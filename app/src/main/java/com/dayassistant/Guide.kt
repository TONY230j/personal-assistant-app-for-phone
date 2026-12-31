package com.dayassistant

data class Item(val label: String, val kind: String, val state: String = "", val code: String = "") {
    val taps get() = kind != "text"
    fun line(n: Int) = "$n $kind \"$label\"" + when { kind == "field" -> if (state.isEmpty()) " (empty)" else " = \"$state\""; state.isNotEmpty() -> " $state"; else -> "" }
}
sealed interface Move {
    data class Tap(val at: Int) : Move
    data class Type(val at: Int, val text: String) : Move
    data object Enter : Move
    data object Scroll : Move
    data object Back : Move
    data class Finish(val say: String) : Move
}

/** Navigation rules. Clear steps are decided here; the AI is asked only when these return null. */
object Guide {
    private fun r(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private val BLOCKED = r("bank|wallet|\\bupi\\b|bhim|paytm|phonepe|paisa|paypal|(^|[._ ])g?pay\\b|\\bsbi|yono|hdfc|icici|axis|kotak|authenticator|password|bitwarden|lastpass|dashlane|binance|coinbase|coindcx|crypto|zerodha|\\bkite\\b|groww|upstox|\\bcred\\b|permissioncontroller|packageinstaller")
    /** Money, password and permission screens: never read, never touched. */
    fun blocked(vararg names: String?) = names.any { it != null && BLOCKED.containsMatchIn(it) }

    private val RISKY = r("\\b(send|post|publish|share|reply|comment|submit|forward|delete|remove|erase|clear|reset|format|uninstall|install|update|buy|pay|purchase|order|checkout|book|subscribe|donate|transfer|withdraw|confirm|accept|agree|allow|approve|call|dial|block|report|sign ?out|log ?out|follow|unfollow|like|join|leave|save changes|turn off|power off|restart|add to cart|place)\\b|₹|भेज|हटा|खरीद|భేజ|పంప|తొలగ|కొను")
    /** Needs your yes first. A button with no name at all is also risky, because nobody can tell what it does. */
    fun risky(i: Item): Boolean { val code = i.code.replace(Regex("([a-z])([A-Z])"), "$1 $2").replace(Regex("[_.-]"), " ")
        return i.label.isBlank() && code.isBlank() || RISKY.containsMatchIn(i.label.take(60)) || RISKY.containsMatchIn(code) }
    fun secret(text: String) = r("\\b\\d(?:[ -]?\\d){11,18}\\b").containsMatchIn(text) || r("\\b(otp|pin|cvv|password|passcode)\\b").containsMatchIn(text)

    private val SEARCH = r("^(?:search|find|look up|look)(?: for)? (.+)$")
    private val FILLER = setOf("open", "show", "go", "to", "my", "the", "a", "an", "turn", "switch", "on", "off", "tap", "click", "press", "in", "of", "for", "me", "chat", "with", "enable", "disable", "please", "from", "page", "and", "check", "view", "see")
    private fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    private fun norm(w: String) = if (w.length > 3) w.removeSuffix("s") else w
    private fun key(s: String) = words(s).filter { it !in FILLER }.map(::norm).toSet()

    fun next(goal: String, done: List<String>, screen: List<Item>): Move? {
        val tapped = done.filter { it.startsWith("tapped ") }.map { it.substringAfter("\"").substringBeforeLast("\"") }
        if (screen.size <= 6) screen.indexOfFirst { it.taps && r("^(not now|skip|close|no thanks|maybe later|dismiss)$").matches(it.label.trim()) && it.label !in tapped }.let { if (it >= 0) return Move.Tap(it) }
        SEARCH.find(goal.trim())?.let { g ->
            val q = g.groupValues[1].trim()
            if ("pressed enter" in done) return Move.Finish("Here are the results for \"$q\".")
            screen.indexOfFirst { it.kind == "field" && it.state.equals(q, true) }.let { if (it >= 0) return Move.Enter }
            val f = screen.withIndex().filter { it.value.kind == "field" }
            (f.firstOrNull { r("search|find").containsMatchIn(it.value.label + it.value.code) } ?: f.singleOrNull())?.let { return Move.Type(it.index, q) }
            val b = screen.withIndex().filter { it.value.taps && r("^search\\b").containsMatchIn(it.value.label) && it.value.label !in tapped }
            return b.minByOrNull { it.value.label.length }?.let { Move.Tap(it.index) }
        }
        val want = key(goal); if (want.isEmpty()) return null
        val on = if (r("\\b(turn on|switch on|enable)\\b").containsMatchIn(goal)) "on" else if (r("\\b(turn off|switch off|disable)\\b").containsMatchIn(goal)) "off" else null
        // Only the first part of a label counts: the rest is often a message someone else wrote.
        fun name(i: Item) = key(i.label.substringBefore(",").replace("Wi-Fi", "wifi", true))
        val full = screen.withIndex().filter { it.value.taps && it.value.kind != "field" && name(it.value).let { n -> n.isNotEmpty() && (n.containsAll(want) || want == n) } }
        if (on != null) full.filter { it.value.kind == "switch" }.let { s -> if (s.size == 1) return if (s[0].value.state == on) Move.Finish("It is $on.") else Move.Tap(s[0].index) }
        if (on == null && tapped.lastOrNull()?.let { key(it.substringBefore(",")).containsAll(want) } == true) return Move.Finish("Opened \"${tapped.last()}\".")
        full.filter { it.value.label !in tapped }.let { if (it.size == 1) return Move.Tap(it[0].index) }
        // Part of the goal: "show battery usage" goes through "Battery". Only when a single item fits.
        screen.withIndex().filter { it.value.taps && it.value.kind != "field" && it.value.label !in tapped && name(it.value).let { n -> n.isNotEmpty() && want.containsAll(n) } }.let { if (it.size == 1) return Move.Tap(it[0].index) }
        return null
    }

    fun prompt(goal: String, done: List<String>, screen: List<Item>) = "GOAL: $goal\nDONE: ${done.takeLast(8).joinToString("; ")}\nSCREEN:\n" + screen.mapIndexed { i, x -> x.line(i + 1) }.joinToString("\n")

    /** The AI's answer, checked against the real screen. null = not usable. */
    fun read(raw: String, screen: List<Item>): Move? {
        val f = Rules.fields(raw); val act = f["ACTION"]?.uppercase()
        val n = f["NUMBER"]?.filter { it.isDigit() }?.toIntOrNull()?.minus(1)?.takeIf { it in screen.indices }
        if (f["REACHED"].equals("YES", true)) return Move.Finish("I think it is done. Please check the screen.")
        return when (act) {
            "TAP" -> n?.takeIf { screen[it].taps }?.let { Move.Tap(it) }
            "TYPE" -> { val t = f["TEXT"].orEmpty().trim('"'); if (n == null) null else if (screen[n].kind != "field") (if (screen[n].taps) Move.Tap(n) else null) else if (t.isBlank() || t == "NONE" || secret(t)) null else Move.Type(n, t) }
            "ENTER" -> Move.Enter; "SCROLL" -> Move.Scroll; "BACK" -> Move.Back
            "STOP" -> Move.Finish("I could not go further.")
            else -> null
        }
    }
}
