package com.dayassistant

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun qr(text: String): Bitmap { val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0); return Bitmap.createBitmap(IntArray(m.width * m.height) { if (m[it % m.width, it / m.width]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }, m.width, m.height, Bitmap.Config.ARGB_8888) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LinkCard(box: CodeBox? = null, wire: Wire = remember { Wire() }) {
    val c = LocalContext.current; val app = c.applicationContext; val b = remember { box ?: Link.box(app) }; val p = remember { Link.prefs(app) }; val scope = rememberCoroutineScope()
    var s by remember { mutableStateOf(runCatching { Link.state(b) }.getOrNull()) }; var busy by remember { mutableStateOf(false) }; var note by remember { mutableStateOf("") }; var bad by remember { mutableStateOf(false) }
    var renew by remember { mutableStateOf(false) }; var typed by remember { mutableStateOf("") }; var name by remember { mutableStateOf("") }; var shown by remember { mutableStateOf<Device?>(null) }; var drop by remember { mutableStateOf<Device?>(null) }; var off by remember { mutableStateOf(false) }
    fun work(f: () -> String) { if (busy) return; busy = true; bad = false; note = "Working..."; scope.launch {
        note = try { withContext(Dispatchers.IO) { f() } } catch (e: CancellationException) { throw e } catch (e: Exception) { bad = true; e.message ?: "That did not work." }
        s = runCatching { Link.state(b) }.getOrNull(); p.edit().putBoolean("on", s != null).apply(); busy = false } }
    fun go(i: Intent) { runCatching { c.startActivity(i) }.onFailure { bad = true; note = "The phone could not open that." } }
    val fmt = remember { DateTimeFormatter.ofPattern("EEE d MMM, h:mm a", Locale.ENGLISH) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val x = s; val d = shown
        if (x == null || renew) {
            if (x == null) Text("This keeps a locked copy of your tasks, plan, clients, invoices, content and memory in your own free GitHub account. Mails, WhatsApp messages and passwords are never sent.")
            Text("Step 1. Tap Make a GitHub key and sign in. Leave only gist ticked, set Expiration to No expiration, and tap Generate token. Then copy the key.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton({ go(Intent(Intent.ACTION_VIEW, Uri.parse(Link.NEWKEY))) }) { Text("Make a GitHub key") }
            Text("Step 2. Paste the key here. This key cannot open your repositories. Never send it to anyone.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(typed, { typed = it }, Modifier.fillMaxWidth(), label = { Text("GitHub key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button({ val t = typed; work { Link.connect(b, t, wire); typed = ""; renew = false; "Connected. Now link a device." } }, enabled = !busy && typed.isNotBlank()) { Text("Connect") }
                if (x != null) TextButton({ typed = ""; renew = false; note = "" }) { Text("Cancel") } }
        } else if (d != null) {
            Text("Link ${d.name}", fontWeight = FontWeight.Medium)
            Text("Phone or tablet: scan this with its camera and open the page."); val q = remember(d.code) { qr(Link.link(x.login, d)).asImageBitmap() }
            Image(q, "Link code", Modifier.size(240.dp).align(Alignment.CenterHorizontally), filterQuality = FilterQuality.None)
            Text("Computer: tap Send page address, open it on the computer, and type this code there."); SelectionContainer { Text(d.code, style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace) }
            Text("Anyone with this code can see your shared data. Do not send the code or a picture of it to anyone.", style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button({ shown = null }) { Text("Finished") }
                OutlinedButton({ go(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, Link.address(x.login, d)), null)) }) { Text("Send page address") } }
        } else {
            Text("Connected to GitHub: ${x.login}")
            x.devices.filter { !it.gone }.forEach { v -> Row(verticalAlignment = Alignment.CenterVertically) { Text(v.name, Modifier.weight(1f), fontWeight = FontWeight.Medium); TextButton({ shown = v }, enabled = v.gist.isNotEmpty()) { Text("Show code") }; TextButton({ drop = v }, enabled = !busy) { Text("Remove") } } }
            if (x.devices.any { it.gone }) Text("A removed device's online copy is not deleted yet. Tap Send now when you have internet.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name, for example My laptop") }, singleLine = true)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ val n = name; name = ""; work { val v = Link.add(b, n, LocalDateTime.now()); Link.push(app, b, wire); shown = Link.state(b)?.devices?.find { it.code == v.code }; "" } }, enabled = !busy) { Text("Link a device") }
                OutlinedButton({ work { Link.push(app, b, wire, force = true); "Sent." } }, enabled = !busy) { Text("Send now") }; TextButton({ renew = true; note = "" }, enabled = !busy) { Text("New key") }; TextButton({ off = true }, enabled = !busy) { Text("Disconnect") } }
            val last = if (busy) null else p.getString("last", null)?.let(LocalDateTime::parse); if (last != null) Text("Last sent: ${last.format(fmt)}. The app sends changes about every 10 minutes while you use it, and at about 7:30 am and 6:30 pm. Other devices can show them up to 5 minutes later.", style = MaterialTheme.typography.bodySmall)
            if (!busy && !bad) p.getString("error", null)?.let { Text("Last try failed: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
        if (note.isNotEmpty()) Text(note, color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    }
    drop?.let { v -> AlertDialog({ drop = null }, { TextButton({ drop = null; work { Link.remove(b, v); Link.push(app, b, wire); "${v.name} was removed and its online copy is deleted." } }) { Text("Remove") } }, dismissButton = { TextButton({ drop = null }) { Text("Keep") } }, title = { Text("Remove ${v.name}?") },
        text = { Text("Its online copy is deleted from GitHub now, and can take about 5 minutes to disappear. The device forgets its own saved copy the next time it opens the page with internet. Until then, the last copy can still be read there.") }) }
    if (off) AlertDialog({ off = false }, { TextButton({ off = false; work { Link.disconnect(app, b, wire); "Disconnected. All online copies are deleted." } }) { Text("Disconnect") } }, dismissButton = { TextButton({ off = false }) { Text("Keep") } }, title = { Text("Disconnect all devices?") }, text = { Text("All online copies are deleted. Then also delete the key on GitHub. Nothing on this phone is deleted.") })
}
