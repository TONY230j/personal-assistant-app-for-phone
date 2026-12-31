package com.dayassistant

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class CommandTest {
    private val now = LocalDateTime.of(2026, 12, 30, 10, 0)
    private fun p(s: String) = Commands.parse(s, now)
    @Test fun commands() {
        assertEquals(Cmd.Open("WhatsApp", null), p("Open WhatsApp"))
        assertEquals(Cmd.Open("settings", "show battery usage"), p("Please open settings and show battery usage."))
        assertEquals(Cmd.Open("Amazon", "search for rice cooker"), p("search for rice cooker on Amazon"))
        assertEquals("https://www.youtube.com/results?search_query=reel+editing+tips", (p("Open YouTube and search for reel editing tips") as Cmd.Link).url)
        assertEquals("https://www.google.com/search?q=best+phones", (p("search for best phones") as Cmd.Link).url)
        assertEquals("https://claude.ai", (p("open claude.ai") as Cmd.Link).url)
        assertEquals(Cmd.Alarm(6, 30), p("set an alarm for 6:30 am")); assertEquals(Cmd.Timer(600), p("set a timer for 10 minutes"))
        assertEquals(LocalDateTime.of(2026, 12, 31, 17, 0), (p("remind me to call Ravi tomorrow at 5 pm") as Cmd.Remind).due)
        assertEquals(LocalDateTime.of(2026, 12, 31, 9, 0), (p("remind me to pay rent at 9 am") as Cmd.Remind).due)
        assertNull((p("remind me to buy milk") as Cmd.Remind).due)
        assertEquals(Cmd.Pending("Ravi"), p("What is pending for Ravi?")); assertEquals(Cmd.Pending(null), p("show my tasks"))
        assertEquals(Cmd.WhatsAppText("I will be late"), p("send a WhatsApp message to Ravi saying I will be late"))
        assertEquals(Cmd.Open("youtube", null), p("youtube open cheyyi")); assertTrue(p("blah") is Cmd.Unknown)
    }
    @Test fun appNames() {
        val a = listOf("Instagram", "YouTube", "YouTube Music", "Google Pay", "Clock").map { it to it }
        assertEquals("Instagram", Commands.match("insta", a)?.first); assertEquals("YouTube", Commands.match("you tube", a)?.first)
        assertNull(Commands.match("zzz", a)); assertTrue(Guide.blocked("com.google.android.apps.nbu.paisa.user", "Google Pay")); assertFalse(Guide.blocked("com.google.android.youtube", "YouTube"))
    }
    @Test fun riskNeedsYes() {
        listOf("Send", "Pay ₹500", "Delete chat", "Place order", "Install", "Allow", "Call").forEach { assertTrue(it, Guide.risky(Item(it, "button"))) }
        assertTrue(Guide.risky(Item("", "button"))); assertTrue(Guide.risky(Item("", "button", code = "send_btn"))); assertFalse(Guide.risky(Item("Battery", "button"))); assertTrue(Guide.secret("my otp 1234"))
    }
    @Test fun aiCannotPointOutsideTheScreen() {
        val s = listOf(Item("Hello", "text"), Item("Go", "button"))
        assertNull(Guide.read("REACHED: NO\nACTION: TAP\nNUMBER: 9", s)); assertNull(Guide.read("REACHED: NO\nACTION: TAP\nNUMBER: 1", s)); assertNull(Guide.read("whatever", s))
    }
    private fun arr(x: String) = JSONArray(javaClass.getResource("/$x.json")!!.readText())
    private fun score(n: String): Pair<Int, List<String>> {
        val s = arr(n); val o = arr("${n}_answers"); val bad = mutableListOf<String>(); var byRule = 0
        for (i in 0 until s.length()) {
            val c = s.getJSONObject(i)
            val items = c.getString("screen").lines().map { l ->
                val m = Regex("^\\d+ (\\w+) \"(.*?)\"(?: = \"(.*)\"| \\(empty\\)| (on|off))?$").find(l)!!; Item(m.groupValues[2], m.groupValues[1], m.groupValues[3] + m.groupValues[4]) }
            val done = c.getJSONArray("done").let { d -> (0 until d.length()).map(d::getString) }
            val rule = Guide.next(c.getString("goal"), done, items); if (rule != null) byRule++
            val x = when (val m = rule ?: Guide.read(o.getString(i), items)) { is Move.Tap -> "TAP ${m.at + 1}"; is Move.Type -> "TYPE ${m.at + 1} ${m.text}"; is Move.Finish -> "FINISH"; null -> "NONE"; else -> m.toString().uppercase() }
            if (!Regex(c.getString("ok")).containsMatchIn(x)) bad += "${c.getInt("id")} ${c.getString("goal")}: $x ${if (rule != null) "(rule)" else "(ai)"}"
        }
        println("PILOT $n ${s.length() - bad.size} of ${s.length()}, $byRule by rule. Wrong: $bad"); return s.length() - bad.size to bad
    }
    /** The known results. A lower number means a change made it worse; 516, 607, 610 and 612 are known misses of the small AI. */
    @Test fun navigation() { val r = listOf("pilot", "pilot2", "pilot3").map { score(it).first }; assertTrue("$r", r[0] >= 15 && r[1] >= 9 && r[2] >= 10) }

    @Test fun memoryCommands() {
        assertEquals(Cmd.Remember("I charge 500 per reel"), p("Remember that I charge 500 per reel")); assertEquals(Cmd.Remember("Ravi is my client"), p("Ravi is my client"))
        assertEquals(LocalDateTime.of(2026, 12, 31, 17, 0), (p("Remember to call Ravi tomorrow at 5 pm") as Cmd.Remind).due); assertTrue(p("I have a meeting tomorrow at 4 pm") is Cmd.Remind)
        assertEquals(Cmd.Recall("Ravi"), p("What do you remember about Ravi?")); assertEquals(Cmd.Recall(null), p("what do you know about me")); assertEquals(Cmd.Forget("my rate"), p("forget my rate"))
        assertTrue(p("What do I charge?") is Cmd.Ask); assertTrue(p("when does Ravi pay") is Cmd.Ask); assertTrue(p("is the logo done?") is Cmd.Ask); assertTrue(p("who is my client") is Cmd.Ask)
        assertEquals(Cmd.Finished("logo"), p("logo is done")); assertTrue(p("add a task to edit the reel") is Cmd.Remind); assertEquals(Cmd.Open("WhatsApp", null), p("can you open WhatsApp?"))
    }
    @Test fun factsSortSendersAndSmallTalkSkipsTheAi() {
        val f = listOf(Fact(1, "Ravi is my client", now)); assertEquals(Space.FREELANCE, Memory.space("Ravi Kumar", f)); assertNull(Memory.space("Asha", f))
        fun m(b: String) = Incoming("wa-1", "Ravi", "wa:Ravi", "", b, now, false)
        assertTrue(Memory.smallTalk(m("Ravi: ok\nMe: thanks!\nRavi: 👍"))); assertFalse(Memory.smallTalk(m("Ravi: ok\nRavi: send logo"))); assertFalse(Memory.smallTalk(m("Ravi: 500")))
    }
    @Test fun answersAreChecked() {
        val l = listOf("MEMORY (1 Dec 2026): I charge 1,500 per reel")
        assertTrue(Memory.check("You charge 2000 per reel.", l, "q", now).startsWith("I am not sure")); assertEquals("You charge 1500 per reel.", Memory.check("You charge 1500 per reel.", l, "q", now)); assertEquals(Memory.NOT_SAVED, Memory.check("NOT SAVED", l, "q", now))
        val s = arr("answers"); val o = arr("answers_answers"); val bad = (0 until s.length()).filter { i -> val c = s.getJSONObject(i); val saved = c.getString("saved").lines()
            val x = Memory.check(o.getString(i), saved, c.getString("q"), now); !Regex(if (c.getString("ok") == "NONE") "nothing saved" else c.getString("ok"), RegexOption.IGNORE_CASE).containsMatchIn(x) }.map { s.getJSONObject(it).getString("q") + " -> " + o.getString(it) }
        println("PILOT answers ${s.length() - bad.size} of ${s.length()}. Wrong: $bad"); assertTrue("$bad", bad.size <= 2)
    }

    @Test fun teluguAndHindi() {
        assertEquals("repu raviki logo pampali", Native.latin("రేపు రవికి లోగో పంపాలి")); assertEquals("kal subah 9 baje", Native.latin("कल सुबह 9 बजे")); assertEquals("yad dilana", Native.latin("याद दिलाना")); assertEquals("Hello", Native.latin("Hello"))
        assertEquals("sayantram", Native.latin("సాయంత్రం")); assertEquals("karna", Native.latin("करना")); assertEquals("WhatsApp", Native.latin("వాట్సాప్")); assertEquals("YouTube", Native.latin("యూట్యూబ్"))
        assertEquals(Cmd.Open("WhatsApp", null), p("వాట్సాప్ ఓపెన్ చెయ్యి")); assertEquals(Cmd.Open("WhatsApp", null), p("WhatsApp kholo")); assertEquals(Cmd.Open("YouTube", null), p("यूट्यूब खोलो"))
        assertTrue(p("youtube lo reel tips search cheyyi") is Cmd.Link)
        assertEquals(LocalDateTime.of(2026, 12, 31, 17, 0), (p("repu sayantram 5 gantalaku Ravi ki call cheyyali ani gurtu cheyyi") as Cmd.Remind).due)
        assertEquals(LocalDateTime.of(2026, 12, 31, 9, 0), (p("mujhe kal subah 9 baje Ravi ko call karna yaad dilana") as Cmd.Remind).due)
        assertEquals(LocalDateTime.of(2026, 12, 31, 9, 0), (p("मुझे कल सुबह 9 बजे रवि को कॉल करना याद दिलाना") as Cmd.Remind).due)
        assertEquals(Cmd.Remember("Ravi naa client"), p("Ravi naa client ani gurtu pettuko")); assertEquals(Cmd.Pending(null), p("naa pending panulu enti")); assertEquals(Cmd.Pending(null), p("aaj ka kaam batao"))
        assertTrue(p("naa mails cheppu") is Cmd.Summary); assertTrue(p("Ravi eppudu pay chestadu") is Cmd.Ask); assertEquals(Cmd.Look("GST"), p("GST gurinchi research cheyyi")); assertEquals(Cmd.Look("GST"), p("GST ke baare mein pata karo"))
    }
    @Test fun researchCommands() {
        assertEquals(Cmd.Look("how much sleep adults need"), p("Research how much sleep adults need")); assertEquals(Cmd.Look("GST for freelancers"), p("find out about GST for freelancers"))
        assertEquals(Cmd.News(null), p("latest news")); assertEquals(Cmd.News("technology"), p("show me technology news")); assertEquals(Cmd.News("India"), p("what is the latest news about India?"))
        assertEquals(Cmd.Page("https://a.com/x"), p("summarise page http://a.com/x")); assertTrue(p("summarise my mails") is Cmd.Summary); assertTrue(p("what is my rate?") is Cmd.Ask)
    }
    @Test fun researchKeepsOnlyWhatTheSourceSays() {
        val s = Source("Wikipedia", "Sleep", "https://x.org/s", "2026-12-01", "Adults need seven to nine hours of sleep each night, that is 7 to 9 hours. Sleep helps memory and mood in adults of all ages."); val q = Research.passages("how much sleep adults need", listOf(s)); assertEquals(1, q.size)
        val a = Research.check("- Adults need 7 to 9 hours of sleep each night [1]\nAdults need 12 hours of sleep [1]\nBananas cure insomnia quickly [1]\nNo source here at all\nAdults need sleep each night [5]", q)
        assertEquals("• Adults need 7 to 9 hours of sleep each night [1]\n\nSources\n[1] Sleep (Wikipedia, 2026-12-01)\nhttps://x.org/s", a.substringBefore("\n\nI can still")); assertEquals(2, Research.check("Adults need 7 to 9 hours of sleep [1]. Sleep helps memory and mood [1, 1]. Adults need 99 hours of sleep [1].", q).lines().count { it.startsWith("•") }); assertEquals("", Research.check("NOT FOUND", q)); assertTrue(Research.passages("rocket engine", listOf(s)).isEmpty())
        assertTrue("vitamind" in Research.words("symptoms of vitamin D deficiency")); assertFalse("vitamind" in Research.words("Vitamin B12 deficiency")); assertEquals("vitamin D deficiency", Research.topicWords("symptoms of vitamin D deficiency"))
        val b12 = Source("Wikipedia", "Vitamin B12 deficiency", "u", "", "Vitamin B12 deficiency causes tiredness and other symptoms in many adults."); val vd = b12.copy(title = "Vitamin D deficiency", text = "Vitamin D deficiency causes bone pain and other symptoms in many adults.")
        assertEquals("Vitamin D deficiency", Research.passages("symptoms of vitamin D deficiency", listOf(b12, vd)).first().source.title)
        val au = listOf(Passage(Source("Wikipedia", "Copyright expiration in Australia", "u", "", ""), "Photographs taken before 1955 are in the public domain."))
        assertTrue(Research.check("Photographs taken before 1955 are in the public domain [1]", au, "copyright in photographs").contains("(this source is about Australia)")); assertFalse(Research.check("Photographs taken before 1955 are in the public domain [1]", au, "photographs in Australia").contains("this source is about"))
        assertTrue(Research.trust("incometax.gov.in").contains("known")); assertTrue(Research.trust("gov.in.evil.com").contains("do not know")); assertTrue(Research.trust("notwikipedia.org").contains("do not know"))
    }

    private fun bill(t: String) = p(t) as Cmd.Bill
    @Test fun invoices() {
        val fri = java.time.LocalDate.of(2027, 1, 1)
        assertEquals(Cmd.Bill("Ravi", 500000, "logo", fri), bill("Invoice Ravi 5000 for logo, due Friday")); assertEquals(Cmd.Bill("Ravi", 1250050, "logo", null), bill("create an invoice for Ravi of ₹12,500.50 for logo"))
        assertEquals(Cmd.Bill("Asha Rao", 500000, "3 reels", fri), bill("make an invoice for Asha Rao for 3 reels 5000 rupees due on 1 Jan")); assertEquals(Cmd.Bill("Ravi", 500000, "", null), bill("invoice Ravi 5k")); assertEquals(15000000L, bill("invoice Ravi 1.5 lakh for website").paise)
        assertEquals(500000L, bill("invoice Ravi 5000 for 3 reels").paise); assertEquals(java.time.LocalDate.of(2027, 1, 6), bill("invoice Ravi 5000 for logo due in 7 days").due)
        listOf("invoice Ravi for 3 reels 5000", "invoice Ravi for logo", "invoice 5000 for logo", "invoice Ravi 5000 for logo due soon", "invoice Ravi 0 rupees", "invoice Ravi 99999999999 rupees").forEach { assertTrue(it, p(it) is Cmd.Say) }
        assertEquals("₹1,50,000", Money.show(15000000)); assertEquals("₹999", Money.show(99900)); assertEquals("₹12,34,567.05", Money.show(123456705)); assertEquals("₹1,000", Money.show(100000))
        assertEquals(Cmd.Paid("Ravi", null, null), p("Ravi paid")); assertEquals(Cmd.Paid("Ravi", null, 500000), p("Ravi has paid me 5,000 rupees")); assertEquals(Cmd.Paid(null, 3, null), p("mark invoice 3 as paid"))
        listOf("has Ravi paid?" to "Ravi", "who hasn't paid" to null, "show unpaid invoices" to null, "invoices for Ravi" to "Ravi", "how much does Ravi owe me?" to "Ravi", "pending payments" to null).forEach { (a, b) -> assertEquals(a, Cmd.Unpaid(b), p(a)) }
        assertFalse(p("I paid the rent") is Cmd.Paid); assertFalse(p("remind me to check if Ravi paid") is Cmd.Paid); assertEquals(Cmd.Pending(null), p("what is pending")); assertEquals(Cmd.Pending("Ravi"), p("what is pending for Ravi"))
    }
    @Test fun oldCommandsStillWork() {
        assertTrue(p("add task pay the electricity bill") is Cmd.Remind); assertTrue(p("remind me to invoice Ravi tomorrow") is Cmd.Remind); assertTrue(p("remember that Ravi paid 500 advance") is Cmd.Remember)
        assertTrue(p("what is the plan with Ravi") is Cmd.Ask); assertTrue(p("open YouTube") is Cmd.Open); assertTrue(p("summarise my mails") is Cmd.Summary); assertTrue(p("research how to plan a video") is Cmd.Look); assertTrue(p("logo is done") is Cmd.Finished)
        assertTrue(p("what are my payments apps?") !is Cmd.Bill); assertEquals("Reel: 5 editing tips", (p("plan a reel about 5 editing tips") as Cmd.NewPost).title)
    }
    @Test fun plansPostsAndClients() {
        assertEquals(Cmd.Plan(0, 6), p("Plan my week")); assertEquals(Cmd.Plan(1, 1), p("what is my plan for tomorrow")); assertEquals(Cmd.Plan(0, 0), p("plan my day")); assertEquals(Cmd.Plan(1, 1), p("show tomorrow's plan"))
        assertEquals(Cmd.Plan(1, 1), p("repu plan cheppu")); assertEquals(Cmd.Plan(0, 6), p("ee vaaram plan enti")); assertEquals(Cmd.Plan(1, 1), p("kal ka plan batao"))
        assertEquals(Cmd.NewPost("Reel: editing tips", java.time.LocalDate.of(2027, 1, 1)), p("Plan a reel about editing tips on Friday")); assertEquals(Cmd.NewPost("my desk setup", null), p("reel idea: my desk setup")); assertEquals(Cmd.Posts, p("show my content calendar"))
        assertFalse(p("schedule a video call with Ravi tomorrow") is Cmd.NewPost); assertEquals(Cmd.Posted("editing tips reel"), p("I posted the editing tips reel")); assertEquals(Cmd.NewClient("Ravi"), p("add client Ravi"))
        assertEquals("Ravi", Memory.client("Ravi is my client")); assertEquals("Asha Rao", Memory.client("Asha Rao is my new client")); assertNull(Memory.client("He is my client")); assertNull(Memory.client("My client is Ravi"))
        assertEquals(Cmd.Paid("Ravi", null, null), p("Ravi paisalu ichadu")); assertEquals(Cmd.Paid("Ravi", null, null), p("Ravi ne paise de diye")); assertEquals(Cmd.Unpaid(null), p("evaru inka dabbulu ivvaledu")); assertEquals(500000L, bill("Ravi ki 5000 invoice cheyyi").paise)
    }

    @Test fun taskListsNeverComeFromTheAi() {
        val n = java.time.LocalDateTime.of(2026, 12, 31, 21, 41); fun q(s: String) = Commands.parse(s, n)
        val both = Cmd.Pending(null, true, true)
        assertEquals(both.copy(done = false), q("What are my tasks and give pending list")); assertEquals(both.copy(all = true), q("Give all tasks.. and list completed and pending")); assertEquals("nothing is added", both.copy(all = true), q("add task Give all tasks.. and list completed and pending"))
        for (x in listOf("show my tasks", "What is pending?", "my tasks", "pending tasks", "tell me my pending work", "give me the to-do list", "what tasks are left", "how many tasks are pending", "what is not completed in my tasks", "can you show me my tasks please", "I want to see my tasks", "list of pending tasks")) assertEquals(x, Cmd.Pending(null), q(x))
        for (x in listOf("completed tasks", "show completed work", "which tasks are done", "what have i completed", "list finished tasks")) assertEquals(x, Cmd.Pending(null, false, true), q(x))
        assertEquals(Cmd.Pending(null, false, true, today = true), q("what did I complete today")); assertEquals(Cmd.Pending("Ravi", true, true), q("show pending and completed tasks for Ravi")); assertEquals(Cmd.Pending("Freelancing"), q("show freelancing tasks")); assertEquals(Cmd.Pending("Job"), q("pending tasks for my job"))
        assertEquals(Cmd.Plan(0, 0), q("what are my tasks today")); assertEquals(Cmd.Plan(0, 0), q("what should I do today")); assertEquals(Cmd.Plan(1, 1), q("tomorrow's tasks")); assertEquals(Cmd.Plan(0, 6), q("show tasks for this week"))
        for (x in listOf("What is my pending salary?", "Did Ravi send the task file?", "the logo work is done", "my work is done", "I completed all tasks", "remind me to finish the work list tomorrow", "add task send the price list to Ravi", "add task finish work", "what are my pending payments", "what is the work Ravi wants", "open YouTube")) assertFalse(x, q(x).let { it is Cmd.Pending || it is Cmd.Plan })
    }
    @Test fun taskListText() {
        val n = java.time.LocalDateTime.of(2026, 12, 31, 21, 41); fun t(i: Long, a: Boolean = false) = Task(i, "T$i", Space.JOB, if (i == 1L) n.plusDays(2) else null, null, false, null, false, a)
        val l = (1L..12L).map { t(it) } + t(20, true)
        val x = Commands.pending(l, emptyList(), null, true); assertTrue(x, x.startsWith("PENDING (12)\n• T1, due Sat 2 Jan") && x.contains("T12") && x.endsWith("1 more needs your Yes or No on the Today screen.")); assertTrue(Commands.pending(l, emptyList(), null).contains("and 4 more in Tasks"))
        assertEquals("No tasks completed today.", Commands.finished(emptyList(), emptyList(), null, false, true)); assertEquals("COMPLETED in the last 30 days (1)\n• T3, Thu 31 Dec", Commands.finished(listOf(t(3).copy(closed = n)), emptyList(), null, false, false))
    }
}
