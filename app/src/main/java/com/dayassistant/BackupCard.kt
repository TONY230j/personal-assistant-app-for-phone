package com.dayassistant

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BackupCard(box: CodeBox? = null) {
    val c = LocalContext.current.applicationContext; val codes = remember { box ?: PhoneCodeBox(c) }; val scope = rememberCoroutineScope(); val p = remember { Backup.prefs(c) }
    var code by remember { mutableStateOf(runCatching { codes.get() }.getOrNull()) }; var fresh by remember { mutableStateOf<String?>(null) }; var typed by remember { mutableStateOf("") }; var show by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }; var bad by remember { mutableStateOf(false) }; var busy by remember { mutableStateOf(false) }; var tick by remember { mutableIntStateOf(0) }
    var file by remember { mutableStateOf<ByteArray?>(null) }; var found by remember { mutableStateOf<JSONObject?>(null) }
    fun work(f: suspend () -> String) { if (busy) return; busy = true; bad = false; note = "Working..."; scope.launch {
        note = try { withContext(Dispatchers.IO) { f() } } catch (e: CancellationException) { throw e } catch (e: Exception) { bad = true; e.message ?: "That did not work." }
        busy = false; tick++; Sync.changed.value++ } }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(Backup.TYPE)) { u -> val k = code; if (u != null && k != null) work { Backup.save(c, u, k) } }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> if (u != null) work {
        c.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        p.edit().putString("folder", u.toString()).remove("auto").commit(); Backup.daily(c, codes); p.getString("error", null)?.let { throw java.io.IOException("The daily backup failed: $it.") }; "Daily backup is on. The first copy is saved and checked." } }
    val opener = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) work { file = Backup.load(c, u); typed = ""; "" } }
    val fmt = remember { DateTimeFormatter.ofPattern("EEE d MMM, h:mm a", Locale.ENGLISH) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val f = fresh
        if (f != null) {
            Text("This is your recovery code. Write it on paper, or keep it in a password app. Without it nobody can open your backup, not even me.")
            SelectionContainer { Text(f, style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Monospace) }
            OutlinedTextField(typed, { typed = it }, Modifier.fillMaxWidth(), label = { Text("Type the last 4 letters to show you saved it") }, singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ try { codes.set(f); code = f; fresh = null; typed = ""; note = "Now save your first backup."; bad = false } catch (e: Exception) { bad = true; note = "The phone could not keep the code: ${e.message}" } }, enabled = Lock.tidy(typed) == f.takeLast(4)) { Text("I saved it") }
                TextButton({ fresh = null; typed = "" }) { Text("Cancel") } }
        } else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (code == null) Button({ fresh = Lock.newCode(); note = "" }, enabled = !busy) { Text("Set up backup") }
            else { Button({ runCatching { saver.launch(Backup.name(LocalDate.now())) }.onFailure { bad = true; note = "This phone has no file picker." } }, enabled = !busy) { Text("Back up now") }
                OutlinedButton({ runCatching { folder.launch(null) } }, enabled = !busy) { Text(if (tick >= 0 && p.getString("folder", null) == null) "Daily backup" else "Change daily folder") } }
            OutlinedButton({ runCatching { opener.launch(arrayOf("*/*")) } }, enabled = !busy) { Text("Restore") }
            if (tick >= 0 && Backup.canUndo(c)) OutlinedButton({ work { Backup.undo(c); "The restore was undone. Your earlier data is back." } }, enabled = !busy) { Text("Undo restore") }
        }
        if (file != null) {
            Text("Type the recovery code of this backup.")
            OutlinedTextField(typed, { typed = it }, Modifier.fillMaxWidth(), label = { Text("Recovery code") }, singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button({ val b = file!!; val t = typed; work { found = Backup.read(b, t); "" } }, enabled = !busy && typed.isNotBlank()) { Text("Open backup") }; TextButton({ file = null; typed = ""; note = "" }) { Text("Cancel") } }
        }
        if (note.isNotEmpty()) Text(note, color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        val last = if (tick >= 0) p.getString("last", null)?.let(LocalDateTime::parse) else null
        Text((if (last == null) "No backup made on this phone yet." else "Last backup: ${last.format(fmt)}.") + if (code != null && p.getString("folder", null) != null) " Daily backup is on; the last 7 are kept." else "", style = MaterialTheme.typography.bodySmall)
        Text("A copy only on this phone does not help if the phone is lost. For \"Back up now\", choose Google Drive in the file list.", style = MaterialTheme.typography.bodySmall)
        if (code != null && fresh == null) { TextButton({ show = !show }) { Text(if (show) "Hide recovery code" else "Show recovery code") }; if (show) SelectionContainer { Text(code!!, fontFamily = FontFamily.Monospace) } }
    }
    found?.let { j -> AlertDialog({ found = null }, { TextButton({ found = null; val t = typed; work { Backup.restore(c, j); if (code == null) runCatching { codes.set(t); code = t }; file = null; typed = ""; "Restored. Reminders are set again. Connect Gmail and download the AI if this is a new phone." } }) { Text("Replace") } },
        dismissButton = { TextButton({ found = null }) { Text("Cancel") } }, title = { Text("Replace everything in this app with this backup?") }, text = { Text(Backup.about(j) + "\n\nWhat is in the app now will be replaced, not mixed. You can undo this.") }) }
}
