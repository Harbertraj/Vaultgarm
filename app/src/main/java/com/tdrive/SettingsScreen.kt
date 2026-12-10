package com.tdrive

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.Coil
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import kotlinx.coroutines.*
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*

@Composable fun SettingsTab() {
    val c = LocalContext.current; val p = remember { Prefs(c) }; val scope = rememberCoroutineScope()
    var backup by remember { mutableStateOf(false) }
    var enc by remember { mutableStateOf(p.encOn) }; var pass by remember { mutableStateOf(p.encPass) }; var showPass by remember { mutableStateOf(false) }
    var oldPin by remember { mutableStateOf("") }; var newPin by remember { mutableStateOf("") }
    var ver by remember { mutableIntStateOf(0) }; var dlg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var netOpen by remember { mutableStateOf(false) }
    var importFor by remember { mutableStateOf<JSONObject?>(null) }
    val stats = remember(ver) { Cloud.entries(c) }
    val live = stats.filter { !it.inTrash }

    val exp = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) scope.launch {
            val ok = withContext(Dispatchers.IO) { try { c.contentResolver.openOutputStream(uri)!!.use { it.write(Cloud.exportBytes(c)) }; true } catch (_: Exception) { false } }
            toast(c, if (ok) "Index exported" else "Export failed")
        }
    }
    val imp = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val n = withContext(Dispatchers.IO) { try { Cloud.importBytes(c, c.contentResolver.openInputStream(uri)!!.use { it.readBytes() }) } catch (_: Exception) { -1 } }
            toast(c, when { n >= 0 -> "Imported $n new files"; n == -2 -> "Enter your encryption passphrase first, then import again"; else -> "Not a valid TDrive index" })
            ver++
        }
    }
    fun savePass() { p.encPass = pass; if (pass.isBlank()) { enc = false; p.encOn = false }; dlg = null; toast(c, "Passphrase saved") }
    val pkb = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)

    Column(Modifier.imePadding().verticalScroll(rememberScrollState())) {
        Header("Settings", "Cloud, security and appearance")
        HeroCard {
            Text("Your cloud", style = MaterialTheme.typography.labelLarge)
            Text("${live.size} files · ${size(live.sumOf { it.optLong("s") })}", style = MaterialTheme.typography.headlineSmall)
            Text("${live.count { it.encrypted }} encrypted · ${live.count { it.inVault }} in Vault · ${live.count { it.fav }} favourites", style = MaterialTheme.typography.bodyMedium)
            Text("${Cloud.folders(c).size} folders · ${stats.count { it.inTrash }} in trash", style = MaterialTheme.typography.bodyMedium)
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SectionCard("Telegram account", Icons.Rounded.Cloud) {
                TelegramLogin()
            }

            SectionCard("Backup & sync", Icons.Rounded.CloudUpload) {
                Text("Choose file types, folders, schedule, Wi-Fi and battery rules.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button({ backup = true }, Modifier.fillMaxWidth()) { Text("Open backup settings") }
            }

            SectionCard("Connected drives", Icons.Rounded.Dns) {
                val drives = remember(ver, netOpen) { Net.all(c) }
                Text("Sign in to a Google account (Gmail address or phone number) to copy its Drive files and Google Photos into your cloud, filtered by photos, videos, songs or files. Dropbox, FTP, SFTP, SMB and WebDAV are added here too. You sign in on the provider's own page, so TDrive never sees your password.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                drives.forEach { o ->
                    VRow(headlineContent = { Text(o.optString("n"), maxLines = 1) },
                        supportingContent = { Text(Net.label(o.optString("t")), maxLines = 1) },
                        leadingContent = { Icon(Icons.Rounded.Dns, null, tint = MaterialTheme.colorScheme.primary) },
                        trailingContent = { if (o.optString("t") == "gdrive") TextButton({ importFor = o }) { Text("Import") } })
                }
                Button({ netOpen = true }, Modifier.fillMaxWidth()) { Text(if (drives.isEmpty()) "Add a drive" else "Add or manage drives") }
            }

            SectionCard("Appearance", Icons.Rounded.Palette) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("System", "Light", "Dark").forEachIndexed { i, l -> VChip(Look.mode == i, { Look.mode = i; Look.save(c) }, { Text(l) }) }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(Look.accents) { i, (n, col) ->
                        Box(Modifier.size(40.dp).clip(androidx.compose.foundation.shape.CircleShape).background(col).clickable { Look.accent = i; Look.save(c) }, Alignment.Center) {
                            if (Look.accent == i) Icon(Icons.Rounded.Check, n, tint = Color.White)
                        }
                    }
                }
                SwitchRow("AMOLED black (dark mode)", Look.amoled) { Look.amoled = it; Look.save(c) }
                var rb by remember { mutableStateOf(p.sp.getBoolean("ex_rb", true)) }
                SwitchRow("File manager: use Recycle Bin when deleting", rb) { rb = it; p.sp.edit().putBoolean("ex_rb", it).apply() }
                TextButton({ p.sp.edit().putBoolean("onb", false).apply(); toast(c, "Welcome tour shows next time you open the app") }) { Text("Show welcome tour again") }
            }

            SectionCard("Encryption", Icons.Rounded.Shield) {
                Text("Encrypts every upload on your phone with AES-256-GCM before it leaves. Telegram only stores unreadable blobs. The Private Vault always uses this passphrase.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(pass, { pass = it }, Modifier.fillMaxWidth(), label = { Text("Passphrase (8+ characters)") }, singleLine = true,
                    visualTransformation = if (showPass) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = { IconButton({ showPass = !showPass }) { Icon(if (showPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, "Show") } })
                Button({
                    if (pass != p.encPass && p.encPass.isNotBlank() && stats.any { it.encrypted }) dlg = "changePass"
                    else if (pass.isNotBlank() && pass.length < 8) toast(c, "Use at least 8 characters") else savePass()
                }, Modifier.fillMaxWidth()) { Text("Save passphrase") }
                SwitchRow("Encrypt all new uploads", enc) { v -> if (v && p.encPass.length < 8) toast(c, "Save a passphrase first") else { enc = v; p.encOn = v } }
                Text("If you lose this passphrase, encrypted files cannot be recovered by anyone.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }

            SectionCard("Vault PIN", Icons.Rounded.Lock) {
                if (Vault.hasPin(c)) {
                    OutlinedTextField(oldPin, { oldPin = it.filter(Char::isDigit).take(8) }, Modifier.fillMaxWidth(), label = { Text("Current PIN") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = pkb)
                    OutlinedTextField(newPin, { newPin = it.filter(Char::isDigit).take(8) }, Modifier.fillMaxWidth(), label = { Text("New PIN (4–8 digits)") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = pkb)
                    Button({
                        if (!Vault.check(c, oldPin)) toast(c, "Current PIN is wrong")
                        else if (newPin.length < 4) toast(c, "New PIN needs 4–8 digits")
                        else { Vault.setPin(c, newPin); oldPin = ""; newPin = ""; toast(c, "PIN changed") }
                    }, Modifier.fillMaxWidth()) { Text("Change PIN") }
                } else Text("Create your PIN by opening Cloud → Vault.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            SectionCard("Backup of your file list", Icons.Rounded.Backup) {
                Text("Your list of cloud files lives only on this phone. Keep a copy so a new phone can restore it (it is encrypted when a passphrase is set).", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton({ exp.launch(if (p.encPass.isBlank()) "tdrive-index.json" else "tdrive-index.json.enc") }, Modifier.fillMaxWidth()) { Text("Export index to a file") }
                OutlinedButton({ imp.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth()) { Text("Import index from a file") }
                OutlinedButton({
                    if (Tg.setupError(c) != null) toast(c, Tg.setupError(c)!!) else scope.launch {
                        busy = "Sending index to Telegram…"
                        val ok = withContext(Dispatchers.IO) { Tg.sendIndex(c) }
                        busy = null; toast(c, if (ok) "Index sent to your channel" else "Could not send index")
                    }
                }, Modifier.fillMaxWidth()) { Text("Send index to my Telegram channel") }
                Busy(busy)
            }
            Spacer(Modifier.height(8.dp + LocalDockPad.current))
        }
    }

    if (netOpen) NetworkTool { netOpen = false; ver++ }
    importFor?.let { GoogleImportDialog(it) { importFor = null } }
    if (backup) BackupScreen { backup = false; enc = p.encOn; ver++ }
    if (dlg == "changePass") Confirm("Change passphrase?", "Files already encrypted with the old passphrase can only be opened with the old one. Keep it somewhere safe.", "Change", { savePass() }, { dlg = null })
}
