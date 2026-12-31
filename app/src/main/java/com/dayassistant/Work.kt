package com.dayassistant

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** How long your own work takes, from what you answered after tapping Done. */
object Habits {
    const val USUAL = 45L
    fun known(space: Space, times: Map<Space, List<Int>>) = (times[space]?.size ?: 0) >= 3
    /** The middle one of your last answers, so one unusual day does not change the plan. */
    fun minutes(space: Space, times: Map<Space, List<Int>>): Long =
        if (!known(space, times)) USUAL else times[space]!!.take(9).sorted().let { it[it.size / 2] }.toLong().coerceIn(15, 240)
    fun explain(times: Map<Space, List<Int>>): String = Space.entries.filter { known(it, times) }.joinToString(", ") { "${it.label} ${minutes(it, times)} min" }
        .let { if (it.isEmpty()) "45 minutes per task is only an estimate. After 3 answers in a space I use your own time." else "From your own answers: $it. Others: 45 minutes, an estimate." }
}

/** paise = amount x 100, so money is never rounded. The number is never used twice. */
data class Invoice(val no: Long, val client: String, val paise: Long, val what: String, val made: LocalDate, val due: LocalDate?, val paid: LocalDate?) {
    fun late(today: LocalDate) = if (paid == null && due != null && due < today) ChronoUnit.DAYS.between(due, today) else 0
}
data class Client(val id: Long, val name: String)
enum class Stage(val label: String) { IDEA("Idea"), MAKING("Making"), READY("Ready"), POSTED("Posted") }
data class Post(val id: Long, val title: String, val date: LocalDate?, val stage: Stage)

object Money {
    private val day = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH)
    private const val NUM = "(\\d[\\d,]*(?:\\.\\d{1,2})?)"
    private fun r(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private val MARKED = listOf(r("(?:₹|\\brs\\.?|\\binr) ?$NUM(?: ?(k|thousand|lakhs?)\\b)?(?: ?/-)?"), r("\\b$NUM ?(k|thousand|lakhs?)?(?: ?(?:rupees|rupayalu|rupaye|rs\\.?|inr)\\b| ?/-)"), r("\\b$NUM ?(k|thousand|lakhs?)\\b"))

    fun paise(num: String, unit: String): Long? = runCatching {
        num.replace(",", "").toBigDecimal().multiply(java.math.BigDecimal(when (unit.lowercase().trimEnd('s')) { "k", "thousand" -> 1000; "lakh" -> 100_000; else -> 1 })).movePointRight(2).longValueExact()
    }.getOrNull()?.takeIf { it in 100..1_000_000_000 }

    /** 15000000 paise = ₹1,50,000 */
    fun show(paise: Long): String {
        val n = (paise / 100).toString(); val head = n.dropLast(3)
        val s = if (head.isEmpty()) n else head.reversed().chunked(2).joinToString(",").reversed() + "," + n.takeLast(3)
        return "₹$s" + if (paise % 100 > 0) ".%02d".format(paise % 100) else ""
    }

    /** "Ravi 5000 for logo, due Friday". If it is not clear which number is the money, it asks. */
    fun read(words: String, now: LocalDateTime): Cmd {
        val (all, due) = Dates.split(words, now); val t = all.replace(r("^(?:for|to) "), "")
        if (due == null && r("\\bdue\\b").containsMatchIn(t)) return Cmd.Say("I did not understand the due date, so I made no invoice. Say it like \"due Friday\" or \"due 5 Jan\".")
        val marked = MARKED.firstNotNullOfOrNull { it.find(t) }; val plain = r("\\b$NUM\\b").findAll(t).toList()
        val m = marked ?: plain.singleOrNull() ?: plain.firstOrNull()?.takeIf { r("^ (?:for|of) ").containsMatchIn(t.substring(it.range.last + 1)) && !r("\\bfor $").containsMatchIn(t.take(it.range.first)) }
            ?: return Cmd.Say(if (plain.isEmpty()) "What is the amount? Say it like \"Invoice Ravi 5000 for logo, due Friday\"." else "I see more than one number. Say \"rupees\" after the amount, for example \"Invoice Ravi 5000 rupees for 3 reels\".")
        val paise = paise(m.groupValues[1], m.groupValues.getOrElse(2) { "" }) ?: return Cmd.Say("I could not use that amount. It must be between ₹1 and ₹1,00,00,000.")
        val rest = t.removeRange(m.range).replace(Regex("\\s+"), " ").trim(' ', ',', '.').replace(r(" of(?= for |$)"), "")
        val name = (if (rest.startsWith("for ", true)) "" else rest).substringBefore(" for ").trim(' ', ',').removeSuffix(" for"); val what = rest.substringAfter(" for ", "").trim(' ', ',')
        if (name.length !in 2..40) return Cmd.Say("Who is the invoice for? Say it like \"Invoice Ravi 5000 for logo, due Friday\".")
        return Cmd.Bill(name.replaceFirstChar { it.uppercase() }, paise, what, due)
    }

    fun line(i: Invoice, today: LocalDate): String = "Invoice ${i.no}: ${i.client}, ${show(i.paise)}" + (if (i.what.isEmpty()) "" else ", ${i.what}") + ", " + when {
        i.paid != null -> "paid ${i.paid.format(day)}"; i.due == null -> "no due date"
        i.late(today) > 0 -> "OVERDUE by ${i.late(today)} day${if (i.late(today) == 1L) "" else "s"}"; i.due == today -> "due today"; else -> "due ${i.due.format(day)}" }
    fun list(all: List<Invoice>, who: String?, today: LocalDate): String {
        val mine = if (who == null) all else of(who, all); val open = mine.filter { it.paid == null }.sortedBy { it.due ?: LocalDate.MAX }; val about = who?.let { " for $it" }.orEmpty()
        if (mine.isEmpty()) return "I have no invoices$about. I only know the ones you made here."
        if (open.isEmpty()) return "Nothing is unpaid$about. Last one: ${line(mine.maxBy { it.no }, today)}."
        return "Unpaid$about: ${show(open.sumOf { it.paise })}\n" + open.joinToString("\n") { "• " + line(it, today) }
    }
    fun of(who: String, all: List<Invoice>): List<Invoice> { val w = Memory.words(who); return if (w.isEmpty()) emptyList() else all.filter { Memory.words(it.client).containsAll(w) } }

    /** Plain text to send yourself. */
    fun text(i: Invoice) = listOfNotNull("INVOICE ${i.no}", "Date: ${i.made.format(day)}", "To: ${i.client}", i.what.ifEmpty { null }?.let { "For: $it" }, "Amount: ${show(i.paise)}", i.due?.let { "Please pay by: ${it.format(day)}" }, i.paid?.let { "Paid on: ${it.format(day)}" }).joinToString("\n")
    fun csv(all: List<Invoice>): String { fun q(s: String) = "\"" + (if (s.firstOrNull() in setOf('=', '+', '-', '@')) "'$s" else s).replace("\"", "\"\"") + "\""
        return "Number,Client,For,Amount in rupees,Date,Due,Paid\n" + all.sortedBy { it.no }.joinToString("\n") { "${it.no},${q(it.client)},${q(it.what)},${it.paise / 100}.%02d,${it.made},${it.due ?: ""},${it.paid ?: ""}".format(it.paise % 100) } }
}

data class DayPlan(val date: LocalDate, val slots: List<Slot>, val busy: List<Busy>)

object Ahead {
    private val name = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH); private val time = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    /** Fills today first, then the next days. What still has no room is returned, never dropped. */
    fun days(tasks: List<Task>, busy: List<List<Busy>>, now: LocalDateTime, times: Map<Space, List<Int>>): Pair<List<DayPlan>, List<Task>> {
        var rest = tasks.filter { !it.done && !it.ask }; val out = ArrayList<DayPlan>()
        for (d in 0L..6L) {
            val date = now.toLocalDate().plusDays(d); val b = busy.getOrElse(d.toInt()) { emptyList() }
            val (s, left) = Planner.plan(rest, b, if (d == 0L) now else date.atStartOfDay()) { Habits.minutes(it.space, times) }
            out += DayPlan(date, s, b); rest = left
        }
        val last = now.toLocalDate().plusDays(6)
        return out to rest.filterNot { Planner.fixed(it) && it.due!!.toLocalDate() > last } // a reminder for next month is not "no room"
    }
    fun late(s: Slot) = s.task.due != null && s.end > s.task.due && !Planner.fixed(s.task)

    fun text(days: List<DayPlan>, left: List<Task>, posts: List<Post>, from: Int, to: Int, only: Space?): String {
        val b = StringBuilder()
        for (d in days.subList(from, to + 1)) {
            val l = (d.busy.map { it.start to (if (it.allDay) "All day: " else it.start.format(time) + "  ") + it.title + " (calendar)" } +
                d.slots.filter { only == null || it.task.space == only }.map { it.start to "${it.start.format(time)}  ${it.task.title}" + (if (only == null) " (${it.task.space.label})" else "") + if (late(it)) " - after its due time" else "" }).sortedBy { it.first }.map { it.second } +
                posts.filter { it.date == d.date && it.stage != Stage.POSTED }.map { "To post: ${it.title} (${it.stage.label})" }
            if (l.isNotEmpty() || from == to) b.append(d.date.format(name)).append("\n").append(if (l.isEmpty()) "Nothing planned." else l.joinToString("\n") { "• $it" }).append("\n\n")
        }
        val no = left.count { only == null || it.space == only }
        return b.toString().trim().ifEmpty { "Nothing planned for the next 7 days." } + if (no > 0) "\n\n$no more task${if (no == 1) " has" else "s have"} no room in the next 7 days." else ""
    }
}
