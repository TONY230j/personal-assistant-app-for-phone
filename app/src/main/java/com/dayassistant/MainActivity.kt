package com.dayassistant

import android.Manifest
import android.content.Context
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
private val timeFmt = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
private val Pine @Composable get() = MaterialTheme.colorScheme.primary
private val Alert @Composable get() = MaterialTheme.colorScheme.error
private val Card @Composable get() = MaterialTheme.colorScheme.surfaceContainer

data class Screen(val tasks: List<Task> = emptyList(), val mails: List<SavedMail> = emptyList(), val busy: List<Busy> = emptyList(), val calendar: Boolean = false, val facts: List<Fact> = emptyList(), val talk: List<Said> = emptyList(),
                  val ahead: List<List<Busy>> = emptyList(), val times: Map<Space, List<Int>> = emptyMap(), val clients: List<Client> = emptyList(), val invoices: List<Invoice> = emptyList(), val posts: List<Post> = emptyList(), val notice: String = "", val closed: List<Task> = emptyList()) {
    fun only(sp: Space?) = if (sp == null) this else copy(tasks = tasks.filter { it.space == sp }, closed = closed.filter { it.space == sp }, mails = mails.filter { it.space == sp }, facts = facts.filter { it.space == sp }, talk = talk.filter { it.space == sp },
        clients = if (sp == Space.FREELANCE) clients else emptyList(), invoices = if (sp == Space.FREELANCE) invoices else emptyList(), posts = if (sp == Space.CONTENT) posts else emptyList())
}
/** What can be done with several ticked tasks at once. */
enum class Many { DONE, DROP, MOVE, YES, NO, LATER }
interface Actions { fun done(t: Task) {}; fun yes(t: Task) {}; fun move(m: SavedMail, s: Space) {}; fun add(title: String, s: Space) {}; fun update() {}; fun command(said: String) {}; fun listen() {}; fun stopListening() {}; fun forget(f: Fact) {}; fun pick(s: Space?) {}; fun moveFact(f: Fact, s: Space) {}
    fun no(t: Task) { done(t) }; fun unyes(t: Task) {}; fun drop(t: Task) {}; fun later(t: Task, on: Boolean) {}; fun decide() {}; fun place(t: Task, s: Space) {}; fun many(kind: Many, l: List<Task>, s: Space? = null) {}; fun undone(t: Task) {}; fun took(t: Task, minutes: Int) {}; fun paid(i: Invoice, yes: Boolean) {}; fun dropInvoice(i: Invoice) {}; fun dropClient(x: Client) {}; fun stage(p: Post, s: Stage) {}; fun dropPost(p: Post) {}; fun share(text: String) {} }

/** The library's new text menu (Compose 1.10.0) can crash when you leave a screen with text still selected, so the older menu is used. Must run before the first screen is drawn. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun steadyTextMenu() { androidx.compose.foundation.ComposeFoundationFlags.isNewContextMenuEnabled = false }

class MainActivity : ComponentActivity() {
    private val shared = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); steadyTextMenu()
        enableEdgeToEdge(); Looks.load(this); Spaces.load(this); Voice.load(this)
        kotlin.concurrent.thread { runCatching { if (Store(applicationContext).use { it.recheck() } > 0) Sync.changed.value++ } }
        BriefWorker.schedule(this); if (savedInstanceState == null) wanted(intent)
        setContent {
            val c = LocalContext.current; val scope = rememberCoroutineScope()
            val tick by Sync.changed.collectAsState(); val status by Sync.status.collectAsState()
            val s by produceState(Screen(), tick) {
                value = withContext(Dispatchers.IO) { Store(c).use { Screen(it.tasks(), it.mails(), PhoneCalendar.day(c, LocalDate.now()), PhoneCalendar.allowed(c), it.facts(), it.talk(), (1L..6L).map { d -> PhoneCalendar.day(c, LocalDate.now().plusDays(d)) }, it.times(), it.clients(), it.invoices(), it.posts(), notice(c, it), it.closed(LocalDateTime.now())) } }
            }
            LaunchedEffect(tick) { withContext(Dispatchers.IO) { Link.soon(c.applicationContext) } }
            val look by Looks.now.collectAsState(); val dark = Looks.dark(look)
            LaunchedEffect(dark) { val t = android.graphics.Color.TRANSPARENT; val st = if (dark) androidx.activity.SystemBarStyle.dark(t) else androidx.activity.SystemBarStyle.light(t, t); enableEdgeToEdge(st, st) }
            val space by Spaces.now.collectAsState()
            var thinking by remember { mutableStateOf(false) }; val hearing by Voice.now.collectAsState(); val note by Voice.note.collectAsState()
            val voice = remember { arrayOfNulls<Voice>(1) }
            fun command(said: String, spoken: Boolean) { Voice.note.value = ""; val sp = Spaces.now.value; scope.launch {
                thinking = true
                val reply = withContext(Dispatchers.IO) {
                    val before = Store(c).use { db -> db.talk().lastOrNull { it.mine && it.space == sp }?.text.also { db.say(true, said, sp) } }; Sync.changed.value++
                    val x = try { Commands.run(c, said, before, sp) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { "That did not work: ${e.message}" }
                    Store(c).use { it.say(false, x, sp) }; Sync.changed.value++; x
                }
                thinking = false; if (spoken) voice[0]?.say(reply)
            } }
            val popup = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r -> r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { command(Native.latin(it), true) } }
            fun openPopup() { runCatching { popup.launch(Voice.intent()) }.onFailure { Voice.note.value = "This phone has no speech service. Use the microphone on your keyboard, or type." } }
            DisposableEffect(Unit) { voice[0] = Voice(c, { command(it, true) }, ::openPopup); onDispose { voice[0]?.close(); voice[0] = null } }
            val micAsk = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) voice[0]?.start() else openPopup() }
            fun listen() { if (c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) voice[0]?.start() else micAsk.launch(Manifest.permission.RECORD_AUDIO) }
            val wanted by Voice.wanted.collectAsState()
            val page by shared.collectAsState(); LaunchedEffect(page) { page?.let { shared.value = null; command("summarise page $it", false) } }
            LaunchedEffect(wanted) { if (wanted > 0) { Voice.wanted.value = 0; listen() } }
            val actions = remember { object : Actions {
                fun db(f: Store.() -> Unit) { scope.launch(Dispatchers.IO) { Store(c).use { it.f() }; Sync.changed.value++ } }
                override fun done(t: Task) = db { done(t.id) }
                override fun no(t: Task) = db { no(t) }
                override fun undone(t: Task) = db { undone(t.id) }
                override fun unyes(t: Task) = db { unconfirm(t) }
                override fun drop(t: Task) = db { done(t.id, How.DROPPED) }
                override fun later(t: Task, on: Boolean) = db { later(t.id, on) }
                override fun place(t: Task, s: Space) = db { place(t.id, s) }
                override fun took(t: Task, minutes: Int) = db { took(t.id, minutes) }
                override fun paid(i: Invoice, yes: Boolean) = db { paid(i.no, if (yes) LocalDate.now() else null) }
                override fun dropInvoice(i: Invoice) = db { dropInvoice(i.no) }
                override fun dropClient(x: Client) = db { dropClient(x.id) }
                override fun stage(p: Post, s: Stage) = db { stage(p.id, s) }
                override fun dropPost(p: Post) = db { dropPost(p.id) }
                override fun share(text: String) { runCatching { c.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text), null)) } }
                override fun yes(t: Task) = db { confirm(t) }
                override fun move(m: SavedMail, s: Space) = db { moveSender(m, s) }
                override fun add(title: String, s: Space) = db { val n = LocalDateTime.now(); val d = Dates.parse(title, n); addTask(title, s, d, null, d != null && d <= n.plusDays(1), null, false, "You added this.") }
                override fun command(said: String) = command(said, false)
                override fun listen() { listen() }
                override fun stopListening() { voice[0]?.stop() }
                override fun pick(s: Space?) = Spaces.set(c, s)
                override fun moveFact(f: Fact, s: Space) = db { moveFact(f.id, s) }
                override fun forget(f: Fact) = db { forget(f.id) }
                override fun update() { scope.launch { Sync.run(c.applicationContext) } }
            } }
            App(s, status, LocalDateTime.now(), actions, start = if (intent?.action == android.content.Intent.ACTION_SEND) 1 else 0, look = look, hearing = hearing, note = note, thinking = thinking, space = space) { Setup() }
        }
    }
    private fun wanted(i: android.content.Intent?) {
        if (i?.action == Voice.SPEAK) Voice.wanted.value++
        if (i?.action == android.content.Intent.ACTION_SEND) { // a web page shared from the browser
            val u = Regex("https?://\\S+").find(i.getStringExtra(android.content.Intent.EXTRA_TEXT).orEmpty())?.value
            if (u == null) Voice.note.value = "Please share a web page. That had no link in it." else shared.value = u
        }
    }
    override fun onNewIntent(i: android.content.Intent) { super.onNewIntent(i); wanted(i) }
    override fun onStart() { super.onStart(); Sync.changed.value++; Brain.warm(applicationContext) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun App(all: Screen, status: String, now: LocalDateTime, act: Actions, start: Int = 0, look: Look = Look.LIGHT, hearing: String? = null, note: String = "", thinking: Boolean = false, space: Space? = null, setup: @Composable () -> Unit) = MaterialTheme(Looks.colors(look)) {
    var tab by remember { mutableIntStateOf(start) }; var open by remember { mutableStateOf<String?>(null) }
    var ended by remember { mutableStateOf<Task?>(null) }
    var part by remember { mutableIntStateOf(0) } // Tasks: 0 open, 1 closed, 2 to decide
    var undo by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    val a = remember(act) { object : Actions by act {
        private fun offer(text: String, f: () -> Unit) { ended = null; undo = text to f }
        override fun done(t: Task) { act.done(t); undo = null; if (!t.ask) ended = t }
        override fun no(t: Task) { act.no(t); offer("You said No: ${t.title}") { act.undone(t) } }
        override fun yes(t: Task) { act.yes(t); offer("Added: ${t.title}") { act.unyes(t) } }
        override fun drop(t: Task) { act.drop(t); offer("${if (t.ask) "Deleted" else "Not needed"}: ${t.title}") { act.undone(t) } }
        override fun later(t: Task, on: Boolean) { act.later(t, on); offer("Waiting in Tasks > To decide: ${t.title}") { act.later(t, !on) } }
        override fun decide() { part = 2; tab = 2; open = null }
        override fun many(kind: Many, l: List<Task>, s: Space?) {
            if (l.isEmpty()) return; val n = if (l.size == 1) "1 task" else "${l.size} tasks"
            when (kind) {
                Many.DONE -> { l.forEach(act::done); offer("$n marked done") { l.forEach(act::undone) } }
                Many.DROP -> { l.forEach(act::drop); offer("$n closed as not needed") { l.forEach(act::undone) } }
                Many.NO -> { l.forEach(act::no); offer("You said No to $n") { l.forEach(act::undone) } }
                Many.LATER -> { l.forEach { act.later(it, true) }; offer("$n waiting in Tasks > To decide") { l.forEach { act.later(it, false) } } }
                Many.YES -> { l.forEach(act::yes); offer("$n added") { l.asReversed().forEach(act::unyes) } }
                Many.MOVE -> if (s != null) { l.forEach { act.place(it, s) }; offer("$n moved to ${s.label}") { l.forEach { act.place(it, it.space) } } }
            }
        }
    } }
    val s = all.only(space); val mail = s.mails.find { it.id == open }
    BackHandler(open != null) { open = null }
    LaunchedEffect(hearing != null) { if (hearing != null) { tab = 1; open = null } }
    Scaffold(bottomBar = {
        Column(Modifier.background(Card).imePadding()) {
            ended?.let { t -> if (tab != 4) Took(t, { a.took(t, it); ended = null }, { a.undone(t); ended = null }) { ended = null } }
            undo?.let { (text, f) -> if (tab != 4) Row(Modifier.fillMaxWidth().padding(16.dp, 6.dp, 8.dp, 0.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(text, Modifier.weight(1f), maxLines = 2, fontWeight = FontWeight.Medium); TextButton({ f(); undo = null }) { Text("Undo") }; TextButton({ undo = null }) { Text("OK") } } }
            if (tab != 4) InputBar(a, hearing, note) { tab = 1; open = null }
            if (!WindowInsets.isImeVisible) NavigationBar(containerColor = Card) {
                listOf("Today", "Talk", "Tasks", "Messages", "Setup").forEachIndexed { i, n ->
                    NavigationBarItem(tab == i, { tab = i; part = 0; open = null }, icon = { Text(listOf("◷", "❝", "✓", "✉", "⚙")[i], style = MaterialTheme.typography.titleLarge) }, label = { Text(n) })
                }
            }
        }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (tab != 4) Box(Modifier.padding(20.dp, 8.dp, 0.dp, 0.dp)) { Chips(space, true) { a.pick(it) } }
            Box(Modifier.fillMaxSize()) {
            when {
                mail != null -> MailDetail(mail, a) { open = null }
                tab == 0 -> Today(s, all, status, now, a) { open = it }
                tab == 1 -> Talk(s, status, thinking, a)
                tab == 2 -> Work(s, space, now, a, part, { part = it }) { open = it }
                tab == 3 -> Mails(s, space) { open = it }
                else -> setup()
            } }
        }
    }
}

@Composable
private fun Took(t: Task, took: (Int) -> Unit, undo: () -> Unit, skip: () -> Unit) = Column(Modifier.fillMaxWidth().padding(16.dp, 10.dp, 16.dp, 0.dp)) {
    Text("Done: ${t.title}", maxLines = 1, fontWeight = FontWeight.Medium); Text("How long did it take? Your answers make the next plans fit you.", style = MaterialTheme.typography.bodySmall)
    Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        listOf(15 to "15 min", 30 to "30 min", 60 to "1 hour", 120 to "2 hours", 180 to "3 hours", 240 to "4 or more").forEach { (m, n) -> SuggestionChip({ took(m) }, { Text(n) }) }
    }
    Row { TextButton(skip) { Text("Skip") }; TextButton(undo) { Text("Not done, undo") } }
}

/** Tasks, and the parts that belong to one space only: clients and invoices (Freelancing), content calendar (Content). */
@Composable
private fun Work(s: Screen, sp: Space?, now: LocalDateTime, a: Actions, part: Int, show: (Int) -> Unit, open: (String) -> Unit) {
    var tab by remember { mutableStateOf("Tasks") }
    val parts = listOf("Tasks") + (if (sp == null || sp == Space.FREELANCE) listOf("Clients", "Invoices") else emptyList()) + (if (sp == null || sp == Space.CONTENT) listOf("Content") else emptyList())
    val now1 = if (tab in parts) tab else "Tasks"
    Column(Modifier.fillMaxSize()) {
        if (parts.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(20.dp, 4.dp, 20.dp, 0.dp), Arrangement.spacedBy(8.dp)) { parts.forEach { p -> FilterChip(now1 == p, { tab = p }, { Text(p) }) } }
        when (now1) { "Clients" -> Clients(s, now, a, open); "Invoices" -> Invoices(s, now, a); "Content" -> Posts(s, now, a); else -> Tasks(s, sp, a, part, show, open) }
    }
}

@Composable
private fun Box1(content: @Composable ColumnScope.() -> Unit) = Surface(color = Card, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) { Column(Modifier.padding(14.dp, 12.dp, 8.dp, 4.dp), content = content) }

@Composable
private fun Clients(s: Screen, now: LocalDateTime, a: Actions, open: (String) -> Unit) = Page {
    item { Text("Clients", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold); Text("To add one, say \"Ravi is my client\".", style = MaterialTheme.typography.bodySmall) }
    items(s.clients, { it.id }) { x ->
        val w = Memory.words(x.name); fun hit(t: String) = w.isNotEmpty() && Memory.words(t).containsAll(w)
        // Only Freelancing is searched, so a friend with the same name is not mixed in.
        val mails = s.mails.filter { it.space == Space.FREELANCE && hit(it.sender) }; val ids = mails.map { it.id }.toSet()
        val tasks = s.tasks.filter { !it.ask && it.space == Space.FREELANCE && (it.mailId in ids || hit(it.title)) }; val unpaid = s.invoices.filter { it.client.equals(x.name, true) && it.paid == null }
        Box1 {
            Text(x.name, fontWeight = FontWeight.Medium)
            Text(if (tasks.isEmpty()) "No open tasks" else tasks.joinToString("\n") { "• " + it.title }, style = MaterialTheme.typography.bodyMedium)
            if (unpaid.isNotEmpty()) Text("Unpaid: ${Money.show(unpaid.sumOf { it.paise })}" + if (unpaid.any { it.late(now.toLocalDate()) > 0 }) ", overdue" else "", color = if (unpaid.any { it.late(now.toLocalDate()) > 0 }) Alert else MaterialTheme.colorScheme.onSurface)
            mails.firstOrNull()?.let { Text("Last message ${it.received.format(dayFmt)}: ${it.summary.ifEmpty { it.subject }}", maxLines = 2, style = MaterialTheme.typography.bodySmall) }
            Row(Modifier.fillMaxWidth(), Arrangement.End) { mails.firstOrNull()?.let { m -> TextButton({ open(m.id) }) { Text("See message") } }; TextButton({ a.dropClient(x) }) { Text("Remove") } }
        }
    }
}

@Composable
private fun Invoices(s: Screen, now: LocalDateTime, a: Actions) {
    var drop by remember { mutableStateOf<Invoice?>(null) }; val today = now.toLocalDate(); val open = s.invoices.filter { it.paid == null }.sortedBy { it.due ?: LocalDate.MAX }; val paid = s.invoices.filter { it.paid != null }
    drop?.let { i -> AlertDialog({ drop = null }, { TextButton({ a.dropInvoice(i); drop = null }) { Text("Delete") } }, dismissButton = { TextButton({ drop = null }) { Text("Keep") } }, title = { Text("Delete invoice ${i.no}?") }, text = { Text("${i.client}, ${Money.show(i.paise)}. This cannot be undone.") }) }
    @Composable fun row(i: Invoice) = Box1 {
        Text("${i.client}  ·  ${Money.show(i.paise)}", fontWeight = FontWeight.Medium)
        Text(Money.line(i, today).substringBefore(":") + (if (i.what.isEmpty()) "" else ", ${i.what}") + ", " + Money.line(i, today).substringAfterLast(", "), style = MaterialTheme.typography.bodySmall, color = if (i.late(today) > 0) Alert else MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(), Arrangement.End) { TextButton({ drop = i }) { Text("Delete") }; TextButton({ a.share(Money.text(i)) }) { Text("Share") }; if (i.paid == null) Button({ a.paid(i, true) }) { Text("Paid") } else TextButton({ a.paid(i, false) }) { Text("Not paid") } }
    }
    Page {
        item { Text("Invoices", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold); Text("Say \"Invoice Ravi 5000 for logo, due Friday\". This is a simple payment note, not a GST tax invoice. The app never sends it by itself.", style = MaterialTheme.typography.bodySmall) }
        if (open.isNotEmpty()) head("Unpaid: ${Money.show(open.sumOf { it.paise })}")
        items(open, { it.no }) { row(it) }
        if (paid.isNotEmpty()) head("Paid")
        items(paid, { it.no }) { row(it) }
        if (s.invoices.isNotEmpty()) item { OutlinedButton({ a.share(Money.csv(s.invoices)) }) { Text("Save a copy of all invoices") } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Posts(s: Screen, now: LocalDateTime, a: Actions) {
    val (posted, open) = s.posts.partition { it.stage == Stage.POSTED }
    Page {
        item { Text("Content calendar", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold); Text("Say \"Plan a reel about editing tips on Friday\".", style = MaterialTheme.typography.bodySmall) }
        (open.groupBy { it.date }.toList() + (if (posted.isEmpty()) emptyList() else listOf(null to posted.takeLast(10).reversed()))).forEach { (d, l) ->
            head(if (l[0].stage == Stage.POSTED) "Posted" else d?.format(dayFmt)?.plus(if (d < now.toLocalDate()) " (late)" else "") ?: "No date")
            items(l, { it.id }) { p -> Box1 {
                Text(p.title, fontWeight = FontWeight.Medium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { Stage.entries.forEach { x -> FilterChip(p.stage == x, { a.stage(p, x) }, { Text(x.label) }) } }
                Row(Modifier.fillMaxWidth(), Arrangement.End) { TextButton({ a.dropPost(p) }) { Text("Delete") } }
            } }
        }
    }
}

/** The one place to give input: speak or type, on every screen except Setup. */
@Composable
private fun InputBar(a: Actions, hearing: String?, note: String, sent: () -> Unit) {
    var said by remember { mutableStateOf("") }; val keys = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    fun send() { if (said.isNotBlank()) { a.command(said.trim()); said = ""; keys?.hide(); sent() } }
    Column(Modifier.fillMaxWidth().padding(12.dp, 8.dp)) {
        if (note.isNotEmpty()) Text(note, Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (hearing != null) {
                Text(hearing.ifEmpty { "Listening..." }, Modifier.weight(1f).padding(vertical = 16.dp), color = Pine, fontWeight = FontWeight.Medium)
                Button({ a.stopListening() }) { Text("Finish") }
            } else {
                OutlinedTextField(said, { said = it }, Modifier.weight(1f), placeholder = { Text("Ask or tell me", maxLines = 1) }, maxLines = 4, shape = RoundedCornerShape(24.dp),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences, imeAction = androidx.compose.ui.text.input.ImeAction.Send),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { send() }))
                val lang by Voice.language.collectAsState(); val c = LocalContext.current
                if (said.isBlank()) TextButton({ Voice.choose(c, Lang.entries[(lang.ordinal + 1) % 3]) }, contentPadding = PaddingValues(0.dp), modifier = Modifier.width(40.dp)) { Text(lang.short) }
                if (said.isBlank()) Button({ a.listen() }) { Text("Speak") } else Button({ send() }) { Text("Send") }
            }
        }
    }
}

@Composable
private fun Talk(s: Screen, status: String, thinking: Boolean, a: Actions) {
    var memory by remember { mutableStateOf(false) }; val list = androidx.compose.foundation.lazy.rememberLazyListState()
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(20.dp, 12.dp, 20.dp, 4.dp), Arrangement.spacedBy(8.dp)) {
            FilterChip(!memory, { memory = false }, { Text("Chat") }); FilterChip(memory, { memory = true }, { Text("Memory (${s.facts.size})") })
        }
        if (memory) Page {
            item { Text("What you told me. Say or type \"Remember that...\" to add more. It stays on this phone, also after app updates.", style = MaterialTheme.typography.bodySmall) }
            grouped(s.facts, Fact::space, s.facts.map { it.space }.distinct().size > 1, { it.id }) { f -> Surface(color = Card, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) { Row(Modifier.padding(14.dp, 6.dp, 4.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { SelectionContainer { Text(f.text) }; Text(f.at.format(dayFmt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                var menu by remember { mutableStateOf(false) }
                Box { TextButton({ menu = true }) { Text("Move") }; DropdownMenu(menu, { menu = false }) { Space.entries.filter { it != Space.IGNORE && it != f.space }.forEach { x -> DropdownMenuItem({ Text(x.label) }, { menu = false; a.moveFact(f, x) }) } } }
                TextButton({ a.forget(f) }) { Text("Delete") }
            } } }
        } else {
            LaunchedEffect(s.talk.size, thinking) { list.scrollToItem(0) }
            LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(20.dp, 8.dp), reverseLayout = true, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (thinking) item { Text("Thinking...", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                else if (status.isNotEmpty()) item { Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                val last = s.talk.lastOrNull(); val before = s.talk.dropLast(1).lastOrNull { it.mine }
                if (!thinking && last?.text == Commands.UNSURE && before != null) item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ a.command("remember that ${before.text}") }) { Text("Remember") }; OutlinedButton({ a.command("add task ${before.text}") }) { Text("Make a task") }
                } }
                if (!thinking && last != null && last.text.startsWith(Memory.NOT_SAVED) && before != null) item { Button({ a.command("research ${before.text}") }) { Text("Research it") } }
                items(s.talk.reversed(), { it.id }) { x -> Row(Modifier.fillMaxWidth(), if (x.mine) Arrangement.End else Arrangement.Start) {
                    Surface(color = if (x.mine) MaterialTheme.colorScheme.secondaryContainer else Card, shape = RoundedCornerShape(14.dp), modifier = Modifier.widthIn(max = 310.dp)) { SelectionContainer { Text(links(x.text), Modifier.padding(14.dp, 10.dp)) } }
                } }
                if (s.talk.isEmpty()) item { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Tap Speak, or type below. For example:")
                    listOf("Remember that I charge 500 rupees per reel", "What do I charge?", "Remind me to call Ravi tomorrow at 5 pm", "What is pending?", "Summarise my mails", "Plan my week", "Invoice Ravi 5000 for logo, due Friday", "Plan a reel about editing tips on Friday").forEach { SuggestionChip({ a.command(it) }, { Text(it) }) }
                } }
            }
        }
    }
}

/** Permissions that are off although the app needs them. Android turns chat reading and phone control off after an update. */
private fun notice(c: android.content.Context, db: Store): String = listOfNotNull(
    "Chat reading is off. Android can turn it off after an update. Turn it on again in Setup, part 4.".takeIf { !ScreenReader.allowed(c) && ScreenReader.used(c) },
    "Notifications are off, so reminders and the daily brief cannot reach you. Allow them in Setup, part 6.".takeIf { !c.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled() },
    Backup.notice(c, db.clients().isNotEmpty() || db.invoices().isNotEmpty() || db.facts().isNotEmpty() || db.tasks().size > 5),
).joinToString("\n")

/** Makes web links tappable. */
@Composable
private fun links(t: String) = androidx.compose.ui.text.buildAnnotatedString { append(t); val st = androidx.compose.ui.text.TextLinkStyles(androidx.compose.ui.text.SpanStyle(color = Pine, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline))
    Regex("https://\\S+").findAll(t).forEach { addLink(androidx.compose.ui.text.LinkAnnotation.Url(it.value, st), it.range.first, it.range.last + 1) } }

/** In "All", each space gets its own heading, so nothing is mixed. */
private fun <T : Any> LazyListScope.grouped(l: List<T>, space: (T) -> Space, heads: Boolean, key: (T) -> Any, row: @Composable (T) -> Unit) {
    if (!heads) items(l, key) { row(it) } else l.groupBy(space).toSortedMap().forEach { (sp, x) -> head(sp.label); items(x, key) { row(it) } }
}

private fun LazyListScope.head(t: String, sub: String? = null) = item {
    Column(Modifier.padding(top = 14.dp)) {
        Text(t, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Page(content: LazyListScope.() -> Unit) = LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Today(s: Screen, all: Screen, status: String, now: LocalDateTime, a: Actions, open: (String) -> Unit) {
    // Planned over all spaces, so two spaces never get the same time; only the open space is shown.
    val (days, left) = remember(all, now.withSecond(0).withNano(0)) { Ahead.days(all.tasks, listOf(all.busy) + all.ahead, now, all.times) }
    val ids = s.tasks.map { it.id }.toSet(); val ask = s.tasks.filter { it.ask && !it.later }; val wait = s.tasks.count { it.later }; var view by remember { mutableIntStateOf(0) }
    val warn = s.mails.filter { it.verdict == Verdict.WARN && it.received.isAfter(now.minusDays(3)) }
    var picked by remember { mutableStateOf<Set<Long>?>(null) }; BackHandler(picked != null) { picked = null }; if (ask.isEmpty() && picked != null) picked = null
    Page {
        item {
            Text(now.format(dayFmt), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text(BriefWorker.briefText(s.tasks, now, true).first + s.invoices.filter { it.late(now.toLocalDate()) > 0 }.let { if (it.isEmpty()) "" else "  ·  ${Money.show(it.sumOf { i -> i.paise })} overdue" }, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            OutlinedButton({ a.update() }) { Text("Update messages") }
            if (status.isNotEmpty()) Text(status, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium)
        }
        if (s.notice.isNotEmpty()) item { Text(s.notice, color = Alert) }
        if (ask.isNotEmpty()) {
            head("Is this work for you?", "I am not sure about these. Yes adds the task and trusts the sender. Later keeps it until you decide.")
            if (ask.size > 1) item { FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { val p = picked; val l = ask.filter { it.id in p.orEmpty() }
                if (p == null) OutlinedButton({ picked = emptySet() }) { Text("Select") } else {
                    OutlinedButton({ picked = if (l.size == ask.size) emptySet() else ask.map { it.id }.toSet() }) { Text(if (l.size == ask.size) "Select none" else "Select all") }
                    OutlinedButton({ a.many(Many.NO, l); picked = null }, enabled = l.isNotEmpty()) { Text("No to ${l.size}") }
                    OutlinedButton({ a.many(Many.LATER, l); picked = null }, enabled = l.isNotEmpty()) { Text("Later") }
                    Button({ a.many(Many.YES, l); picked = null }, enabled = l.isNotEmpty()) { Text("Yes to ${l.size}") }
                    TextButton({ picked = null }) { Text("Cancel") } } } }
            items(ask, { "a${it.id}" }) { t -> TaskCard(t, open, picked = picked?.contains(t.id), pick = { picked = picked.orEmpty().toggle(t.id) }) {
                TextButton({ a.later(t, true) }) { Text("Later") }; TextButton({ a.no(t) }) { Text("No") }; Button({ a.yes(t) }) { Text("Yes") }
            } }
        }
        if (wait > 0) item { OutlinedButton({ a.decide() }) { Text("To decide ($wait)") } }
        val alerts = s.mails.filter { it.why == Rules.ALERT && it.received.isAfter(now.minusDays(2)) }
        if (alerts.isNotEmpty()) {
            head("Was this you?", "Payments and logins from the last 2 days. If one was not you, use your bank's own app or the number on your card, not a link in the mail.")
            items(alerts, { "x${it.id}" }) { MailRow(it, open) }
        }
        head("Plan", Habits.explain(all.times))
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("Today", "Tomorrow", "Week").forEachIndexed { i, n -> FilterChip(view == i, { view = i }, { Text(n) }) } } }
        for (d in if (view == 2) days else listOf(days[view])) {
            val lines = (d.slots.filter { it.task.id in ids }.map { it.start to it } + d.busy.map { it.start to it }).sortedBy { it.first }; val posts = s.posts.filter { it.date == d.date && it.stage != Stage.POSTED }
            if (view == 2 && (lines.isNotEmpty() || posts.isNotEmpty())) head(d.date.format(dayFmt))
            if (view != 2 && lines.isEmpty() && posts.isEmpty()) item { Text(if (view == 1) "Nothing planned for tomorrow." else if (s.tasks.none { !it.ask }) "No open tasks." else "No free time left before 7 pm.") }
            items(lines) { (at, x) -> Row(Modifier.fillMaxWidth()) {
                Text(if (x is Busy && x.allDay) "All day" else at.format(timeFmt), Modifier.width(78.dp).padding(top = 14.dp), style = MaterialTheme.typography.bodySmall)
                if (x is Slot) TaskCard(x.task, open, if (Ahead.late(x)) "This is after its due time." else null) { TextButton({ a.done(x.task) }) { Text("Done") } }
                else Text((x as Busy).title + "  (calendar)", Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(10.dp)).padding(14.dp))
            } }
            items(posts, { "p${it.id}" }) { p -> Row(Modifier.fillMaxWidth()) { Text("To post", Modifier.width(78.dp).padding(top = 14.dp), style = MaterialTheme.typography.bodySmall); Text("${p.title} (${p.stage.label})", Modifier.fillMaxWidth().background(Card, RoundedCornerShape(10.dp)).padding(14.dp)) } }
        }
        val later = days.drop(1).sumOf { d -> d.slots.count { it.task.id in ids } }; val none = left.filter { it.id in ids }
        if (view == 0 && later > 0) item { Text("$later more planned after today. See Week.", style = MaterialTheme.typography.bodySmall) }
        if (none.isNotEmpty()) {
            head("No room in the next 7 days")
            items(none, { "l${it.id}" }) { t -> TaskCard(t, open) { TextButton({ a.done(t) }) { Text("Done") } } }
        }
        if (warn.isNotEmpty()) {
            head("Be careful", "These look like scams. No task was made.")
            items(warn, { "w${it.id}" }) { MailRow(it, open) }
        }
    }
}

private fun copy(c: Context, text: String) = c.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("text", text))

@Composable
private fun TaskCard(t: Task, open: (String) -> Unit, note: String? = null, picked: Boolean? = null, pick: (() -> Unit)? = null, buttons: @Composable RowScope.() -> Unit) = Surface(color = if (picked == true) MaterialTheme.colorScheme.secondaryContainer else Card, shape = RoundedCornerShape(10.dp),
    modifier = Modifier.fillMaxWidth().then(if (pick != null && picked != null) Modifier.toggleable(picked, role = androidx.compose.ui.semantics.Role.Checkbox) { pick() } else Modifier)) {
    Row(verticalAlignment = Alignment.CenterVertically) { if (picked != null) Checkbox(picked, null, Modifier.padding(start = 12.dp))
    Column(Modifier.padding(14.dp, 12.dp, 8.dp, if (picked != null) 12.dp else 4.dp)) {
        // While ticking, a press anywhere on the card ticks it, so text is selectable only outside that mode.
        if (picked != null) Text(t.title, fontWeight = FontWeight.Medium) else SelectionContainer { Text(t.title, fontWeight = FontWeight.Medium) }
        val due = t.due?.let { "Due ${it.format(dayFmt)}" + if (it.hour == 23 && it.minute == 59) (t.dueWords?.let { w -> " (\"$w\")" } ?: "") else ", ${it.format(timeFmt)}" } ?: t.dueWords?.let { "Due: \"$it\"" }
        Text(listOfNotNull(t.space.label, due, if (t.urgent) "Urgent" else null).joinToString("  ·  "), style = MaterialTheme.typography.bodySmall,
            color = if (t.urgent) Alert else MaterialTheme.colorScheme.onSurfaceVariant)
        if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = Alert)
        if (t.ask || t.why.contains("check")) Text(t.why, style = MaterialTheme.typography.bodySmall)
        if (picked == null) Row(Modifier.fillMaxWidth(), Arrangement.End, Alignment.CenterVertically) {
            if (t.mailId != null) { TextButton({ open(t.mailId) }) { Text("See message") }; Spacer(Modifier.weight(1f)) }
            buttons()
        }
    } }
}
private fun Set<Long>.toggle(id: Long) = if (id in this) this - id else this + id

@Composable
private fun Chips(sel: Space?, all: Boolean, pick: (Space?) -> Unit) = Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
    if (all) FilterChip(sel == null, { pick(null) }, { Text("All") })
    Space.entries.filter { it != Space.IGNORE }.forEach { FilterChip(sel == it, { pick(it) }, { Text(it.label) }) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Tasks(s: Screen, sp: Space?, a: Actions, part: Int, show: (Int) -> Unit, open: (String) -> Unit) {
    val c = LocalContext.current; var text by remember { mutableStateOf("") }; val old = part == 1; val wait = s.tasks.filter { it.later }; var menu by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<Set<Long>?>(null) }; BackHandler(picked != null) { picked = null }; if (part != 0 && picked != null) picked = null
    val list = Planner.order(s.tasks); if (list.isEmpty() && picked != null) picked = null
    val l = list.filter { it.id in picked.orEmpty() } // only what is on the screen now can be changed
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) { Page {
            item { Text("Tasks", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold) }
            item { FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(part == 0, { show(0) }, { Text("Open (${list.size})") }); FilterChip(part == 2, { show(2) }, { Text("To decide (${wait.size})") }); FilterChip(old, { show(1) }, { Text("Recently closed (${s.closed.size})") })
                if (part == 0 && picked == null && list.isNotEmpty()) TextButton({ picked = emptySet() }) { Text("Select") } } }
            if (old) {
                item { Text(if (s.closed.isEmpty()) "Nothing was closed in the last 30 days." else "Tapped by mistake? Bring it back here. Kept in this list for 30 days.", style = MaterialTheme.typography.bodySmall) }
                items(s.closed, { "c${it.id}" }) { t -> TaskCard(t.copy(urgent = false, ask = false, why = ""), open, null) {
                    Text(closedText(t), Modifier.weight(1f).padding(end = 8.dp), style = MaterialTheme.typography.bodySmall); TextButton({ a.undone(t) }) { Text("Bring back") } } }
            } else if (part == 2) {
                item { Text(if (wait.isEmpty()) "Nothing is waiting. Tap Later on a question to keep it here." else "These stay here until you choose. They are not in your plan and send no reminders. Go ahead makes a task and trusts the sender. No means not work. Delete removes only this one.", style = MaterialTheme.typography.bodySmall) }
                grouped(wait, Task::space, sp == null, { "d${it.id}" }) { t -> TaskCard(t, open) { TextButton({ a.drop(t) }) { Text("Delete") }; TextButton({ a.no(t) }) { Text("No") }; Button({ a.yes(t) }) { Text("Go ahead") } } }
            } else {
                if (picked == null) item { Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(text, { text = it }, Modifier.weight(1f), label = { Text("Add a${sp?.let { " " + it.label.lowercase() } ?: ""} task") }, singleLine = true)
                    TextButton({ a.add(text.trim(), sp ?: Memory.guess(text) ?: Space.PERSONAL); text = "" }, enabled = text.isNotBlank()) { Text("Add") }
                } }
                if (list.isEmpty()) item { Text("No open tasks here.") }
                grouped(list, Task::space, sp == null, { it.id }) { t -> TaskCard(t, open, picked = picked?.contains(t.id), pick = { picked = picked.orEmpty().toggle(t.id) }) { TextButton({ a.done(t) }) { Text("Done") } } }
            }
        } }
        if (picked != null) Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).padding(16.dp, 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) { Text("${l.size} selected", Modifier.weight(1f), fontWeight = FontWeight.Medium)
                TextButton({ picked = if (l.size == list.size) emptySet() else list.map { it.id }.toSet() }) { Text(if (l.size == list.size) "Select none" else "Select all") }; TextButton({ picked = null }) { Text("Cancel") } }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { val on = l.isNotEmpty()
                Button({ a.many(Many.DONE, l); picked = null }, enabled = on) { Text("Mark done") }
                OutlinedButton({ a.many(Many.DROP, l); picked = null }, enabled = on) { Text("Not needed") }
                OutlinedButton({ copy(c, l.joinToString("\n") { "• " + it.title }); picked = null }, enabled = on) { Text("Copy") }
                Box { OutlinedButton({ menu = true }, enabled = on) { Text("Move") }; DropdownMenu(menu, { menu = false }) { Space.entries.filter { it != Space.IGNORE }.forEach { x -> DropdownMenuItem({ Text("To ${x.label}") }, { menu = false; a.many(Many.MOVE, l, x); picked = null }) } } } }
        }
    }
}
private fun closedText(t: Task) = when (t.how) { How.DONE -> "Done"; How.NO -> "You said No"; How.DROPPED -> if (t.ask) "Deleted" else "Not needed"; How.AUTO -> "Closed by the app"; How.IGNORED -> "Sender ignored"; else -> "Closed earlier" } + (t.closed?.let { ", ${it.format(dayFmt)}, ${it.format(timeFmt)}" } ?: "")

@Composable
private fun Mails(s: Screen, sp: Space?, open: (String) -> Unit) {
    val list = s.mails
    Page {
        item { Text("Messages", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold) }
        if (list.isEmpty()) item { Text("No messages read yet.") }
        grouped(list, SavedMail::space, sp == null, { it.id }) { MailRow(it, open) }
    }
}

@Composable
private fun MailRow(m: SavedMail, open: (String) -> Unit) = Surface(color = Card, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().clickable { open(m.id) }) {
    Column(Modifier.padding(14.dp)) {
        Text(m.source, style = MaterialTheme.typography.labelSmall, color = Pine)
        Text(m.sender, fontWeight = FontWeight.Medium); Text(m.summary.ifEmpty { m.subject.ifBlank { m.body.take(60) } }, maxLines = if (m.summary.isEmpty()) 1 else 3)
        Text(if (m.verdict == Verdict.WARN) m.why else "${m.space.label}  ·  ${when (m.verdict) { Verdict.TASK -> "Task made"; Verdict.ASK -> "Asked you"; else -> if (m.why == Rules.ALERT) "Check that it was you" else if (m.why == Rules.ADVERT) "Advert" else "Nothing to do" }}",
            style = MaterialTheme.typography.bodySmall, color = if (m.verdict == Verdict.WARN) Alert else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun MailDetail(m: SavedMail, a: Actions, back: () -> Unit) = Page {
    item { TextButton(back) { Text("Back") } }
    item { SelectionContainer { Column { Text(m.subject.ifBlank { "(no subject)" }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold); Text("${m.source}: ${m.sender}\n${if (m.whatsApp) "" else m.address + "\n"}${m.received.format(dayFmt)}, ${m.received.format(timeFmt)}", style = MaterialTheme.typography.bodySmall) } } }
    if (m.summary.isNotEmpty()) { head("Summary", "Written by the AI. The original is below."); item { SelectionContainer { Text(m.summary) } } }
    item { Text("Why: ${m.why}", color = if (m.verdict == Verdict.WARN) Alert else Pine) }
    if (m.cut) item { Text(if (m.whatsApp) "Long chat: only the latest part was read." else "Long mail: only the first part was read. Open Gmail for the rest.", color = Alert) }
    head("Wrong place? Move this sender to")
    item { Chips(m.space, false) { it?.let { s -> a.move(m, s) } } }
    item { OutlinedButton({ a.move(m, Space.IGNORE) }) { Text("Always ignore this sender") } }
    head("Original message", "Press and hold the text to select part of it.")
    item { val c = LocalContext.current; OutlinedButton({ copy(c, m.body) }, enabled = m.body.isNotBlank()) { Text("Copy message") } }
    item { Surface(color = Card, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) { SelectionContainer { Text(m.body.ifBlank { "(no text)" }, Modifier.padding(14.dp)) } } }
}

@Composable
fun Setup() {
    val c = LocalContext.current; val scope = rememberCoroutineScope(); val login = remember { Login(c) }
    var saved by remember { mutableStateOf(login.email) }; var email by remember { mutableStateOf("") }; var pass by remember { mutableStateOf("") }
    var ready by remember { mutableStateOf(Model.ready(c)) }; val ai by DownloadWorker.state.collectAsState(); var wipe by remember { mutableStateOf(false) }
    val prefs = remember { c.getSharedPreferences("download", Context.MODE_PRIVATE) }
    var mobile by remember { mutableStateOf(prefs.getBoolean("mobile", false)) }; var note by remember { mutableStateOf("") }; var busy by remember { mutableStateOf(false) }
    var ctl by remember { mutableStateOf(Control.allowed(c)) }
    var scr by remember { mutableStateOf(ScreenReader.allowed(c)) }; var scrOn by remember { mutableStateOf(ScreenReader.on(c)) }; val sp = remember { ScreenReader.prefs(c) }
    var wa by remember { mutableStateOf(WhatsApp.allowed(c)) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { wa = WhatsApp.allowed(c); scr = ScreenReader.allowed(c); ctl = Control.allowed(c); onPauseOrDispose { } }
    fun go(i: android.content.Intent) { runCatching { c.startActivity(i) }.onFailure { note = "The phone could not open that page." } }
    fun web(u: String) = go(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u)))
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { Sync.changed.value++ }
    val running by remember { androidx.work.WorkManager.getInstance(c).getWorkInfosForUniqueWorkFlow(DownloadWorker.NAME) }.collectAsState(emptyList())
    val loading = running.any { !it.state.isFinished }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) scope.launch { DownloadWorker.import(c.applicationContext, u) } }
    LaunchedEffect(ai, running) { ready = Model.ready(c) }
    LaunchedEffect(Unit) { // clears a download left waiting by version 0.3 or older
        val old = prefs.getLong("id", -1)
        if (old >= 0) { runCatching { c.getSystemService(android.app.DownloadManager::class.java).remove(old) }; prefs.edit().remove("id").apply(); Model.part(c).delete() }
    }
    Page {
        item { Text("Setup", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold) }
        head("Theme")
        item { val look by Looks.now.collectAsState(); @OptIn(ExperimentalLayoutApi::class) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Look.entries.forEach { l -> FilterChip(look == l, { Looks.set(c, l) }, { Text(l.label) }) } } }
        head("Voice language", "Telugu and Hindi are written in English letters.")
        item { val l by Voice.language.collectAsState(); Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Lang.entries.forEach { x -> FilterChip(l == x, { Voice.choose(c, x) }, { Text(x.label) }) } } }
        head("1. Free AI", "2.5 GB, one time. After that the AI works without internet.")
        item { if (ready) Column { Text("Ready"); val way = PhoneAi.way(c); if (way.isNotEmpty()) Text(way, style = MaterialTheme.typography.bodySmall)
            if (way.contains("processor")) TextButton({ PhoneAi.retry(c); note = "Close the app fully and open it again." }) { Text("Try the faster way again") }
        } else Column {
            if (!loading) {
                Row(verticalAlignment = Alignment.CenterVertically) { Switch(mobile, { mobile = it }); Text(if (mobile) "Wi-Fi or mobile data (uses 2.5 GB of your pack)" else "Wi-Fi only", Modifier.padding(start = 12.dp)) }
                Button({ prefs.edit().putBoolean("mobile", mobile).apply(); DownloadWorker.start(c, mobile) }) { Text("Download AI") }
            } else OutlinedButton({ DownloadWorker.stop(c) }) { Text("Stop download") }
            Text(ai.ifEmpty { if (loading) "Waiting for the phone to start the download..." else "" })
            Text("Still not working? Download the file in your browser, then choose it here.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
            Row { TextButton({ web(Model.URL) }) { Text("Open in browser") }; TextButton({ pick.launch(arrayOf("*/*")) }) { Text("Choose file") } }
        } }
        head("2. Gmail", "Read only. This app cannot send or delete mail.")
        if (saved != null) item { Row(verticalAlignment = Alignment.CenterVertically) { Text("Connected: $saved", Modifier.weight(1f)); TextButton({ login.forget(); saved = null }) { Text("Disconnect") } } }
        else item { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Your normal Gmail password will not work here. Google gives a separate 16-letter app password:")
            OutlinedButton({ web("https://myaccount.google.com/signinoptions/two-step-verification") }) { Text("Step 1: Turn on 2-Step Verification") }
            OutlinedButton({ web("https://myaccount.google.com/apppasswords") }) { Text("Step 2: Create app password") }
            Text("Name it Day Assistant, tap Create, and copy the 16 letters.\nStep 3: Paste them below.")
            OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), label = { Text("Gmail address") }, singleLine = true)
            OutlinedTextField(pass, { pass = it }, Modifier.fillMaxWidth(), label = { Text("16-letter app password") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
            Button({
                val p = pass.filterNot { it.isWhitespace() }; val e = email.trim()
                if (!e.contains("@")) note = "Type your full Gmail address."
                else if (p.length != 16) note = "An app password has 16 letters. You typed ${p.length}. Use Step 2, not your normal password."
                else { busy = true; note = "Checking with Gmail..."; scope.launch {
                    note = withContext(Dispatchers.IO) { try { Gmail.check(e, p); login.save(e, p); "" }
                        catch (x: javax.mail.AuthenticationFailedException) { "Gmail refused this login. Check the address, and create a new app password with the same Google account." }
                        catch (x: Exception) { "Gmail could not be reached. Check your internet and try again." } }
                    busy = false; if (note.isEmpty()) { saved = login.email; pass = "" }
                } }
            }, enabled = !busy) { Text("Connect Gmail") }
            if (note.isNotEmpty()) Text(note, color = Alert)
        } }
        head("3. WhatsApp messages you receive", "Reads new message notifications. It cannot reply.")
        item { if (wa) Text("Connected. New messages will be collected from now on.") else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ go(android.content.Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) { Text("Allow notification access") }
            Text("Choose Day Assistant and turn it on. Android lets it see every app's notifications, but this app keeps only WhatsApp ones.\nIf the phone says \"Restricted setting\": open app settings below, tap the three dots at the top, choose Allow restricted settings, then try again.", style = MaterialTheme.typography.bodySmall)
        } }
        head("4. WhatsApp chat on screen", "Optional. Also reads the chat you have open and the replies you send.")
        item { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!scr) {
                Text("This is a powerful Android permission. This app uses it only for WhatsApp, only to read, and never reads what you are still typing. Some bank apps may refuse to open while it is on.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton({ go(android.content.Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("Allow chat reading") }
                Text("Find \"Day Assistant Chat Reader\" in the list (it may be under Downloaded or Installed apps) and turn it on. If it says \"Restricted setting\", use the same steps as in part 3.", style = MaterialTheme.typography.bodySmall)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) { Switch(scrOn, { scrOn = it; sp.edit().putBoolean("on", it).apply() }); Text(if (scrOn) "Reading the open WhatsApp chat" else "Paused", Modifier.padding(start = 12.dp)) }
                val last = sp.getString("last", null)?.let { LocalDateTime.parse(it) }; val layout = sp.getString("layout", null)
                Text(if (last == null) "No chat read yet. Open a WhatsApp chat, then come back here." else "Working. Last chat read ${last.format(dayFmt)}, ${last.format(timeFmt)}.", style = MaterialTheme.typography.bodySmall)
                if (layout != null) {
                    Text("A chat was open but its messages could not be recognised. Copy this report and send it to your developer. It has no names or message text.", color = Alert, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton({ c.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("report", layout)) }) { Text("Copy report") }
                }
            }
        } }
        head("5. Phone control", "Optional. Does steps inside other apps when you tell it to.")
        item { if (ctl) Text("On. A bar with a Stop button shows while it works.") else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("This permission can read and tap any screen. The app uses it only after your command, asks before it sends, deletes, orders or installs, and never works in bank, payment or password apps.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton({ go(android.content.Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("Allow phone control") }
            Text("Turn on \"Day Assistant Control\". Opening apps, searching, alarms and reminders work without it.", style = MaterialTheme.typography.bodySmall)
        } }
        head("6. Calendar and reminders", "Brief at about 7:30 am, check at about 6:30 pm.")
        item { val note = c.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()
            Text("Calendar: ${if (PhoneCalendar.allowed(c)) "allowed" else "not allowed"}. Reminders: ${if (note) "allowed" else "not allowed"}.", color = if (PhoneCalendar.allowed(c) && note) MaterialTheme.colorScheme.onSurface else Alert) }
        item { Button({ ask.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.POST_NOTIFICATIONS)) }) { Text("Allow calendar and reminders") } }
        head("7. Battery", "Allow background use for this app, or the phone may stop the reminders.")
        item { OutlinedButton({ c.startActivity(android.content.Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${c.packageName}"))) }) { Text("Open app settings") } }
        head("8. Backup", "Tasks, memory, clients, invoices, content calendar and messages, locked with your code. Not inside: your Gmail password and the AI file.")
        item { BackupCard() }
        head("9. Other devices", "See your work on a laptop, tablet or other phone, with any internet. Viewing only for now.")
        item { LinkCard() }
        head("Your data")
        item { TextButton({ wipe = true }) { Text("Delete all saved messages, tasks and memory", color = Alert) } }
    }
    if (wipe) AlertDialog({ wipe = false }, { TextButton({ wipe = false; scope.launch(Dispatchers.IO) { Store(c).use { it.clear() }; Backup.dropUndo(c); Sync.changed.value++ } }) { Text("Delete") } },
        dismissButton = { TextButton({ wipe = false }) { Text("Keep") } }, title = { Text("Delete everything saved in this app?") }, text = { Text("Your Gmail, WhatsApp and backup files are not changed.") })
}
