package com.dayassistant

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import androidx.work.*
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What you asked for, worked out by plain rules. No AI, so these always do the same thing. */
sealed interface Cmd {
    data class Open(val app: String, val then: String?) : Cmd
    data class Link(val url: String, val say: String) : Cmd
    data class Alarm(val hour: Int, val minute: Int) : Cmd
    data class Timer(val seconds: Int) : Cmd
    data class WhatsAppText(val text: String) : Cmd
    data class Remind(val text: String, val due: LocalDateTime?) : Cmd
    data class Pending(val about: String?, val open: Boolean = true, val done: Boolean = false, val all: Boolean = false, val today: Boolean = false) : Cmd
    data class Remember(val text: String) : Cmd
    data class Forget(val about: String) : Cmd
    data class Recall(val about: String?) : Cmd
    data class Finished(val about: String) : Cmd
    data class Summary(val source: String?, val space: Space?, val from: String?) : Cmd
    data class Say(val text: String) : Cmd
    data class Bill(val client: String, val paise: Long, val what: String, val due: LocalDate?) : Cmd
    data class Paid(val who: String?, val no: Long?, val paise: Long?) : Cmd
    data class Unpaid(val who: String?) : Cmd
    data class NewClient(val name: String) : Cmd
    data object Clients : Cmd
    data class NewPost(val title: String, val date: LocalDate?) : Cmd
    data class Posted(val about: String) : Cmd
    data object Posts : Cmd
    data class Plan(val from: Int, val to: Int) : Cmd
    data class Look(val topic: String) : Cmd
    data class News(val topic: String?) : Cmd
    data class Page(val url: String) : Cmd
    data class Ask(val question: String) : Cmd
    data class Unknown(val text: String) : Cmd
}

object Commands {
    private fun r(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private fun q(s: String) = java.net.URLEncoder.encode(s.trim(), "UTF-8")

    fun parse(words: String, now: LocalDateTime): Cmd {
        r("^(?:please )?(?:summari[sz]e|read|research|explain|check)(?: this| the)?(?: web)?(?: ?(?:page|site|link|website|article))?:? (https?://\\S+)$").find(words.trim())?.let { return Cmd.Page(it.groupValues[1].replaceFirst("http://", "https://")) }
        val said = Native.command(Native.latin(words)); val s = said.trim().trimEnd('.', '!', '?').replace(r("^(hey |ok |please |can you |could you |jarvis,? )+"), "").replace(r("\\s+please$"), "").trim()
        r("^(?:mark )?invoice (?:number |no\\.? )?(\\d+) (?:is |as |was )?paid$").find(s)?.let { return Cmd.Paid(null, it.groupValues[1].toLong(), null) }
        r("^(?:show|list|what(?:'s| is| are)?|which)?(?: me)?(?: all)?(?: my| the)? ?(?:unpaid|pending|overdue|open)? ?(?:invoices?|payments?)(?: (?:of|for|from) (.+?))?(?: (?:are|is) (?:unpaid|pending|due|overdue))?$").find(s)?.let { return Cmd.Unpaid(it.groupValues[1].ifBlank { null }) }
        r("^who (?:has not|have not|hasn'?t|haven'?t|did not|didn'?t)(?: yet)? pa(?:id|y)(?: me)?(?: yet)?$|^who owes(?: me)?(?: money)?$").find(s)?.let { return Cmd.Unpaid(null) }
        r("^(?:has|did) (.+?) pa(?:id|y)(?: me)?(?: yet)?$|^how much does (.+?) owe(?: me)?$").find(s)?.let { return Cmd.Unpaid(it.groupValues[1].ifEmpty { it.groupValues[2] }) }
        r("^(?:(?:create|make|add|raise|write)(?: an?| the)?(?: new)? |new )?invoice (.+)$").find(s)?.let { return Money.read(it.groupValues[1], now) }
        r("^(?!i |we |who |has |did |what |if |when |remind |remember |mark )(.{2,40}?) (?:has |have |just )*paid(?: me)?(?: (?:₹|rs\\.? ?)?(\\d[\\d,]*(?:\\.\\d{1,2})?) ?(k|thousand|lakhs?)?(?: ?rupees| ?rs)?)?(?: (?:the|his|her|their)? ?(?:invoice|bill|money|amount))?(?: today)?$").find(s)?.let { m -> return Cmd.Paid(m.groupValues[1], null, m.groupValues[2].ifEmpty { null }?.let { Money.paise(it, m.groupValues[3]) ?: -1 }) }
        r("^(?:add|new)(?: an?)?(?: new)? client:? (.{2,40})$").find(s)?.let { return Cmd.NewClient(it.groupValues[1].trim()) }
        r("^(?:show|list|who are)(?: me)?(?: all)?(?: my| the)? clients$").find(s)?.let { return Cmd.Clients }
        r("^(?:show|open|what(?:'s| is))(?: me)?(?: in| on)?(?: my| the)? (?:content|posting|reels?|video) (?:calendar|plan|schedule|ideas)$|^what (?:should|do) i (?:have to |need to )?post(?: today| tomorrow| this week)?$").find(s)?.let { return Cmd.Posts }
        r("^(?:plan|schedule|add|create)(?: an?| my| the)?(?: new)? (reel|video|post|short|story|carousel)(?! call| office| meeting)(?: idea)?(?: about| for|:)? (.+)$|^(?:content|reel|video|post) idea:? (.+)$").find(s)?.let { m ->
            val (t, d) = Dates.split(m.groupValues[2].ifEmpty { m.groupValues[3] }, now); return Cmd.NewPost((if (m.groupValues[1].isEmpty()) "" else m.groupValues[1].replaceFirstChar { it.uppercase() } + ": ") + t.removePrefix("about "), d) }
        r("^i(?:'ve| have)? (?:just )?posted (?:the |my )?(.+)$|^posted (?:the |my )?(.+)$").find(s)?.let { return Cmd.Posted(it.groupValues.drop(1).first { g -> g.isNotEmpty() }) }
        r("^(?:plan|show(?: me)?|what(?:'s| is))(?: my| the)? ?(?:plan|schedule)?(?: for| of)? ?(?:my |the )?(day after tomorrow|today|day|tomorrow|(?:this |next |coming )?week|next 7 days)(?:'s)?(?: plan| schedule)?$").find(s)?.takeIf { r("plan|schedule").containsMatchIn(s) }?.let {
            return when (it.groupValues[1].lowercase()) { "today", "day" -> Cmd.Plan(0, 0); "tomorrow" -> Cmd.Plan(1, 1); "day after tomorrow" -> Cmd.Plan(2, 2); else -> Cmd.Plan(0, 6) } }
        tasks(s)?.let { return it }
        r("^(?:remind me|remember|don'?t forget|do not forget) (?:to|about) (.+)$|^remind me (?:that )?(.+)$|^(?:add|create|make|new)(?: a| an)?(?: new)? task(?: to| for|:)? (.+)$").find(s)?.let { val t = it.groupValues.drop(1).first { g -> g.isNotEmpty() }; return (if (r("\\btasks\\b|\\blist\\b").containsMatchIn(t)) tasks(t.trimEnd('.', '!', '?')) else null) ?: remind(t, now) }
        r("^(?:do )?(?:some )?(?:research|find out|look into|study)(?: and tell me)?(?: about| on| for|:)? (.+)$").find(s)?.let { return Cmd.Look(it.groupValues[1]) }
        r("^(?:what(?:'s| is| are)? |show (?:me )?|tell me |read (?:me )?|give me )?(?:the )?(?:latest |today'?s |top )*(?:(.+?) )?(?:news|headlines)(?: today)?(?: (?:about|on|for|from|in) (.+?))?(?: today)?$").find(s)?.let { m -> return Cmd.News(m.groupValues[2].ifBlank { m.groupValues[1] }.takeIf { it.isNotBlank() && it.lowercase() !in setOf("the", "latest", "me") }) }
        r("^(?:summari[sz]e|(?:give me |show me )?(?:a |the )?summary (?:of|for)|read(?: me| out)?|what(?:'s| is) (?:new )?in|what are|show(?: me)?)(?: all)?(?: my| the)?(?: today'?s| new| latest| unread)* ?(job|work|office|freelanc\\w*|client|content|personal)? ?(gmails?|e-?mails?|mails?|inbox|whatsapp(?: messages| chats)?|messages?|chats?)(?: today)?(?: from (.+))?$").find(s)?.let { m ->
            val k = m.groupValues[2].lowercase(); val w = m.groupValues[1].lowercase()
            return Cmd.Summary(if ("mail" in k || k == "inbox") "Gmail" else if ("whatsapp" in k || "chat" in k) "WhatsApp" else null,
                if (w.isEmpty()) null else if (w.startsWith("freel") || w == "client") Space.FREELANCE else if (w == "content") Space.CONTENT else if (w == "personal") Space.PERSONAL else Space.JOB, m.groupValues[3].ifBlank { null })
        }
        r("^what (?:do|did) you (?:remember|know)(?: (?:about|of) (.+))?$|^(?:show|open)(?: me)?(?: my| your)? memory$").find(s)?.let { m -> return Cmd.Recall(m.groupValues[1].takeIf { it.isNotBlank() && it.lowercase() !in setOf("me", "myself") }) }
        r("^(?:remember|note down|make a note|take a note|save|keep in mind|don'?t forget)(?: this| that|:|,)* (.+)$").find(s)?.let { return Cmd.Remember(it.groupValues[1]) }
        r("^forget(?: about| that| what i said about)? (.+)$").find(s)?.let { return Cmd.Forget(it.groupValues[1]) }
        r("^(?:mark )?(.+?) (?:is |as )(?:done|finished|completed?)$|^(?:i(?:'ve| have)? )?(?:finished|completed|done with) (.+)$").find(s)?.takeIf { !QUESTION.containsMatchIn(s) }?.let { return Cmd.Finished(it.groupValues.drop(1).first { g -> g.isNotEmpty() }) }
        r("^(?:set|start)(?: a| an)? timer (?:for )?(\\d+) ?(second|minute|min|hour)s?$").find(s)?.let { val n = it.groupValues[1].toInt(); return Cmd.Timer(n * when (it.groupValues[2].lowercase()) { "second" -> 1; "hour" -> 3600; else -> 60 }) }
        r("^(?:set|put)(?: a| an)? alarm (?:for |at )?(.+)$|^wake me(?: up)? (?:at )?(.+)$").find(s)?.let {
            val t = Dates.time(it.groupValues.drop(1).first { g -> g.isNotEmpty() }.lowercase()) ?: return Cmd.Unknown(s); return Cmd.Alarm(t.hour, t.minute)
        }
        r("^(?:send|write|message)(?: a)?(?: message)?(?: on| in)? ?(?:whatsapp)?(?: message)?(?: to .+?)? (?:saying|that says|:) (.+)$").find(s)?.let { return Cmd.WhatsAppText(it.groupValues[1]) }
        r("^(?:navigate|directions|take me|route) to (.+)$").find(s)?.let { return Cmd.Link("https://www.google.com/maps/dir/?api=1&destination=" + q(it.groupValues[1]), "Directions to ${it.groupValues[1]}") }
        r("^(?:open |go to )?(youtube|google|maps|google maps|play store)(?: and| ,)? (?:search|find|look)(?: for)? (.+)$").find(s)?.let { return search(it.groupValues[1], it.groupValues[2]) }
        r("^(?:search|find|look up|google)(?: for)? (.+?) (?:on|in) (youtube|google|maps|google maps|play store)$").find(s)?.let { return search(it.groupValues[2], it.groupValues[1]) }
        r("^(?:search|google|look up)(?: the web| online)?(?: for)? (.+)$").find(s)?.takeIf { !r("\\b(on|in) \\w+$").containsMatchIn(s) }?.let { return search("google", it.groupValues[1]) }
        r("^(?:open |go to )?((?:https?://)?(?:[\\w-]+\\.)+(?:com|in|org|net|io|ai|dev|app|co)(?:/\\S*)?)$").find(s)?.let { val u = it.groupValues[1]; return Cmd.Link(if (u.startsWith("http")) u else "https://$u", u) }
        r("^(?:search|find)(?: for)? (.+?) (?:on|in) ([\\w ]+)$").find(s)?.let { return Cmd.Open(it.groupValues[2], "search for ${it.groupValues[1]}") }
        r("^(?:open|launch|start|go to)(?: the| my)? (.+?)(?: app)?(?:(?:,| and| then| and then) (.+))?$").find(s)?.let { return Cmd.Open(it.groupValues[1], it.groupValues[2].ifBlank { null }) }
        r("^(.+?)(?: app)? (?:open cheyyi|open chey|open karo|kholo|khol do|teruvu)$").find(s)?.let { return Cmd.Open(it.groupValues[1], null) }
        r("^in (?:the )?(.+?)(?: app)?, (.+)$").find(s)?.let { return Cmd.Open(it.groupValues[1], it.groupValues[2]) }
        if (said.trim().endsWith("?") || QUESTION.containsMatchIn(s)) return Cmd.Ask(s)
        if (r("^i(?:'ve| have) ").containsMatchIn(s) && Dates.scan(s, now) != null) return remind(s, now)
        if (FACT.containsMatchIn(s)) return Cmd.Remember(s)
        return Cmd.Unknown(s)
    }

    private val TASKWORD = r("\\b(tasks?|works?|todo|pending|incomplete|remaining)\\b")
    private val LISTWORDS = "task work todo pending incomplete remaining list open left complete completed done finish finished closed show see display read full both item thing statu today tomorrow week need want now current currently everything also separately yet still due".split(" ").toSet()
    private val LISTSTART = r("^(what|which|how|show|give|list|tell|see|display|read|all|my|full|open|pending|complete|completed|done|finished|closed|incomplete|remaining|tasks?|todo|today|tomorrow|do i|are|any|can|the|i (want|need) (a|the|my|all|to see))\\b")
    private val STATEMENT = r("\\b(is|are|as) (all )?(done|completed?|finished)$|\\bi(?:'ve)? (have |just )*(finished|completed|done)\\b")
    private val SPACEWORD = mapOf("job" to "Job", "office" to "Job", "freelance" to "Freelancing", "freelancing" to "Freelancing", "content" to "Content", "personal" to "Personal")

    /** "Give all tasks and list completed and pending": any sentence that holds only task words. The list is read from your tasks, never written by the AI. */
    fun tasks(said: String): Cmd? {
        val s = said.replace(r("\\bto[- ]do\\b(?= |s?$)(?! (?:today|now|tomorrow)\\b)"), "todo").replace(r("[.,;:!?]+"), " ").replace(r("\\s+"), " ").trim()
        r("^what (?:should|do|must|can) i (?:have to |need to )?(?:do|work on|finish)(?: (today|now|tomorrow|this week))?$").find(s)?.let { return when (it.groupValues[1].lowercase()) { "tomorrow" -> Cmd.Plan(1, 1); "this week" -> Cmd.Plan(0, 6); else -> Cmd.Plan(0, 0) } }
        val did = r("^what (?:have i|did i|i have|i) (?:finish(?:ed)?|completed?|done|do)(?: (?:so far|yet))?(?: (today))?$").find(s); if (did != null) return Cmd.Pending(null, open = false, done = true, today = did.groupValues[1].isNotEmpty())
        if (!TASKWORD.containsMatchIn(s) || !LISTSTART.containsMatchIn(s) || (STATEMENT.containsMatchIn(s) && !r("^(what|which|how|show|give|list|tell)\\b").containsMatchIn(s))) return null
        val m = r("^(.+?) (?:for|from|with|of) (?:my |the )?(.+)$").find(s)?.takeIf { TASKWORD.containsMatchIn(it.groupValues[1]) && (Memory.words(it.groupValues[2]) - LISTWORDS).isNotEmpty() }
        val rest = (Memory.words(m?.groupValues?.get(1) ?: s) - LISTWORDS).toList(); val sp = rest.singleOrNull()?.let { SPACEWORD[it] }; if (rest.isNotEmpty() && (sp == null || m != null)) return null
        val about = m?.groupValues?.get(2)?.let { SPACEWORD[it.lowercase()] ?: it } ?: sp
        fun has(w: String) = r("\\b($w)\\b").containsMatchIn(s)
        val not = has("(not|yet to be|yet to) (done|completed?|finished|finish|closed)|incomplete"); val done = !not && has("completed|complete|done|finished|closed"); val open = not || has("pending|open|remaining|left|due|incomplete") || !done
        if (about == null && !done) { if (has("today") && !has("pending")) return Cmd.Plan(0, 0); if (has("tomorrow")) return Cmd.Plan(1, 1); if (has("week")) return Cmd.Plan(0, 6) }
        return Cmd.Pending(about, open, done, has("all|full|everything"), done && !open && has("today"))
    }

    const val UNSURE = "I am not sure what to do with that. Should I remember it, or make it a task?"
    private val QUESTION = r("^(who|what|when|where|which|why|how|do|does|did|is|are|am|was|were|will|should|has|tell me|give me|summari[sz]e|whose)(?:'s|'re)?\\b")
    private val FACT = r("^my .{2,40} (?:is|are) .+|^i(?: am|'m| charge| work| prefer| like| live| use| always| never| usually| have|'ve) .+|^[^,.]{2,40} (?:is|are) my .+")
    private fun remind(t: String, now: LocalDateTime) = Cmd.Remind(t, Dates.parse(Native.times(t), now) ?: Dates.parse("today ${Native.times(t)}", now)?.takeIf { d -> d.hour != 23 || d.minute != 59 }?.let { d -> if (d <= now) d.plusDays(1) else d })

    private fun search(where: String, what: String) = when (where.lowercase()) {
        "youtube" -> Cmd.Link("https://www.youtube.com/results?search_query=" + q(what), "YouTube: $what")
        "google" -> Cmd.Link("https://www.google.com/search?q=" + q(what), "Google: $what")
        "play store" -> Cmd.Link("https://play.google.com/store/search?c=apps&q=" + q(what), "Play Store: $what")
        else -> Cmd.Link("https://www.google.com/maps/search/?api=1&query=" + q(what), "Maps: $what")
    }

    /** Best app for a spoken name, or null. "insta" finds Instagram; a tie is not guessed. */
    fun <T> match(name: String, apps: List<Pair<String, T>>): Pair<String, T>? {
        fun k(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        val n = k(name); if (n.length < 2) return null
        apps.filter { k(it.first) == n }.let { if (it.isNotEmpty()) return it[0] }
        val near = apps.filter { k(it.first).startsWith(n) || (k(it.first).length > 3 && n.startsWith(k(it.first))) }.ifEmpty { apps.filter { n.length >= 4 && k(it.first).contains(n) } }
        return near.minByOrNull { it.first.length }?.takeIf { b -> near.count { it.first.length == b.first.length } == 1 }
    }

    private val dueDay = java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", java.util.Locale.ENGLISH)
    private fun lines(l: List<Task>, mails: List<SavedMail>, all: Boolean, where: String, extra: (Task) -> String): String {
        val from = mails.associate { it.id to it.sender }; val max = if (all) 40 else 8
        return l.take(max).joinToString("\n") { "• ${it.title}" + (from[it.mailId]?.let { s -> " ($s)" } ?: "") + extra(it) } + if (l.size > max) "\nand ${l.size - max} more in $where" else ""
    }
    private fun List<Task>.on(about: String?, mails: List<SavedMail>): List<Task> { val from = mails.associate { it.id to it.sender }; return filter { t -> about == null || listOf(t.title, t.space.label, from[t.mailId].orEmpty()).any { it.contains(about, true) } } }

    fun pending(tasks: List<Task>, mails: List<SavedMail>, about: String?, all: Boolean = false, head: Boolean = false): String {
        val l = Planner.order(tasks).on(about, mails); val ask = tasks.filter { it.ask && !it.later }.on(about, mails).size; val wait = tasks.filter { it.later }.on(about, mails).size
        val more = (if (ask == 0) "" else "\n$ask more ${if (ask == 1) "needs" else "need"} your Yes or No on the Today screen.") + if (wait == 0) "" else "\n$wait waiting in Tasks > To decide."
        if (l.isEmpty()) return (if (about == null) "No open tasks." else "No open tasks found for $about.") + more
        return (if (head || all) "PENDING (${l.size})\n" else "") + lines(l, mails, all, "Tasks") { it.due?.let { d -> ", due ${d.format(dueDay)}" } ?: "" } + more
    }
    fun finished(closed: List<Task>, mails: List<SavedMail>, about: String?, all: Boolean, today: Boolean): String {
        val l = closed.on(about, mails); val span = if (today) "today" else "in the last 30 days"
        return if (l.isEmpty()) "No tasks completed $span${about?.let { " for $it" } ?: ""}." else "COMPLETED $span (${l.size})\n" + lines(l, mails, all, "Tasks > Recently closed") { it.closed?.let { d -> ", ${d.format(dueDay)}" } ?: "" }
    }

    /** Summaries of the last 2 days, each space under its own heading. */
    fun summary(all: List<SavedMail>, x: Cmd.Summary, space: Space?, now: LocalDateTime): String {
        val sp = x.space ?: space
        val l = all.filter { (x.source == null || it.source == x.source) && (sp == null || it.space == sp) && (x.from == null || it.sender.contains(x.from, true)) && (x.from != null || it.received.isAfter(now.minusDays(2))) }
        val what = when (x.source) { "Gmail" -> "mails"; "WhatsApp" -> "WhatsApp messages"; else -> "messages" }
        if (l.isEmpty()) return "No saved $what${x.from?.let { " from $it" } ?: " from the last 2 days"}${sp?.let { " in ${it.label}" } ?: ""}. Tap Update messages on the Today screen to check for new ones."
        val warn = l.count { it.verdict == Verdict.WARN }; val skip = l.count { it.verdict != Verdict.WARN && it.space == Space.IGNORE }; val show = l.filter { it.verdict != Verdict.WARN && it.space != Space.IGNORE }
        return (show.take(12).groupBy { it.space }.toSortedMap().map { (s, m) -> "${s.label}\n" + m.joinToString("\n") { "• ${it.sender}: ${it.summary.ifEmpty { it.subject.ifBlank { it.body.take(80) } }}" } } +
            listOfNotNull(if (show.size > 12) "${show.size - 12} more in Messages." else null, if (skip > 0) "$skip not important." else null, if (warn > 0) "$warn look like scams. Please be careful." else null)).joinToString("\n\n")
    }

    private fun apps(c: Context): List<Pair<String, String>> = c.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .map { it.loadLabel(c.packageManager).toString() to it.activityInfo.packageName }

    /** Does the work and says what happened. */
    suspend fun run(c: Context, said: String, before: String? = null, space: Space? = null): String {
        fun <T> List<T>.here(f: (T) -> Space) = filter { space == null || f(it) == space } // with a space open, nothing from another one is used
        val only = space?.let { " I looked only in ${it.label}." } ?: ""
        val now = LocalDateTime.now()
        fun go(i: Intent, ok: String) = runCatching { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); ok }.getOrElse { "The phone could not open that." }
        val today = now.toLocalDate(); val x = parse(said, now)
        // Money and clients live only in Freelancing, posts only in Content. Another open space neither shows nor adds them.
        if (space != null && space != Space.FREELANCE && (x is Cmd.Bill || x is Cmd.Paid || x is Cmd.Unpaid || x is Cmd.NewClient || x is Cmd.Clients)) return "Clients and invoices are kept in Freelancing. Open Freelancing or All at the top, then say it again."
        if (space != null && space != Space.CONTENT && (x is Cmd.NewPost || x is Cmd.Posted || x is Cmd.Posts)) return "The content calendar is kept in Content. Open Content or All at the top, then say it again."
        return when (x) {
            is Cmd.Say -> x.text
            is Cmd.Bill -> { val i = Store(c).use { it.bill(x, today) }; Sync.changed.value++; "Saved. ${Money.line(i, today)}.\nPlease check the name and amount. To send or delete it, open Tasks > Invoices." + if (i.due == null) " It has no due date, so I cannot tell you when it is late." else "" }
            is Cmd.Paid -> Store(c).use { db -> val all = db.invoices(); val open = (if (x.no != null) all.filter { it.no == x.no } else Money.of(x.who.orEmpty(), all)).filter { it.paid == null }
                val hit = if (x.paise == null) open else open.filter { it.paise == x.paise }; val who = x.who ?: "invoice ${x.no}"
                when { open.isEmpty() -> "I found no unpaid invoice for $who."
                    hit.isEmpty() -> "That amount does not match, so I marked nothing as paid. " + Money.list(all, x.who, today)
                    hit.size > 1 -> "${hit.size} invoices match, so I marked none. Say for example \"Invoice ${hit.last().no} is paid\".\n" + hit.joinToString("\n") { "• " + Money.line(it, today) }
                    else -> { db.paid(hit[0].no, today); Sync.changed.value++; "Marked as paid: invoice ${hit[0].no}, ${hit[0].client}, ${Money.show(hit[0].paise)}." } } }
            is Cmd.Unpaid -> Store(c).use { Money.list(it.invoices(), x.who, today) }
            is Cmd.NewClient -> { Store(c).use { it.addClient(x.name) }; Sync.changed.value++; "${x.name} is in your clients. See Tasks > Clients." }
            is Cmd.Clients -> Store(c).use { it.clients() }.let { l -> if (l.isEmpty()) "You have no clients saved. Say \"Ravi is my client\"." else l.joinToString("\n") { "• ${it.name}" } }
            is Cmd.NewPost -> { Store(c).use { it.addPost(x.title, x.date) }; Sync.changed.value++; "Added to your content calendar: \"${x.title}\"" + (x.date?.let { " on ${it.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", java.util.Locale.ENGLISH))}." } ?: ", with no date yet.") }
            is Cmd.Posted -> Store(c).use { db -> val w = Memory.words(x.about); val p = db.posts().filter { it.stage != Stage.POSTED && w.isNotEmpty() && Memory.words(it.title).containsAll(w) }
                when (p.size) { 0 -> "I found no planned post called \"${x.about}\"."; 1 -> { db.stage(p[0].id, Stage.POSTED); Sync.changed.value++; "Marked as posted: ${p[0].title}." }; else -> "${p.size} posts match. Please choose the right one in Tasks > Content." } }
            is Cmd.Posts -> Store(c).use { it.posts() }.filter { it.stage != Stage.POSTED }.let { l -> if (l.isEmpty()) "Your content calendar is empty. Say \"Plan a reel about editing tips on Friday\"." else l.joinToString("\n") { "• ${it.date?.toString() ?: "No date"}: ${it.title} (${it.stage.label})" } }
            is Cmd.Plan -> Store(c).use { db -> val (d, left) = Ahead.days(db.tasks(), (0L..6L).map { PhoneCalendar.day(c, today.plusDays(it)) }, now, db.times())
                Ahead.text(d, if (x.to == 6) left else emptyList(), if (space == null || space == Space.CONTENT) db.posts() else emptyList(), x.from, x.to, space) }
            is Cmd.Link -> go(Intent(Intent.ACTION_VIEW, Uri.parse(x.url)), x.say)
            is Cmd.Alarm -> go(Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, x.hour).putExtra(AlarmClock.EXTRA_MINUTES, x.minute), "Please check the alarm in your clock app.")
            is Cmd.Timer -> go(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, x.seconds), "Please check the timer in your clock app.")
            is Cmd.WhatsAppText -> go(Intent(Intent.ACTION_SEND).setType("text/plain").setPackage("com.whatsapp").putExtra(Intent.EXTRA_TEXT, x.text), "Choose the chat and press Send yourself.")
            is Cmd.Remind -> { Store(c).use { it.addTask(x.text, space ?: Memory.guess(x.text) ?: Space.PERSONAL, x.due, null, x.due != null && x.due <= now.plusDays(1), null, false, Planner.ASKED) }; Sync.changed.value++
                if (x.due == null) "Added to Tasks. I found no time in it, so there is no separate reminder." else { Reminder.at(c, x.text, x.due); "I will remind you around ${x.due.toLocalTime()} on ${x.due.toLocalDate()}." } }
            is Cmd.Pending -> Store(c).use { db -> val all = db.tasks().here(Task::space); val m = db.mails()
                val done = db.closed(now).here(Task::space).filter { (it.how == How.DONE || it.how == null && !it.ask) && (!x.today || it.closed?.toLocalDate() == today) }
                listOfNotNull(if (x.open) pending(all, m, x.about, x.all, x.done) else null, if (x.done) finished(done, m, x.about, x.all, x.today) else null).joinToString("\n\n") }
            is Cmd.Summary -> Store(c).use { summary(it.mails(), x, space, now) }
            is Cmd.Open -> {
                val a = match(x.app, apps(c)) ?: return "I could not find an app called \"${x.app}\"."
                if (x.then != null && Guide.blocked(a.second, a.first)) return "I do not work inside bank, payment or password apps. Open ${a.first} yourself."
                if (x.then != null && Control.on == null) return "To do steps inside ${a.first}, turn on Phone control in Setup."
                val i = c.packageManager.getLaunchIntentForPackage(a.second) ?: return "${a.first} could not be opened."
                go(i, "Opened ${a.first}.").also { if (x.then != null) Control.on?.start(x.then, a.first, a.second) }
            }
            is Cmd.Remember -> if (Guide.secret(x.text)) "I do not save passwords, PINs, OTPs or card numbers. Please keep those in a password app."
                else { val sp = space ?: Memory.guess(x.text) ?: Space.PERSONAL; val cl = if (space == null || space == Space.FREELANCE) Memory.client(x.text) else null; val old = Store(c).use { db -> cl?.let { db.addClient(it) }; db.remember(x.text, now, sp) }; val moved = Store(c).use { it.placeByMemory() }; Sync.changed.value++; "Saved to ${sp.label} memory: \"${x.text}\"." + (old?.let { " This replaces \"${it.text}\"." } ?: "") + (cl?.let { " $it is also in Tasks > Clients." } ?: "") + if (moved.isEmpty()) "" else " Moved ${moved.size} chat${if (moved.size == 1) "" else "s"} or senders: ${moved.take(6).joinToString(", ")}." }
            is Cmd.Recall -> Store(c).use { it.facts().here(Fact::space) }.let { f -> if (x.about == null) f else Memory.find(x.about, f) }.let { f ->
                if (f.isEmpty()) "I have nothing saved" + (x.about?.let { " about $it." } ?: " yet. Say \"Remember that...\".") + only else f.take(10).joinToString("\n") { "• ${it.text}" } + if (f.size > 10) "\nand ${f.size - 10} more under Memory" else "" }
            is Cmd.Forget -> Store(c).use { db -> val f = Memory.find(x.about, db.facts().here(Fact::space))
                when (f.size) { 0 -> "I have nothing saved about ${x.about}.$only"; 1 -> { db.forget(f[0].id); Sync.changed.value++; "Forgotten: \"${f[0].text}\"." }
                    else -> "${f.size} saved things match. Please delete the right one under Memory:\n" + f.take(6).joinToString("\n") { "• ${it.text}" } } }
            is Cmd.Finished -> Store(c).use { db -> val w = Memory.words(x.about); val t = db.tasks().here(Task::space).filter { !it.ask && w.isNotEmpty() && Memory.words(it.title).containsAll(w) }
                when (t.size) { 0 -> "I found no open task called \"${x.about}\".$only"; 1 -> { db.done(t[0].id); Sync.changed.value++; "Marked as done: ${t[0].title}." }
                    else -> "${t.size} tasks match. Please tap Done on the right one in Tasks." } }
            is Cmd.News -> withContext(Dispatchers.IO) { runCatching { Research.headlines(x.topic) }.getOrElse { "The news could not be loaded. ${Research.explain(it as? java.io.IOException ?: java.io.IOException())}" } }
            is Cmd.Look -> if (!Model.ready(c)) "Download the AI in Setup first." else {
                val (found, failed) = Research.find(x.topic); val p = Research.passages(x.topic, found)
                val a = if (p.isEmpty()) "" else Research.check(Brain.use(c) { it.research(Research.prompt(x.topic, p)) }, p, x.topic)
                if (a.isNotEmpty()) a + (if (failed > 0) "\n\n$failed source did not answer, so this may be incomplete." else "")
                else (if (failed > 0 && found.isEmpty()) "My sources could not be reached. Check the internet and try again." else Research.NOTHING) + " You can search the web yourself, open a good page, and share it to this app:\nhttps://www.google.com/search?q=" + q(x.topic)
            }
            is Cmd.Page -> if (!Model.ready(c)) "Download the AI in Setup first." else try {
                val (html, type) = withContext(Dispatchers.IO) { Research.get(x.url) }
                if (!type.contains("html") && !type.contains("text")) "This is not a normal web page, so I cannot read it." else {
                    val s = Research.page(html, x.url); val p = Research.pageParts(s)
                    val a = if (s.text.length < 200) "" else Research.check(Brain.use(c) { it.research(Research.prompt("What are the main points of this page?", p)) }, p)
                    if (a.isEmpty()) "I could not read clear text on that page. It may need a login, or it builds its text later." else a + "\n\n" + Research.trust(s.site) + if (p.sumOf { it.text.length } < s.text.length * 0.9) " It is a long page; I read only the first part." else ""
                }
            } catch (e: java.io.IOException) { "The page could not be opened. ${Research.explain(e)}" }
            is Cmd.Ask -> {
                val earlier = before?.takeIf { Memory.followUp(x.question) }
                val l = Store(c).use { Memory.lines(x.question + " " + earlier.orEmpty(), it.facts().here(Fact::space), it.tasks().here(Task::space), it.mails().here(SavedMail::space)) }
                if (l.isEmpty()) Memory.NOT_SAVED + only else if (!Model.ready(c)) "Download the AI in Setup first."
                else Memory.check(Brain.use(c) { it.answer(Memory.prompt(x.question, earlier, l, now)) }, l, x.question + " " + earlier.orEmpty(), now).let { if (it == Memory.NOT_SAVED) it + only else it }
            }
            is Cmd.Unknown -> if (x.text.split(" ").size >= 3) UNSURE else "I did not understand. Try \"Open YouTube and search for reel tips\" or \"What is pending?\""
        }
    }
}

class Reminder(c: Context, p: WorkerParameters) : Worker(c, p) {
    override fun doWork(): Result { BriefWorker.show(applicationContext, id.hashCode(), "Reminder", inputData.getString("text") ?: return Result.success()); return Result.success() }
    companion object {
        /** After a restore: the old reminders go, the restored ones are set. */
        fun reset(c: Context, tasks: List<Task>) { WorkManager.getInstance(c).cancelAllWorkByTag(Reminder::class.java.name); tasks.forEach { at(c, it.title, it.due!!) } }
        fun at(c: Context, text: String, at: LocalDateTime) { WorkManager.getInstance(c).enqueue(OneTimeWorkRequestBuilder<Reminder>()
            .setInitialDelay(Duration.between(LocalDateTime.now(), at).coerceAtLeast(Duration.ZERO)).setInputData(workDataOf("text" to text)).build()) }
    }
}
