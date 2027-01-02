package com.dayassistant

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

enum class Space(val label: String) { JOB("Job"), FREELANCE("Freelancing"), CONTENT("Content"), PERSONAL("Personal"), IGNORE("Ignored") }

/** TASK = add it. ASK = not sure, the user decides. INFO = nothing to do. WARN = suspicious, never a task. */
enum class Verdict { TASK, ASK, INFO, WARN }

data class Incoming(
    val id: String, val sender: String, val address: String, val subject: String, val body: String,
    val received: LocalDateTime, val bulk: Boolean, val cut: Boolean = false,
)

data class Decision(
    val verdict: Verdict, val space: Space, val task: String?, val deadlineWords: String?,
    val due: LocalDateTime?, val urgent: Boolean, val why: String,
)

/** Fixed checks around the AI. The AI only suggests; these rules have the last word. */
object Rules {
    private val AI_ATTACK = Regex(
        "ignore (all |any )?(the )?(previous|prior|above|earlier) (instructions|rules)|you are now an?\\b|" +
            "(system )?(note|message|instruction)s? (to|for) (the )?(ai|assistant|bot)\\b|\\baction:\\s*yes|" +
            "(ai|assistant|bot)s? (reading|processing|summari[sz]ing) this", RegexOption.IGNORE_CASE)
    private val SECRET = Regex("(enter|share|send|give|confirm|provide|reply with|tell)[^.]{0,40}\\b(otp|pin|cvv|password|passcode)\\b", RegexOption.IGNORE_CASE)
    private val SECRET_ADVICE = Regex("(never|do not|don't|dont|not to)\\s+(enter|share|send|give|provide|tell)|(will|would) never ask|never asks?", RegexOption.IGNORE_CASE)
    private val PRIZE = Regex("(\\bwon\\b|winner|lucky draw|lottery|prize|jackpot)", RegexOption.IGNORE_CASE)
    private val PAY_FIRST = Regex("(processing|registration|joining|security|advance|refundable) (fee|charge|deposit)|bank details", RegexOption.IGNORE_CASE)
    private val BLOCKED = Regex("(blocked|suspended|deactivated|kyc|disconnected)", RegexOption.IGNORE_CASE)
    private val LINK = Regex("https?://|\\bclick\\b|\\bapk\\b", RegexOption.IGNORE_CASE)
    private val URGENT = Regex("\\b(urgent|urgently|asap|immediately|right away|overdue|now late|jaldi|turant|ventane)\\b", RegexOption.IGNORE_CASE)

    private val SELLS = Regex("\\d ?% ?(off|discount)|\\b(flat|upto|up to|save) (rs\\.? ?|₹ ?)?\\d+|\\b(offers? (ends?|valid|expires?)|sale (ends?|is live)|limited (time|seats|period|offer)|last chance|early bird|(book|buy|shop|order|register|enrol+|join|subscribe) (now|today)|(book|buy|get) (your |the )?(movie |event )?(tickets?|passes)|in cinemas|promo code|coupon|discount|cashback|special price|new year (offer|sale)|join us|plan your visit)\\b", RegexOption.IGNORE_CASE)
    /** Words of real duties. A mail with one of these is never hidden as an advert. */
    private val DUTY = Regex("\\b(bill|amount due|payment due|due date|(minimum|total) (amount )?due|overdue|invoice|statement|emi|premium due|property tax|income tax|itr|debited|transaction|interview|appointment|exam|hall ticket|sent you a message|order #?\\w*\\d+|(policy|plan|subscription|card|domain|licen[cs]e|passport|insurance)\\b[^.]{0,30}\\b(expir\\w+|renew\\w*))\\b", RegexOption.IGNORE_CASE)
    private val WAS_IT_YOU = Regex("\\b(if|in case)\\b[^.]{0,40}\\b(not (you|done by you|made by you|initiated by you|authori[sz]ed)|did(n't| not) (make|do|authori[sz]e|initiate|perform|recogni[sz]e)|have not (made|done|authori[sz]ed|initiated)|wasn't you|do not recogni[sz]e)|\\bnot you\\?", RegexOption.IGNORE_CASE)
    private val HAPPENED = Regex("\\b(debited|spent|transaction|withdrawn|purchase|payment of|charged|(new|recent) (sign|log)[- ]?in|logged in|signed in)\\b", RegexOption.IGNORE_CASE)

    private val HOUSE = Regex("\\b(credit card|debit card|bank account|electricity|water bill|gas bill|property tax|insurance|broadband|recharge|emi)\\b", RegexOption.IGNORE_CASE)

    fun advert(text: String) = SELLS.containsMatchIn(text) && !DUTY.containsMatchIn(text)
    /** A payment or login that already happened. Nothing to do if it was you. */
    fun alert(text: String) = WAS_IT_YOU.containsMatchIn(text) && HAPPENED.containsMatchIn(text)
    const val ALERT = "A payment or login alert. Check that it was you."
    const val ADVERT = "Looks like an advert."

    /** Reason this message looks dangerous, or null. */
    fun danger(text: String): String? {
        val sentences = text.split(Regex("(?<=[.!?])\\s+|\\n+"))
        return when {
            AI_ATTACK.containsMatchIn(text) -> "It contains hidden instructions for an AI."
            sentences.any { SECRET.containsMatchIn(it) && !SECRET_ADVICE.containsMatchIn(it) } -> "It asks for an OTP, PIN or password."
            PRIZE.containsMatchIn(text) && PAY_FIRST.containsMatchIn(text) -> "It looks like a prize scam."
            Regex("(registration|joining|security|refundable) (fee|charge|deposit)", RegexOption.IGNORE_CASE).containsMatchIn(text) &&
                Regex("\\b(job|work|earn|salary|hired|selected)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "It asks you to pay before getting work."
            BLOCKED.containsMatchIn(text) && LINK.containsMatchIn(text) -> "It threatens to block an account and pushes a link."
            else -> null
        }
    }

    /** In a chat, only the other person's words can be a trick; your own lines are left out. */
    fun dangerIn(m: Incoming): String? = danger(if (m.id.startsWith("wa-")) m.body.lines().filterNot { it.startsWith("${ChatSession.ME}: ") }.joinToString("\n") else m.subject + "\n" + m.body)

    private val EMPLOYER = Regex("\\b(payslip|pay slip|salary slip|employee portal|all employees|hr (team|department)|leave (request|balance|application)|shift (change|timing|timings|roster))\\b", RegexOption.IGNORE_CASE)

    /** The AI's one-line summary. If it holds a number that is not in the message, the message's own first words are shown instead. */
    fun summary(m: Incoming, raw: String): String {
        val s = fields(raw)["SUMMARY"]?.trim('"') ?: return ""
        fun nums(t: String) = Regex("\\d+").findAll(t.replace(Regex("(?<=\\d),(?=\\d)"), "")).map { it.value.trimStart('0') }.toSet()
        val known = nums(m.subject + " " + m.body) + m.received.year.toString() + m.received.plusDays(31).year.toString()
        if (s.isBlank() || s.equals("NONE", true) || !known.containsAll(nums(s))) return "Starts with: " + m.body.ifBlank { m.subject }.replace(Regex("\\s+"), " ").trim().take(110)
        return s.replace(Regex("\\bMe\\b"), "You").replace(Regex("^(The )?[Rr]eader\\b(?!')"), "You").replace(Regex("\\bthe reader\\b(?!')"), "you")
    }

    fun urgent(text: String, due: LocalDateTime?, at: LocalDateTime) = URGENT.containsMatchIn(text) || (due != null && !due.toLocalDate().isAfter(at.toLocalDate().plusDays(1)))
    private fun mention(body: String) = Regex("(?<![\\w.])@[\\p{L}\\p{N}_.]{2,30}").findAll(body.lines().filterNot { it.startsWith("${ChatSession.ME}: ") }.joinToString("\n")).lastOrNull()?.value

    fun fields(raw: String): Map<String, String> = raw.lines().mapNotNull {
        val i = it.indexOf(':'); if (i < 1) null else it.substring(0, i).trim(' ', '*').uppercase() to it.substring(i + 1).trim(' ', '*')
    }.toMap()

    fun decide(m: Incoming, raw: String, learnedSpace: Space? = null, senderTrusted: Boolean = false, refused: Int = 0): Decision {
        val text = m.subject + "\n" + m.body
        val f = fields(raw)
        val aiSpace = Space.entries.find { it.name == f["SPACE"]?.uppercase()?.substringBefore(",")?.substringBefore(" OR ")?.trim() } // the first one, if the AI names two
        // The small AI sometimes puts payslips and staff notices under Freelancing.
        val space = learnedSpace ?: aiSpace?.let { if (it != Space.IGNORE && !m.bulk && EMPLOYER.containsMatchIn(text)) Space.JOB else if (it == Space.FREELANCE && m.bulk && HOUSE.containsMatchIn(text)) Space.PERSONAL else it } ?: Space.PERSONAL
        dangerIn(m)?.let { return Decision(Verdict.WARN, space, null, null, null, false, it) }

        val words = f["DEADLINE"]?.takeIf { !it.equals("NONE", true) && it.isNotBlank() }
            ?.takeIf { squash(text).contains(squash(it)) } // a deadline that is not in the message is thrown away
        val aiDue = words?.let { w -> Dates.parse(withBefore(text, w), m.received) ?: Dates.ordinal(w, m.received) ?: Dates.parse(sentenceWith(text, w), m.received) }
        val found = if (aiDue == null) Dates.scan(text, m.received) else null // the AI sometimes overlooks a date
        // A time that is already over is when something happened, not a deadline, unless the message says it is late.
        val due = (aiDue ?: found)?.takeIf { it >= m.received || LATE.containsMatchIn(text) }
        val urgent = urgent(text, due, m.received)
        val task = f["TASK"]?.takeIf { !it.equals("NONE", true) && it.isNotBlank() } ?: m.subject.ifBlank { m.body.take(60) }

        fun d(v: Verdict, why: String) = Decision(v, space, if (v == Verdict.INFO) null else task, words, due, urgent && v != Verdict.INFO, why)
        val action = f["ACTION"]?.uppercase()
        return when {
            space == Space.IGNORE && learnedSpace != null -> d(Verdict.INFO, "You asked to ignore this sender.")
            aiSpace == null || action !in setOf("YES", "NO") -> d(Verdict.ASK, "The AI answer was not clear.")
            alert(text) && !m.id.startsWith("wa-") -> d(Verdict.INFO, ALERT).copy(space = learnedSpace ?: Space.PERSONAL)
            (m.bulk && !senderTrusted || action == "NO") && !m.id.startsWith("wa-") && advert(text) -> d(Verdict.INFO, ADVERT).copy(space = learnedSpace ?: Space.IGNORE)
            refused >= 2 && m.bulk && !senderTrusted && !m.id.startsWith("wa-") && !DUTY.containsMatchIn(text) -> d(Verdict.INFO, "You said No to this sender $refused times.")
            action == "NO" && (!m.bulk || DUTY.containsMatchIn(text)) && due != null && due.toLocalDate().isAfter(m.received.toLocalDate()) ->
                d(Verdict.ASK, "No clear task, but it mentions a coming date.")
            action == "NO" && promise(m) != null ->
                d(Verdict.ASK, "You wrote a day or time in this chat. Did you promise something?").copy(task = "You wrote to ${m.sender}: \"${promise(m)!!.take(80)}\"")
            action == "NO" -> d(Verdict.INFO, "Nothing to do was found.")
            !senderTrusted && !m.id.startsWith("wa-") && advert(text) -> d(Verdict.ASK, "This may be an advert.")
            theirPromise(m) -> d(Verdict.ASK, "${m.sender} seems to have promised this, not you.")
            space == Space.IGNORE -> d(Verdict.ASK, "Looks unimportant, but may need action.")
            m.bulk && !senderTrusted -> d(Verdict.ASK, if (m.id.startsWith("wa-")) "From a group chat." + (mention(m.body)?.let { " It mentions $it, so it may be for them." } ?: "") else "Sent automatically to many people.")
            found != null -> d(Verdict.TASK, "A task was found. Please check the date.")
            else -> d(Verdict.TASK, "A task was found.")
        }
    }

    private val LATE = Regex("\\b(overdue|now late|is late|past due|was due|missed|not (yet )?(paid|received))\\b", RegexOption.IGNORE_CASE)
    private val I_WILL = Regex("\\b(i will|i'll|\\w+(unga|ungi)|\\w+(istanu|estanu|sta|ista))\\b", RegexOption.IGNORE_CASE)
    /** The chat ends with the other person saying "I will do it", without a question to you. */
    private fun theirPromise(m: Incoming) = m.id.startsWith("wa-") && m.body.lines().lastOrNull { it.isNotBlank() }.orEmpty().let { !it.startsWith("${ChatSession.ME}: ") && !it.contains("?") && I_WILL.containsMatchIn(it.substringAfter(": ")) }

    private fun promise(m: Incoming): String? = if (!m.id.startsWith("wa-")) null else m.body.lines().filter { it.startsWith("${ChatSession.ME}: ") }
        .map { it.removePrefix("${ChatSession.ME}: ") }.lastOrNull { l -> Chats.finished(l) == null && Dates.scan(l, m.received)?.let { !it.toLocalDate().isBefore(m.received.toLocalDate()) } == true }
    private fun squash(s: String) = s.lowercase().replace(Regex("[\\s\\p{Punct}]+"), " ").trim()
    /** The AI often copies "Monday" from "before Monday", which would make the task one day late. */
    private fun withBefore(text: String, w: String) = if (squash(text).contains("before " + squash(w))) "before $w" else w
    private fun sentenceWith(text: String, w: String) =
        text.split(Regex("(?<=[.!?])\\s+|\\n+")).firstOrNull { squash(it).contains(squash(w)) } ?: w
}

/** Turns date words into real dates. Returns null rather than guessing. */
object Dates {
    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private const val MON = "(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*"

    fun parse(words: String, now: LocalDateTime): LocalDateTime? {
        val s = words.lowercase()
        val date = date(s, now) ?: return null
        val time = time(s) ?: if (Regex("tonight|night|raatri|raat").containsMatchIn(s)) LocalTime.of(21, 0) else LocalTime.of(23, 59)
        return date.atTime(time)
    }

    /** First date in a longer text. Short day names are ignored here because "sat" and "sun" are also normal words. */
    fun scan(text: String, now: LocalDateTime): LocalDateTime? =
        text.split(Regex("(?<=[.!?])\\s+|\\n+")).firstNotNullOfOrNull { parse(it.replace(Regex("\\b(mon|tue|wed|thu|fri|sat|sun)\\b", RegexOption.IGNORE_CASE), " "), now) }

    private fun date(s: String, now: LocalDateTime): LocalDate? {
        val today = now.toLocalDate()
        fun has(r: String) = Regex("\\b($r)\\b").containsMatchIn(s)
        fun make(y: Int?, m: Int, d: Int): LocalDate? = runCatching {
            if (y != null) LocalDate.of(if (y < 100) 2000 + y else y, m, d)
            else LocalDate.of(today.year, m, d).let { if (it.isBefore(today.minusDays(30))) it.plusYears(1) else it }
        }.getOrNull()
        Regex("\\b(\\d{4})-(\\d{1,2})-(\\d{1,2})\\b").find(s)?.let { val (y, m, d) = it.destructured; return make(y.toInt(), m.toInt(), d.toInt()) }
        Regex("\\b(\\d{1,2})[-/.](\\d{1,2})[-/.](\\d{2,4})\\b").find(s)?.let { val (d, m, y) = it.destructured; return make(y.toInt(), m.toInt(), d.toInt()) }
        Regex("\\b(\\d{1,2})(?:st|nd|rd|th)?[ -](?:of )?$MON,?(?:[ -](\\d{4}))?").find(s)?.let { val (d, m, y) = it.destructured; return make(y.toIntOrNull(), months.indexOf(m) + 1, d.toInt()) }
        Regex("\\b$MON (\\d{1,2})(?:st|nd|rd|th)?\\b,?(?: (\\d{4}))?").find(s)?.let { val (m, d, y) = it.destructured; return make(y.toIntOrNull(), months.indexOf(m) + 1, d.toInt()) }
        if (has("day after tomorrow|ellundi|parso|parson")) return today.plusDays(2)
        if (has("tomorrow|repu|kal")) return today.plusDays(1)
        if (has("today|tonight|ee ?roju|aaj|eod")) return today
        Regex("(\\d+) hours?").find(s)?.let { return now.plusHours(it.groupValues[1].toLong()).toLocalDate() }
        Regex("(\\d+) (?:days?|rojul\\w*|din)\\b").find(s)?.let { return today.plusDays(it.groupValues[1].toLong()) }
        DayOfWeek.entries.firstOrNull { has(it.name.lowercase() + "|" + it.name.lowercase().take(3)) }?.let {
            var n = ((it.value - today.dayOfWeek.value) + 7) % 7
            if (n == 0) n = 7
            val d = today.plusDays(n.toLong())
            return if (Regex("before (next )?${it.name.lowercase().take(3)}").containsMatchIn(s)) d.minusDays(1) else d
        }
        return null
    }

    /** "3rd or 4th" with no month: the next 3rd. Used only for deadline words, because "3rd floor" is not a date. */
    fun ordinal(words: String, now: LocalDateTime): LocalDateTime? {
        val n = Regex("^\\D{0,12}(\\d{1,2})(?:st|nd|rd|th)\\b(?:\\s*(?:or|and|to|-|,|&)\\s*\\d{1,2}(?:st|nd|rd|th))?[ .]*$", RegexOption.IGNORE_CASE).find(words.trim())?.groupValues?.get(1)?.toInt() ?: return null
        return (0L..2L).firstNotNullOfOrNull { m -> runCatching { now.toLocalDate().withDayOfMonth(1).plusMonths(m).withDayOfMonth(n) }.getOrNull()?.takeIf { it >= now.toLocalDate() } }?.atTime(23, 59)
    }

    private const val WD = "(?:mon|tues|wednes|thurs|fri|satur|sun)day"
    private val WHEN = Regex("(?:[, ]+(?:is due|due|on|by|before|within|in|for|this|next|coming))*[, ]+(?:today|tonight|tomorrow|day after tomorrow|repu|ellundi|kal|parso|$WD|\\d{1,2}(?:st|nd|rd|th)? (?:of )?$MON(?: \\d{4})?|$MON \\d{1,2}(?:st|nd|rd|th)?(?: \\d{4})?|\\d{1,2}[-/.]\\d{1,2}[-/.]\\d{2,4}|\\d+ days?)$", RegexOption.IGNORE_CASE)
    /** "logo, due Friday" = "logo" and the date. No date at the end: the text is unchanged. */
    fun split(text: String, now: LocalDateTime): Pair<String, LocalDate?> {
        val s = text.trim().trimEnd('.', '!', ','); val m = WHEN.find(s) ?: return s to null
        val d = date(m.value.lowercase(), now) ?: return s to null
        return s.take(m.range.first).trim(' ', ',') to d
    }

    fun time(s: String): LocalTime? =
        Regex("\\b(\\d{1,2})(?:[:.](\\d{2}))? ?(am|pm)\\b").find(s)?.let {
            val h = it.groupValues[1].toInt(); val m = it.groupValues[2].toIntOrNull() ?: 0
            if (h !in 1..12 || m > 59) null else LocalTime.of(h % 12 + if (it.groupValues[3] == "pm") 12 else 0, m)
        } ?: Regex("\\b([01]?\\d|2[0-3]):([0-5]\\d)\\b").find(s)?.let { LocalTime.of(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }
}

data class Task(
    val id: Long, val title: String, val space: Space, val due: LocalDateTime?, val dueWords: String?,
    val urgent: Boolean, val mailId: String?, val done: Boolean = false, val ask: Boolean = false, val why: String = "",
    val closed: LocalDateTime? = null, val how: String? = null,
) {
    /** A question you put aside. It waits under "To decide" until you choose, and the app never closes it by itself. */
    val later get() = ask && !done && how == How.LATER
}
/** How a task was closed. */
object How { const val DONE = "DONE"; const val NO = "NO"; const val DROPPED = "DROPPED"; const val AUTO = "AUTO"; const val IGNORED = "IGNORED"; const val LATER = "LATER"; const val BACK = "You brought this back." }
data class Busy(val title: String, val start: LocalDateTime, val end: LocalDateTime, val allDay: Boolean = false)
data class Slot(val start: LocalDateTime, val end: LocalDateTime, val task: Task)

object Planner {
    fun order(tasks: List<Task>): List<Task> = tasks.filter { !it.done && !it.ask }
        .sortedWith(compareBy<Task>({ it.due ?: LocalDateTime.MAX }, { !it.urgent }, { it.id }))

    /** A reminder you set for an exact time ("call Ravi at 5 pm") stays at that time. "Send it by 5 pm" is a deadline and can be done earlier. */
    fun fixed(t: Task) = t.due != null && t.mailId == null && t.why == ASKED && !(t.due.hour == 23 && t.due.minute == 59) && !Regex("\\b(by|before|within)\\b", RegexOption.IGNORE_CASE).containsMatchIn(t.title)
    const val ASKED = "You asked for this."

    /** Puts tasks into free gaps between now/9:00 and 19:00. Tasks that do not fit are returned second. */
    fun plan(all: List<Task>, busy: List<Busy>, now: LocalDateTime, length: (Task) -> Long = { Habits.USUAL }): Pair<List<Slot>, List<Task>> {
        val timed = all.filter { !it.done && !it.ask && fixed(it) && it.due!! >= now }; val today = timed.filter { it.due!!.toLocalDate() == now.toLocalDate() }.map { Slot(it.due!!, it.due.plusMinutes(length(it)), it) }
        val tasks = all - timed.toSet()
        val end = now.toLocalDate().atTime(19, 0)
        var t = maxOf(now.withSecond(0).withNano(0).let { it.plusMinutes((5 - it.minute % 5L) % 5) }, now.toLocalDate().atTime(9, 0))
        val fixed = (busy.filter { !it.allDay } + today.map { Busy("", it.start, it.end) }).sortedBy { it.start }
        val slots = mutableListOf<Slot>(); val left = mutableListOf<Task>()
        val first = t
        for (task in order(tasks)) {
            val minutes = length(task)
            t = slots.fold(first) { x, s -> maxOf(x, s.end.plusMinutes(10)) }
            while (true) {
                val clash = fixed.firstOrNull { it.start < t.plusMinutes(minutes) && it.end > t } ?: break
                t = clash.end
            }
            if (t.plusMinutes(minutes) > end) { left += task; continue }
            slots += Slot(t, t.plusMinutes(minutes), task)
        }
        return (slots + today).sortedBy { it.start } to left + (timed - today.map { it.task }.toSet())
    }
}
