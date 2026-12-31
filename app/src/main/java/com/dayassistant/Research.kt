package com.dayassistant

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject
import org.w3c.dom.Element

data class Source(val site: String, val title: String, val url: String, val date: String, val text: String)
class TooBusy(val seconds: Long) : IOException("The site is busy. Try again in a minute.")
data class Passage(val source: Source, val text: String)

/** Looks things up in a few known sources. No key, no cost. Only the topic you typed is sent to them. */
object Research {
    const val NOTHING = "I found nothing reliable about that in my sources."
    private const val HEALTH = "health|disease|symptoms?|medicine|treatment|diet|sleep|diabetes|pain|fever|vitamin|exercise|stress|doctor|blood|heart|cancer|weight|pregnan\\w*|allerg\\w*|infection|anxiety|depression|headache|migraine"
    private fun q(s: String) = URLEncoder.encode(s, "UTF-8")
    private val LOOSE = "symptom cause treatment treat sign adult people person need affect effect good bad best better take work make use help tip price cost study research evidence today year day one".split(" ").toSet()
    /** "vitamin D" and "type 2" stay one word, so vitamin D is never mixed up with vitamin B12. */
    fun words(s: String) = Memory.words(s.replace(Regex("\\b(vitamin|type|hepatitis|grade|class|stage|section|form|phase|version)s? ([a-z]?\\d{1,3}[a-z]?|[a-z])\\b", RegexOption.IGNORE_CASE), "$1$2"))
    /** The words that say what the question is about, without "symptoms of", "best" and so on. */
    fun key(topic: String) = words(topic).let { w -> (w - LOOSE).ifEmpty { w } }
    private fun has(s: String, r: String) = Regex("\\b($r)\\b", RegexOption.IGNORE_CASE).containsMatchIn(s)

    fun get(url: String, limit: Int = 2_000_000): Pair<String, String> {
        val u = URL(url); if (u.protocol != "https") throw IOException("Only secure (https) pages can be read.")
        val c = u.openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000; c.readTimeout = 15_000; c.setRequestProperty("User-Agent", "DayAssistant/0.8 (Android app, personal use)")
            if (c.responseCode == 429) throw TooBusy(c.getHeaderField("Retry-After")?.toLongOrNull() ?: 60)
            if (c.responseCode != 200) throw IOException("The site answered with code ${c.responseCode}.")
            val type = c.contentType.orEmpty(); val out = java.io.ByteArrayOutputStream(); val b = ByteArray(16_384)
            c.inputStream.use { s -> while (out.size() < limit) { val n = s.read(b); if (n < 0) break; out.write(b, 0, n) } }
            val set = Regex("charset=\"?([\\w-]+)", RegexOption.IGNORE_CASE).find(type)?.groupValues?.get(1)
            return String(out.toByteArray(), runCatching { charset(set ?: "UTF-8") }.getOrDefault(Charsets.UTF_8)) to type
        } finally { c.disconnect() }
    }
    fun explain(e: IOException) = if (e is java.net.UnknownHostException) "The phone cannot find that site. Check the internet." else Fetcher.explain(e)
    private fun xml(s: String) = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(s.byteInputStream()).documentElement
    private fun Element.all(t: String) = getElementsByTagName(t).let { l -> (0 until l.length).map { l.item(it) as Element } }
    private fun plain(h: String) = Gmail.html(h).replace(Regex("\\s+"), " ").trim()

    fun wikiTitles(json: String): List<String> = JSONObject(json).getJSONObject("query").getJSONArray("search").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("title") } }
    fun wikiPage(json: String): Source? = JSONObject(json).getJSONObject("query").getJSONArray("pages").optJSONObject(0)?.let { p ->
        if (p.optString("extract").isBlank()) null else Source("Wikipedia", p.getString("title"), p.getString("fullurl"), p.optString("touched").take(10), p.getString("extract")) }
    fun medline(x: String): List<Source> = xml(x).all("document").map { d -> val f = d.all("content").associate { it.getAttribute("name") to it.textContent }
        Source("MedlinePlus (US National Library of Medicine)", plain(f["title"].orEmpty()), d.getAttribute("url"), "", plain(f["FullSummary"].orEmpty())) }.filter { it.text.isNotBlank() }
    fun studies(json: String): List<Source> = JSONObject(json).getJSONObject("resultList").getJSONArray("result").let { a -> (0 until a.length()).map(a::getJSONObject) }.filter { it.optString("abstractText").isNotBlank() }.map {
        Source(if (has(it.getString("title") + " " + it.getString("abstractText"), "mice|mouse|rats?|zebrafish|murine")) "One study, with animals, Europe PMC" else "One study, Europe PMC", plain(it.getString("title")), "https://europepmc.org/article/${it.getString("source")}/${it.getString("id")}", it.optString("pubYear"), plain(it.getString("abstractText"))) }
    fun news(x: String): List<Source> = xml(x).all("item").map { i -> fun t(n: String) = i.all(n).firstOrNull()?.textContent.orEmpty().trim()
        Source("BBC News", t("title"), t("link").substringBefore("?"), t("pubDate").take(16), t("description")) }

    private suspend fun wiki(topic: String): List<Source> = coroutineScope {
        val api = "https://en.wikipedia.org/w/api.php?format=json&formatversion=2&action=query"
        val titles = wikiTitles(get("$api&list=search&srlimit=3&srsearch=${q(topic)}").first)
        titles.map { t -> async(Dispatchers.IO) { runCatching { wikiPage(get("$api&prop=extracts%7Cinfo&inprop=url&explaintext=1&redirects=1&titles=${q(t)}").first) }.getOrNull() } }.awaitAll().filterNotNull().also { if (it.isEmpty() && titles.isNotEmpty()) throw IOException("Wikipedia did not answer.") }
    }

    /** The topic as typed, without the small and loose words. Keeps "vitamin D" whole. */
    fun topicWords(topic: String) = topic.split(Regex("[^\\p{L}\\p{N}]+")).filter { w -> w.length == 1 && w.uppercase() == w || Memory.words(w).any { x -> key(topic).any { it.startsWith(x) } } }.joinToString(" ")

    /** Returns the sources, and how many of the lookups failed. */
    suspend fun find(topic: String): Pair<List<Source>, Int> = coroutineScope {
        val jobs = mutableListOf(async(Dispatchers.IO) { runCatching { try { wiki(topic) } catch (e: TooBusy) { if (e.seconds > 40) throw e; kotlinx.coroutines.delay((e.seconds + 1) * 1000); wiki(topic) } } })
        if (has(topic, HEALTH)) jobs += async(Dispatchers.IO) { runCatching { listOf(topic, topicWords(topic)).distinct().firstNotNullOfOrNull { t -> medline(get("https://wsearch.nlm.nih.gov/ws/query?db=healthTopics&retmax=4&term=${q(t)}").first).filter { s -> words(s.title).any { it in key(topic) } }.take(2).ifEmpty { null } }.orEmpty() } }
        if (has(topic, "$HEALTH|study|studies|research|evidence|science|scientific")) jobs += async(Dispatchers.IO) { runCatching { studies(get("https://www.ebi.ac.uk/europepmc/webservices/rest/search?format=json&resultType=core&pageSize=3&query=${q("TITLE:(" + key(topic).joinToString(" AND ") + ") AND HAS_ABSTRACT:y")}").first) } }
        jobs.awaitAll().let { r -> r.flatMap { it.getOrDefault(emptyList()) } to r.count { it.isFailure } }
    }
    fun headlines(topic: String?): String {
        val feed = when { topic == null -> "news"; has(topic, "tech|technology|ai|phones?") -> "news/technology"; has(topic, "business|economy|money|market") -> "news/business"; has(topic, "india|indian") -> "news/world/asia/india"; has(topic, "health") -> "news/health"; else -> "news" }
        val all = news(get("https://feeds.bbci.co.uk/$feed/rss.xml").first); val w = topic?.let(Memory::words).orEmpty()
        val l = if (topic == null || feed != "news") all else all.filter { s -> words(s.title + " " + s.text).any { it in w } }
        return if (l.isEmpty()) "BBC News has nothing about \"$topic\" on its front page now." else l.take(6).joinToString("\n\n") { "• ${it.title}\n${it.date}\n${it.url}" } + "\n\nAll from BBC News. One news site can miss things."
    }

    /** The parts that fit the question best, at most two from one page, so the small AI reads only what matters. */
    fun passages(question: String, sources: List<Source>, max: Int = 6): List<Passage> {
        val w = words(question); val k = key(question); if (w.isEmpty()) return emptyList()
        return sources.flatMap { s ->
            val parts = ArrayList<String>(); var cur = ""
            s.text.split(Regex("(?<=[.!?])\\s+|\\n+")).filter { it.length > 25 && !it.startsWith("==") }.forEach { if (cur.length + it.length > 650 && cur.isNotEmpty()) { parts += cur; cur = "" }; cur = (cur + " " + it.take(650)).trim() }
            if (cur.isNotEmpty()) parts += cur
            if (k.count { it in words(s.title + " " + s.text) } < (k.size + 1) / 2) return@flatMap emptyList()
            val inTitle = words(s.title).count { it in w }
            parts.mapIndexed { i, p -> Passage(s, p) to words(p).count { it in w } * 2 + inTitle * 2 + (if (i == 0) 1 else 0) }.filter { it.second >= minOf(3, w.size * 2) }.sortedByDescending { it.second }.take(2)
        }.sortedByDescending { it.second }.take(max).map { it.first }
    }
    fun prompt(question: String, p: List<Passage>) = "QUESTION: $question\nSOURCES:\n" + p.mapIndexed { i, x -> "[${i + 1}] ${x.source.title}: ${x.text}" }.joinToString("\n")

    private fun nums(s: String) = Regex("\\d+").findAll(s.replace(Regex("(?<=\\d),(?=\\d)"), "")).map { it.value.trimStart('0') }.toSet()
    /** Keeps a line only if its source exists, holds every number in it, and shares most of its words. Then adds the links. */
    fun check(raw: String, p: List<Passage>, question: String = ""): String {
        val order = ArrayList<Source>()
        val lines = raw.lines().flatMap { it.split(Regex("(?<=\\])[.;]?\\s+(?=[A-Z])")) }.map { it.trim().trimStart('-', '•', '*', ' ') }.mapNotNull { l ->
            val refs = Regex("\\[([\\d, ]+)]").findAll(l).flatMap { it.groupValues[1].split(",") }.mapNotNull { n -> n.trim().toIntOrNull()?.let { p.getOrNull(it - 1) } }.toList(); val t = l.replace(Regex("\\s*\\[[\\d, ]+]"), "").trim().trimEnd('.')
            if (refs.isEmpty() || t.length < 12) return@mapNotNull null
            val from = refs.joinToString(" ") { it.source.title + " " + it.text }; val w = words(t); val known = words(from)
            if (!nums(from).containsAll(nums(t)) || w.count { it in known } < w.size * 0.6) return@mapNotNull null
            val marks = refs.map { it.source }.distinct().map { s -> if (s !in order) order += s; order.indexOf(s) + 1 }
            val place = refs.firstNotNullOfOrNull { Regex("\\b(?:in|of) (?:the )?([A-Z][a-z]+(?: [A-Z][a-z]+)*)").find(it.source.title)?.groupValues?.get(1) }?.takeIf { !t.contains(it, true) && !question.contains(it, true) }
            "• $t " + (if (place != null) "(this source is about $place) " else "") + marks.joinToString("") { "[$it]" }
        }.distinct()
        if (lines.isEmpty()) return ""
        return lines.joinToString("\n") + "\n\nSources\n" + order.mapIndexed { i, s -> "[${i + 1}] ${s.title} (${s.site}${if (s.date.isEmpty()) "" else ", " + s.date})\n${s.url}" }.joinToString("\n") + "\n\nI can still misread a source. Open it before you decide anything about money, law or health."
    }

    fun page(html: String, url: String): Source {
        val title = Regex("(?is)<title[^>]*>(.*?)</title>").find(html)?.groupValues?.get(1)?.let(::plain).orEmpty()
        val body = html.replace(Regex("(?is)<(script|style|nav|header|footer|aside|form|noscript|svg|button)\\b[^>]*>.*?</\\1>"), " ")
        val main = Regex("(?is)<(article|main)\\b[^>]*>(.*)</\\1>").find(body)?.groupValues?.get(2)?.takeIf { plain(it).length > 400 } ?: body
        val text = Gmail.html(main).lines().map { it.replace(Regex("\\s+"), " ").trim() }.filter { it.length > 25 }.joinToString("\n")
        return Source(URL(url).host.removePrefix("www."), title.ifEmpty { url }, url, "", text)
    }
    fun trust(host: String) = if (Regex("(^|\\.)(gov|edu|mil|int)$|\\.(gov|ac|edu|nic|res)\\.[a-z]{2}$|(^|\\.)(wikipedia\\.org|bbc\\.com|bbc\\.co\\.uk|reuters\\.com|nature\\.com|developer\\.android\\.com)$").containsMatchIn(host)) "This is a known source."
        else "I do not know this site, so check its claims somewhere else too."
    /** A page from the web, cut into numbered parts from the start. */
    fun pageParts(s: Source): List<Passage> { val out = ArrayList<Passage>(); var cur = ""
        for (l in s.text.lines()) { if (cur.length + l.length > 900 && cur.isNotEmpty()) { out += Passage(s, cur); cur = ""; if (out.size == 5) return out }; cur = (cur + " " + l.take(900)).trim() }
        if (cur.isNotEmpty()) out += Passage(s, cur); return out }
}
