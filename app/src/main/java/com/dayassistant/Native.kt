package com.dayassistant

/** Telugu and Hindi: script to English letters, and spoken commands to the English ones the app already knows. */
object Native {
    private val C = mapOf(0x15 to "k", 0x16 to "kh", 0x17 to "g", 0x18 to "gh", 0x19 to "n", 0x1A to "ch", 0x1B to "chh", 0x1C to "j", 0x1D to "jh", 0x1E to "n", 0x1F to "t", 0x20 to "th", 0x21 to "d", 0x22 to "dh", 0x23 to "n",
        0x24 to "t", 0x25 to "th", 0x26 to "d", 0x27 to "dh", 0x28 to "n", 0x29 to "n", 0x2A to "p", 0x2B to "ph", 0x2C to "b", 0x2D to "bh", 0x2E to "m", 0x2F to "y", 0x30 to "r", 0x31 to "r", 0x32 to "l", 0x33 to "l", 0x34 to "l",
        0x35 to "v", 0x36 to "sh", 0x37 to "sh", 0x38 to "s", 0x39 to "h", 0x5B to "z", 0x5C to "d", 0x5D to "dh", 0x5E to "f")
    private val V = mapOf(0x05 to "a", 0x06 to "a", 0x07 to "i", 0x08 to "i", 0x09 to "u", 0x0A to "u", 0x0B to "ru", 0x0D to "e", 0x0E to "e", 0x0F to "e", 0x10 to "ai", 0x11 to "o", 0x12 to "o", 0x13 to "o", 0x14 to "au")
    private val M = mapOf(0x3E to "a", 0x3F to "i", 0x40 to "i", 0x41 to "u", 0x42 to "u", 0x43 to "ru", 0x45 to "e", 0x46 to "e", 0x47 to "e", 0x48 to "ai", 0x49 to "o", 0x4A to "o", 0x4B to "o", 0x4C to "au")
    private val FIX = listOf("v(h)?atsa(a)?i?y?a?p+" to "WhatsApp", "yutt?y?[ua]b" to "YouTube", "gug[ua]l" to "Google", "j[iu]?me?y?a?il|jimel" to "Gmail", "me?yil|imeyil" to "mail", "me?yils|imeyils" to "mails", "mesej(es|lu)?" to "messages",
        "s[ea]rch" to "search", "opan" to "open", "ri?s[ea]rch" to "research", "in(a)?stagram" to "Instagram", "men" to "mein", "alarm|alaram" to "alarm", "pendi?ng" to "pending")

    /** "రేపు రవికి లోగో పంపాలి" becomes "repu raviki logo pampali". Text already in English letters is not touched. */
    fun latin(s: String): String {
        if (s.none { it.code in 0x0900..0x097F || it.code in 0x0C00..0x0C7F }) return s
        return Regex("[\\u0900-\\u097F\\u0C00-\\u0C7F\\u200C\\u200D]+").replace(s) { m ->
            var w = word(m.value); FIX.forEach { (a, b) -> if (Regex(a, RegexOption.IGNORE_CASE).matches(w)) w = b }; w }
    }
    private fun word(t: String): String {
        val hindi = t.any { it.code in 0x0900..0x097F }; val cons = ArrayList<String>(); val vow = ArrayList<String>() // one entry per letter; "~" = the silent-or-not short a
        for (ch in t) {
            val o = ch.code and 0x7F
            when {
                ch.code > 0x2000 || o == 0x3C -> Unit
                o in C -> { cons += C[o]!!; vow += "~" }
                o in V -> { cons += ""; vow += V[o]!! }
                o in M -> if (vow.isNotEmpty()) vow[vow.size - 1] = M[o]!!
                o == 0x4D -> if (vow.isNotEmpty()) vow[vow.size - 1] = ""
                o == 0x02 || o == 0x01 -> { cons += "N"; vow += "" }
                o == 0x03 -> { cons += "h"; vow += "" }
                o in 0x66..0x6F -> { cons += "${o - 0x66}"; vow += "" }
            }
        }
        if (hindi) { // Hindi does not speak the short "a" at the end, or between two spoken letters
            if (vow.size > 1 && vow.last() == "~") vow[vow.size - 1] = ""
            for (i in vow.size - 2 downTo 1) if (vow[i] == "~" && vow[i - 1] != "" && vow[i + 1] != "" && vow[i + 1] != "~" && cons[i + 1] != "N") vow[i] = ""
        }
        return cons.indices.joinToString("") { i -> val c = if (cons[i] == "N") (if (i + 1 < cons.size && cons[i + 1].firstOrNull() in setOf('p', 'b', 'm') || i == cons.size - 1 && !hindi) "m" else "n") else cons[i]; c + if (vow[i] == "~") "a" else vow[i] }
    }

    private fun r(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private const val DO = "(?:cheyyi|chey|cheyi|cheyyandi|cheyandi|cheyyu|karo|kar do|kardo|kar|karna|kijiye|kariye)"
    private const val FIND = "(?:search $DO|vetuku|vethuku|vetukandi|vetakandi|khojo|dhundo|dhoondo|dhundho)"
    private const val ABOUT = "(?:gurinchi|ke baa?re (?:mein|me|men))"
    private val ASKS = r("\\b(enti|emiti|emi|evaru|eppudu|ekkada|entha|enta|enduku|ela|kya|kaun|kab|kahan|kitna|kitne|kitni|kyon|kyun|kaise)\\b")

    /** The same wish as an English command, or the text unchanged. */
    fun command(said: String): String {
        val s = said.trim().trimEnd('.', '!', '?', '।').trim()
        r("^(youtube|google|maps|google maps|play store) (?:lo|la|par|pe|mein|me) (.+?)(?: kosam| ke liye| $ABOUT| ko)? $FIND$").find(s)?.let { return "search ${it.groupValues[2]} on ${it.groupValues[1]}" }
        r("^(.+?)(?: app)?(?: ni| ko)? (?:open $DO|teruvu|teravandi|kholo|khol do|kholna|kholiye)$").find(s)?.let { return "open ${it.groupValues[1]}" }
        r("^(.+?) $ABOUT (?:research $DO|$FIND|telusuko|pata karo|pata lagao)$").find(s)?.let { return "research ${it.groupValues[1]}" }
        r("^(.+?) $ABOUT (?:cheppu|cheppandi|batao|bataiye|bolo)$").find(s)?.let { return "tell me about ${it.groupValues[1]}" }
        r("^(?:naa?ku |nannu |mujhe )?(.+?)(?: ani| ki| ke liye| kosam)? (?:gurtu|gurthu|yaad|yad) (?:$DO|dila do|dilana|dilao|dila dena|dilaiye)$").find(s)?.let { return "remind me to ${times(it.groupValues[1])}" }
        r("^(?:idi )?(?:gurtu|gurthu) (?:pettuko|unchuko)[:, ]+(.+)$|^(.+?)(?: ani)? (?:gurtu|gurthu) (?:pettuko|unchuko)$|^(?:yaad|yad) rakh\\w*[:, ]+(?:ki )?(.+)$|^(.+?) (?:yaad|yad) rakh\\w*$").find(s)
            ?.let { return "remember that ${it.groupValues.drop(1).first { g -> g.isNotEmpty() }}" }
        if (s.split(" ").size <= 7 && r("\\b(mails?|gmail|inbox|messages?|whatsapp)\\b").containsMatchIn(s) && r("\\b(cheppu|cheppandi|chaduvu|chadivi|batao|sunao|padho|bataiye)\\b").containsMatchIn(s))
            return if (r("whatsapp").containsMatchIn(s)) "summarise my whatsapp messages" else if (r("mail|inbox").containsMatchIn(s)) "summarise my mails" else "summarise my messages"
        if (s.split(" ").size <= 6 && r("\\b(pending|panulu|pani|kaam|kam)\\b").containsMatchIn(s) && r("\\b(enti|emi|em|unnayi|undi|cheppu|chupinchu|kya|batao|dikhao)\\b").containsMatchIn(s)) return "what is pending"
        r("^(?:naa? |mera |mere )?(repu|ellundi|kal|ee ?roju|aaj|ee vaa?ram|is hafte|iss hafte)(?:ti| ka| ki)? plan(?: (?:enti|cheppu|cheppandi|chupinchu|cheyyi|batao|bataiye|kya hai|dikhao|banao))?$").find(s)?.let { return "plan " + when (it.groupValues[1].lowercase().replace(" ", "")) { "repu", "kal" -> "tomorrow"; "ellundi" -> "day after tomorrow"; "eeroju", "aaj" -> "today"; else -> "my week" } }
        r("^(.+?)(?: ne)? (?:dabbulu|paisalu|paisa|paise|payment) (?:ichadu|ichindi|icharu|ichesadu|icchadu|de diya|de diye|diya|diye|kar diya|chesadu|chesindi|chesaru)$").find(s)?.let { return "${it.groupValues[1]} paid" }
        r("^(?:evaru|kisne) .*(?:ivvaledu|ivaledu|cheyyaledu|cheyaledu|nahi diya|nahi diye|nahi kiya)$").find(s)?.let { return "who has not paid" }
        r("^(.+?) (?:ki|ku|ko) (\\d[\\d,]*)(?: rupees| rupayalu| rupaye)?(?: ka)? invoice (?:$DO|banao|bana do|pettu|petu)$").find(s)?.let { return "invoice ${it.groupValues[1]} ${it.groupValues[2]} rupees" }
        if (ASKS.containsMatchIn(s)) return "$s?"
        return said
    }

    /** "sayantram 5 gantalaku" or "subah 9 baje" becomes a time the date rules know. */
    fun times(s: String): String {
        val am = "udayam|udayanne|poddunna|podduna|poddunne|subah|savere"; val pm = "saa?yantram|sayantranam|madhyahnam|raa?tri|shaa?m|dopahar|raa?t"
        return r("(?:\\b($am|$pm)(?: ko)? )?\\b(\\d{1,2})(?::(\\d\\d))? ?(?:gantal\\w*|baje)\\b(?: ($am|$pm))?").replace(s) { m ->
            val h = m.groupValues[2].toInt(); val w = m.groupValues[1].ifEmpty { m.groupValues[4] }
            val half = if (w.isNotEmpty()) (if (r(am).matches(w)) "am" else "pm") else if (h in 7..11) "am" else "pm"
            if (h !in 1..12) m.value else "$h${m.groupValues[3].let { if (it.isEmpty()) "" else ":$it" }} $half" }
    }
}
