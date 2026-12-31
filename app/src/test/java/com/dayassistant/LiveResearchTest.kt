package com.dayassistant

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Asks the real websites. Runs only when docs/live exists, because it needs the internet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveResearchTest {
    @Test fun realSources() = runBlocking {
        assumeTrue(File("../docs/live").exists()); val out = JSONArray()
        for (t in File("../docs/live").readLines().filter { it.isNotBlank() }) {
            if (out.length() > 0) kotlinx.coroutines.delay(45_000); val (s, failed) = Research.find(t); val p = Research.passages(t, s)
            println("LIVE $t | failed=$failed | ${s.map { it.site.take(12) + ":" + it.title.take(40) + ":" + it.text.length }} | passages=${p.map { it.source.title.take(30) }}")
            out.put(JSONObject().put("q", t).put("prompt", Research.prompt(t, p)).put("p", JSONArray(p.map { x -> JSONObject().put("site", x.source.site).put("title", x.source.title).put("url", x.source.url).put("date", x.source.date).put("text", x.text) })))
        }
        File("src/test/resources/research.json").writeText(out.toString(1))
        for (t in listOf(null, "technology", "India")) println("NEWS $t: " + Research.headlines(t).take(300).replace("\n", " / "))
    }

    /** What the user would see, from the answers docs/eval_research.py saved. */
    @Test fun checkedAnswers() {
        val f = File("src/test/resources/research_answers.json"); assumeTrue(f.exists()); val a = JSONArray(f.readText())
        for (i in 0 until a.length()) { val o = a.getJSONObject(i); val p = o.getJSONArray("p").let { l -> (0 until l.length()).map { l.getJSONObject(it) } }.map { Passage(Source(it.getString("site"), it.getString("title"), it.getString("url"), it.getString("date"), ""), it.getString("text")) }
            println("SHOWN " + o.getString("q") + " => " + Research.check(o.getString("raw"), p, o.getString("q")).ifEmpty { Research.NOTHING }.replace("\n", " / ")) }
    }
}
