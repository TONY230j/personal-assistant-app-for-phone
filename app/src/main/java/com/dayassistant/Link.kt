package com.dayassistant

import android.content.Context
import android.util.Base64
import androidx.work.*
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.time.LocalDateTime
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Talks to your own Firebase database. Replaced in tests. */
open class Wire {
    protected open fun url(host: String, path: String) = "https://$host/$path.json"
    /** Answer code and text. */
    open fun call(host: String, path: String, put: String? = null): Pair<Int, String> {
        val c = URL(url(host, path)).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000; c.readTimeout = 20_000; c.instanceFollowRedirects = false; c.useCaches = false
            if (put != null) { c.requestMethod = "PUT"; c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(put.toByteArray()) } }
            val code = c.responseCode; return code to ((if (code < 400) c.inputStream else c.errorStream)?.use { String(it.readBytes()) } ?: "")
        } finally { c.disconnect() }
    }
}

data class Device(val name: String, val code: String, val made: String, val gone: Boolean = false)
data class LinkState(val host: String, val key: String, val ready: Boolean, val devices: List<Device>)

/**
 * Shows your tasks, plan, clients, invoices, content and memory on your other devices.
 * Each device has its own code. The code gives the place (id) and the lock (key), so Firebase only ever sees locked text.
 * Mails, chats and passwords are never sent.
 */
object Link {
    const val PAGE = "https://tony230j.github.io/personal-assistant-app-for-phone/"
    const val MAX = 10
    private val AAD = "DAYLINK1".toByteArray()
    fun prefs(c: Context) = c.getSharedPreferences("link", Context.MODE_PRIVATE)!!
    fun box(c: Context): CodeBox = PhoneCodeBox(c, prefs(c))

    // ---- saved settings ----
    fun state(box: CodeBox): LinkState? = box.get()?.takeIf { it.isNotEmpty() }?.let { JSONObject(it) }?.let { j ->
        LinkState(j.getString("host"), j.getString("key"), j.getBoolean("ready"), j.getJSONArray("devices").let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).let { Device(it.getString("name"), it.getString("code"), it.getString("made"), it.getBoolean("gone")) } } }) }
    private fun save(box: CodeBox, s: LinkState?) = box.set(if (s == null) "" else JSONObject().put("host", s.host).put("key", s.key).put("ready", s.ready)
        .put("devices", JSONArray(s.devices.map { JSONObject().put("name", it.name).put("code", it.code).put("made", it.made).put("gone", it.gone) })).toString())

    /** Accepts only a Firebase Realtime Database address, so data can never go anywhere else. */
    fun host(typed: String): String? = typed.trim().lowercase().removePrefix("https://").substringBefore('/').takeIf { Regex("[a-z0-9-]+\\.(firebaseio\\.com|[a-z0-9-]+\\.firebasedatabase\\.app)").matches(it) }

    /**
     * Only this phone knows the key, so only it can create a copy. A linked device knows its own place and could spoil its own copy,
     * which is replaced by the next send. Removing a device deletes its place, and after that it can write nothing.
     */
    fun rules(key: String) = """
        {
          "rules": {
            "s": {
              "${'$'}id": {
                ".write": "newData.child('k').val() === '$key' || (!newData.exists() && data.child('k').val() === '$key')",
                "k": { ".validate": "newData.isString()" },
                "v": { ".read": true, ".validate": "newData.isString() && newData.val().length < 3000000" },
                "${'$'}other": { ".validate": false }
              }
            }
          }
        }""".trimIndent()

    // ---- lock ----
    private fun mac(code: String, what: String) = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(Lock.tidy(code).toByteArray(), "HmacSHA256")) }.doFinal("day-assistant $what".toByteArray())
    fun id(code: String) = mac(code, "id").joinToString("") { "%02x".format(it) }.take(40)
    fun seal(plain: String, code: String): String {
        val iv = ByteArray(12).also(SecureRandom()::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(mac(code, "key"), "AES"), GCMParameterSpec(128, iv)); updateAAD(AAD) }
        return Base64.encodeToString(iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }
    fun open(sealed: String, code: String): String {
        val b = Base64.decode(sealed, Base64.NO_WRAP)
        return String(Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(mac(code, "key"), "AES"), GCMParameterSpec(128, b, 0, 12)); updateAAD(AAD) }.doFinal(b, 12, b.size - 12))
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
    @Synchronized fun begin(box: CodeBox, typed: String): LinkState {
        val h = host(typed) ?: throw IOException("This is not a Firebase database address. It ends in firebaseio.com or firebasedatabase.app.")
        val r = SecureRandom(); val key = (1..40).map { "abcdefghijkmnpqrstuvwxyz23456789"[r.nextInt(32)] }.joinToString("")
        return LinkState(h, key, false, emptyList()).also { save(box, it) }
    }
    /** Nothing private is sent here. It checks that the app can save, and that strangers can neither list nor change anything. */
    @Synchronized fun check(box: CodeBox, w: Wire = Wire()) {
        val s = state(box) ?: throw IOException("Enter the database address first."); val id = id(Lock.newCode()); fun body(k: String, v: String?) = JSONObject().put("k", k).put("v", v).toString()
        val open = "The database is open to strangers. In Firebase, open Rules, delete everything there, paste the rules from this app, and tap Publish."
        val (list, _) = say { w.call(s.host, "s") }; if (list == 200) throw IOException(open)
        val (fake, _) = say { w.call(s.host, "s/$id", body("wrong", "x")) }; if (fake == 200) throw IOException(open)
        val (put, _) = say { w.call(s.host, "s/$id", body(s.key, "hello")) }
        if (put == 404) throw IOException("No database was found at this address. Check it in Firebase, on the Data tab.")
        if (put != 200) throw IOException("The rules are not active yet. In Firebase, open Rules, paste the rules from this app, and tap Publish. (Answer $put)")
        val (get, back) = say { w.call(s.host, "s/$id/v") }; if (get != 200 || back.trim() != "\"hello\"") throw IOException("The test text did not come back. Check the rules in Firebase. (Answer $get)")
        wipe(w, s, id); save(box, s.copy(ready = true))
    }
    private fun say(f: () -> Pair<Int, String>) = try { f() } catch (e: java.net.UnknownHostException) { throw IOException("The database was not found, or there is no internet.") } catch (e: IOException) { throw IOException("No connection to Firebase. Check your internet and try again.") }

    // ---- devices ----
    @Synchronized fun add(box: CodeBox, name: String, now: LocalDateTime): Device {
        val s = state(box)?.takeIf { it.ready } ?: throw IOException("Connect Firebase first."); if (s.devices.count { !it.gone } >= MAX) throw IOException("You can link up to $MAX devices. Remove one first.")
        return Device(name.trim().ifEmpty { "Device ${s.devices.size + 1}" }.take(40), Lock.newCode(), now.toString()).also { save(box, s.copy(devices = s.devices + it)) }
    }
    @Synchronized fun remove(box: CodeBox, d: Device) { val s = state(box) ?: return; save(box, s.copy(devices = s.devices.map { if (it.code == d.code) it.copy(gone = true) else it })) }
    fun link(host: String, code: String) = "$PAGE#$host/$code"

    /** Sends a new locked copy to each device if something changed, and wipes the copies of removed devices. */
    @Synchronized fun push(c: Context, box: CodeBox = box(c), w: Wire = Wire(), now: LocalDateTime = LocalDateTime.now(), force: Boolean = false): Int {
        val s = state(box)?.takeIf { it.ready } ?: return 0; val p = prefs(c); var n = 0
        try {
            for (d in s.devices.filter { it.gone }) { wipe(w, s, id(d.code)); p.edit().remove("sent-${id(d.code)}").apply(); state(box)?.let { x -> save(box, x.copy(devices = x.devices.filter { it.code != d.code })) } }
            val live = s.devices.filter { !it.gone }
            if (live.isNotEmpty()) {
                val j = pack(c, now); val mark = MessageDigest.getInstance("SHA-256").digest(j.toString().toByteArray()).joinToString("") { "%02x".format(it) }; val text = j.put("made", now.toString()).toString()
                for (d in live) { val k = "sent-${id(d.code)}"; val old = p.getString(k, null)?.split(" ")
                    // Unchanged data is sent again after 6 hours, so the other device can see that it is still current.
                    if (!force && old != null && old[0] == mark && LocalDateTime.parse(old[1]) > now.minusHours(6)) continue
                    put(w, s, d, seal(text, d.code)); p.edit().putString(k, "$mark $now").apply(); n++ }
                p.edit().putString("last", now.toString()).apply()
            }
            p.edit().remove("error").apply(); return n
        } catch (e: IOException) { p.edit().putString("error", e.message).apply(); throw e }
    }
    private fun put(w: Wire, s: LinkState, d: Device, v: String) = ok(say { w.call(s.host, "s/${id(d.code)}", JSONObject().put("k", s.key).put("v", v).toString()) }.first)
    private fun wipe(w: Wire, s: LinkState, id: String) { ok(say { w.call(s.host, "s/$id", JSONObject().put("k", s.key).toString()) }.first); ok(say { w.call(s.host, "s/$id", "null") }.first) }
    private fun ok(code: Int) {
        if (code != 200) throw IOException(if (code == 401 || code == 403) "Firebase refused. Paste the rules from this app again and tap Publish." else "Firebase answered with error $code. It will be tried again later.")
    }

    /** Wipes every online copy first. Only then the connection is forgotten. */
    fun disconnect(c: Context, box: CodeBox = box(c), w: Wire = Wire()) { state(box)?.devices?.forEach { remove(box, it) }; push(c, box, w); synchronized(this) { save(box, null) }; prefs(c).edit().remove("last").remove("error").remove("on").apply() }

    // ---- when ----
    fun soon(c: Context) { if (prefs(c).getBoolean("on", false)) WorkManager.getInstance(c).enqueueUniqueWork("link", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<LinkWorker>()
        .setInitialDelay(Duration.ofSeconds(8)).setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, Duration.ofMinutes(1)).build()) }
}

class LinkWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) { try { Link.push(applicationContext); Result.success() } catch (e: IOException) { if (runAttemptCount < 5) Result.retry() else Result.failure() } }
}
