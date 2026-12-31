package com.dayassistant

import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xxhdpi")
class BackupTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val c get() = ApplicationProvider.getApplicationContext<Context>(); private val now = LocalDateTime.of(2026, 12, 31, 14, 0); private val code = "ABCD-EFGH-JKLM-NPQR-STUV"
    @Before fun clean() { androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(c); c.deleteDatabase("assistant.db"); Backup.prefs(c).edit().clear().commit(); Backup.dropUndo(c) }
    private fun fill() = Store(c).use { db ->
        db.save(Incoming("wa-1", "Asha తెలుగు 😀", "whatsapp:asha", "", "Me: \"quoted\"\nnew line", now, true, true), Decision(Verdict.ASK, Space.FREELANCE, "Call Asha", "3rd or 4th", now.plusDays(3), true, "From a group chat."), summary = "s")
        db.addTask("Call Ravi", Space.PERSONAL, now.plusYears(1).withHour(17), null, false, null, false, Planner.ASKED); db.addTask("Old", Space.JOB, null, null, false, null, false, ""); db.done(3); db.took(3, 90)
        db.remember("I charge 500 per reel", now, Space.FREELANCE); db.say(true, "hello", Space.JOB); db.addPending(ChatMessage("Ravi", "Ravi", "hi", now, false))
        db.bill(Cmd.Bill("Ravi", 1250050, "logo", now.toLocalDate()), now.toLocalDate()); db.bill(Cmd.Bill("Asha", 100, "", null), now.toLocalDate()); db.dropInvoice(2); db.addPost("Reel", null); db.moveSender(db.mail("wa-1")!!, Space.CONTENT) }
    private fun tables() = Store(c).use { it.dump().getJSONObject("tables").toString() }
    private fun fails(part: String, f: () -> Unit) { val e = assertThrows(IOException::class.java) { f() }; assertTrue(e.message, e.message!!.contains(part)) }

    @Test fun everythingComesBackTheSame() = runBlocking {
        fill(); val before = tables(); val f = File(c.cacheDir, "b.daybackup"); val u = Uri.fromFile(f); val said = Backup.save(c, u, code, now); assertTrue(said, said.contains("1 invoices") && said.contains("3 tasks"))
        val raw = String(f.readBytes(), Charsets.ISO_8859_1); listOf("Ravi", "logo", "Call", "mail").forEach { assertFalse(it, raw.contains(it)) }
        c.deleteDatabase("assistant.db"); Store(c).use { it.addTask("New phone task", Space.JOB, null, null, false, null, false, "") }
        val j = Backup.read(f.readBytes(), "abcd efgh jklm npqr stuv"); Backup.restore(c, j, now); assertEquals(before, tables())
        Store(c).use { assertEquals("a deleted invoice number is not used again", 3L, it.bill(Cmd.Bill("Ravi", 100, "", null), now.toLocalDate()).no); assertEquals(1250050L, it.invoices().last().paise); assertEquals(listOf(90), it.times()[Space.JOB]) }
        fun reminders() = androidx.work.WorkManager.getInstance(c).getWorkInfosByTag(Reminder::class.java.name).get().count { !it.state.isFinished }
        assertEquals("only Call Ravi has a reminder", 1, reminders()); Backup.restore(c, j, now); assertEquals("no double reminder", 1, reminders())
        Backup.restore(c, Backup.pack(c, now).also { x -> x.getJSONObject("tables").getJSONObject("task").put("rows", org.json.JSONArray()) }, now); assertEquals(0, reminders()); Backup.undo(c, now); assertEquals(before, tables()); assertEquals(1, reminders())
    }
    @Test fun undoBringsBackTheNewPhone() = runBlocking {
        fill(); val j = Backup.pack(c, now); c.deleteDatabase("assistant.db"); Store(c).use { it.addTask("New phone task", Space.JOB, null, null, false, null, false, "") }; Backup.restore(c, j, now)
        assertTrue(Backup.canUndo(c)); Backup.undo(c, now); Store(c).use { assertEquals(listOf("New phone task"), it.tasks().map { t -> t.title }) }; assertFalse(Backup.canUndo(c))
    }
    @Test fun badFilesChangeNothing() = runBlocking {
        fill(); val b = Lock.close(Backup.zip(Backup.pack(c, now)), code); val before = tables()
        fails("code is wrong") { Backup.read(b, "ABCD-EFGH-JKLM-NPQR-STUW") }; fails("20 letters") { Backup.read(b, "ABCD") }; fails("not a Day Assistant") { Backup.read("hello".toByteArray(), code) }
        fails("damaged") { Backup.read(b.copyOf(b.size - 5), code) }; for (i in listOf(3, 10, 30, 60, b.size - 1)) assertThrows(IOException::class.java) { Backup.read(b.clone().also { it[i] = (it[i] + 1).toByte() }, code) }
        val newer = Backup.pack(c, now).put("version", 99); fails("newer app") { Backup.read(Lock.close(Backup.zip(newer), code), code) }
        val broken = Backup.pack(c, now); broken.getJSONObject("tables").getJSONObject("task").getJSONArray("rows").getJSONArray(0).put(2, "NOT_A_SPACE")
        assertThrows(IOException::class.java) { runBlocking { Backup.restore(c, broken, now) } }; assertEquals(before, tables())
        val part = Backup.pack(c, now); part.getJSONObject("tables").remove("task"); assertThrows(IOException::class.java) { runBlocking { Backup.restore(c, part, now) } }; assertEquals(before, tables())
    }
    @Test fun olderBackupStillWorks() = runBlocking {
        fill(); val j = Backup.pack(c, now).put("version", 5); val t = j.getJSONObject("tables"); listOf("client", "invoice", "post").forEach { t.remove(it) }
        t.getJSONObject("task").getJSONArray("columns").put(10, "gone_column"); Backup.restore(c, j, now); Store(c).use { assertEquals(2, it.tasks().size); assertTrue(it.invoices().isEmpty()) }
    }
    @Test fun codesFilesAndNotices() {
        val s = (1..200).map { Lock.newCode() }; assertEquals(200, s.toSet().size); assertTrue(s.all { Lock.looksRight(it) && it.length == 24 }); assertFalse(Lock.looksRight("ABCD-EFGH-JKLM-NPQR-STU0"))
        val days = (1..10).map { Backup.name(LocalDate.of(2026, 12, it)) }; assertEquals(days.take(3).toSet(), Backup.old(days + "holiday.jpg" + "day-assistant-notes.daybackup").toSet()); assertTrue(Backup.old(days.take(7)).isEmpty())
        assertNull(Backup.notice(c, false, now)); assertTrue(Backup.notice(c, true, now)!!.contains("no backup yet")); val p = Backup.prefs(c); p.edit().putString("last", now.minusDays(1).toString()).commit(); assertNull(Backup.notice(c, true, now))
        assertTrue(Backup.notice(c, true, now.plusDays(9))!!.contains("7 days")); p.edit().putString("error", "x").commit(); assertTrue(Backup.notice(c, true, now)!!.contains("failed"))
    }
    @Test fun codeMustBeSavedFirst() {
        var kept: String? = null; val box = object : CodeBox { override fun get() = kept; override fun set(code: String) { kept = code } }
        rule.setContent { androidx.compose.material3.MaterialTheme(Looks.colors(Look.LIGHT)) { androidx.compose.material3.Surface { BackupCard(box) } } }
        rule.onNodeWithText("Back up now").assertDoesNotExist(); rule.onNodeWithText("Set up backup").performClick(); rule.onNodeWithText("I saved it").assertIsNotEnabled()
        val text = androidx.compose.ui.semantics.SemanticsProperties.Text
        val shown = rule.onNode(SemanticsMatcher("code") { n -> text in n.config && n.config[text].any { t -> Lock.looksRight(t.text) } }).fetchSemanticsNode().config[text][0].text
        rule.waitForIdle(); val v = rule.activity.window.decorView; val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888); rule.runOnUiThread { v.draw(android.graphics.Canvas(b)) }; File("build/shots").mkdirs(); File("build/shots/backup.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        rule.onNode(hasSetTextAction()).performTextInput(shown.takeLast(4).lowercase()); rule.onNodeWithText("I saved it").performClick(); assertEquals(shown, kept); rule.onNodeWithText("Back up now").assertExists(); rule.onNodeWithText("Daily backup").assertExists()
    }

    @Test fun dailyCopyKeepsSevenAndTouchesNothingElse() {
        fill(); val dir = File(c.cacheDir, "docs").apply { deleteRecursively(); mkdirs() }; FakeFolder.dir = dir
        org.robolectric.Robolectric.buildContentProvider(FakeFolder::class.java).create(android.content.pm.ProviderInfo().apply { authority = "test.docs"; exported = true; grantUriPermissions = true; readPermission = "android.permission.MANAGE_DOCUMENTS"; writePermission = readPermission })
        File(dir, "holiday.jpg").writeText("mine"); (1..9).forEach { File(dir, Backup.name(LocalDate.of(2026, 12, it))).writeText("old") }
        val box = object : CodeBox { override fun get() = code; override fun set(code: String) {} }; val p = Backup.prefs(c)
        Backup.daily(c, box, now); assertNull(p.getString("auto", null)) // no folder chosen: nothing happens
        p.edit().putString("folder", android.provider.DocumentsContract.buildTreeDocumentUri("test.docs", "root").toString()).commit(); Backup.daily(c, box, now); assertNull(p.getString("error", null))
        val names = dir.list()!!.toSet(); assertEquals((4..9).map { Backup.name(LocalDate.of(2026, 12, it)) }.toSet() + Backup.name(now.toLocalDate()) + "holiday.jpg", names); assertEquals("mine", File(dir, "holiday.jpg").readText())
        val made = File(dir, Backup.name(now.toLocalDate())); assertEquals(3, Backup.count(Backup.read(made.readBytes(), code), "task")); val t = made.readBytes(); Backup.daily(c, box, now.plusHours(2)); assertArrayEquals("once a day", t, made.readBytes())
        dir.deleteRecursively(); Backup.daily(c, box, now.plusDays(1)); assertNotNull(p.getString("error", null)); assertTrue(Backup.notice(c, true, now)!!.contains("failed"))
    }
}

class FakeFolder : android.provider.DocumentsProvider() {
    companion object { lateinit var dir: File }
    private fun f(id: String) = if (id == "root") dir else File(dir, id)
    private fun rows(l: List<File>) = android.database.MatrixCursor(arrayOf("document_id", "_display_name")).apply { l.forEach { addRow(arrayOf(it.name, it.name)) } }
    override fun onCreate() = true
    override fun queryRoots(p: Array<out String>?) = rows(emptyList())
    override fun queryDocument(id: String, p: Array<out String>?) = rows(listOf(f(id)))
    override fun queryChildDocuments(id: String, p: Array<out String>?, o: String?) = rows(f(id).listFiles()?.toList() ?: throw java.io.FileNotFoundException("the folder is gone"))
    override fun isChildDocument(a: String, b: String) = true
    override fun createDocument(a: String, m: String, n: String): String { File(dir, n).createNewFile(); return n }
    override fun deleteDocument(id: String) { f(id).delete() }
    override fun openDocument(id: String, mode: String, s: android.os.CancellationSignal?) = android.os.ParcelFileDescriptor.open(f(id), android.os.ParcelFileDescriptor.parseMode(mode))!!
}
