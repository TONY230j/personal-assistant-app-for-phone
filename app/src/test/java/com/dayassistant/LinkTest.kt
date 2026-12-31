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
    private val c get() = ApplicationProvider.getApplicationContext<Context>(); private val now = java.time.LocalDate.now().atTime(10, 2); private val addr = "my-day-default-rtdb.asia-southeast1.firebasedatabase.app"
    class Mem : CodeBox { var x: String? = null; override fun get() = x; override fun set(code: String) { x = code } }
    /** Behaves like Firebase with the app's rules. */
    class Fake(var key: String?, var open: Boolean = false, var down: Boolean = false) : Wire() {
        val saved = HashMap<String, JSONObject>(); var puts = 0
        override fun call(host: String, path: String, put: String?): Pair<Int, String> {
            if (down) throw IOException("x"); val p = path.split("/")
            if (put == "null") return if (open || (key != null && saved.remove(p[1])?.optString("k") == key)) 200 to "null" else 401 to ""
            if (put != null) { val j = JSONObject(put); if (!open && (key == null || j.optString("k") != key)) return 401 to ""; saved[p[1]] = j; puts++; return 200 to put }
            return if (p.size == 3 && (open || key != null)) 200 to (saved[p[1]]?.optString("v", "")?.takeIf { it.isNotEmpty() }?.let { "\"$it\"" } ?: "null") else if (open) 200 to "{}" else 401 to ""
        }
    }
    @Before fun clean() { androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(c); c.deleteDatabase("assistant.db"); Link.prefs(c).edit().clear().commit() }
    private fun fill() = Store(c).use { db ->
        db.save(Incoming("m1", "Asha", "a@a.io", "Private subject", "Private mail text", now, false), Decision(Verdict.TASK, Space.FREELANCE, "Send logo to Asha <b>today</b>", null, now.withHour(23).withMinute(59), true, "ok"), summary = "Private summary")
        db.addTask("Call the bank", Space.PERSONAL, null, null, false, null, false, ""); db.addTask("Is it yours", Space.JOB, null, null, false, null, true, "Private why"); db.remember("I charge 500 per reel", now, Space.FREELANCE)
        db.bill(Cmd.Bill("Asha తెలుగు", 500000, "logo", now.toLocalDate().minusDays(3)), now.toLocalDate()); db.addPost("Reel about colour", now.toLocalDate().plusDays(1)); db.say(true, "Private talk", Space.JOB) }
    private fun fails(part: String, f: () -> Unit) { val e = assertThrows(IOException::class.java) { f() }; assertTrue(e.message, e.message!!.contains(part)) }

    @Test fun onlyFirebaseAddresses() {
        assertEquals(addr, Link.host(" https://$addr/ ")); assertEquals("a-1.firebaseio.com", Link.host("a-1.firebaseio.com"))
        listOf("evil.com", "https://evil.com/a.firebaseio.com", "a.firebaseio.com.evil.com", "a@evil.com", "http://a.firebaseio.com", "").forEach { assertNull(it, Link.host(it)) }
    }
    @Test fun connectOnlyWhenClosedToStrangers() {
        val b = Mem(); fails("not a Firebase") { Link.begin(b, "evil.com") }; val k = Link.begin(b, addr).key; assertEquals(40, k.length); JSONObject(Link.rules(k))
        fails("open to strangers") { Link.check(b, Fake(null, open = true)) }; fails("not active") { Link.check(b, Fake(null)) }; fails("not active") { Link.check(b, Fake("other")) }; fails("internet") { Link.check(b, Fake(k, down = true)) }
        assertFalse(Link.state(b)!!.ready); fails("Connect") { Link.add(b, "x", now) }; val f = Fake(k); Link.check(b, f); assertTrue(Link.state(b)!!.ready); assertTrue("the test text is wiped", f.saved.values.none { it.has("v") })
    }
    @Test fun sharesWorkButNoMessages() {
        fill(); val b = Mem(); val k = Link.begin(b, addr).key; val f = Fake(k); Link.check(b, f); val one = Link.add(b, "Laptop", now); val two = Link.add(b, "", now); assertEquals(2, Link.push(c, b, f, now)); assertNotEquals(one.code, two.code)
        val v = f.saved[Link.id(one.code)]!!.getString("v"); listOf("Asha", "logo", "bank").forEach { assertFalse(v.contains(it)) }; val text = Link.open(v, one.code); assertThrows(Exception::class.java) { Link.open(v, two.code) }
        listOf("Send logo to Asha", "Call the bank", "Is it yours", "500 per reel", "₹5,000", "Reel about colour").forEach { assertTrue(it, text.contains(it)) }; assertFalse(text, text.contains("Private")); assertFalse(text.contains("a@a.io"))
        assertEquals("nothing changed", 0, Link.push(c, b, f, now.plusSeconds(5))); assertEquals("shown as current again", 2, Link.push(c, b, f, now.plusHours(7))); Store(c).use { it.addTask("New", Space.JOB, null, null, false, null, false, "") }; assertEquals(2, Link.push(c, b, f, now.plusHours(7)))
        Link.remove(b, one); f.down = true; fails("internet") { Link.push(c, b, f, now) }; assertTrue("tried again later", Link.state(b)!!.devices.any { it.gone }); f.down = false; Link.push(c, b, f, now); assertNull(f.saved[Link.id(one.code)]); assertEquals(listOf(two.code), Link.state(b)!!.devices.map { it.code })
        repeat(9) { Link.add(b, "d", now) }; fails("up to 10") { Link.add(b, "d", now) }; f.down = true; fails("internet") { Link.disconnect(c, b, f) }; assertNotNull(Link.state(b)); f.down = false; Link.disconnect(c, b, f); assertNull(Link.state(b)); assertTrue(f.saved.values.none { it.has("v") }); assertEquals(0, Link.push(c, b, f, now))
    }
    @Test fun screen() {
        fill(); val b = Mem(); var f = Fake(null); val w = object : Wire() { override fun call(host: String, path: String, put: String?) = f.call(host, path, put) }
        rule.setContent { androidx.compose.material3.MaterialTheme(Looks.colors(Look.LIGHT)) { androidx.compose.material3.Surface { LinkCard(b, w) } } }; fun tap(n: String) { rule.onNodeWithText(n).performClick(); rule.waitForIdle(); Thread.sleep(300); rule.waitForIdle() }
        fun wait(n: String) = rule.waitUntil(8000) { rule.onAllNodesWithText(n, substring = true).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(hasSetTextAction()).performTextInput("https://$addr/"); tap("Next"); wait("Copy rules"); tap("Test connection"); wait("not active yet"); f = Fake(Link.state(b)!!.key); tap("Test connection"); wait("Link a device")
        rule.onNode(hasSetTextAction()).performTextInput("My laptop"); tap("Link a device"); wait("Link My laptop"); val d = Link.state(b)!!.devices.single(); rule.onNodeWithText(d.code).assertExists(); wait("Finished"); assertTrue(f.saved[Link.id(d.code)]!!.has("v"))
        val v = rule.activity.window.decorView; val m = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888); rule.runOnUiThread { v.draw(android.graphics.Canvas(m)) }; File("build/shots").mkdirs(); File("build/shots/link.png").outputStream().use { m.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        val q = qr(Link.link(addr, d.code)); val px = IntArray(q.width * q.height).also { q.getPixels(it, 0, q.width, 0, 0, q.width, q.height) }
        assertEquals(Link.link(addr, d.code), com.google.zxing.qrcode.QRCodeReader().decode(com.google.zxing.BinaryBitmap(com.google.zxing.common.GlobalHistogramBinarizer(com.google.zxing.RGBLuminanceSource(q.width, q.height, px))), mapOf(com.google.zxing.DecodeHintType.PURE_BARCODE to true)).text)
        tap("Finished"); tap("Remove"); rule.onAllNodesWithText("Remove").onLast().performClick(); wait("was removed"); assertTrue(Link.state(b)!!.devices.isEmpty())
    }
    /** Runs against Google's Firebase test server when EMULATOR is set, and leaves a copy for the browser test. */
    @Test fun realRules() {
        val e = System.getenv("EMULATOR") ?: return; val w = object : Wire() { override fun url(host: String, path: String) = "$e/$path.json?ns=demo" }
        fun setRules(t: String) { val h = java.net.URL("$e/.settings/rules.json?ns=demo").openConnection() as java.net.HttpURLConnection; h.requestMethod = "PUT"; h.setRequestProperty("Authorization", "Bearer owner"); h.doOutput = true; h.outputStream.use { it.write(t.toByteArray()) }; assertEquals(200, h.responseCode) }
        fill(); val b = Mem(); val k = Link.begin(b, "demo.firebaseio.com").key; setRules("""{"rules":{".read":true,".write":true}}"""); fails("open to strangers") { Link.check(b, w) }; setRules("""{"rules":{".read":false,".write":false}}"""); fails("not active") { Link.check(b, w) }
        setRules(Link.rules(k)); Link.check(b, w); val d = Link.add(b, "Laptop", now); val gone = Link.add(b, "Old", now); assertEquals(2, Link.push(c, b, w, now)); val id = Link.id(d.code)
        for (p in listOf("", "s", "s/$id", "s/$id/k")) assertEquals("stranger reads '$p'", 401, w.call("", p).first)
        for ((p, x) in listOf("s" to "null", "" to "null", "s" to "{}", "s/$id" to """{"k":"bad","v":"x"}""", "other" to "1")) assertEquals("stranger writes '$p'", 401, w.call("", p, x).first)
        Link.remove(b, gone); Link.push(c, b, w, now); assertEquals("null", w.call("", "s/${Link.id(gone.code)}/v").second.trim()); assertEquals(200, w.call("", "s/$id/v").first)
        val g = Link.id(gone.code); for ((p, x) in listOf("s/$g/v" to "\"x\"", "s/$g/k" to "\"x\"", "s/$g" to """{"v":"x"}""", "s/$g/z" to "1")) assertEquals("removed device writes '$p'", 401, w.call("", p, x).first)
        for ((p, x) in listOf("s/$id/k" to "\"x\"", "s/$id/z" to "1", "s/$id/v" to "{\"a\":1}")) assertEquals("linked device writes '$p'", 401, w.call("", p, x).first)
        File("build/link-sample.json").writeText(JSONObject().put("code", d.code).put("gone", gone.code).put("id", id).put("key", k).toString())
    }
}
