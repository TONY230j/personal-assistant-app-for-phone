package com.dayassistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.work.*
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

/** Downloads one big file. Keeps what it has, and continues from there after any break. */
class Fetcher(private val url: String, private val part: File, private val total: Long, private val stopped: () -> Boolean,
              private val say: (String) -> Unit, private val wait: (Long) -> Unit = Thread::sleep) {
    class Failed(message: String) : IOException(message)

    /** true = the whole file is here, false = you stopped it. */
    fun run(): Boolean {
        var bad = 0
        while (part.length() < total) {
            if (stopped()) return false
            val had = part.length()
            try { once() } catch (e: Failed) { throw e } catch (e: IOException) {
                if (stopped()) return false
                bad = if (part.length() > had) 1 else bad + 1
                if (bad >= 8) throw Failed(explain(e))
                say("${mb(part.length())} of ${mb(total)} MB. Connection broke, trying again... (${explain(e)})")
                wait(minOf(30_000L, 1000L shl bad))
            }
        }
        if (part.length() > total) { part.delete(); throw Failed("The file was the wrong size. Please try again.") }
        return !stopped()
    }

    private fun once() {
        val from = part.length()
        say("${mb(from)} of ${mb(total)} MB. Connecting...")
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 20_000; c.readTimeout = 30_000
            c.setRequestProperty("Accept-Encoding", "identity"); c.setRequestProperty("Range", "bytes=$from-")
            val code = c.responseCode
            if (code == 429 || code >= 500) throw IOException("The server is busy (code $code).")
            if (code != 206 && code != 200) throw Failed("The server refused the download (code $code).")
            RandomAccessFile(part, "rw").use { out ->
                if (code == 200) out.setLength(0) else out.seek(from) // 200 = the server started again from the beginning
                val b = ByteArray(1 shl 18); var shown = System.nanoTime(); var since = out.length()
                c.inputStream.use { s ->
                    while (!stopped()) {
                        val n = s.read(b); if (n < 0) break
                        out.write(b, 0, n)
                        val sec = (System.nanoTime() - shown) / 1e9
                        if (sec >= 1) {
                            val now = out.length(); val speed = (now - since) / sec
                            val left = if (speed > 1000) " About ${maxOf(1, ((total - now) / speed / 60).toInt())} min left." else ""
                            say("${mb(now)} of ${mb(total)} MB (${now * 100 / total}%), ${"%.1f".format(speed / 1e6)} MB per second.$left")
                            shown = System.nanoTime(); since = now
                        }
                    }
                }
            }
            if (!stopped() && part.length() < total) throw IOException("The connection closed early.")
        } finally { c.disconnect() }
    }

    companion object {
        fun mb(b: Long) = b / 1_000_000
        fun explain(e: IOException) = when (e) {
            is UnknownHostException -> "The phone cannot find huggingface.co. Check the internet, a VPN or Private DNS."
            is SocketTimeoutException -> "No answer from the server for 30 seconds."
            is SSLException -> "A secure connection was not possible. Check the phone's date and time, or a VPN."
            else -> if (e.message.orEmpty().contains("ENOSPC")) "The phone storage is full." else e.message ?: "The connection failed."
        }
    }
}

class DownloadWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun getForegroundInfo() = info("Starting...")
    private fun info(t: String): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("download", "AI download", NotificationManager.IMPORTANCE_LOW))
        val n: Notification = NotificationCompat.Builder(applicationContext, "download").setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading the AI").setContentText(t).setOngoing(true).setOnlyAlertOnce(true).build()
        return ForegroundInfo(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val c = applicationContext; val part = Model.part(c)
        runCatching { setForeground(info("Starting...")) } // if the phone refuses this, the download still runs while the app is open
        try {
            if ((c.getExternalFilesDir(null)?.usableSpace ?: 0) < Model.BYTES - part.length() + 300_000_000) { state.value = "Not enough free space. Please free about 3 GB."; return@withContext Result.failure() }
            var last = 0L
            val nm = c.getSystemService(NotificationManager::class.java)
            val ok = Fetcher(Model.URL, part, Model.BYTES, { isStopped }, { t ->
                if (!isStopped) state.value = t
                if (System.currentTimeMillis() - last > 3000) { last = System.currentTimeMillis(); runCatching { nm.notify(2, info(t).notification) } }
            }).run()
            if (!ok) return@withContext Result.retry()
            state.value = "Checking the file..."
            state.value = if (Model.verify(c)) "" else "The file was damaged and was removed. Please download again."
            if (Model.ready(c)) Result.success() else Result.failure()
        } catch (e: IOException) { state.value = "Stopped: ${Fetcher.explain(e)} Tap Download AI to continue from ${Fetcher.mb(part.length())} MB."; Result.failure() }
    }

    companion object {
        val state = MutableStateFlow("")
        const val NAME = "ai-download"
        fun start(c: Context, mobile: Boolean) {
            state.value = if (mobile) "Starting..." else "Waiting for Wi-Fi. To use mobile data, tap Stop and turn on the switch."
            // CONNECTED also covers mobile data; UNMETERED means Wi-Fi without a data limit.
            WorkManager.getInstance(c).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<DownloadWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(if (mobile) NetworkType.CONNECTED else NetworkType.UNMETERED).build()).build())
        }
        fun stop(c: Context) { WorkManager.getInstance(c).cancelUniqueWork(NAME); state.value = "Stopped. What is downloaded is kept." }

        /** Uses a file you downloaded yourself, for example with Chrome. */
        suspend fun import(c: Context, uri: Uri) = withContext(Dispatchers.IO) {
            stop(c); val part = Model.part(c)
            try {
                var n = 0L; var next = 0L
                part.outputStream().use { o -> (c.contentResolver.openInputStream(uri) ?: throw IOException("The file could not be opened.")).use { i ->
                    val b = ByteArray(1 shl 20)
                    while (true) { val r = i.read(b); if (r < 0) break; o.write(b, 0, r); n += r; if (n > Model.BYTES) break; if (n >= next) { state.value = "Copying ${Fetcher.mb(n)} of ${Fetcher.mb(Model.BYTES)} MB..."; next = n + 50_000_000 } }
                } }
                state.value = "Checking the file..."
                state.value = if (Model.verify(c)) "" else { part.delete(); "That is not the right file, or its download was not complete." }
            } catch (e: Exception) { part.delete(); state.value = "The file could not be copied: ${e.message}" }
        }
    }
}
