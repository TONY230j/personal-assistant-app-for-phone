package com.dayassistant

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

data class Fact(val id: Long, val text: String, val at: LocalDateTime, val space: Space = Space.PERSONAL)
/** space = the space that was open; null means "All". */
data class Said(val id: Long, val mine: Boolean, val text: String, val space: Space? = null)

/** What you told the app. Only your own words are ever saved here, never something from a message. */
object Memory {
    const val NOT_SAVED = "I have nothing saved about that. You can tell me, for example \"Remember that...\". To look it up, say \"Research...\"."
    private val day = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
    private val time = DateTimeFormatter.ofPattern("EEE d MMM yyyy, h:mm a", Locale.ENGLISH)
    private val SMALL = ("a an the is are am was were do does did i me my you your he she it they him her them his their we our us to for of in on at by with from about and or not that this what when where who whom which why how much many " +
        "will would should can could have has had tell give say said know any some all there be been get got please").split(" ").toSet()
    private fun norm(w: String) = if (w.length > 3) w.removeSuffix("s") else w
    fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 && it !in SMALL }.map(::norm).toSet()

    /** "my rate is 800" replaces the older "my rate is 500", so the memory stays up to date. */
    fun replaces(new: String, old: Fact): Boolean {
        fun subject(s: String) = Regex("^my (.{2,40}?) (?:is|are) ", RegexOption.IGNORE_CASE).find(s.trim())?.groupValues?.get(1)?.lowercase()
        return subject(new).let { it != null && it == subject(old.text) }
    }

    fun find(about: String, facts: List<Fact>): List<Fact> { val w = words(about); return if (w.isEmpty()) emptyList() else facts.filter { words(it.text).containsAll(w) } }

    /** The saved lines that may answer the question, or empty when nothing fits. The AI sees only these. */
    fun lines(q: String, facts: List<Fact>, tasks: List<Task>, mails: List<SavedMail>): List<String> {
        val w = words(q); fun hits(s: String) = words(s).count { it in w }
        val f = facts.sortedWith(compareByDescending<Fact> { hits(it.text) }.thenByDescending { it.at }).take(25)
        val from = mails.associate { it.id to it.sender }
        val t = tasks.filter { !it.ask && hits(it.title + " " + from[it.mailId].orEmpty() + " " + it.space.label) > 0 }.take(6)
        val m = mails.filter { it.verdict != Verdict.WARN }.map { it to hits(it.sender) * 2 + hits(it.subject + " " + it.body) }.filter { it.second > 0 }.sortedByDescending { it.second }.take(4).map { it.first }
        return f.map { "MEMORY (${it.at.format(day)}): ${it.text}" } +
            t.map { "TASK: ${it.title}" + (from[it.mailId]?.let { s -> " (from $s)" } ?: "") + (it.due?.let { d -> ", due ${d.format(if (d.hour == 23 && d.minute == 59) day else time)}" } ?: ", no date") } +
            m.map { "MESSAGE from ${it.sender}, ${it.received.format(day)}: ${(it.subject + " " + it.body).replace(Regex("\\s+"), " ").take(350)}" }
    }
    fun prompt(q: String, before: String?, lines: List<String>, now: LocalDateTime) =
        "TODAY: ${now.format(time)}\nSAVED:\n${lines.joinToString("\n")}\n" + (before?.let { "EARLIER QUESTION: $it\n" } ?: "") + "QUESTION: $q"
    fun followUp(q: String) = Regex("\\b(he|she|him|her|his|they|them|their|it|that|those)\\b", RegexOption.IGNORE_CASE).containsMatchIn(q)

    /** A number that is not in the saved lines was made up, so that answer is not shown. */
    fun check(raw: String, lines: List<String>, q: String, now: LocalDateTime): String {
        val a = raw.trim().replace("**", ""); if (a.isEmpty() || a.contains("NOT SAVED", true)) return NOT_SAVED
        fun nums(s: String) = Regex("\\d+").findAll(s.replace(Regex("(?<=\\d),(?=\\d)"), "")).map { it.value.trimStart('0') }.toSet()
        val known = nums(lines.joinToString(" ") + " " + q + " " + now.format(time)) + ""
        if (!known.containsAll(nums(a))) return "I am not sure. This is what I have saved:\n" + lines.take(3).joinToString("\n") { "• " + it.substringAfter(": ").take(160) }
        return a
    }

    /** "Ravi is my client" puts Ravi's messages under Freelancing, without waiting for you to move them. */
    fun space(sender: String, facts: List<Fact>): Space? {
        val name = sender.lowercase().split(Regex("[^\\p{L}]+")).firstOrNull { it.length > 2 } ?: return null
        val f = facts.sortedByDescending { it.at }.filter { name in it.text.lowercase().split(Regex("[^\\p{L}]+")) }.joinToString(" ") { it.text }
        fun has(r: String) = Regex("\\b($r)\\b", RegexOption.IGNORE_CASE).containsMatchIn(f)
        return if (has("boss|manager|colleague|coworker|hr|my (main )?(job|office|company|employer|work|workplace)")) Space.JOB else if (has("client|freelance|freelancing|customer|my (own )?(business|studio|side work|firm)")) Space.FREELANCE else if (has("sponsor|brand deal|video editor|content partner")) Space.CONTENT
            else if (has("(my )?(friend|mother|father|brother|sister|wife|husband|cousin|uncle|aunt)")) Space.PERSONAL else null
    }

    /** "Ravi is my client" = Ravi */
    fun client(text: String): String? = Regex("^([\\p{L}][\\p{L}\\p{N} .&'-]{1,38}?) (?:is|are) (?:my|a|our) (?:new |old |regular |freelance )?clients?\\b", RegexOption.IGNORE_CASE).find(text.trim())?.groupValues?.get(1)?.takeIf { it.lowercase() !in setOf("he", "she", "they", "this", "that", "who", "it") }

    /** Which space your own words belong to, used only when "All" is open. You can move it later. */
    fun guess(text: String): Space? {
        fun has(r: String) = Regex("\\b($r)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)
        return when {
            has("boss|manager|office|salary|payslip|colleague|coworker|hr|my job|my company|leave request") -> Space.JOB
            has("clients?|freelanc\\w*|invoices?|charge|quotation|proposal|project|upwork|fiverr") -> Space.FREELANCE
            has("reels?|videos?|posts?|channel|youtube|instagram|sponsors?|content|followers|thumbnail") -> Space.CONTENT
            has("mother|father|amma|nanna|brother|sister|wife|husband|friend|doctor|home|rent|birthday") -> Space.PERSONAL
            else -> null
        }
    }

    private val ACK = Regex("^(ok+|okay|k|kk|thanks?|thank you|thx|tq|hi+|hello|hey|yes|no|good (morning|night|evening|afternoon)|gm|gn|welcome|nice|super|great|cool|done|[\\p{So}\\p{Sk}\\p{Cs}\\p{Mn}\\s\\u200d]+)[.! ]*$", RegexOption.IGNORE_CASE)
    /** A chat with only "ok", "thanks" or an emoji has no work in it, so the AI is not asked. */
    fun smallTalk(m: Incoming) = m.id.startsWith("wa-") && m.body.lines().filter { it.isNotBlank() }.let { l -> l.isNotEmpty() && l.all { ACK.matches(it.substringAfter(": ").trim()) } }
}
