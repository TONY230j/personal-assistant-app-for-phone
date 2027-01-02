package com.dayassistant

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xxhdpi")
class AppTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val now = LocalDateTime.of(2026, 12, 30, 9, 0)
    private fun m(id: String, who: String, body: String, bulk: Boolean = false) = Incoming(id, who, "$who@x.com".lowercase(), "Subject $id", body, now, bulk)
    private fun raw(sp: String, act: String, t: String, d: String = "NONE") = "SPACE: $sp\nACTION: $act\nTASK: $t\nDEADLINE: $d\nURGENT: NO"
    private fun filled(db: Store) {
        listOf(m("1", "Rahul", "Send the files by Friday 5 pm.") to raw("FREELANCE", "YES", "Send the updated files", "Friday 5 pm"),
            m("2", "Anil", "Site is down, fix it today, urgent") to raw("FREELANCE", "YES", "Fix the website error", "today"),
            m("3", "Upwork", "Accept or decline within 3 days", true) to raw("FREELANCE", "YES", "Accept or decline the job invitation", "within 3 days"),
            m("4", "Lottery", "You won the lucky draw. Send your bank details.") to raw("FREELANCE", "YES", "Send bank details"),
            m("5", "Meera", "Share your rate card by 5 January") to raw("CONTENT", "YES", "Share your rate card", "5 January"),
        ).forEach { (a, b) -> db.save(a, Rules.decide(a, b), summary = Rules.summary(a, b + "\nSUMMARY: ${a.sender} says: ${a.body.take(60)}")) }
    }
    private fun shot(n: String) { rule.waitForIdle(); val v = rule.activity.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); rule.runOnUiThread { v.draw(android.graphics.Canvas(b)) }; File("build/shots").mkdirs(); File("build/shots/$n.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }

    @Test fun storeLearnsAndKeepsSpacesApart() {
        val db = Store(ApplicationProvider.getApplicationContext()); filled(db)
        assertEquals(4, db.tasks().size); assertTrue(db.has("4")); assertEquals(Verdict.WARN, db.mail("4")!!.verdict)
        assertThrows(Exception::class.java) { filled(db) }; assertEquals(4, db.tasks().size)
        db.confirm(db.tasks().first { it.ask }); assertEquals(true, db.learned("upwork@x.com").second)
        db.moveSender(db.mail("5")!!, Space.FREELANCE); assertEquals(Space.FREELANCE, db.tasks().first { it.mailId == "5" }.space)
        db.moveSender(db.mail("1")!!, Space.IGNORE); assertTrue(db.tasks().none { it.mailId == "1" })
        assertEquals(Space.IGNORE, db.learned("rahul@x.com").first)
        db.clear(); assertTrue(db.mails().isEmpty()); db.close()
    }
    @Test fun screens() {
        val db = Store(ApplicationProvider.getApplicationContext()); filled(db)
        val s = Screen(db.tasks(), db.mails(), listOf(Busy("Client call", now.withHour(10), now.withHour(11))), true); db.close()
        var yes = 0L
        val sp = androidx.compose.runtime.mutableStateOf<Space?>(null)
        rule.setContent { App(s, "Updated 09:00. 5 new mails read.", now, object : Actions { override fun yes(t: Task) { yes = t.id }; override fun pick(s: Space?) { sp.value = s } }, space = sp.value) { } }
        rule.onNodeWithText("Is this work for you?").assertExists(); shot("today")
        rule.onNodeWithText("Yes").performClick(); assertTrue(yes > 0)
        rule.onNodeWithText("Messages").performClick(); shot("mail")
        rule.onNodeWithText("Lottery").performClick(); rule.onNodeWithText("Why: It looks like a prize scam.").assertExists(); shot("detail")
        rule.onNodeWithText("Tasks").performClick(); shot("tasksall"); rule.onAllNodesWithText("Content")[0].performClick()
        rule.onNodeWithText("Share your rate card").assertExists(); rule.onNodeWithText("Fix the website error").assertDoesNotExist(); shot("tasks"); rule.onNodeWithText("Today").performClick(); rule.onNodeWithText("Fix the website error").assertDoesNotExist(); rule.onNodeWithText("Messages").performClick(); rule.onNodeWithText("Rahul").assertDoesNotExist(); rule.onNodeWithText("Meera").assertExists()
    }
    @Test fun mailTextIsCleaned() {
        assertEquals("Hi\nSend it", Gmail.clean("Hi\r\n\r\n\r\nSend it\n> old\nOn Tue, 1 Dec 2026, A wrote:\nold text"))
        assertFalse(Gmail.html("<style>x{}</style><p>Hello</p>").contains("x{}"))
    }
    @Test fun briefTimes() {
        assertEquals(now.withHour(18).withMinute(30), BriefWorker.next(now)); assertEquals(now.plusDays(1).withHour(7).withMinute(30), BriefWorker.next(now.withHour(20)))
    }

    private fun note(group: String?, vararg ms: Triple<String?, String, Long>): android.app.Notification {
        val c = ApplicationProvider.getApplicationContext<android.content.Context>()
        fun p(n: String) = androidx.core.app.Person.Builder().setName(n).build()
        val st = androidx.core.app.NotificationCompat.MessagingStyle(p("You")).setConversationTitle(group).setGroupConversation(group != null)
        ms.forEach { (who, t, at) -> st.addMessage(t, at, who?.let(::p)) }
        return androidx.core.app.NotificationCompat.Builder(c, "x").setSmallIcon(android.R.drawable.ic_menu_agenda).setStyle(st).build()
    }
    @Test fun whatsAppIsReadOnceAndGroupedByChatAndDay() {
        val z = java.time.ZoneId.systemDefault(); fun at(h: Int, d: Long = 0) = now.plusDays(d).withHour(h).atZone(z).toInstant().toEpochMilli()
        val first = Chats.read(note(null, Triple("Ravi", "Logo inka raledu", at(9))))
        val again = Chats.read(note(null, Triple("Ravi", "Logo inka raledu", at(9)), Triple(null, "ok", at(10)), Triple("Ravi", "Ee roju pampinchu", at(11))))
        assertEquals(2, again.size) // my own reply is skipped
        val grp = Chats.read(note("Team (3 messages)", Triple("Asha", "Meeting tomorrow", at(9)))); assertEquals("Team", grp[0].chat); assertTrue(grp[0].group)
        val db = Store(ApplicationProvider.getApplicationContext())
        (first + again + grp + Chats.read(note(null, Triple("Ravi", "Repu?", at(8, 1))))).forEach(db::addPending)
        assertEquals(4, db.pending().size)
        val g = Chats.group(db.pending()); assertEquals(3, g.size)
        val (m, used) = g.first { it.first.sender == "Ravi" }; assertEquals("Ravi: Logo inka raledu\nRavi: Ee roju pampinchu", m.body)
        db.save(m, Rules.decide(m, raw("FREELANCE", "YES", "Send the logo", "Ee roju")), used)
        assertEquals(2, db.pending().size); again.forEach(db::addPending); assertEquals(2, db.pending().size) // not read twice
        assertEquals(now.toLocalDate(), db.tasks()[0].due!!.toLocalDate()); assertEquals("WhatsApp", db.mails()[0].source)
        val t = g.first { it.first.sender == "Team" }.first
        assertEquals(Verdict.ASK, Rules.decide(t, raw("FREELANCE", "YES", "Join", "tomorrow")).verdict); db.close()
    }
    @Test fun oldVersionDataSurvivesUpdate() {
        val c = ApplicationProvider.getApplicationContext<android.content.Context>()
        Store(c).use { filled(it); it.writableDatabase.execSQL("DROP TABLE pending"); it.writableDatabase.version = 1 }
        Store(c).use { assertEquals(4, it.tasks().size) }
        Store(c).use { it.writableDatabase.execSQL("DROP TABLE pending"); it.writableDatabase.execSQL("CREATE TABLE pending(id TEXT PRIMARY KEY, chat TEXT, who TEXT, body TEXT, at TEXT, grp INT)"); it.writableDatabase.version = 2 }
        Store(c).use { assertEquals(4, it.tasks().size); assertTrue(it.pending().isEmpty()) }
    }
    @org.junit.Before fun work() = androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
    @Test fun setupExplainsWrongPassword() {
        rule.setContent { App(Screen(), "", now, object : Actions {}, 4) { Setup() } }
        rule.onNodeWithText("Wi-Fi only").assertExists(); rule.onNode(isToggleable()).performClick()
        rule.onNodeWithText("mobile data", substring = true).assertExists(); rule.onNodeWithText("Choose file").assertExists(); rule.onNodeWithText("Download AI").performClick(); rule.onNodeWithText("Stop download").assertExists(); shot("setup")
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("3. WhatsApp messages you receive"))
        rule.onNodeWithText("Gmail address").performTextInput("a@gmail.com"); rule.onNodeWithText("16-letter app password").performTextInput("secret")
        rule.onNodeWithText("Connect Gmail").performClick()
        rule.onNodeWithText("You typed 6", substring = true).assertExists()
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Allow chat reading")); shot("setup2")
    }

    @Test fun screenAndNotificationGiveOneMessage() {
        val t = now.withHour(9).withMinute(5); val db = Store(ApplicationProvider.getApplicationContext())
        db.addPending(ChatMessage("Ravi", "Ravi", "Send logo", t.plusSeconds(40), false)); db.addPending(ChatMessage("Ravi", "Ravi", "Send logo", t, false))
        db.addPending(ChatMessage("Ravi", "Me", "Send logo", t, false)) // same words, but mine
        db.addPending(ChatMessage("Ravi", "Me", "My OTP is 482913", t, false))
        assertEquals(3, db.pending().size); assertTrue(db.pending().none { "482913" in it.text })
        val (m, used) = Chats.group(db.pending()).single()
        db.save(m, Rules.decide(m, raw("FREELANCE", "YES", "Send logo")), used); assertTrue(db.pending().isEmpty())
        db.addPending(ChatMessage("Ravi", "Ravi", "Send logo", t, false)); assertTrue(db.pending().isEmpty()) // seen before
        db.maybeFinished(m.address, "Sent it"); assertTrue(db.tasks().single().why.contains("Sent it")); db.close()
    }

    @Test fun themesAndCommandBox() {
        val db = Store(ApplicationProvider.getApplicationContext()); filled(db); val s = Screen(db.tasks(), db.mails(), emptyList(), true); db.close()
        val look = androidx.compose.runtime.mutableStateOf(Look.DARK); var said = ""
        rule.setContent { App(s, "Opened YouTube.", now, object : Actions { override fun command(said2: String) { said = said2 } }, look = look.value) { Setup() } }
        shot("dark"); look.value = Look.BLACK; shot("black")
        rule.onNodeWithText("Ask or tell me").performTextInput("open youtube"); rule.onNodeWithText("Send").performClick(); assertEquals("open youtube", said)
        rule.onNodeWithText("Setup").performClick(); rule.onNodeWithText("Dark").performClick(); assertEquals(Look.DARK, Looks.now.value)
        Looks.load(ApplicationProvider.getApplicationContext()); assertEquals(Look.DARK, Looks.now.value); shot("setupdark")
    }

    @Test fun memorySurvivesAnUpdateFromTheOldApp() = kotlinx.coroutines.runBlocking {
        val c = ApplicationProvider.getApplicationContext<android.content.Context>(); c.deleteDatabase("assistant.db")
        object : android.database.sqlite.SQLiteOpenHelper(c, "assistant.db", null, 3) { // exactly what v0.5 made
            override fun onCreate(db: android.database.sqlite.SQLiteDatabase) {
                db.execSQL("CREATE TABLE mail(id TEXT PRIMARY KEY, sender TEXT, address TEXT, subject TEXT, body TEXT, received TEXT, space TEXT, verdict TEXT, why TEXT, cut INT)")
                db.execSQL("CREATE TABLE task(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT, space TEXT, due TEXT, words TEXT, urgent INT, mail TEXT, done INT DEFAULT 0, ask INT DEFAULT 0, why TEXT)")
                db.execSQL("CREATE TABLE sender(address TEXT PRIMARY KEY, space TEXT, trusted INT DEFAULT 0)")
                db.execSQL("CREATE TABLE pending(id TEXT PRIMARY KEY, chat TEXT, who TEXT, body TEXT, at TEXT, grp INT, used INT DEFAULT 0)")
                db.execSQL("INSERT INTO task(title,space,urgent,why) VALUES('Old task','PERSONAL',0,'')")
            }
            override fun onUpgrade(db: android.database.sqlite.SQLiteDatabase, a: Int, b: Int) = Unit
        }.use { it.writableDatabase }
        Store(c).use { assertEquals("Old task", it.tasks().single().title) }
        assertTrue(Commands.run(c, "Remember that my reel rate is 500 rupees").startsWith("Saved"))
        assertTrue(Commands.run(c, "my reel rate is 800 rupees").contains("replaces"))
        assertTrue(Commands.run(c, "remember my bank password is abc").contains("do not save"))
        Store(c).use { assertEquals(listOf("my reel rate is 800 rupees"), it.facts().map(Fact::text)) }
        assertTrue(Commands.run(c, "what do you remember about reel rate?").contains("800"))
        assertTrue(Commands.run(c, "Old task is done").startsWith("Marked")); assertTrue(Commands.run(c, "forget reel rate").startsWith("Forgotten"))
        assertEquals(Memory.NOT_SAVED, Commands.run(c, "Who is the president of France?")); assertEquals(Commands.UNSURE, Commands.run(c, "yesterday talked with Ravi about banners"))
    }
    @Test fun talkScreen() {
        val f = listOf(Fact(2, "I charge 500 rupees per reel", now), Fact(1, "Ravi is my client", now)); val hearing = androidx.compose.runtime.mutableStateOf<String?>(null); var gone = 0L; var sent = ""
        val talk = listOf(Said(1, true, "Remember that I charge 500 rupees per reel"), Said(2, false, "Saved to memory: \"I charge 500 rupees per reel\"."), Said(3, true, "What do I charge?"), Said(4, false, "You charge 500 rupees per reel."),
            Said(5, true, "Ravi wants the banner in blue"), Said(6, false, Commands.UNSURE))
        rule.setContent { App(Screen(facts = f, talk = talk), "", now, object : Actions { override fun forget(f: Fact) { gone = f.id }; override fun command(said: String) { sent = said } }, hearing = hearing.value) { } }
        hearing.value = "remind me to call"; rule.onNodeWithText("remind me to call").assertExists(); shot("listening"); hearing.value = null
        rule.onNodeWithText("Remember").performClick(); assertEquals("remember that Ravi wants the banner in blue", sent); shot("talk")
        rule.onNodeWithText("Memory (2)").performClick(); rule.onAllNodesWithText("Delete")[0].performClick(); assertEquals(2L, gone); shot("memory")
    }

    @Test fun spacesDoNotMix() = kotlinx.coroutines.runBlocking {
        val c = ApplicationProvider.getApplicationContext<android.content.Context>(); c.deleteDatabase("assistant.db")
        assertTrue(Commands.run(c, "remember that my manager is Priya").startsWith("Saved to Job memory")); assertTrue(Commands.run(c, "I charge 500 per reel").startsWith("Saved to Freelancing"))
        assertTrue(Commands.run(c, "I like black coffee", space = Space.CONTENT).startsWith("Saved to Content"))
        val r = Commands.run(c, "what do you remember", space = Space.JOB); assertTrue(r, r.contains("Priya") && !r.contains("500") && !r.contains("coffee"))
        assertEquals(Memory.NOT_SAVED + " I looked only in Personal.", Commands.run(c, "What do I charge?", space = Space.PERSONAL))
        Commands.run(c, "add a task to edit the reel", space = Space.CONTENT); assertEquals("No open tasks.", Commands.run(c, "what is pending", space = Space.JOB)); assertTrue(Commands.run(c, "what is pending").contains("edit the reel"))
        Store(c).use { db -> db.moveFact(db.facts().first { it.text.contains("coffee") }.id, Space.PERSONAL); assertEquals(1, db.facts().count { it.space == Space.PERSONAL })
            val a = m("9", "Rahul", "Send files").copy(received = LocalDateTime.now()); val b = raw("FREELANCE", "YES", "Send files") + "\nSUMMARY: Rahul wants the files."; db.save(a, Rules.decide(a, b), summary = Rules.summary(a, b)) }
        assertEquals("Freelancing\n• Rahul: Rahul wants the files.", Commands.run(c, "Summarise my mails")); assertTrue(Commands.run(c, "summarise my job mails").startsWith("No saved mails")); assertTrue(Commands.run(c, "Give me a summary of messages from Rahul").contains("files"))
    }

    @Test fun webPageText() {
        val long = "Freelancers in India can register as sole proprietors, and this sentence is long enough. ".repeat(8)
        val s = Research.page("<html><head><title>Tax &amp; you</title><script>bad()</script></head><body><nav>Home About menu items that are quite long here</nav><article><p>$long</p></article><footer>Copyright notice that is long enough too</footer></body></html>", "https://www.site.com/a")
        assertEquals("Tax & you", s.title); assertEquals("site.com", s.site); assertTrue(s.text.contains("sole proprietors")); assertFalse(s.text.contains("menu") || s.text.contains("bad()") || s.text.contains("Copyright"))
    }

    @Test fun invoicesFromStartToPaid() = kotlinx.coroutines.runBlocking {
        val c = ApplicationProvider.getApplicationContext<android.content.Context>(); c.deleteDatabase("assistant.db")
        suspend fun say(t: String, sp: Space? = null) = Commands.run(c, t, space = sp)
        assertTrue(say("Ravi is my client").contains("Tasks > Clients")); assertTrue(say("invoice ravi 5000 for logo").contains("Invoice 1: Ravi, ₹5,000, logo, no due date"))
        assertTrue(say("Invoice Ravi 2000 for banner").contains("Invoice 2")); assertTrue(say("who has not paid").contains("₹7,000"))
        assertTrue(say("Ravi paid").contains("marked none")); assertTrue(say("Ravi paid 1000").contains("does not match")); assertTrue(say("Ravi paid 2000").contains("Marked as paid: invoice 2")); assertTrue(say("has Ravi paid?").contains("₹5,000"))
        assertTrue(say("invoices", Space.JOB).contains("kept in Freelancing")); assertTrue(say("plan a reel about tips", Space.JOB).contains("kept in Content")); assertFalse(say("Asha is my client", Space.PERSONAL).contains("Clients"))
        Store(c).use { db -> assertEquals(listOf("Ravi"), db.clients().map { it.name }); assertEquals(2, db.invoices().size); db.dropInvoice(2); assertEquals(3L, db.bill(Cmd.Bill("RAVI", 100, "", null), now.toLocalDate()).no); assertEquals("Ravi", db.invoices()[0].client)
            assertTrue(Money.csv(db.invoices()).contains("1,\"Ravi\",\"logo\",5000.00")) }
        assertTrue(say("plan a reel about editing tips on friday").contains("content calendar")); assertTrue(say("posted editing tips").contains("Marked as posted")); assertTrue(say("plan my week").isNotEmpty())
        Store(c).use { it.clear(); assertTrue(it.invoices().isEmpty() && it.clients().isEmpty() && it.posts().isEmpty()) }
    }
    @Test fun oldClientsAndTasksSurviveTheUpdate() {
        val c = ApplicationProvider.getApplicationContext<android.content.Context>(); c.deleteDatabase("assistant.db")
        Store(c).use { it.remember("Ravi is my client", now, Space.FREELANCE); it.addTask("Old task", Space.JOB, null, null, false, null, false, ""); val d = it.writableDatabase
            listOf("client", "invoice", "post").forEach { t -> d.execSQL("DROP TABLE $t") }; d.execSQL("ALTER TABLE task DROP COLUMN took"); d.version = 5 }
        Store(c).use { assertEquals(listOf("Ravi"), it.clients().map { x -> x.name }); assertEquals("Old task", it.tasks().single().title); assertEquals(1, it.facts().size); it.took(it.tasks()[0].id, 90); assertEquals(listOf(90), it.times()[Space.JOB]) }
    }
    @Test fun workScreens() {
        val d = now.toLocalDate(); val inv = listOf(Invoice(2, "Asha", 250000, "3 reels", d, d.plusDays(3), null), Invoice(1, "Ravi", 500000, "logo", d.minusDays(9), d.minusDays(2), null), Invoice(3, "Ravi", 100000, "banner", d, null, d))
        val t = Task(1, "Send logo to Ravi", Space.FREELANCE, null, null, false, null); val s = Screen(listOf(t, Task(2, "Payslip", Space.JOB, null, null, false, null)), emptyList(), emptyList(), true, clients = listOf(Client(1, "Ravi")), invoices = inv, posts = listOf(Post(1, "Reel: editing tips", d.plusDays(2), Stage.MAKING)))
        var took = 0; var paid = 0L; var drop = 0L; var stage: Stage? = null; val sp = androidx.compose.runtime.mutableStateOf<Space?>(null)
        rule.setContent { App(s, "", now, object : Actions { override fun took(t: Task, minutes: Int) { took = minutes }; override fun paid(i: Invoice, yes: Boolean) { paid = i.no }; override fun dropInvoice(i: Invoice) { drop = i.no }; override fun stage(p: Post, s: Stage) { stage = s } }, 2, space = sp.value) { Setup() } }
        rule.onNodeWithText("Invoices").performClick(); rule.onNodeWithText("OVERDUE by 2 days", substring = true).assertExists(); rule.onNodeWithText("Unpaid: ₹7,500").assertExists(); shot("invoices")
        rule.onAllNodesWithText("Delete")[0].performClick(); assertEquals(0L, drop); rule.onNodeWithText("Keep").performClick(); rule.onAllNodesWithText("Paid")[0].performClick(); assertEquals(1L, paid)
        rule.onNodeWithText("Clients").performClick(); rule.onNodeWithText("Unpaid: ₹5,000, overdue").assertExists(); rule.onNodeWithText("Send logo to Ravi", substring = true).assertExists(); shot("clients")
        rule.onNodeWithText("Content", useUnmergedTree = true).let { rule.onAllNodesWithText("Content")[1].performClick() }; rule.onNodeWithText("Reel: editing tips").assertExists(); rule.onNodeWithText("Ready").performClick(); assertEquals(Stage.READY, stage); shot("content")
        sp.value = Space.JOB; rule.onNodeWithText("Invoices").assertDoesNotExist(); rule.onNodeWithText("Reel: editing tips").assertDoesNotExist(); sp.value = null
        rule.onNodeWithText("Today").performClick(); rule.onNodeWithText("Week").performClick(); rule.onNodeWithText("₹5,000 overdue", substring = true).assertExists(); rule.onAllNodesWithText("Done")[0].performClick(); rule.onNodeWithText("How long did it take?", substring = true).assertExists(); shot("week")
        rule.onNodeWithText("2 hours").performClick(); assertEquals(120, took); rule.onNodeWithText("How long did it take?", substring = true).assertDoesNotExist()
    }

    @Test fun oldQuestionsAreCheckedAgain() {
        val c = ApplicationProvider.getApplicationContext<android.content.Context>(); c.deleteDatabase("assistant.db")
        Store(c).use { db -> fun put(id: String, sub: String, body: String) = db.save(Incoming(id, "S$id", "$id@x.in", sub, body, now, true), Decision(Verdict.ASK, Space.FREELANCE, "T$id", null, null, false, "Sent automatically to many people."))
            put("a", "Film", "In cinemas now. Book your tickets."); put("b", "Card bill", "Total amount due Rs 90. 20% off on dining."); put("c", "Alert", "Rs 5 spent on your card. If you did not make this transaction, call us.")
            assertEquals(2, db.recheck()); assertEquals(0, db.recheck()); assertEquals(listOf("Tb"), db.tasks().map { it.title }); assertEquals(Rules.ALERT, db.mail("c")!!.why); assertEquals(3, db.mails().size)
            val s = Screen(db.tasks(), db.mails(), emptyList(), true); rule.setContent { App(s, "", now, object : Actions {}) { Setup() } } }
        rule.onNodeWithText("Was this you?").assertExists(); rule.onNodeWithText("Tb").assertExists(); rule.onNodeWithText("Ta").assertDoesNotExist(); shot("alerts")
    }

    @Test fun oneSentenceMovesAWholeBusiness() = kotlinx.coroutines.runBlocking {
        val c = ApplicationProvider.getApplicationContext<android.content.Context>(); c.deleteDatabase("assistant.db")
        Store(c).use { db -> fun put(id: String, who: String) = db.save(Incoming("wa-$id", who, "whatsapp:$who", "", "x", now, true), Decision(Verdict.ASK, Space.FREELANCE, "T$id", "3rd or 4th", now.withHour(23), true, "From a group chat."))
            put("1", "Acme x Villa"); put("2", "ACME @ Accounts"); put("3", "Ravi"); put("4", "Acme : Flat"); db.moveSender(db.mail("wa-4")!!, Space.CONTENT); db.recheck(); assertTrue(db.tasks().all { it.due!!.dayOfMonth == 3 && !it.urgent }) }
        val r = Commands.run(c, "Acme is my job"); assertTrue(r, r.contains("Moved 2 chats"))
        Store(c).use { db -> assertEquals(Space.JOB, db.mail("wa-1")!!.space); assertEquals(Space.JOB, db.mail("wa-2")!!.space); assertEquals(Space.FREELANCE, db.mail("wa-3")!!.space); assertEquals(Space.CONTENT, db.mail("wa-4")!!.space); assertEquals(2, db.tasks().count { it.space == Space.JOB })
            assertEquals(Space.FREELANCE, Memory.space("Acme Villa", listOf(Fact(1, "Acme is my own business", now))))
            db.save(Incoming("m1", "Tool", "t@t.io", "s", "b", now, true), Decision(Verdict.ASK, Space.FREELANCE, "Try", null, null, false, "")); val t = db.tasks().first { it.title == "Try" }; db.no(t); assertEquals(1, db.refused("t@t.io")); db.no(t); assertEquals(2, db.refused("t@t.io")); db.confirm(t); assertEquals(0, db.refused("t@t.io")) }
    }

    @Test fun wrongTapsComeBackAsTheyWere() {
        val c = ApplicationProvider.getApplicationContext<android.content.Context>(); c.deleteDatabase("assistant.db"); val t0 = LocalDateTime.now()
        Store(c).use { db -> fun ask(id: String, why: String) = db.save(Incoming(id, "Tool", "t@t.io", "Sale 50% off", "Buy now, offer ends tonight", now, true), Decision(Verdict.ASK, Space.FREELANCE, "Q$id", null, null, false, why))
            ask("m1", "x")
            fun q(n: String) = db.tasks().first { it.title == n }
            db.no(q("Qm1")); assertEquals(1, db.refused("t@t.io")); val x = db.closed(t0).single(); assertEquals(How.NO, x.how); db.undone(x.id); assertTrue(q("Qm1").ask); assertEquals(0, db.refused("t@t.io")); assertTrue(db.closed(t0).isEmpty())
            db.undone(x.id); assertEquals("bringing back twice changes nothing", 0, db.refused("t@t.io")); assertEquals("not closed again by the app", 0, db.recheck())
            db.no(q("Qm1")); db.undone(x.id); db.confirm(q("Qm1")); assertTrue(db.learned("t@t.io").second); assertFalse(q("Qm1").ask); db.unconfirm(q("Qm1")); assertTrue(q("Qm1").ask); assertFalse("a wrong Yes does not leave trust", db.learned("t@t.io").second)
            db.addTask("Logo", Space.JOB, null, null, false, null, false, ""); val l = q("Logo"); db.done(l.id); db.took(l.id, 60); db.undone(l.id); assertTrue("a wrong Done does not teach the planner", db.times().isEmpty()); db.place(l.id, Space.PERSONAL); assertEquals(Space.PERSONAL, q("Logo").space)
            db.done(l.id, How.DROPPED, t0.minusDays(31)); assertTrue(db.closed(t0).isEmpty()); db.addTask("Before update", Space.JOB, null, null, false, null, false, ""); db.writableDatabase.execSQL("UPDATE task SET done=1 WHERE title='Before update'"); assertEquals("Before update", db.closed(t0).single().title) }
    }
    @Test fun selectAndUndo() {
        fun t(id: Long, n: String, ask: Boolean = false, sp: Space = Space.JOB) = Task(id, n, sp, null, null, false, null, false, ask, if (ask) "From a group chat." else "")
        val s = androidx.compose.runtime.mutableStateOf(Screen(listOf(t(1, "Alpha"), t(2, "Beta"), t(3, "Gamma", sp = Space.PERSONAL), t(4, "Q one", true), t(5, "Q two", true)), closed = listOf(t(9, "Old one").copy(done = true, closed = now, how = How.NO)))); val log = mutableListOf<String>()
        val act = object : Actions { override fun done(t: Task) { log += "done${t.id}" }; override fun no(t: Task) { log += "no${t.id}" }; override fun yes(t: Task) { log += "yes${t.id}" }; override fun undone(t: Task) { log += "back${t.id}" }; override fun unyes(t: Task) { log += "unyes${t.id}" }; override fun drop(t: Task) { log += "drop${t.id}" }; override fun place(t: Task, s: Space) { log += "$s${t.id}" } }
        fun took(vararg x: String) { assertEquals(x.toList(), log); log.clear() }
        rule.setContent { App(s.value, "", now, act) {} }; fun tap(n: String) = rule.onNodeWithText(n).performClick()
        rule.onAllNodesWithText("No")[0].performClick(); took("no4"); rule.onNodeWithText("You said No: Q one").assertExists(); tap("Undo"); took("back4"); rule.onNodeWithText("Undo").assertDoesNotExist()
        rule.onAllNodesWithText("Yes")[1].performClick(); took("yes5"); tap("Undo"); took("unyes5"); tap("Select"); shot("pickask"); rule.onNodeWithText("No to 0").assertIsNotEnabled(); tap("Select all"); tap("No to 2"); took("no4", "no5"); tap("Undo"); took("back4", "back5")
        rule.onNodeWithText("Tasks").performClick(); tap("Select"); tap("Beta"); rule.onNodeWithText("1 selected").assertExists(); tap("Gamma"); rule.onNodeWithText("2 selected").assertExists(); shot("pick"); tap("Mark done"); took("done2", "done3"); tap("Undo"); took("back2", "back3")
        tap("Select"); tap("Alpha"); tap("Not needed"); took("drop1"); shot("undo"); tap("OK"); tap("Select"); tap("Select all"); tap("Move"); tap("To Freelancing"); took("FREELANCE1", "FREELANCE2", "FREELANCE3"); tap("Undo"); took("JOB1", "JOB2", "PERSONAL3")
        tap("Select"); tap("Select all"); s.value = s.value.copy(tasks = s.value.tasks.filter { it.id != 1L }); rule.onNodeWithText("2 selected").assertExists(); tap("Cancel")
        tap("Recently closed (1)"); rule.onNodeWithText("You said No", substring = true).assertExists(); shot("closed"); tap("Bring back"); took("back9")
    }

    @OptIn(ExperimentalTestApi::class)
    @Config(shadows = [NoMagnifier::class])
    @Test fun textCanBeSelectedAndCopied() {
        steadyTextMenu()
        val clip = ApplicationProvider.getApplicationContext<android.content.Context>().getSystemService(android.content.ClipboardManager::class.java); fun clipped() = clip.primaryClip?.getItemAt(0)?.text?.toString()
        val s = Screen(listOf(Task(1, "Logotask", Space.JOB, null, null, false, null), Task(2, "Bannertask", Space.JOB, null, null, false, null)), listOf(SavedMail("m1", "Asha", "a@x.com", "Subjectword", "Bodyword", now, Space.JOB, Verdict.INFO, "x", false)), talk = listOf(Said(1, false, "Answerword")))
        rule.setContent { App(s, "", now, object : Actions {}) {} }; fun tap(n: String) = rule.onNodeWithText(n).performClick()
        fun hold(n: String) { clip.clearPrimaryClip(); rule.onNodeWithText(n).performTouchInput { longClick(centerLeft + androidx.compose.ui.geometry.Offset(20f, 0f)) }; rule.waitForIdle()
            rule.onNode(isFocused()).performKeyInput { withKeyDown(androidx.compose.ui.input.key.Key.CtrlLeft) { pressKey(androidx.compose.ui.input.key.Key.C) } }; rule.waitForIdle(); assertEquals(n, clipped()) }
        tap("Tasks"); hold("Logotask"); rule.onNodeWithText("1 selected").assertDoesNotExist(); tap("Talk"); hold("Answerword"); tap("Messages"); tap("Asha"); hold("Subjectword"); hold("Bodyword"); shot("selecttext"); clip.clearPrimaryClip(); tap("Copy message"); assertEquals("Bodyword", clipped())
        tap("Tasks"); tap("Select"); tap("Select all"); shot("pickcopy"); tap("Copy"); assertEquals(setOf("• Logotask", "• Bannertask"), clipped()!!.lines().toSet())
    }

    /** Leaving a screen while text is selected crashed the library's new menu. The older one must survive it, and its Copy must work. */
    @Config(shadows = [NoMagnifier::class])
    @Test fun leavingWithSelectedText() {
        if (System.getenv("NEW_MENU") == null) steadyTextMenu(); var copy: (() -> Unit)? = null; val own = androidx.compose.runtime.mutableStateOf(false)
        val bar = object : androidx.compose.ui.platform.TextToolbar { override val status = androidx.compose.ui.platform.TextToolbarStatus.Hidden; override fun hide() {}
            override fun showMenu(rect: androidx.compose.ui.geometry.Rect, onCopyRequested: (() -> Unit)?, onPasteRequested: (() -> Unit)?, onCutRequested: (() -> Unit)?, onSelectAllRequested: (() -> Unit)?) { copy = onCopyRequested } }
        val s = Screen(listOf(Task(1, "Logotask", Space.JOB, null, null, false, null)), emptyList(), talk = listOf(Said(1, false, "Answerword")))
        rule.setContent { val real = androidx.compose.ui.platform.LocalTextToolbar.current; androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalTextToolbar provides if (own.value) bar else real) { App(s, "", now, object : Actions {}) {} } }
        fun tap(n: String) { rule.onNodeWithText(n).performClick() }; fun hold(n: String) { rule.onNodeWithText(n).performTouchInput { longClick(centerLeft + androidx.compose.ui.geometry.Offset(20f, 0f)) }; rule.waitForIdle() }
        repeat(12) { tap("Tasks"); hold("Logotask"); tap("Talk"); hold("Answerword") }; tap("Tasks"); own.value = true; rule.waitForIdle(); hold("Logotask"); assertNotNull("no Copy in the menu", copy); rule.runOnUiThread { copy!!() }
        assertEquals("Logotask", ApplicationProvider.getApplicationContext<android.content.Context>().getSystemService(android.content.ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test fun questionsCanWait() {
        val c = ApplicationProvider.getApplicationContext<android.content.Context>(); c.deleteDatabase("assistant.db"); val db = Store(c); val at = LocalDateTime.of(2027, 1, 2, 10, 0)
        fun ask(i: String, body: String) = db.save(Incoming(i, "Jobs", "jobs@x.io", "Hello", body, at, true), Decision(Verdict.ASK, Space.JOB, "See $i", null, at.plusHours(3), true, "Sent automatically to many people."))
        ask("a", "Flat 50% off, offer ends today"); ask("b", "Flat 50% off, offer ends today"); fun t(i: String) = db.tasks().single { it.title == "See $i" }
        db.later(t("a").id, true); assertTrue(t("a").later); assertEquals("only the one not kept is closed as an advert", 1, db.recheck()); assertEquals(listOf("See a"), db.tasks().map { it.title })
        assertTrue(Planner.order(db.tasks()).isEmpty()); assertTrue(Commands.pending(db.tasks(), db.mails(), null).endsWith("1 waiting in Tasks > To decide.")); assertFalse(Commands.pending(db.tasks(), db.mails(), null).contains("Yes or No")); val b = BriefWorker.briefText(db.tasks(), at, true); assertEquals("Nothing due today", b.first); assertTrue(b.second, b.second.contains("1 waiting") && !b.second.contains("yes or no"))
        db.no(t("a")); assertEquals(1, db.refused("jobs@x.io")); val id = db.closed(LocalDateTime.now())[0].id; db.undone(id); assertTrue("comes back as waiting", t("a").later); assertEquals("Sent automatically to many people.", t("a").why); assertEquals(0, db.refused("jobs@x.io"))
        db.done(t("a").id, How.DROPPED); assertEquals("Delete teaches nothing", 0, db.refused("jobs@x.io")); db.undone(id); assertTrue(t("a").later)
        db.confirm(t("a")); assertFalse(t("a").later); assertEquals(1, Planner.order(db.tasks()).size); db.later(id, true); assertEquals("a real task cannot be put aside", 1, Planner.order(db.tasks()).size); db.unconfirm(t("a")); assertTrue(t("a").later); db.later(id, false); assertTrue(t("a").ask && !t("a").later); db.no(t("a")); db.undone(id); assertFalse(t("a").later); db.close()
    }
    @Test fun toDecideScreen() {
        val log = ArrayList<String>(); val all = androidx.compose.runtime.mutableStateOf(Screen(listOf(Task(1, "View job details and connect", Space.JOB, null, null, false, "m", false, true, "Sent automatically to many people."), Task(2, "Second", Space.JOB, null, null, false, "m", false, true, "x")), listOf(SavedMail("m", "Jobs", "j@x.io", "Sub", "Body", now, Space.JOB, Verdict.ASK, "x", false))))
        fun put(id: Long, f: (Task) -> Task) { all.value = all.value.copy(tasks = all.value.tasks.map { if (it.id == id) f(it) else it }) }
        rule.setContent { App(all.value, "", now, object : Actions { override fun later(t: Task, on: Boolean) { log += "later $on"; put(t.id) { it.copy(how = if (on) How.LATER else null) } }; override fun drop(t: Task) { log += "drop ${t.id}" }; override fun no(t: Task) { log += "no ${t.id}" }; override fun yes(t: Task) { log += "yes ${t.id}" }; override fun undone(t: Task) { log += "undone ${t.id}" } }, look = Look.DARK) {} }
        fun tap(n: String) { rule.onNodeWithText(n).performClick(); rule.waitForIdle() }; shot("later"); rule.onAllNodesWithText("Later")[0].performClick(); rule.waitForIdle(); rule.onNodeWithText("View job details and connect").assertDoesNotExist(); tap("Undo"); rule.onNodeWithText("View job details and connect").assertExists()
        rule.onAllNodesWithText("Later")[0].performClick(); tap("To decide (1)"); rule.onNodeWithText("View job details and connect").assertExists(); rule.onNodeWithText("Second").assertDoesNotExist(); shot("decide"); tap("See message"); tap("Back"); rule.onNodeWithText("To decide (1)").assertExists(); rule.onNodeWithText("Go ahead").assertExists()
        tap("Delete"); tap("Undo"); tap("No"); tap("Undo"); tap("Go ahead"); assertEquals(listOf("later true", "later false", "later true", "drop 1", "undone 1", "no 1", "undone 1", "yes 1"), log)
        tap("Today"); tap("Later"); rule.onNodeWithText("Is this work for you?").assertDoesNotExist(); rule.onNodeWithText("To decide (2)").assertExists(); tap("Tasks"); rule.onNodeWithText("Open (0)").assertExists(); rule.onNodeWithText("No open tasks here.").assertExists()
    }
}

/** The simulated phone cannot draw Android's text magnifier. */
@org.robolectric.annotation.Implements(android.widget.Magnifier::class)
class NoMagnifier {
    @org.robolectric.annotation.Implementation fun show(x: Float, y: Float) {}
    @org.robolectric.annotation.Implementation fun show(x: Float, y: Float, a: Float, b: Float) {}
    @org.robolectric.annotation.Implementation fun update() {}
    @org.robolectric.annotation.Implementation fun dismiss() {}
}
