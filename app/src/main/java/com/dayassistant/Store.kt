package com.dayassistant

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.time.LocalDate
import java.time.LocalDateTime
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class SavedMail(val id: String, val sender: String, val address: String, val subject: String, val body: String,
                     val received: LocalDateTime, val space: Space, val verdict: Verdict, val why: String, val cut: Boolean, val summary: String = "") {
    val whatsApp get() = id.startsWith("wa-")
    val source get() = if (whatsApp) "WhatsApp" else "Gmail"
}

/** Everything stays in this private database on the phone. */
class Store(context: Context) : SQLiteOpenHelper(context, "assistant.db", null, VERSION) {
    companion object { const val VERSION = 8; private val TABLES = listOf("mail", "task", "sender", "pending", "fact", "talk", "client", "invoice", "post") }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE mail(id TEXT PRIMARY KEY, sender TEXT, address TEXT, subject TEXT, body TEXT, received TEXT, space TEXT, verdict TEXT, why TEXT, cut INT)")
        db.execSQL("CREATE TABLE task(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT, space TEXT, due TEXT, words TEXT, urgent INT, mail TEXT, done INT DEFAULT 0, ask INT DEFAULT 0, why TEXT)")
        db.execSQL("CREATE TABLE sender(address TEXT PRIMARY KEY, space TEXT, trusted INT DEFAULT 0)")
        onUpgrade(db, 1, VERSION)
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) db.execSQL("CREATE TABLE IF NOT EXISTS pending(id TEXT PRIMARY KEY, chat TEXT, who TEXT, body TEXT, at TEXT, grp INT)")
        if (old < 3) db.execSQL("ALTER TABLE pending ADD COLUMN used INT DEFAULT 0")
        if (old < 4) {
            db.execSQL("CREATE TABLE IF NOT EXISTS fact(id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT, at TEXT)")
            db.execSQL("CREATE TABLE IF NOT EXISTS talk(id INTEGER PRIMARY KEY AUTOINCREMENT, mine INT, text TEXT)")
        }
        if (old < 5) { add(db, "mail", "summary"); add(db, "fact", "space"); add(db, "talk", "space") }
        if (old < 7) add(db, "sender", "nos")
        if (old < 8) { add(db, "task", "closed"); add(db, "task", "how"); add(db, "task", "was") }
        if (old < 6) {
            add(db, "task", "took")
            db.execSQL("CREATE TABLE IF NOT EXISTS client(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT UNIQUE COLLATE NOCASE)")
            db.execSQL("CREATE TABLE IF NOT EXISTS invoice(no INTEGER PRIMARY KEY AUTOINCREMENT, client TEXT NOT NULL, paise INTEGER NOT NULL, what TEXT, made TEXT NOT NULL, due TEXT, paid TEXT)")
            db.execSQL("CREATE TABLE IF NOT EXISTS post(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, date TEXT, stage TEXT NOT NULL)")
            // "Ravi is my client", told to an older version, becomes a client now
            db.rawQuery("SELECT text FROM fact WHERE space IS NULL OR space='FREELANCE'", null).use { c -> while (c.moveToNext()) Memory.client(c.getString(0))?.let { addClient(it, db) } }
        }
    }

    private fun add(db: SQLiteDatabase, table: String, col: String) {
        val there = db.rawQuery("SELECT * FROM $table LIMIT 0", null).use { it.getColumnIndex(col) >= 0 }
        if (!there) db.execSQL("ALTER TABLE $table ADD COLUMN $col TEXT")
    }

    /**
     * The same message can come from a notification (again and again) and from the screen. It is kept once:
     * same chat, same words, at most 2 minutes apart, because the screen shows no seconds.
     */
    fun addPending(m: ChatMessage) {
        val text = ChatScreens.hide(m.text)
        val twice = rows("SELECT at FROM pending WHERE chat=? AND body=? AND ${if (m.who == ChatSession.ME) "who='Me'" else "who<>'Me'"}", m.chat, text) { LocalDateTime.parse(getString(0)) }
            .any { java.time.Duration.between(it, m.at).abs().seconds <= 120 }
        if (!twice) writableDatabase.insertWithOnConflict("pending", null, ContentValues().apply {
            put("id", m.id); put("chat", m.chat); put("who", m.who); put("body", text); put("at", m.at.toString()); put("grp", if (m.group) 1 else 0)
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }
    fun isGroup(chat: String) = readableDatabase.rawQuery("SELECT 1 FROM pending WHERE chat=? AND grp=1", arrayOf(chat)).use { it.moveToFirst() }
    /** Read messages are kept 3 days, only to recognise repeats. */
    fun forgetOld(now: LocalDateTime) { writableDatabase.delete("pending", "used=1 AND at<?", arrayOf(now.minusDays(3).toString())) }

    /** You wrote "sent" or "done" in this chat: the open task gets a question, it is never closed by itself. */
    fun maybeFinished(address: String, words: String) {
        writableDatabase.execSQL("UPDATE task SET why=? WHERE done=0 AND ask=0 AND mail IN (SELECT id FROM mail WHERE address=?)", arrayOf("You wrote \"${words.take(60)}\" in this chat. Please check if this is finished.", address))
    }
    fun pending(): List<ChatMessage> = rows("SELECT * FROM pending WHERE used=0 ORDER BY at") {
        ChatMessage(str("chat")!!, str("who")!!, str("body")!!, LocalDateTime.parse(str("at")), long("grp") == 1L)
    }

    fun facts(): List<Fact> = rows("SELECT * FROM fact ORDER BY id DESC") { Fact(long("id"), str("text")!!, LocalDateTime.parse(str("at")), str("space")?.let(Space::valueOf) ?: Memory.guess(str("text")!!) ?: Space.PERSONAL) }
    /** Saves one fact. Returns the older fact that it replaced, if there was one. */
    fun remember(text: String, now: LocalDateTime, space: Space): Fact? {
        val all = facts().filter { it.space == space }; val old = all.find { it.text.equals(text, true) } ?: all.find { Memory.replaces(text, it) }
        old?.let { forget(it.id) }
        writableDatabase.insertOrThrow("fact", null, ContentValues().apply { put("text", text); put("at", now.toString()); put("space", space.name) })
        return old?.takeIf { !it.text.equals(text, true) }
    }
    fun moveFact(id: Long, space: Space) { writableDatabase.update("fact", ContentValues().apply { put("space", space.name) }, "id=?", arrayOf("$id")) }
    fun forget(id: Long) { writableDatabase.delete("fact", "id=?", arrayOf("$id")) }
    fun talk(): List<Said> = rows("SELECT * FROM (SELECT * FROM talk ORDER BY id DESC LIMIT 100) ORDER BY id") { Said(long("id"), long("mine") == 1L, str("text")!!, str("space")?.let(Space::valueOf)) }
    fun say(mine: Boolean, text: String, space: Space? = null) {
        writableDatabase.insertOrThrow("talk", null, ContentValues().apply { put("mine", if (mine) 1 else 0); put("text", text); put("space", space?.name) })
        writableDatabase.execSQL("DELETE FROM talk WHERE id <= (SELECT MAX(id) FROM talk) - 200")
    }

    fun took(id: Long, minutes: Int) { writableDatabase.update("task", ContentValues().apply { put("took", minutes) }, "id=?", arrayOf("$id")) }
    /** Your answers, newest first. */
    fun times(): Map<Space, List<Int>> = rows("SELECT space, took FROM task WHERE took IS NOT NULL ORDER BY id DESC LIMIT 200") { Space.valueOf(str("space")!!) to long("took").toInt() }.groupBy({ it.first }, { it.second })

    fun addClient(name: String, db: SQLiteDatabase = writableDatabase) { db.insertWithOnConflict("client", null, ContentValues().apply { put("name", name) }, SQLiteDatabase.CONFLICT_IGNORE) }
    fun clients(): List<Client> = rows("SELECT * FROM client ORDER BY name COLLATE NOCASE") { Client(long("id"), str("name")!!) }
    fun dropClient(id: Long) { writableDatabase.delete("client", "id=?", arrayOf("$id")) }

    /** Uses the client's saved spelling, so "ravi" and "Ravi" are one client. */
    fun bill(b: Cmd.Bill, today: LocalDate): Invoice {
        addClient(b.client); val name = clients().first { it.name.equals(b.client, true) }.name
        val no = writableDatabase.insertOrThrow("invoice", null, ContentValues().apply { put("client", name); put("paise", b.paise); put("what", b.what); put("made", today.toString()); put("due", b.due?.toString()) })
        return invoices().first { it.no == no }
    }
    fun invoices(): List<Invoice> = rows("SELECT * FROM invoice ORDER BY no DESC") { Invoice(long("no"), str("client")!!, long("paise"), str("what").orEmpty(), LocalDate.parse(str("made")), str("due")?.let(LocalDate::parse), str("paid")?.let(LocalDate::parse)) }
    fun paid(no: Long, on: LocalDate?) { writableDatabase.update("invoice", ContentValues().apply { put("paid", on?.toString()) }, "no=?", arrayOf("$no")) }
    fun dropInvoice(no: Long) { writableDatabase.delete("invoice", "no=?", arrayOf("$no")) }

    fun addPost(title: String, date: LocalDate?) { writableDatabase.insertOrThrow("post", null, ContentValues().apply { put("title", title); put("date", date?.toString()); put("stage", Stage.IDEA.name) }) }
    fun posts(): List<Post> = rows("SELECT * FROM post ORDER BY date IS NULL, date, id") { Post(long("id"), str("title")!!, str("date")?.let(LocalDate::parse), Stage.valueOf(str("stage")!!)) }
    fun stage(id: Long, s: Stage) { writableDatabase.update("post", ContentValues().apply { put("stage", s.name) }, "id=?", arrayOf("$id")) }
    fun dropPost(id: Long) { writableDatabase.delete("post", "id=?", arrayOf("$id")) }

    /** Every table as it is, for a backup. */
    fun dump(): org.json.JSONObject {
        val db = readableDatabase; val all = org.json.JSONObject(); db.beginTransaction()
        try {
            for (t in TABLES + "sqlite_sequence") db.rawQuery("SELECT * FROM $t", null).use { c ->
                val rows = org.json.JSONArray(); while (c.moveToNext()) rows.put(org.json.JSONArray().apply { for (i in 0 until c.columnCount) put(c.value(i)) })
                all.put(t, org.json.JSONObject().put("columns", org.json.JSONArray(c.columnNames.toList())).put("rows", rows)) }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return org.json.JSONObject().put("version", VERSION).put("tables", all)
    }

    /** Replaces everything, or, if anything is wrong, changes nothing. */
    fun fill(j: org.json.JSONObject) {
        val db = writableDatabase; val all = j.getJSONObject("tables"); db.beginTransaction()
        try {
            for (t in TABLES + "sqlite_sequence") {
                db.execSQL("DELETE FROM $t"); val x = all.optJSONObject(t) ?: if (t == "mail" || t == "task") throw java.io.IOException("The backup is not complete. Nothing was changed.") else continue
                val here = db.rawQuery("SELECT * FROM $t LIMIT 0", null).use { it.columnNames.toSet() }; val cols = x.getJSONArray("columns").let { a -> (0 until a.length()).map(a::getString) }; val rows = x.getJSONArray("rows")
                val keep = cols.indices.filter { cols[it] in here }
                for (r in 0 until rows.length()) { val row = rows.getJSONArray(r)
                    db.execSQL("INSERT INTO $t(${keep.joinToString(",") { cols[it] }}) VALUES(${keep.joinToString(",") { "?" }})", keep.map { if (row.isNull(it)) null else row.get(it) }.toTypedArray()) }
            }
            tasks(); mails(); facts(); talk(); clients(); invoices(); posts(); pending(); times() // every screen must be able to read it, or it is rolled back
            db.setTransactionSuccessful()
        } catch (e: java.io.IOException) { throw e } catch (e: Exception) { throw java.io.IOException("The backup could not be used. Nothing was changed.") } finally { db.endTransaction() }
    }

    fun has(id: String) = readableDatabase.rawQuery("SELECT 1 FROM mail WHERE id=?", arrayOf(id)).use { it.moveToFirst() }

    fun save(m: Incoming, d: Decision, used: List<ChatMessage> = emptyList(), summary: String = "") {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.insertOrThrow("mail", null, ContentValues().apply {
                put("id", m.id); put("sender", m.sender); put("address", m.address); put("subject", m.subject); put("body", m.body)
                put("received", m.received.toString()); put("space", d.space.name); put("verdict", d.verdict.name); put("why", d.why); put("cut", if (m.cut) 1 else 0); put("summary", summary)
            })
            if (d.verdict == Verdict.TASK || d.verdict == Verdict.ASK)
                addTask(d.task ?: m.subject, d.space, d.due, d.deadlineWords, d.urgent, m.id, d.verdict == Verdict.ASK, d.why)
            used.forEach { db.execSQL("UPDATE pending SET used=1 WHERE chat=? AND who=? AND at=? AND body=?", arrayOf(it.chat, it.who, it.at.toString(), it.text)) }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun addTask(title: String, space: Space, due: LocalDateTime?, words: String?, urgent: Boolean, mail: String?, ask: Boolean, why: String) {
        writableDatabase.insertOrThrow("task", null, ContentValues().apply {
            put("title", title); put("space", space.name); put("due", due?.toString()); put("words", words)
            put("urgent", if (urgent) 1 else 0); put("mail", mail); put("ask", if (ask) 1 else 0); put("why", why)
        })
    }

    fun tasks(): List<Task> = rows("SELECT * FROM task WHERE done=0 ORDER BY id DESC") { taskRow() }
    /** Closed in the last 30 days. Tasks closed before version 1.0.1 have no time, so the newest of them are shown last. */
    fun closed(now: LocalDateTime): List<Task> = rows("SELECT * FROM task WHERE done=1 AND (closed IS NULL OR closed>=?) ORDER BY closed IS NULL, closed DESC, id DESC LIMIT 100", now.minusDays(30).toString()) { taskRow() }
    private fun Cursor.taskRow() = Task(long("id"), str("title")!!, Space.valueOf(str("space")!!), str("due")?.let(LocalDateTime::parse), str("words"),
        long("urgent") == 1L, str("mail"), long("done") == 1L, long("ask") == 1L, str("why") ?: "", str("closed")?.let(LocalDateTime::parse), str("how"))
    fun mails(): List<SavedMail> = rows("SELECT * FROM mail ORDER BY received DESC LIMIT 300") { mailRow() }
    fun mail(id: String): SavedMail? = rows("SELECT * FROM mail WHERE id=?", id) { mailRow() }.firstOrNull()
    private fun Cursor.mailRow() = SavedMail(str("id")!!, str("sender")!!, str("address")!!, str("subject")!!, str("body")!!,
        LocalDateTime.parse(str("received")), Space.valueOf(str("space")!!), Verdict.valueOf(str("verdict")!!), str("why")!!, long("cut") == 1L, str("summary").orEmpty())

    fun done(id: Long, how: String = How.DONE, now: LocalDateTime = LocalDateTime.now()) { writableDatabase.execSQL("UPDATE task SET was=CASE WHEN ask=1 AND how=? THEN how ELSE was END, done=1, closed=?, how=? WHERE id=? AND done=0", arrayOf<Any>(How.LATER, now.toString(), how, id)) }
    /** "Later" on a question: it waits under To decide. */
    fun later(id: Long, on: Boolean) { writableDatabase.update("task", ContentValues().apply { if (on) put("how", How.LATER) else putNull("how") }, "id=? AND done=0 AND ask=1", arrayOf("$id")) }
    /** Opens a closed task again, as it was: a question comes back as a question, and its "No" is not counted. */
    fun undone(id: Long) {
        val t = rows("SELECT * FROM task WHERE id=? AND done=1", "$id") { taskRow() }.firstOrNull() ?: return; val waited = t.ask && rows("SELECT was FROM task WHERE id=?", "$id") { str("was") }.firstOrNull() == How.LATER
        writableDatabase.update("task", ContentValues().apply { put("done", 0); putNull("closed"); putNull("took"); if (waited) { put("how", How.LATER); putNull("was") } else { putNull("how"); if (t.ask) put("why", How.BACK) } }, "id=?", arrayOf("$id"))
        if (t.ask && (t.how == null || t.how == How.NO)) t.mailId?.let { mail(it) }?.let { writableDatabase.execSQL("UPDATE sender SET nos=MAX(0,COALESCE(nos,0)-1) WHERE address=?", arrayOf(it.address)) }
    }
    fun place(id: Long, space: Space) { writableDatabase.update("task", ContentValues().apply { put("space", space.name) }, "id=?", arrayOf("$id")) }
    private fun set(id: Long, col: String, v: Int) { writableDatabase.update("task", ContentValues().apply { put(col, v) }, "id=?", arrayOf("$id")) }

    /** Yes on an "Ask you" item: keep it, and trust this sender next time. */
    fun confirm(t: Task) {
        set(t.id, "ask", 0)
        t.mailId?.let { mail(it) }?.let { m -> val was = rows("SELECT trusted, nos FROM sender WHERE address=?", m.address) { "${long("trusted")},${long("nos")}" }.firstOrNull() ?: "0,0"
            writableDatabase.update("task", ContentValues().apply { put("was", was) }, "id=?", arrayOf("${t.id}")) }
        t.mailId?.let { mail(it) }?.let { learn(it.address, null, true); writableDatabase.execSQL("UPDATE sender SET nos=0 WHERE address=?", arrayOf(it.address)) }
    }

    /** Takes back a "Yes": it is a question again, and the sender is trusted only if they were before. */
    fun unconfirm(t: Task) {
        val was = rows("SELECT was FROM task WHERE id=?", "${t.id}") { str("was") }.firstOrNull()?.split(","); set(t.id, "ask", 1)
        if (was != null) t.mailId?.let { mail(it) }?.let { writableDatabase.execSQL("UPDATE sender SET trusted=?, nos=? WHERE address=?", arrayOf<Any>(was[0].toInt(), was[1].toInt(), it.address)) }
    }

    /** "No" on a question. Two of these and an automatic sender is not asked about again, except for bills. */
    fun no(t: Task) { done(t.id, How.NO); t.mailId?.let { mail(it) }?.takeIf { !it.whatsApp }?.let { m -> writableDatabase.execSQL("INSERT OR IGNORE INTO sender(address) VALUES(?)", arrayOf(m.address)); writableDatabase.execSQL("UPDATE sender SET nos=COALESCE(nos,0)+1 WHERE address=?", arrayOf(m.address)) } }
    fun refused(address: String): Int = rows("SELECT nos FROM sender WHERE address=?", address) { long("nos").toInt() }.firstOrNull() ?: 0

    /** After "Acme is my job": moves every saved Acme chat at once. Senders you moved yourself are left alone. */
    fun placeByMemory(): List<String> {
        val f = facts(); val out = ArrayList<String>()
        for ((address, l) in mails().filter { it.verdict != Verdict.WARN && it.space != Space.IGNORE }.groupBy { it.address }) {
            if (learned(address).first != null) continue; val sp = Memory.space(l[0].sender, f) ?: continue; if (l.all { it.space == sp }) continue
            val v = ContentValues().apply { put("space", sp.name) }; writableDatabase.update("mail", v, "address=?", arrayOf(address))
            writableDatabase.update("task", v, "mail IN (SELECT id FROM mail WHERE address=?)", arrayOf(address)); out += l[0].sender
        }
        return out
    }

    /** Open questions from an older version that the newer rules know are adverts or alerts. The mail stays in Messages. */
    fun recheck(): Int {
        var n = 0
        for (t in tasks()) { // "3rd or 4th" was wrongly read as today
            val w = t.dueWords ?: continue; val m = t.mailId?.let { mail(it) } ?: continue; if (Dates.parse(w, m.received) != null) continue
            val d = Dates.ordinal(w, m.received) ?: continue; if (d == t.due) continue
            writableDatabase.update("task", ContentValues().apply { put("due", d.toString()); put("urgent", if (Rules.urgent(m.subject + "\n" + m.body, d, m.received)) 1 else 0) }, "id=?", arrayOf("${t.id}")); n++
        }
        for (t in tasks().filter { it.ask }) {
            val m = t.mailId?.let { mail(it) } ?: continue; if (m.whatsApp || t.later || t.why == How.BACK) continue
            val text = m.subject + "\n" + m.body; val auto = t.why.startsWith("Sent automatically") || t.why.startsWith("Looks unimportant") || t.why.startsWith("No clear task")
            val why = if (Rules.alert(text)) Rules.ALERT else if (auto && Rules.advert(text)) Rules.ADVERT else continue
            done(t.id, How.AUTO); n++
            writableDatabase.update("mail", ContentValues().apply { put("verdict", Verdict.INFO.name); put("why", why); if (learned(m.address).first == null) put("space", (if (why == Rules.ALERT) Space.PERSONAL else Space.IGNORE).name) }, "id=?", arrayOf(m.id))
        }
        return n
    }

    /** Moves a sender to another space, now and for future mail. */
    fun moveSender(m: SavedMail, space: Space) {
        learn(m.address, space, null)
        val v = ContentValues().apply { put("space", space.name) }
        writableDatabase.update("mail", v, "address=?", arrayOf(m.address))
        if (space == Space.IGNORE) writableDatabase.execSQL("UPDATE task SET done=1, closed=?, how=? WHERE done=0 AND mail IN (SELECT id FROM mail WHERE address=?)", arrayOf(LocalDateTime.now().toString(), How.IGNORED, m.address))
        else writableDatabase.update("task", v, "mail IN (SELECT id FROM mail WHERE address=?)", arrayOf(m.address))
    }

    private fun learn(address: String, space: Space?, trusted: Boolean?) {
        writableDatabase.execSQL("INSERT OR IGNORE INTO sender(address) VALUES(?)", arrayOf(address))
        writableDatabase.update("sender", ContentValues().apply {
            space?.let { put("space", it.name) }; trusted?.let { put("trusted", if (it) 1 else 0) }
        }, "address=?", arrayOf(address))
    }
    fun learned(address: String): Pair<Space?, Boolean> =
        rows("SELECT * FROM sender WHERE address=?", address) { str("space")?.let(Space::valueOf) to (long("trusted") == 1L) }.firstOrNull() ?: (null to false)

    fun clear() { writableDatabase.execSQL("DELETE FROM mail"); writableDatabase.execSQL("DELETE FROM task"); writableDatabase.execSQL("DELETE FROM sender"); writableDatabase.execSQL("DELETE FROM pending"); writableDatabase.execSQL("DELETE FROM fact"); writableDatabase.execSQL("DELETE FROM talk")
        listOf("client", "invoice", "post").forEach { writableDatabase.execSQL("DELETE FROM $it") } }

    private fun <T> rows(sql: String, vararg a: String, f: Cursor.() -> T): List<T> =
        readableDatabase.rawQuery(sql, a).use { c -> buildList { while (c.moveToNext()) add(c.f()) } }
    private fun Cursor.str(n: String): String? = getString(getColumnIndexOrThrow(n))
    private fun Cursor.long(n: String): Long = getLong(getColumnIndexOrThrow(n))
}

/** Gmail login, encrypted with a key that never leaves the phone's secure storage. */
class Login(context: Context) {
    private val p = context.getSharedPreferences("login", Context.MODE_PRIVATE)
    val email: String? get() = p.getString("email", null)

    fun save(email: String, password: String) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = c.iv + c.doFinal(password.toByteArray())
        p.edit().putString("email", email).putString("secret", Base64.encodeToString(out, Base64.NO_WRAP)).apply()
    }
    fun password(): String? = p.getString("secret", null)?.let {
        val b = Base64.decode(it, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }
        String(c.doFinal(b, 12, b.size - 12))
    }
    fun forget() = p.edit().clear().apply()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("mail", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("mail", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
}
