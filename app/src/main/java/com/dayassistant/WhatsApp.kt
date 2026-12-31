package com.dayassistant

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.Executors

data class ChatMessage(val chat: String, val who: String, val text: String, val at: LocalDateTime, val group: Boolean) {
    val id get() = "$chat|$who|$at|${text.hashCode()}"
}

object Chats {
    fun address(chat: String) = "whatsapp:${chat.lowercase()}"

    /** One item per chat per day: single lines like "ok, send it" make no sense alone, and "tomorrow" depends on the day. */
    fun group(all: List<ChatMessage>): List<Pair<Incoming, List<ChatMessage>>> =
        all.groupBy { it.chat to it.at.toLocalDate() }.values.map { l ->
            val ms = l.sortedBy { it.at }; val last = ms.last()
            val body = ms.joinToString("\n") { "${it.who}: ${it.text}" }
            Incoming("wa-${last.id}", last.chat, address(last.chat), "", body.takeLast(Gmail.BODY_LIMIT), last.at, last.group, body.length > Gmail.BODY_LIMIT) to ms
        }.sortedBy { it.first.received }

    private val FINISHED = Regex("^(?!.*\\b(will|not|later|tomorrow|repu|kal|once|when|after)\\b).*\\b(sent|done|completed|finished|delivered|uploaded|paid|pampinchanu|pampincha|ayipoyindi|bhej diya|kar diya|ho gaya)\\b", RegexOption.IGNORE_CASE)
    /** My own latest message that sounds like the work is finished, or null. */
    fun finished(ms: List<ChatMessage>): String? = ms.lastOrNull { it.who == ChatSession.ME }?.text?.let(::finished)
    fun finished(mine: String): String? = mine.takeIf { !it.contains("?") && FINISHED.containsMatchIn(it) }

    /** Reads the messages inside one WhatsApp notification. Skips calls, backups, summaries and your own replies. */
    fun read(n: Notification): List<ChatMessage> {
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0 || n.category == Notification.CATEGORY_CALL) return emptyList()
        val s = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) ?: return emptyList()
        val title = s.conversationTitle?.toString() ?: n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        return s.messages.mapNotNull { m ->
            val who = m.person?.name?.toString() ?: return@mapNotNull null // no person means you wrote it
            if (who == s.user.name?.toString()) return@mapNotNull null
            val text = m.text?.toString()?.trim().orEmpty().ifEmpty { return@mapNotNull null }
            val chat = (if (s.isGroupConversation) title ?: who else who).replace(Regex(" \\(\\d+ [^)]*\\)$"), "") // "Team (3 messages)"
            ChatMessage(chat, who, text, LocalDateTime.ofInstant(Instant.ofEpochMilli(m.timestamp), ZoneId.systemDefault()), s.isGroupConversation)
        }
    }
}

/** Android calls this for each new notification. Everything that is not WhatsApp is dropped at once. */
class WhatsApp : NotificationListenerService() {
    private val io = Executors.newSingleThreadExecutor()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName !in packages) return
        val found = runCatching { Chats.read(sbn.notification) }.getOrDefault(emptyList())
        if (found.isNotEmpty()) io.execute { Store(applicationContext).use { db -> found.forEach(db::addPending) } }
    }
    override fun onListenerConnected() { runCatching { activeNotifications?.forEach(::onNotificationPosted) } }
    override fun onListenerDisconnected() { requestRebind(ComponentName(this, WhatsApp::class.java)) }
    override fun onDestroy() { io.shutdown(); super.onDestroy() }

    companion object {
        val packages = setOf("com.whatsapp", "com.whatsapp.w4b")
        fun allowed(c: Context) = c.packageName in NotificationManagerCompat.getEnabledListenerPackages(c)
    }
}
