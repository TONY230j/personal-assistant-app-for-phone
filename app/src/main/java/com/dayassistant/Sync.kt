package com.dayassistant

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.*
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import javax.mail.AuthenticationFailedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

object Sync {
    val status = MutableStateFlow("")
    val changed = MutableStateFlow(0)
    private val lock = Mutex()
    /** Waits for a running update, and stops a new one from starting meanwhile. */
    suspend fun <T> alone(f: () -> T): T = lock.withLock { f() }

    /** Reads new mail and sorts it. Each mail is saved at once, so a stop in the middle loses nothing. Returns true if it worked. */
    suspend fun run(c: Context, limit: Int = 40): Boolean = withContext(Dispatchers.IO) {
        if (!lock.tryLock()) return@withContext false
        try {
            val login = Login(c)
            val email = login.email; val pass = runCatching { login.password() }.getOrNull()
            if (!Model.ready(c)) { status.value = "Download the AI in Setup first."; return@withContext false }
            Store(c).use { db ->
                val chats = Chats.group(db.pending())
                if (chats.isEmpty() && (email == null || pass == null) && !WhatsApp.allowed(c) && !ScreenReader.allowed(c)) { status.value = "Connect Gmail or WhatsApp in Setup first."; return@withContext false }
                db.forgetOld(LocalDateTime.now()); db.recheck()
                // A Gmail problem must not stop WhatsApp, and the other way round.
                var gmailError: String? = null
                val (mails, more) = if (email == null || pass == null) emptyList<Incoming>() to 0 else {
                    status.value = "Reading Gmail..."
                    try { Gmail.fetch(email, pass, 3, limit, progress = { i, n -> status.value = "Reading mail $i of $n..." }, known = db::has) }
                    catch (e: AuthenticationFailedException) { gmailError = "Gmail refused the login. Connect it again in Setup."; emptyList<Incoming>() to 0 }
                    catch (e: Exception) { gmailError = "Gmail could not be reached."; emptyList<Incoming>() to 0 }
                }
                var failed = 0; val facts = db.facts()
                val work = chats.map { it.first to it.second } + mails.map { it to emptyList<ChatMessage>() }
                val t0 = System.currentTimeMillis(); var asked = 0
                work.forEachIndexed { i, (m, used) ->
                    yield() // lets the background time limit stop cleanly between messages
                    status.value = "Sorting ${i + 1} of ${work.size}..."
                    val (learned, trusted) = db.learned(m.address); val space = learned ?: Memory.space(m.sender, facts)
                    // The AI is skipped where its answer would change nothing: senders you ignore, and scams.
                    val raw = if (space == Space.IGNORE || Rules.dangerIn(m) != null || Memory.smallTalk(m)) "SPACE: IGNORE\nACTION: NO" else {
                        asked++
                        try { Brain.use(c) { it.ask(m) } } catch (e: CancellationException) { throw e } catch (e: Exception) { failed++; "" } // an empty answer goes to "Ask you", never hidden
                    }
                    Chats.finished(used)?.let { db.maybeFinished(m.address, it) }
                    db.save(m, Rules.decide(m, raw, space, trusted, db.refused(m.address)), used, Rules.summary(m, raw)); changed.value++
                }
                val each = if (asked > 0) " ${"%.1f".format((System.currentTimeMillis() - t0) / 1000.0 / asked)} seconds each." else ""
                status.value = "Updated ${LocalTime.now().withSecond(0).withNano(0)}. ${mails.size} mails and ${chats.size} chats read.$each" +
                    (if (more > 0) " $more older mails are still waiting; update again." else "") + (if (failed > 0) " The AI failed on $failed." else "") + (gmailError?.let { " $it" } ?: "")
                gmailError == null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            status.value = "Update failed: ${e.message ?: e.javaClass.simpleName}"; false
        } finally { changed.value++; lock.unlock() }
    }
}

/** Morning brief at 7:30 and evening check at 18:30. */
class BriefWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        val ok = try { withTimeoutOrNull(8 * 60_000L) { Sync.run(applicationContext) } ?: false } finally { schedule(applicationContext) }
        withContext(Dispatchers.IO) { Backup.daily(applicationContext); runCatching { Link.push(applicationContext) } }
        notifyBrief(applicationContext, ok)
        return Result.success()
    }

    companion object {
        private val times = listOf(LocalTime.of(7, 30), LocalTime.of(18, 30))

        fun next(now: LocalDateTime): LocalDateTime =
            times.map { now.toLocalDate().atTime(it) }.firstOrNull { it.isAfter(now.plusMinutes(1)) } ?: now.toLocalDate().plusDays(1).atTime(times[0])

        fun schedule(c: Context) {
            val now = LocalDateTime.now(); val at = next(now)
            // The time is part of the name, so a running job never cancels itself when it books the next one.
            WorkManager.getInstance(c).enqueueUniqueWork("brief-${at.toLocalTime()}", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<BriefWorker>().setInitialDelay(Duration.between(now, at)).build())
        }

        fun briefText(tasks: List<Task>, now: LocalDateTime, synced: Boolean, invoices: List<Invoice> = emptyList(), posts: List<Post> = emptyList(), tomorrow: List<String> = emptyList()): Pair<String, String> {
            val open = Planner.order(tasks); val ask = tasks.count { it.ask && !it.later }; val wait = tasks.count { it.later }
            val today = open.filter { it.urgent || (it.due != null && it.due.toLocalDate() <= now.toLocalDate()) }
            val title = if (today.isEmpty()) "Nothing due today" else "${today.size} due or urgent today"
            val body = (today.ifEmpty { open }.take(6).groupBy { it.space }.toSortedMap().map { (sp, l) -> "${sp.label}: " + l.joinToString("; ") { it.title } } +
                invoices.filter { it.paid == null && it.due != null && it.due <= now.toLocalDate() }.sortedBy { it.due }.take(4).map { "Freelancing: " + Money.line(it, now.toLocalDate()) } +
                posts.filter { it.stage != Stage.POSTED && it.date != null && it.date <= now.toLocalDate() }.take(3).map { "Content: post \"${it.title}\" (${it.stage.label})" } +
                (if (tomorrow.isEmpty()) emptyList() else listOf("Tomorrow: " + tomorrow.take(4).joinToString("; "))) +
                listOfNotNull(if (ask > 0) "$ask need your yes or no" else null, if (wait > 0) "$wait waiting in Tasks > To decide" else null, if (!synced) "Messages could not be fully updated, so this list may be old." else null))
            return title to body.joinToString("\n").ifEmpty { "No open tasks." }
        }

        fun notifyBrief(c: Context, synced: Boolean) {
            val now = LocalDateTime.now()
            val (title, body) = Store(c).use { db -> val t = db.tasks()
                val next = if (now.hour < 15) emptyList() else Ahead.days(t, (0L..1L).map { PhoneCalendar.day(c, now.toLocalDate().plusDays(it)) }, now, db.times()).first[1].let { d -> d.busy.map { it.title } + d.slots.map { it.task.title } }
                briefText(t, now, synced, db.invoices(), db.posts(), next) }
            show(c, 1, title, body)
        }

        fun show(c: Context, id: Int, title: String, body: String) {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("brief", "Daily brief", NotificationManager.IMPORTANCE_HIGH))
            if (!nm.areNotificationsEnabled()) return
            nm.notify(id, NotificationCompat.Builder(c, "brief").setSmallIcon(android.R.drawable.ic_menu_agenda).setContentTitle(title)
                .setContentText(body.lineSequence().first()).setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build())
        }
    }
}
