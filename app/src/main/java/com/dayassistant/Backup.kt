package com.dayassistant

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.SecureRandom
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject

/** Locks bytes with the recovery code: AES-256-GCM, so a changed or cut file is noticed and refused. */
object Lock {
    private val MAGIC = "DAYBACK1".toByteArray(); private const val ROUNDS = 210_000; private const val LETTERS = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
    const val MAX = 100_000_000

    /** 20 random letters and numbers, without the ones that look alike (0 O 1 I). */
    fun newCode(): String { val r = SecureRandom(); return (1..20).map { LETTERS[r.nextInt(LETTERS.length)] }.joinToString("").chunked(4).joinToString("-") }
    fun tidy(code: String) = code.uppercase().filter { it.isLetterOrDigit() }
    fun looksRight(code: String) = tidy(code).let { it.length == 20 && it.all { c -> c in LETTERS } }

    private fun key(code: String, salt: ByteArray) = SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(tidy(code).toCharArray(), salt, ROUNDS, 256)).encoded, "AES")
    fun close(plain: ByteArray, code: String): ByteArray {
        val salt = ByteArray(16).also(SecureRandom()::nextBytes); val iv = ByteArray(12).also(SecureRandom()::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(code, salt), GCMParameterSpec(128, iv)); updateAAD(MAGIC) }
        return MAGIC + salt + iv + c.doFinal(plain)
    }
    fun open(file: ByteArray, code: String): ByteArray {
        if (file.size < 53 || !file.copyOf(8).contentEquals(MAGIC)) throw IOException("This is not a Day Assistant backup file, or it is damaged.")
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(code, file.copyOfRange(8, 24)), GCMParameterSpec(128, file.copyOfRange(24, 36))); updateAAD(MAGIC) }
        return try { c.doFinal(file, 36, file.size - 36) } catch (e: AEADBadTagException) { throw IOException("The code is wrong, or the file is damaged. Nothing was changed.") }
    }
}

/** Keeps the recovery code on this phone, locked by the phone's secure storage, so daily backups need no typing. */
interface CodeBox { fun get(): String?; fun set(code: String) }
class PhoneCodeBox(c: Context, private val p: android.content.SharedPreferences = Backup.prefs(c)) : CodeBox {
    override fun get(): String? = p.getString("code", null)?.let { val b = Base64.decode(it, Base64.NO_WRAP); String(Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }.doFinal(b, 12, b.size - 12)) }
    override fun set(code: String) { val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }; p.edit().putString("code", Base64.encodeToString(c.iv + c.doFinal(code.toByteArray()), Base64.NO_WRAP)).commit() }
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }; (ks.getKey("backup", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply { init(KeyGenParameterSpec.Builder("backup", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()) }.generateKey()
    }
}

object Backup {
    const val TYPE = "application/octet-stream"
    private val NAME = Regex("day-assistant-\\d{4}-\\d{2}-\\d{2}\\.daybackup")
    fun prefs(c: Context) = c.getSharedPreferences("backup", Context.MODE_PRIVATE)!!
    fun name(d: LocalDate) = "day-assistant-$d.daybackup"

    // ---- what is inside ----
    fun pack(c: Context, now: LocalDateTime): JSONObject {
        val look = c.getSharedPreferences("look", Context.MODE_PRIVATE)
        return Store(c).use { it.dump() }.put("made", now.toString()).put("look", JSONObject().apply { listOf("look", "space", "lang").forEach { k -> look.getString(k, null)?.let { v -> put(k, v) } } })
    }
    fun zip(j: JSONObject): ByteArray = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(j.toString().toByteArray()) } }.toByteArray()
    fun unzip(b: ByteArray): JSONObject = JSONObject(String(GZIPInputStream(b.inputStream()).use { s -> val o = ByteArrayOutputStream(); val buf = ByteArray(65536); while (true) { val n = s.read(buf); if (n < 0) break; o.write(buf, 0, n); if (o.size() > Lock.MAX) throw IOException("The backup is too big.") }; o.toByteArray() }))

    fun read(file: ByteArray, code: String): JSONObject {
        if (!Lock.looksRight(code)) throw IOException("The recovery code has 20 letters and numbers, like ABCD-EFGH-JKLM-NPQR-STUV.")
        val j = try { unzip(Lock.open(file, code)) } catch (e: org.json.JSONException) { throw IOException("The backup could not be read. Nothing was changed.") }
        if (j.getInt("version") > Store.VERSION) throw IOException("This backup is from a newer app. Install the newest Day Assistant first. Nothing was changed.")
        return j
    }
    fun count(j: JSONObject, table: String) = j.getJSONObject("tables").optJSONObject(table)?.getJSONArray("rows")?.length() ?: 0
    fun about(j: JSONObject): String = "Made on ${LocalDateTime.parse(j.getString("made")).format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM yyyy, h:mm a", java.util.Locale.ENGLISH))}. " +
        "It holds ${count(j, "task")} tasks (open and done), ${count(j, "client")} clients, ${count(j, "invoice")} invoices, ${count(j, "post")} posts, ${count(j, "fact")} memories and ${count(j, "mail")} messages."

    // ---- save ----
    /** Writes, then reads the file back and opens it. Says "saved" only if that worked. */
    fun save(c: Context, to: Uri, code: String, now: LocalDateTime = LocalDateTime.now()): String {
        val j = pack(c, now); val b = Lock.close(zip(j), code)
        (c.contentResolver.openOutputStream(to, "wt") ?: throw IOException("That place could not be opened.")).use { it.write(b) }
        val back = load(c, to); if (!back.contentEquals(b)) throw IOException("The saved file does not match. Please try again, or choose another place.")
        read(back, code); prefs(c).edit().putString("last", now.toString()).remove("error").apply()
        return "Saved and checked. ${about(j)}"
    }
    fun load(c: Context, from: Uri): ByteArray = (c.contentResolver.openInputStream(from) ?: throw IOException("That file could not be opened.")).use { s ->
        val o = ByteArrayOutputStream(); val buf = ByteArray(65536); while (true) { val n = s.read(buf); if (n < 0) break; o.write(buf, 0, n); if (o.size() > Lock.MAX) throw IOException("This file is too big to be a backup.") }; o.toByteArray() }

    /** Once a day into the folder you chose. Only this app's own old daily files are removed, and only after the new one is checked. */
    fun daily(c: Context, box: CodeBox = PhoneCodeBox(c), now: LocalDateTime = LocalDateTime.now()) {
        val tree = prefs(c).getString("folder", null)?.let(Uri::parse) ?: return; if (prefs(c).getString("auto", null) == now.toLocalDate().toString()) return
        try {
            val code = box.get() ?: throw IOException("the recovery code is missing"); val dir = DocumentsContract.getTreeDocumentId(tree); val r = c.contentResolver
            fun files() = r.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, dir), arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null as android.os.Bundle?, null)!!.use { q -> buildList { while (q.moveToNext()) add(q.getString(1) to DocumentsContract.buildDocumentUriUsingTree(tree, q.getString(0))) } }
            val n = name(now.toLocalDate()); val to = files().firstOrNull { it.first == n }?.second ?: DocumentsContract.createDocument(r, DocumentsContract.buildDocumentUriUsingTree(tree, dir), TYPE, n) ?: throw IOException("the folder cannot be written")
            save(c, to, code, now); prefs(c).edit().putString("auto", now.toLocalDate().toString()).apply()
            old(files().map { it.first }).forEach { x -> files().firstOrNull { it.first == x }?.let { runCatching { DocumentsContract.deleteDocument(r, it.second) } } }
        } catch (e: Exception) { prefs(c).edit().putString("error", e.message ?: "unknown problem").apply() }
    }
    fun old(names: List<String>, keep: Int = 7) = names.filter { NAME.matches(it) }.sortedDescending().drop(keep)

    fun notice(c: Context, valuable: Boolean, now: LocalDateTime = LocalDateTime.now()): String? {
        val p = prefs(c); p.getString("error", null)?.let { return "The daily backup failed: $it. Check Setup, part 8." }
        val last = p.getString("last", null)?.let(LocalDateTime::parse)
        return if (!valuable) null else if (last == null) "You have no backup yet. Make one in Setup, part 8." else if (last < now.minusDays(7)) "Your last backup is more than 7 days old. Make a new one in Setup, part 8." else null
    }

    // ---- restore ----
    private fun undoFile(c: Context) = File(c.filesDir, "before-restore")
    fun canUndo(c: Context) = undoFile(c).exists()
    fun dropUndo(c: Context) { undoFile(c).delete() }

    suspend fun restore(c: Context, j: JSONObject, now: LocalDateTime = LocalDateTime.now()) = Sync.alone {
        val f = undoFile(c); val tmp = File(f.path + ".new"); tmp.writeBytes(zip(pack(c, now))); if (!tmp.renameTo(f)) throw IOException("A safety copy could not be made, so nothing was changed.")
        put(c, j, now)
    }
    suspend fun undo(c: Context, now: LocalDateTime = LocalDateTime.now()) = Sync.alone { put(c, unzip(undoFile(c).readBytes()), now); undoFile(c).delete(); Unit }

    private fun put(c: Context, j: JSONObject, now: LocalDateTime) {
        val tasks = Store(c).use { it.fill(j); it.tasks() }
        val e = c.getSharedPreferences("look", Context.MODE_PRIVATE).edit(); j.optJSONObject("look")?.let { l -> l.keys().forEach { k -> e.putString(k, l.getString(k)) } }; e.apply()
        Looks.load(c); Spaces.load(c); Voice.load(c)
        Reminder.reset(c, tasks.filter { Planner.fixed(it) || it.why == Planner.ASKED && it.due != null }.filter { it.due!! > now })
        Sync.changed.value++
    }
}

fun Cursor.value(i: Int): Any = when (getType(i)) { Cursor.FIELD_TYPE_NULL -> JSONObject.NULL; Cursor.FIELD_TYPE_INTEGER -> getLong(i); Cursor.FIELD_TYPE_FLOAT -> getDouble(i); else -> getString(i) }
