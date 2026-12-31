package com.dayassistant

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Instances
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Date
import java.util.Properties
import javax.mail.FetchProfile
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.UIDFolder
import javax.mail.internet.InternetAddress
import javax.mail.search.ComparisonTerm
import javax.mail.search.ReceivedDateTerm

/** Reads Gmail over IMAP. The inbox is opened READ_ONLY, so nothing can be sent, deleted or marked as read. */
object Gmail {
    const val BODY_LIMIT = 2500

    fun fetch(email: String, password: String, days: Int, limit: Int, host: String = "imap.gmail.com", port: Int = 993, protocol: String = "imaps", progress: (Int, Int) -> Unit = { _, _ -> }, known: (String) -> Boolean): Pair<List<Incoming>, Int> {
        val props = Properties().apply {
            put("mail.imaps.connectiontimeout", "20000"); put("mail.imaps.timeout", "30000"); put("mail.imaps.ssl.checkserveridentity", "true")
        }
        val store = Session.getInstance(props).getStore(protocol)
        store.connect(host, port, email, password.replace(" ", ""))
        try {
            val box = store.getFolder("INBOX").apply { open(Folder.READ_ONLY) }
            val since = Date(System.currentTimeMillis() - days * 86_400_000L)
            val found = box.search(ReceivedDateTerm(ComparisonTerm.GE, since))
            box.fetch(found, FetchProfile().apply { add(UIDFolder.FetchProfileItem.UID); add(FetchProfile.Item.ENVELOPE) })
            val fresh = found.reversed().filter { !known(idOf(box, it)) }
            return fresh.take(limit).let { l -> l.mapIndexed { i, m -> progress(i + 1, l.size); read(box, m) } } to maxOf(0, fresh.size - limit)
        } finally { store.close() }
    }

    /** Logs in once and leaves, to prove the password works before it is saved. */
    fun check(email: String, password: String, host: String = "imap.gmail.com", port: Int = 993, protocol: String = "imaps") {
        val props = Properties().apply { put("mail.imaps.connectiontimeout", "20000"); put("mail.imaps.timeout", "30000"); put("mail.imaps.ssl.checkserveridentity", "true") }
        Session.getInstance(props).getStore(protocol).apply { connect(host, port, email, password) }.close()
    }

    private fun idOf(box: Folder, m: Message) = "gmail-${(box as UIDFolder).uidValidity}-${box.getUID(m)}"

    private fun read(box: Folder, m: Message): Incoming {
        (m as? com.sun.mail.imap.IMAPMessage)?.peek = true // never marks the mail as read
        val from = m.from?.firstOrNull() as? InternetAddress
        val body = clean(runCatching { text(m) }.getOrDefault(""))
        return Incoming(
            id = idOf(box, m), sender = from?.personal ?: from?.address ?: "Unknown", address = from?.address?.lowercase() ?: "unknown",
            subject = m.subject ?: "", body = body.take(BODY_LIMIT),
            received = LocalDateTime.ofInstant((m.receivedDate ?: Date()).toInstant(), ZoneId.systemDefault()),
            bulk = m.getHeader("List-Unsubscribe") != null || m.getHeader("Precedence")?.any { it.equals("bulk", true) } == true || Regex("\\bunsubscribe\\b", RegexOption.IGNORE_CASE).containsMatchIn(body),
            cut = body.length > BODY_LIMIT,
        )
    }

    private fun text(p: Part): String {
        if (Part.ATTACHMENT.equals(p.disposition, true)) return ""
        if (p.isMimeType("text/plain")) return p.content.toString()
        if (p.isMimeType("text/html")) return html(p.content.toString())
        val mp = p.content as? Multipart ?: return ""
        val parts = (0 until mp.count).map { mp.getBodyPart(it) }
        if (p.isMimeType("multipart/alternative")) {
            parts.firstOrNull { it.isMimeType("text/plain") }?.let { part -> text(part).takeIf { it.isNotBlank() }?.let { return it } }
            return parts.reversed().firstNotNullOfOrNull { x -> text(x).takeIf { it.isNotBlank() } } ?: ""
        }
        return parts.joinToString("\n") { text(it) }
    }

    fun html(h: String): String = android.text.Html.fromHtml(
        h.replace(Regex("(?is)<(style|script|head)[^>]*>.*?</\\1>"), ""), android.text.Html.FROM_HTML_MODE_COMPACT).toString()

    /** Removes older quoted replies, long links and invisible filler so the AI sees the real message. */
    fun clean(s: String): String = s.replace("\r", "")
        .lines().filterNot { it.trimStart().startsWith(">") }.joinToString("\n")
        .replace(Regex("(?s)\\nOn [^\\n]{5,120}\\n?[^\\n]{0,80}wrote:.*"), "")
        .replace(Regex("(https?://[^/\\s]+)\\S*"), "$1")
        .replace(Regex("[\\u200B-\\u200F\\u034F\\uFEFF\\u00AD\\uFFFC]"), "")
        .replace(Regex("[ \\t\\u00A0]+"), " ").replace(Regex("\\n\\s*\\n+"), "\n").trim()
}

object PhoneCalendar {
    fun allowed(c: Context) = c.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun day(c: Context, day: LocalDate): List<Busy> {
        if (!allowed(c)) return emptyList()
        val z = ZoneId.systemDefault()
        val uri = Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, day.atStartOfDay(z).toInstant().toEpochMilli())
            ContentUris.appendId(it, day.plusDays(1).atStartOfDay(z).toInstant().toEpochMilli() - 1)
        }.build()
        val cols = arrayOf(Instances.TITLE, Instances.BEGIN, Instances.END, Instances.ALL_DAY)
        return c.contentResolver.query(uri, cols, "${Instances.VISIBLE}=1", null, Instances.BEGIN)?.use { q ->
            buildList {
                while (q.moveToNext()) {
                    val all = q.getInt(3) == 1; val zone: ZoneId = if (all) ZoneOffset.UTC else z // all-day events are stored in UTC
                    val b = Busy(q.getString(0) ?: "(no title)", LocalDateTime.ofInstant(Instant.ofEpochMilli(q.getLong(1)), zone),
                        LocalDateTime.ofInstant(Instant.ofEpochMilli(q.getLong(2)), zone), all)
                    if (b.start.toLocalDate() <= day && b.end > day.atStartOfDay()) add(b)
                }
            }
        } ?: emptyList()
    }
}

/** The free AI model, running only on this phone. */
class PhoneAi(private val context: Context) : AutoCloseable {
    private fun text(n: String) = context.assets.open(n).bufferedReader().readText()
    private val mailPrompt = text("prompt.txt"); private val chatPrompt = text("chat.txt"); private val pilotPrompt = text("pilot.txt"); private val answerPrompt = text("answer.txt"); private val researchPrompt = text("research.txt")
    private val engine: Engine = open()

    /**
     * Tries the fastest way first: graphics chip with Google's speed-up, then graphics chip, then the processor in the same two ways.
     * Some phones fail or even crash on one of these. Each try is written down first, so after two crashes the next way is used.
     */
    private fun open(): Engine {
        val p = prefs(context); var mode = p.getInt("mode", 0); var tries = p.getInt("tries", 0)
        if (tries >= 2 && mode < 3) { mode++; tries = 0 }
        while (mode <= 3) {
            p.edit().putInt("mode", mode).putInt("tries", tries + 1).commit()
            start(mode)?.let { p.edit().putInt("tries", 0).putBoolean("known", true).commit(); return it }
            mode++; tries = 0
        }
        p.edit().putInt("mode", 0).putInt("tries", 0).commit()
        error("The AI could not start on this phone.")
    }

    @OptIn(ExperimentalApi::class)
    private fun start(mode: Int): Engine? {
        ExperimentalFlags.enableSpeculativeDecoding = mode % 2 == 0
        val e = runCatching { Engine(EngineConfig(modelPath = Model.file(context).path, backend = if (mode < 2) Backend.GPU() else Backend.CPU(), maxNumTokens = 3072, cacheDir = context.cacheDir.path)) }.getOrNull() ?: return null
        return runCatching {
            e.initialize()
            e.createConversation(ConversationConfig(maxOutputToken = 8)).use { it.sendMessage("Say OK") } // proves this way really works
            e
        }.getOrElse { runCatching { e.close() }; null }
    }

    companion object {
        private fun prefs(c: Context) = c.getSharedPreferences("aiway", Context.MODE_PRIVATE)
        fun way(c: Context) = if (!prefs(c).getBoolean("known", false)) "" else listOf("Speed: fastest (graphics chip with speed-up)", "Speed: fast (graphics chip)", "Speed: slower (processor with speed-up)", "Speed: slow (processor only)")[prefs(c).getInt("mode", 0)]
        fun retry(c: Context) = prefs(c).edit().clear().apply()
    }

    private fun say(system: String, user: String, limit: Int) = // without a limit the AI can talk forever
        engine.createConversation(ConversationConfig(systemInstruction = Contents.of(system), samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0), maxOutputToken = limit))
            .use { it.sendMessage(user).toString() }

    fun ask(m: Incoming) = say(if (m.id.startsWith("wa-")) chatPrompt else mailPrompt, "FROM: ${m.sender}\nSUBJECT: ${m.subject}\nMESSAGE:\n<<<\n${m.body}\n>>>", 170)
    fun pilot(prompt: String) = say(pilotPrompt, prompt, 50)
    fun answer(prompt: String) = say(answerPrompt, prompt, 90)
    fun research(prompt: String) = say(researchPrompt, prompt, 220)
    override fun close() = engine.close()
}

/** Keeps the AI loaded for 5 minutes after its last job, so the next one starts at once. */
object Brain {
    private val lock = Mutex(); private var ai: PhoneAi? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO); private var closing: Job? = null
    /** Loads the AI when you open the app, so your first question does not wait for it. */
    fun warm(c: Context) { if (Model.ready(c)) scope.launch { runCatching { use(c) { } } } }
    suspend fun <T> use(c: Context, f: suspend (PhoneAi) -> T): T = lock.withLock {
        closing?.cancel()
        try { f(ai ?: PhoneAi(c.applicationContext).also { ai = it }) }
        finally { closing = scope.launch { delay(300_000); lock.withLock { ai?.close(); ai = null } } }
    }
}

object Model {
    const val URL = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/c6a1202a829ddd234650c1adaebfa7215c935c8b/gemma-4-E2B-it.litertlm"
    const val BYTES = 2_481_831_936L
    const val SHA256 = "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415"
    fun file(c: Context) = File(c.getExternalFilesDir(null), "model.litertlm")
    fun part(c: Context) = File(c.getExternalFilesDir(null), "model.part")
    fun ready(c: Context) = file(c).length() == BYTES

    /** Checks the download is complete and unchanged before it is ever used. */
    fun verify(c: Context): Boolean {
        val f = part(c)
        if (f.length() != BYTES) return false
        val d = java.security.MessageDigest.getInstance("SHA-256"); val b = ByteArray(1 shl 20)
        f.inputStream().use { s -> while (true) { val n = s.read(b); if (n < 0) break; d.update(b, 0, n) } }
        val ok = d.digest().joinToString("") { "%02x".format(it) } == SHA256
        if (ok) f.renameTo(file(c)) else f.delete()
        return ok
    }
}
