package com.dayassistant

import android.content.Context
import android.util.Base64
import androidx.work.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.time.LocalDateTime
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class Reply(val code: Int, val text: String, val scopes: String? = null)

/** Talks to GitHub. Replaced in tests. */
open class Wire(private val base: String = "https://api.github.com") {
    open fun call(method: String, path: String, token: String, body: String? = null): Reply {
        val c = URL(base + path).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000; c.readTimeout = 30_000; c.instanceFollowRedirects = false; c.useCaches = false
            // Android can send PATCH. Java on a computer cannot, so there it is sent as POST with the real name beside it.
            try { c.requestMethod = method } catch (e: java.net.ProtocolException) { c.requestMethod = "POST"; c.setRequestProperty("X-HTTP-Method-Override", method) }
            c.setRequestProperty("Authorization", "Bearer $token"); c.setRequestProperty("Accept", "application/vnd.github+json"); c.setRequestProperty("User-Agent", "day-assistant")
            if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toByteArray()) } }
            val code = c.responseCode
            return Reply(code, (if (code < 400) c.inputStream else c.errorStream)?.use { String(it.readBytes()) } ?: "", c.getHeaderField("X-OAuth-Scopes"))
        } finally { c.disconnect() }
    }
}

/** gist = where this device's locked copy is on GitHub; empty until it is sent for the first time. */
data class Device(val name: String, val code: String, val made: String, val gone: Boolean = false, val gist: String = "")
data class LinkState(val login: String, val token: String, val devices: List<Device>)

/**
 * Shows your tasks, plan, clients, invoices, content and memory on your other devices.
 * Each device has its own code. The code gives the file name (id) and the lock (key), so GitHub only ever sees locked text.
 * A hidden gist can be read by anyone who has its address, so the lock is what protects it, not the hiding.
 * Mails, chats and passwords are never sent.
 */
object Link {
    const val PAGE = "https://tony230j.github.io/personal-assistant-app-for-phone/"
    const val MAX = 10
    const val NEWKEY = "https://github.com/settings/tokens/new?description=Day+Assistant&scopes=gist"
    private const val GAP = 10L // minutes between automatic sends, because GitHub keeps every old version
    private val AAD = "DAYLINK2".toByteArray()
    fun prefs(c: Context) = c.getSharedPreferences("link", Context.MODE_PRIVATE)!!
    fun box(c: Context): CodeBox = PhoneCodeBox(c, prefs(c))

    // ---- saved settings ----
    /** A setting saved by version 1.1, for Firebase, has no login and counts as not connected. */
    fun state(box: CodeBox): LinkState? = box.get()?.takeIf { it.isNotEmpty() }?.let { JSONObject(it) }?.takeIf { it.has("login") }?.let { j ->
        LinkState(j.getString("login"), j.getString("token"), j.getJSONArray("devices").let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).let { Device(it.getString("name"), it.getString("code"), it.getString("made"), it.getBoolean("gone"), it.getString("gist")) } } }) }
    private fun save(box: CodeBox, s: LinkState?) = box.set(if (s == null) "" else JSONObject().put("login", s.login).put("token", s.token)
        .put("devices", JSONArray(s.devices.map { JSONObject().put("name", it.name).put("code", it.code).put("made", it.made).put("gone", it.gone).put("gist", it.gist) })).toString())
    private fun change(box: CodeBox, code: String, f: (Device) -> Device?) { val s = state(box) ?: return; save(box, s.copy(devices = s.devices.mapNotNull { if (it.code == code) f(it) else it })) }

    // ---- lock ----
    private fun mac(code: String, what: String) = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(Lock.tidy(code).toByteArray(), "HmacSHA256")) }.doFinal("day-assistant $what".toByteArray())
    fun id(code: String) = mac(code, "id").joinToString("") { "%02x".format(it) }.take(40)
    fun file(code: String) = "day-${id(code).take(12)}.txt"
    fun seal(plain: String, code: String): String {
        val iv = ByteArray(12).also(SecureRandom()::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(mac(code, "key"), "AES"), GCMParameterSpec(128, iv)); updateAAD(AAD) }
        val small = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(plain.toByteArray()) } }.toByteArray()
        return Base64.encodeToString(iv + c.doFinal(small), Base64.NO_WRAP)
    }
    fun open(sealed: String, code: String): String {
        val b = Base64.decode(sealed, Base64.NO_WRAP)
        val small = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(mac(code, "key"), "AES"), GCMParameterSpec(128, b, 0, 12)); updateAAD(AAD) }.doFinal(b, 12, b.size - 12)
        return GZIPInputStream(small.inputStream()).use { String(it.readBytes()) }
    }

    // ---- what is shared ----
    fun pack(c: Context, now: LocalDateTime): JSONObject = Store(c).use { db ->
        fun list(l: List<JSONObject>) = JSONArray(l)
        val tasks = db.tasks(); val (days, left) = Ahead.days(tasks, (0L..6L).map { PhoneCalendar.day(c, now.toLocalDate().plusDays(it)) }, now, db.times())
        fun task(t: Task) = JSONObject().put("title", t.title).put("space", t.space.name).put("due", t.due?.toString()).put("words", t.dueWords).put("urgent", t.urgent).put("ask", t.ask)
        JSONObject().put("v", 1)
            .put("tasks", list((Planner.order(tasks) + tasks.filter { it.ask }).map(::task)))
            .put("days", list(days.map { d -> JSONObject().put("date", d.date.toString()).put("items", list((d.slots.map { it.start to JSONObject().put("at", it.start.toString()).put("title", it.task.title).put("space", it.task.space.name).put("late", Ahead.late(it)) } +
                d.busy.map { it.start to JSONObject().put("at", it.start.toString()).put("title", it.title).put("allDay", it.allDay).put("calendar", true) }).sortedBy { it.first }.map { it.second })) }))
            .put("left", list(left.map(::task)))
            .put("clients", list(db.clients().map { JSONObject().put("name", it.name) }))
            .put("invoices", list(db.invoices().map { JSONObject().put("no", it.no).put("client", it.client).put("amount", Money.show(it.paise)).put("what", it.what).put("due", it.due?.toString()).put("paid", it.paid?.toString()) }))
            .put("posts", list(db.posts().map { JSONObject().put("title", it.title).put("date", it.date?.toString()).put("stage", it.stage.label) }))
            .put("facts", list(db.facts().map { JSONObject().put("text", it.text).put("space", it.space.name) }))
    }

    // ---- connect ----
    /** Accepts only a key that can touch gists and nothing else, so a lost phone can never open your repositories. Also replaces an old key. */
    @Synchronized fun connect(box: CodeBox, typed: String, w: Wire = Wire()) {
        val t = typed.trim(); if (!Regex("ghp_[A-Za-z0-9]{30,250}").matches(t)) throw IOException("This is not the right kind of key. It starts with ghp_. Tap Make a GitHub key and copy the whole key.")
        val r = say { w.call("GET", "/user", t) }; if (r.code == 401) throw IOException("GitHub does not know this key. Copy it again, or make a new one."); ok(r.code, 200)
        val can = r.scopes.orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if ("gist" !in can) throw IOException("This key cannot save. Make a new one with gist ticked.")
        if (can.size > 1) throw IOException("This key can do too much (${(can - "gist").joinToString()}). Delete it on GitHub and make a new one with only gist ticked.")
        val login = JSONObject(r.text).getString("login"); val old = state(box)
        if (old != null && old.login != login) throw IOException("This key belongs to another GitHub account ($login). Disconnect ${old.login} first.")
        save(box, LinkState(login, t, old?.devices ?: emptyList()))
    }
    private fun say(f: () -> Reply) = try { f() } catch (e: java.net.UnknownHostException) { throw IOException("There is no internet, or GitHub could not be found.") } catch (e: IOException) { throw IOException("No connection to GitHub. Check your internet and try again.") }

    // ---- devices ----
    @Synchronized fun add(box: CodeBox, name: String, now: LocalDateTime): Device {
        val s = state(box) ?: throw IOException("Connect GitHub first."); if (s.devices.count { !it.gone } >= MAX) throw IOException("You can link up to $MAX devices. Remove one first.")
        return Device(name.trim().ifEmpty { "Device ${s.devices.size + 1}" }.take(40), Lock.newCode(), now.toString()).also { save(box, s.copy(devices = s.devices + it)) }
    }
    @Synchronized fun remove(box: CodeBox, d: Device) = change(box, d.code) { it.copy(gone = true) }
    fun address(login: String, d: Device) = "$PAGE#$login/${d.gist}"
    fun link(login: String, d: Device) = "${address(login, d)}/${d.code}"

    /** Sends a new locked copy to each device if something changed, and wipes the copies of removed devices. */
    @Synchronized fun push(c: Context, box: CodeBox = box(c), w: Wire = Wire(), now: LocalDateTime = LocalDateTime.now(), force: Boolean = false): Int {
        val s = state(box) ?: return 0; val p = prefs(c); var n = 0
        try {
            for (d in s.devices.filter { it.gone }) { wipe(w, s, d); p.edit().remove("sent-${id(d.code)}").apply(); change(box, d.code) { null } }
            val live = s.devices.filter { !it.gone }
            if (live.isNotEmpty()) {
                val j = pack(c, now); val mark = MessageDigest.getInstance("SHA-256").digest(j.toString().toByteArray()).joinToString("") { "%02x".format(it) }; val text = j.put("made", now.toString()).toString()
                for (d in live) { val k = "sent-${id(d.code)}"; val old = if (d.gist.isEmpty()) null else p.getString(k, null)?.split(" ")
                    // Unchanged data is sent again after 6 hours, so the other device can see that it is still current.
                    if (!force && old != null && old[0] == mark && LocalDateTime.parse(old[1]) > now.minusHours(6)) continue
                    put(box, w, s, d, seal(text, d.code)); p.edit().putString(k, "$mark $now").apply(); n++ }
                p.edit().putString("last", now.toString()).apply()
            }
            p.edit().remove("error").apply(); return n
        } catch (e: IOException) { p.edit().putString("error", e.message).apply(); throw e }
    }
    private fun put(box: CodeBox, w: Wire, s: LinkState, d: Device, v: String) {
        val body = JSONObject().put("description", "Day Assistant, locked copy").put("files", JSONObject().put(file(d.code), JSONObject().put("content", v)))
        val at = d.gist.ifEmpty { find(w, s, d).orEmpty() } // an earlier try may have saved it although its answer was lost
        if (at.isNotEmpty()) { val r = say { w.call("PATCH", "/gists/$at", s.token, body.toString()) }; if (r.code != 404) { ok(r.code, 200); if (at != d.gist) change(box, d.code) { it.copy(gist = at) }; return } }
        val r = say { w.call("POST", "/gists", s.token, body.put("public", false).toString()) }; ok(r.code, 201); val g = JSONObject(r.text).getString("id")
        change(box, d.code) { it.copy(gist = g) }; if (at.isNotEmpty()) throw IOException("The copy for ${d.name} was deleted on GitHub, so a new one was made. Tap Show code and link that device again.")
    }
    private fun find(w: Wire, s: LinkState, d: Device): String? { val r = say { w.call("GET", "/gists?per_page=100", s.token) }; ok(r.code, 200); val a = JSONArray(r.text); return (0 until a.length()).map(a::getJSONObject).firstOrNull { it.getJSONObject("files").has(file(d.code)) }?.getString("id") }
    /** Deletes the gist. Its old versions go with it. */
    private fun wipe(w: Wire, s: LinkState, d: Device) { val g = d.gist.ifEmpty { find(w, s, d) ?: return }; val r = say { w.call("DELETE", "/gists/$g", s.token) }; if (r.code != 404) ok(r.code, 204) }
    private fun ok(code: Int, want: Int) { if (code != want) throw IOException(when (code) {
        401 -> "Your GitHub key has ended or was deleted. Tap New key."; 403, 429 -> "GitHub refused for now. It will be tried again later."; else -> "GitHub answered with error $code. It will be tried again later." }) }

    /** Wipes every online copy first. Only then the connection is forgotten. */
    fun disconnect(c: Context, box: CodeBox = box(c), w: Wire = Wire()) { state(box)?.devices?.forEach { remove(box, it) }; push(c, box, w); synchronized(this) { save(box, null) }; prefs(c).edit().remove("last").remove("error").remove("on").apply() }

    // ---- when ----
    fun wait(last: String?, now: LocalDateTime): Duration = last?.let { Duration.between(now, LocalDateTime.parse(it).plusMinutes(GAP)) }?.coerceIn(Duration.ofSeconds(8), Duration.ofMinutes(GAP)) ?: Duration.ofSeconds(8)
    fun soon(c: Context) { if (prefs(c).getBoolean("on", false)) WorkManager.getInstance(c).enqueueUniqueWork("link", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<LinkWorker>()
        .setInitialDelay(wait(prefs(c).getString("last", null), LocalDateTime.now())).setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, Duration.ofMinutes(1)).build()) }
}

class LinkWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) { try { Link.push(applicationContext); Result.success() } catch (e: IOException) { if (runAttemptCount < 5) Result.retry() else Result.failure() } }
}
