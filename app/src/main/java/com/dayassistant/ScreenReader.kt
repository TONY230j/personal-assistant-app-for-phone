package com.dayassistant

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.HandlerThread
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** One piece of the screen, in the order it is shown. */
data class Bit(val id: String, val text: String, val left: Int, val right: Int)
data class Line(val mine: Boolean, val who: String?, val text: String, val time: LocalTime?, val today: Boolean?) {
    val key get() = "$mine|$text|$time"
}
data class ChatScreen(val chat: String, val lines: List<Line>, val group: Boolean)

/** Turns a WhatsApp chat screen into messages. No Android in here, so it can be tested anywhere. */
object ChatScreens {
    private val DAY = Regex("(today|yesterday|sunday|monday|tuesday|wednesday|thursday|friday|saturday|\\d{1,2}[ /.-](\\w{3,9}|\\d{1,2})[ /.-]\\d{2,4}|\\w{3,9} \\d{1,2}, \\d{4})", RegexOption.IGNORE_CASE)
    private val TIME = Regex("(\\d{1,2}):(\\d{2})\\s*([ap])?\\.?m?", RegexOption.IGNORE_CASE)

    /** null = not a chat we can read. */
    fun read(bits: List<Bit>, width: Int): ChatScreen? {
        val chat = bits.firstOrNull { it.id == "conversation_contact_name" }?.text?.trim().orEmpty().ifEmpty { return null }
        val at = bits.indices.filter { bits[it].id == "message_text" && bits[it].text.isNotBlank() }
        if (at.isEmpty()) return null
        var today: Boolean? = null; var from = 0; var group = false
        val lines = at.mapIndexed { n, i ->
            // Day labels and the sender's name come before the message; its time and ticks come after it.
            val before = bits.subList(from, i)
            before.lastOrNull { it.id != "date" && DAY.matches(it.text.trim()) }?.let { today = it.text.trim().equals("today", true) }
            val who = before.lastOrNull { it.id.startsWith("name_in_group") }?.text?.trim()
            if (who != null) group = true
            val after = bits.subList(i + 1, at.getOrElse(n + 1) { bits.size })
            val time = after.indexOfFirst { it.id == "date" }
            val tick = after.indexOfFirst { it.id == "status" }
            from = i + 1 + maxOf(time, tick, -1) + 1
            val b = bits[i]
            Line(tick >= 0 || b.left > (width - b.right) * 1.5, who, b.text.trim(), time.takeIf { it >= 0 }?.let { clock(after[it].text) }, today)
        }
        return ChatScreen(chat, lines, group)
    }

    fun clock(s: String): LocalTime? = TIME.find(s.replace(Regex("[\\u00A0\\u202F]"), " "))?.let {
        val h = it.groupValues[1].toInt(); val m = it.groupValues[2].toInt(); val ap = it.groupValues[3].lowercase()
        if (m > 59 || h > 23 || (ap.isNotEmpty() && h !in 1..12)) null
        else LocalTime.of(if (ap.isEmpty()) h else h % 12 + if (ap == "p") 12 else 0, m)
    }

    private val CARD = Regex("\\b\\d(?:[ -]?\\d){12,18}\\b")
    private val SECRET = Regex("\\b(otp|pin|passcode|password|cvv|verification code)\\b", RegexOption.IGNORE_CASE)
    /** Card numbers and one-time codes are never saved. */
    fun hide(s: String): String = s.replace(CARD, "[hidden]").let { if (SECRET.containsMatchIn(it)) it.replace(Regex("\\b\\d{3,10}\\b"), "[hidden]") else it }
}

/**
 * Remembers what one open chat already showed. Old messages on screen are skipped: only messages under
 * the "Today" label, or ones that appear below the last known message, count as new.
 */
class ChatSession(private val chat: String) {
    private val seen = LinkedHashSet<String>()
    fun fresh(s: ChatScreen, now: LocalDateTime): List<ChatMessage> {
        val last = s.lines.indexOfLast { it.key in seen }
        val out = s.lines.filterIndexed { i, l -> l.key !in seen && (l.today == true || (l.today == null && last in 0 until i)) }
        s.lines.forEach { seen += it.key }
        return out.map { l ->
            var at = l.time?.let { now.toLocalDate().atTime(it) } ?: now.withSecond(0).withNano(0)
            if (at.isAfter(now.plusMinutes(2))) at = at.minusDays(1) // "11:50 pm" seen at 9 am was last night
            ChatMessage(chat, if (l.mine) ME else l.who ?: if (s.group) "Someone" else chat, l.text, at, s.group)
        }
    }
    companion object { const val ME = "Me" }
}

/** Looks at the open WhatsApp chat. Off until you allow it in Android's Accessibility settings. */
class ScreenReader : AccessibilityService() {
    private val thread = HandlerThread("screen").apply { start() }
    private val work = Handler(thread.looper)
    private var session: Pair<String, ChatSession>? = null
    private val look = Runnable { runCatching { read() } }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        if (e.packageName?.toString() !in WhatsApp.packages || !on(this)) return
        if (!work.hasCallbacks(look)) work.postDelayed(look, 700)
    }
    override fun onInterrupt() = Unit
    override fun onDestroy() { thread.quitSafely(); super.onDestroy() }

    private fun read() {
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() !in WhatsApp.packages || !on(this)) return
        val bits = ArrayList<Bit>(); walk(root, bits, 0)
        val s = ChatScreens.read(bits, resources.displayMetrics.widthPixels)
        val p = prefs(this).edit()
        if (s == null) {
            // Only the names of the screen parts are kept, never their words, so a WhatsApp design change can be fixed.
            if (bits.any { it.id == "entry" }) p.putString("layout", bits.map { it.id }.filter { it.isNotEmpty() }.groupingBy { it }.eachCount().toString()).apply()
            return
        }
        val now = LocalDateTime.now()
        val ses = session?.takeIf { it.first == s.chat }?.second ?: ChatSession(s.chat).also { session = s.chat to it }
        val found = ses.fresh(s, now)
        if (found.isNotEmpty()) Store(applicationContext).use { db ->
            val group = s.group || db.isGroup(s.chat)
            found.forEach { db.addPending(it.copy(group = group)) }
        }
        p.putString("last", now.toString()).putInt("count", s.lines.size).remove("layout").apply()
    }

    private fun walk(n: AccessibilityNodeInfo, out: MutableList<Bit>, depth: Int) {
        if (depth > 40 || out.size > 1500) return
        val id = n.viewIdResourceName?.substringAfter(":id/").orEmpty()
        // The typing box is noted but its words are never read.
        val text = if (n.isEditable || n.isPassword) "" else n.text?.toString().orEmpty()
        if (id.isNotEmpty() || text.isNotEmpty()) { val r = Rect(); n.getBoundsInScreen(r); out += Bit(id, text, r.left, r.right) }
        for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, out, depth + 1) }
    }

    companion object {
        fun prefs(c: Context) = c.getSharedPreferences("screen", Context.MODE_PRIVATE)!!
        fun on(c: Context) = prefs(c).getBoolean("on", true)
        fun used(c: Context) = on(c) && prefs(c).getString("last", null) != null
        fun allowed(c: Context) = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            .split(':').any { android.content.ComponentName.unflattenFromString(it) == android.content.ComponentName(c, ScreenReader::class.java) }
    }
}
