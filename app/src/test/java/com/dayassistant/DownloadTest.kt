package com.dayassistant

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class DownloadTest {
    private val data = ByteArray(3_000_000) { (it * 31 / 7).toByte() }
    private fun with(code: Int = 0, ranges: Boolean = true, cut: Int = 700_000, f: (String, File, MutableList<String>) -> Unit) {
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>()); val s = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) { while (!s.isClosed) runCatching { s.accept().use { x ->
            val head = generateSequence(x.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList(); val o = x.getOutputStream()
            if (head[0].contains("/go")) { o.write("HTTP/1.1 302 Found\r\nLocation: /file\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@use }
            val r = head.first { it.startsWith("Range:", true) }.substringAfter(":").trim(); asked += r
            if (code != 0) { o.write("HTTP/1.1 $code X\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@use }
            val from = if (ranges) r.removePrefix("bytes=").removeSuffix("-").toInt() else 0
            o.write("HTTP/1.1 ${if (ranges) 206 else 200} OK\r\nContent-Length: ${data.size - from}\r\nConnection: close\r\n\r\n".toByteArray())
            o.write(data, from, minOf(cut, data.size - from)); o.flush() // breaks off early
        } } }
        val p = File.createTempFile("part", null).apply { delete() }
        try { f("http://127.0.0.1:${s.localPort}/go", p, asked) } finally { s.close(); p.delete() }
    }
    private fun get(u: String, p: File, stop: () -> Boolean = { false }) = Fetcher(u, p, data.size.toLong(), stop, {}, {}).run()

    @Test fun continuesAfterEveryBreak() = with { u, p, asked -> assertTrue(get(u, p)); assertArrayEquals(data, p.readBytes()); assertTrue(asked.size >= 5); assertEquals("bytes=0-", asked[0]) }
    @Test fun continuesAfterStop() = with { u, p, _ -> assertFalse(get(u, p) { p.length() > 1_000_000 }); assertTrue(p.length() in 1..data.size); assertTrue(get(u, p)); assertArrayEquals(data, p.readBytes()) }
    @Test fun serverWithoutResume() = with(ranges = false, cut = Int.MAX_VALUE) { u, p, _ -> p.writeBytes(ByteArray(500)); assertTrue(get(u, p)); assertArrayEquals(data, p.readBytes()) }
    @Test fun refusedSaysWhy() = with(code = 403) { u, p, _ -> assertTrue(assertThrows(Fetcher.Failed::class.java) { get(u, p) }.message!!.contains("403")) }
    @Test fun givesUpWithReasonAndDoesNotLoopForever() = with(code = 503) { u, p, asked -> assertThrows(Fetcher.Failed::class.java) { get(u, p) }; assertEquals(8, asked.size) }
    /** The real file on the real server: starts, stops, continues. */
    @Test fun realServer() {
        val p = File.createTempFile("real", null).apply { delete() }; val said = mutableListOf<String>()
        try {
            for (goal in listOf(60_000_000L, 120_000_000L)) { Fetcher(Model.URL, p, Model.BYTES, { p.length() >= goal }, { said += it }).run(); assertTrue(p.length() >= goal) }
            println(said.takeLast(3))
            val real = File(System.getenv("DAY_MODEL") ?: "model.litertlm")
            if (real.exists()) real.inputStream().buffered().use { a -> p.inputStream().buffered().use { b -> repeat(120) { assertArrayEquals(a.readNBytes(1_000_000), b.readNBytes(1_000_000)) } } }
        } finally { p.delete() }
    }
}
