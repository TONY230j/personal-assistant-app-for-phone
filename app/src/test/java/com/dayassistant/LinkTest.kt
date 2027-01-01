package com.dayassistant

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import org.json.JSONObject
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
class LinkTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val c get() = ApplicationProvider.getApplicationContext<Context>(); private val now = java.time.LocalDate.now().atTime(10, 2); private val key = "ghp_" + "a1B2".repeat(9)
    class Mem : CodeBox { var x: String? = null; override fun get() = x; override fun set(code: String) { x = code } }
    /** Behaves like GitHub's gists. */
    class Fake(var scopes: String? = "gist", var login: String = "me-1", var down: Boolean = false, var dead: Boolean = false, var lost: Boolean = false) : Wire() {
        val saved = LinkedHashMap<String, JSONObject>(); var n = 0
        override fun call(method: String, path: String, token: String, body: String?): Reply {
            if (down) throw IOException("x"); if (dead || !token.startsWith("ghp_")) return Reply(401, "{}"); val id = path.substringAfter("/gists/", "")
            return when {
                path == "/user" -> Reply(200, JSONObject().put("login", login).toString(), scopes)
                method == "GET" -> Reply(200, org.json.JSONArray(saved.map { (k, v) -> JSONObject(v.toString()).put("id", k) }).toString())
                method == "POST" -> { val j = JSONObject(body!!); assertFalse("must be hidden", j.getBoolean("public")); val g = "%032x".format(++n); saved[g] = j; if (lost) { lost = false; throw IOException("answer lost") }; Reply(201, JSONObject().put("id", g).toString()) }
                id !in saved -> Reply(404, "{}")
                method == "PATCH" -> { saved[id] = JSONObject(body!!); Reply(200, "{}") }
                method == "DELETE" -> { saved.remove(id); Reply(204, "") }
                else -> Reply(500, "")
            }
        }
        fun text(d: Device) = saved[d.gist]!!.getJSONObject("files").getJSONObject(Link.file(d.code)).getString("content")
    }
    @Before fun clean() { androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(c); c.deleteDatabase("assistant.db"); Link.prefs(c).edit().clear().commit() }
    private fun fill() = Store(c).use { db ->
        db.save(Incoming("m1", "Asha", "a@a.io", "Private subject", "Private mail text", now, false), Decision(Verdict.TASK, Space.FREELANCE, "Send logo to Asha <b>today</b>", null, now.withHour(23).withMinute(59), true, "ok"), summary = "Private summary")
        db.addTask("Call the bank", Space.PERSONAL, null, null, false, null, false, ""); db.addTask("Is it yours", Space.JOB, null, null, false, null, true, "Private why"); db.remember("I charge 500 per reel", now, Space.FREELANCE)
        db.bill(Cmd.Bill("Asha తెలుగు", 500000, "logo", now.toLocalDate().minusDays(3)), now.toLocalDate()); db.addPost("Reel about colour", now.toLocalDate().plusDays(1)); db.say(true, "Private talk", Space.JOB) }
    private fun fails(part: String, f: () -> Unit) { val e = assertThrows(IOException::class.java) { f() }; assertTrue(e.message, e.message!!.contains(part)) }

    @Test fun onlyASmallKey() {
        val b = Mem(); val f = Fake(); listOf("", "hello", "github_pat_abc", "ghp_short", "ghp_" + "a".repeat(36) + "\nX: y").forEach { fails("right kind") { Link.connect(b, it, f) } }
        f.scopes = "gist, repo"; fails("too much (repo)") { Link.connect(b, key, f) }; f.scopes = ""; fails("gist ticked") { Link.connect(b, key, f) }; f.scopes = null; fails("gist ticked") { Link.connect(b, key, f) }
        f.dead = true; fails("does not know") { Link.connect(b, key, f) }; f.dead = false; f.down = true; fails("internet") { Link.connect(b, key, f) }; f.down = false; f.scopes = "gist"; assertNull(Link.state(b)); fails("Connect") { Link.add(b, "x", now) }
        b.x = """{"host":"a.firebaseio.com","key":"k","ready":true,"devices":[]}"""; assertNull("old Firebase setting", Link.state(b)); assertEquals(0, Link.push(c, b, f, now)); Link.connect(b, " $key\n", f); val d = Link.add(b, "Laptop", now)
        f.login = "other"; fails("another GitHub account") { Link.connect(b, key, f) }; f.login = "me-1"; Link.connect(b, key.dropLast(1) + "Z", f); assertEquals("a new key keeps the devices", listOf(d), Link.state(b)!!.devices); assertTrue(Link.state(b)!!.token.endsWith("Z"))
    }
    @Test fun sharesWorkButNoMessages() {
        fill(); val b = Mem(); val f = Fake(); Link.connect(b, key, f); Link.add(b, "Laptop", now); Link.add(b, "", now); assertEquals(2, Link.push(c, b, f, now)); val (one, two) = Link.state(b)!!.devices; assertNotEquals(one.code, two.code); assertNotEquals(one.gist, two.gist)
        val v = f.text(one); val all = f.saved.toString(); listOf("Asha", "logo", "bank", one.code, key).forEach { assertFalse(all.contains(it)) }; val text = Link.open(v, one.code); assertThrows(Exception::class.java) { Link.open(v, two.code) }
        listOf("Send logo to Asha", "Call the bank", "Is it yours", "500 per reel", "₹5,000", "Reel about colour").forEach { assertTrue(it, text.contains(it)) }; assertFalse(text, text.contains("Private")); assertFalse(text.contains("a@a.io")); assertFalse(text.contains("ghp_"))
        File("build/link-sample.json").writeText(JSONObject().put("code", one.code).put("file", Link.file(one.code)).put("text", v).put("other", f.text(two)).toString())
        assertEquals("nothing changed", 0, Link.push(c, b, f, now.plusSeconds(5))); assertEquals("shown as current again", 2, Link.push(c, b, f, now.plusHours(7))); Store(c).use { it.addTask("New", Space.JOB, null, null, false, null, false, "") }; assertEquals(2, Link.push(c, b, f, now.plusHours(7))); assertEquals("still one copy each", 2, f.saved.size)
        Link.remove(b, one); f.down = true; fails("internet") { Link.push(c, b, f, now) }; assertTrue("tried again later", Link.state(b)!!.devices.any { it.gone }); f.down = false; Link.push(c, b, f, now); assertNull(f.saved[one.gist]); assertEquals(listOf(two.code), Link.state(b)!!.devices.map { it.code })
        repeat(9) { Link.add(b, "d", now) }; fails("up to 10") { Link.add(b, "d", now) }; Link.push(c, b, f, now, true); assertEquals(10, f.saved.size); f.saved["f".repeat(32)] = JSONObject().put("files", JSONObject().put("my own notes.txt", JSONObject()))
        f.down = true; fails("internet") { Link.disconnect(c, b, f) }; assertNotNull(Link.state(b)); f.down = false; Link.disconnect(c, b, f); assertNull(Link.state(b)); assertEquals("only its own copies are deleted", setOf("f".repeat(32)), f.saved.keys.toSet()); assertEquals(0, Link.push(c, b, f, now))
    }
    @Test fun whenGitHubMisbehaves() {
        val b = Mem(); val f = Fake(lost = true); Link.connect(b, key, f); Link.add(b, "Laptop", now); fails("internet") { Link.push(c, b, f, now) }; assertEquals("", Link.state(b)!!.devices[0].gist); Link.push(c, b, f, now); assertEquals("the lost copy is found, not doubled", 1, f.saved.size); val g = Link.state(b)!!.devices[0].gist; assertTrue(g in f.saved)
        f.dead = true; fails("New key") { Link.push(c, b, f, now, true) }; f.dead = false; f.saved.clear(); fails("link that device again") { Link.push(c, b, f, now, true) }; assertNotEquals(g, Link.state(b)!!.devices[0].gist); assertEquals("already sent with the new copy", 0, Link.push(c, b, f, now)); assertEquals(1, f.saved.size); assertTrue(Link.open(f.text(Link.state(b)!!.devices[0]), Link.state(b)!!.devices[0].code).contains("tasks"))
        fun w(l: LocalDateTime?) = Link.wait(l?.toString(), now).seconds
        assertEquals(8, w(null)); assertEquals(8, w(now.minusHours(1))); assertEquals(480, w(now.minusMinutes(2))); assertEquals("clock moved back", 600, w(now.plusDays(1)))
    }
    /** The real web request, against a small server here. */
    @Test fun requestIsCorrect() {
        val srv = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")); var got = ""
        val t = kotlin.concurrent.thread { srv.accept().use { k -> val i = k.getInputStream(); val o = StringBuilder(); while (!o.endsWith("\r\n\r\n")) o.append(i.read().toChar()); val n = Regex("(?i)content-length: (\\d+)").find(o)!!.groupValues[1].toInt(); repeat(n) { o.append(i.read().toChar()) }; got = o.toString()
            k.getOutputStream().write("HTTP/1.1 200 OK\r\nX-OAuth-Scopes: gist\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}".toByteArray()) } }
        assertEquals(Reply(200, "{}", "gist"), Wire("http://127.0.0.1:${srv.localPort}").call("PATCH", "/gists/1", key, "{\"a\":1}")); t.join(5000); srv.close()
        assertTrue(got, got.contains("/gists/1 HTTP") && got.contains("Authorization: Bearer $key") && got.contains("User-Agent: day-assistant") && (got.startsWith("PATCH") || got.contains("X-HTTP-Method-Override: PATCH")) && got.endsWith("{\"a\":1}"))
    }
    @Test fun screen() {
        fill(); val b = Mem(); val f = Fake("gist, repo")
        rule.setContent { androidx.compose.material3.MaterialTheme(Looks.colors(Look.LIGHT)) { androidx.compose.material3.Surface { LinkCard(b, f) } } }; fun tap(n: String) { rule.onNodeWithText(n).performClick(); rule.waitForIdle(); Thread.sleep(300); rule.waitForIdle() }
        fun wait(n: String) = rule.waitUntil(8000) { rule.onAllNodesWithText(n, substring = true).fetchSemanticsNodes().isNotEmpty() }
rule.onNode(hasSetTextAction()).performTextInput(key); rule.onNode(hasSetTextAction()).assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("•".repeat(40)))); tap("Connect"); wait("too much"); f.scopes = "gist"; tap("Connect"); wait("Link a device")
        rule.onNode(hasSetTextAction()).performTextInput("My laptop"); tap("Link a device"); wait("Link My laptop"); val d = Link.state(b)!!.devices.single(); rule.onNodeWithText(d.code).assertExists(); wait("Finished"); assertTrue(d.gist in f.saved)
        val v = rule.activity.window.decorView; val m = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888); rule.runOnUiThread { v.draw(android.graphics.Canvas(m)) }; File("build/shots").mkdirs(); File("build/shots/link.png").outputStream().use { m.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        val q = qr(Link.link("me-1", d)); val px = IntArray(q.width * q.height).also { q.getPixels(it, 0, q.width, 0, 0, q.width, q.height) }
        assertEquals(Link.link("me-1", d), com.google.zxing.qrcode.QRCodeReader().decode(com.google.zxing.BinaryBitmap(com.google.zxing.common.GlobalHistogramBinarizer(com.google.zxing.RGBLuminanceSource(q.width, q.height, px))), mapOf(com.google.zxing.DecodeHintType.PURE_BARCODE to true)).text)
        tap("Finished"); tap("Remove"); rule.onAllNodesWithText("Remove").onLast().performClick(); wait("was removed"); assertTrue(Link.state(b)!!.devices.isEmpty())
    }
}
