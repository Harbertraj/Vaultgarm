package com.tdrive

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

private val kindLabels = listOf("Photos", "Videos", "Music & audio", "Documents", "Archives (ZIP, RAR…)", "Apps (APK)", "Other files")
private val kindIcons = listOf(Icons.Rounded.Image, Icons.Rounded.Videocam, Icons.Rounded.MusicNote, Icons.Rounded.Description,
    Icons.Rounded.FolderZip, Icons.Rounded.Android, Icons.Rounded.InsertDriveFile)

/** Shown once, so nothing is ever uploaded without the user saying yes. */
@Composable fun BackupAsk(onSetUp: () -> Unit, onLater: () -> Unit) {
    AlertDialog(
        onDismissRequest = onLater,
        icon = { Icon(Icons.Rounded.CloudUpload, null) },
        title = { Text("Back up your files?") },
        text = { Text("Choose what to copy to your private Telegram channel: photos, videos, music, documents or whole folders. Nothing is uploaded unless you say so.") },
        confirmButton = { Button(onSetUp) { Text("Choose what to back up") } },
        dismissButton = { TextButton(onLater) { Text("Not now") } }
    )
}

@Composable fun BackupScreen(onClose: () -> Unit) {
    val c = LocalContext.current
    val cfg = remember { BackupConfig(c) }
    var auto by remember { mutableStateOf(cfg.auto) }
    var kinds by remember { mutableStateOf(cfg.kinds) }
    var folders by remember { mutableStateOf(cfg.folders) }
    var skipped by remember { mutableStateOf(cfg.skipped) }
    var wifi by remember { mutableStateOf(cfg.wifiOnly) }
    var charging by remember { mutableStateOf(cfg.charging) }
    var battery by remember { mutableStateOf(cfg.batteryOk) }
    var hours by remember { mutableIntStateOf(cfg.hours) }
    var maxMb by remember { mutableIntStateOf(cfg.maxMb) }
    var newOnly by remember { mutableStateOf(cfg.since > 0) }
    var hidden by remember { mutableStateOf(cfg.hidden) }
    var encrypt by remember { mutableStateOf(Prefs(c).encOn) }
    var pickFolder by remember { mutableStateOf(false) }
    var showDevice by remember { mutableStateOf(false) }
    var granted by remember { mutableStateOf(hasAllFiles(c)) }
    var changed by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1000); granted = hasAllFiles(c) } }

    val manager = remember { WorkManager.getInstance(c) }
    val manual by remember { manager.getWorkInfosForUniqueWorkFlow("bk") }.collectAsState(emptyList())
    val picked by remember { manager.getWorkInfosForUniqueWorkFlow("bkq") }.collectAsState(emptyList())
    val periodic by remember { manager.getWorkInfosForUniqueWorkFlow("auto") }.collectAsState(emptyList())
    val running = (manual + picked + periodic).firstOrNull { it.state == WorkInfo.State.RUNNING }
    val queued = (manual + picked).filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
    val waiting = running == null && queued.isNotEmpty()
    val retrying = queued.any { it.runAttemptCount > 0 }

    val pending by produceState<List<Media>?>(null, changed, running?.state, granted) {
        value = withContext(Dispatchers.IO) { BackupScan.pending(c) }
    }
    val deviceFolders by produceState(emptyList<BackupScan.DeviceFolder>(), kinds) {
        value = withContext(Dispatchers.IO) { BackupScan.deviceFolders(c) }
    }

    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun askNotify() { if (Build.VERSION.SDK_INT >= 33) notify.launch(Manifest.permission.POST_NOTIFICATIONS) }
    var pickFiles by remember { mutableStateOf(false) }
    /** Files chosen in the in-app picker are queued and uploaded in the background, one by one. */
    fun queuePicked(items: List<Picked>) {
        val err = Tg.setupError(c)
        if (err != null) { toast(c, err); return }
        cfg.queue = cfg.queue + items.map { it.media.uri.toString() }
        backupQueue(c)
        toast(c, "${items.size} file(s) queued")
    }

    fun reschedule() { scheduleAuto(c); changed++ }

    FullDialog("Backup & sync", onClose) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {

            HeroCard(inset = 0.dp) {
                val count = pending
                Text(
                    when {
                        running != null -> "Backing up…"
                        waiting && retrying -> "Upload failed, will retry"
                        waiting -> if (wifi) "Waiting for Wi-Fi" else "Waiting for network"
                        count == null -> "Checking your files…"
                        count.isEmpty() -> "Everything selected is backed up"
                        else -> "${count.size} files ready to back up"
                    }, style = MaterialTheme.typography.headlineSmall
                )
                if (running != null) {
                    val total = running.progress.getInt("total", 0)
                    val done = running.progress.getInt("done", 0)
                    if (total > 0) {
                        Text("${done + 1} of $total · ${running.progress.getString("name") ?: ""}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        LinearProgressIndicator(progress = { done / total.toFloat() }, Modifier.fillMaxWidth().padding(top = 8.dp))
                    } else LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                } else if (!count.isNullOrEmpty()) Text(size(count.sumOf { it.size }))
                Spacer(Modifier.height(14.dp))
                if (running != null || waiting) HeroButton("Stop after current file", Icons.Rounded.Stop) { stopBackup(c) }
                else HeroButton("Back up now", Icons.Rounded.CloudUpload) {
                    val err = Tg.setupError(c)
                    if (err != null) toast(c, err) else { askNotify(); backupNow(c) }
                }
            }

            Tg.setupError(c)?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            SectionCard("Automatic backup", Icons.Rounded.Sync) {
                SwitchRow("Back up automatically", auto) { v ->
                    val err = Tg.setupError(c)
                    if (v && err != null) toast(c, err) else {
                        auto = v; cfg.auto = v; cfg.asked = true
                        if (v) askNotify()
                        reschedule()
                    }
                }
                if (auto) {
                    Text("How often", style = MaterialTheme.typography.labelLarge)
                    Choices(listOf(1 to "Hourly", 6 to "6 hours", 12 to "12 hours", 24 to "Daily", 168 to "Weekly"), hours) { hours = it; cfg.hours = it; reschedule() }
                    SwitchRow("Only while charging", charging) { charging = it; cfg.charging = it; reschedule() }
                    SwitchRow("Pause when battery is low", battery) { battery = it; cfg.batteryOk = it; reschedule() }
                }
                SwitchRow("Wi-Fi only (no mobile data)", wifi) {
                    wifi = it; cfg.wifiOnly = it; reschedule()
                    // a waiting backup still carries the old network rule
                    if (waiting) { backupNow(c); if (cfg.queue.isNotEmpty()) { WorkManager.getInstance(c).cancelUniqueWork("bkq"); backupQueue(c) } }
                }
            }

            SectionCard("What to back up", Icons.Rounded.Checklist) {
                kindLabels.forEachIndexed { i, label ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(kindIcons[i], null, tint = MaterialTheme.colorScheme.primary)
                        Text(label, Modifier.weight(1f).padding(horizontal = 12.dp))
                        Switch(i in kinds, { on -> kinds = if (on) kinds + i else kinds - i; cfg.kinds = kinds; changed++ })
                    }
                }
                if (!granted && (kinds.any { it >= 3 } || folders.isNotEmpty()))
                    Text("Documents, archives, APKs, other files and folders need “All files access”. Allow it from the Files tab.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                if (deviceFolders.isNotEmpty()) {
                    val off = deviceFolders.count { it.path in skipped }
                    TextButton({ showDevice = !showDevice }) {
                        Text("Device folders · ${deviceFolders.size - off} of ${deviceFolders.size} on")
                        Icon(if (showDevice) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                    }
                    if (showDevice) deviceFolders.forEach { d ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("${File(d.path).name} · ${d.count}", maxLines = 1)
                                Text(d.path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Switch(d.path !in skipped, { on -> skipped = if (on) skipped - d.path else skipped + d.path; cfg.skipped = skipped; changed++ })
                        }
                    }
                }
            }

            SectionCard("Folders and single files", Icons.Rounded.FolderOpen) {
                Text("Chosen folders are backed up completely, including every file type inside them.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                folders.sorted().forEach { f ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(File(f).name, maxLines = 1)
                            Text(f, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton({ folders = folders - f; cfg.folders = folders; changed++ }) { Icon(Icons.Rounded.Close, "Remove folder") }
                    }
                }
                OutlinedButton({ if (granted) pickFolder = true else toast(c, "Allow “All files access” from the Files tab first") }, Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.CreateNewFolder, null); Text("  Add a folder")
                }
                OutlinedButton({ pickFiles = true }, Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.UploadFile, null); Text("  Pick files and upload")
                }
            }

            SectionCard("More options", Icons.Rounded.Tune) {
                Text("Skip files larger than", style = MaterialTheme.typography.labelLarge)
                Choices(listOf(0 to "No limit", 100 to "100 MB", 500 to "500 MB", 2000 to "2 GB"), maxMb) { maxMb = it; cfg.maxMb = it; changed++ }
                SwitchRow("Only files added from now on", newOnly) { newOnly = it; cfg.since = if (it) System.currentTimeMillis() else 0L; changed++ }
                SwitchRow("Include hidden files in folders", hidden) { hidden = it; cfg.hidden = it; changed++ }
                SwitchRow("Encrypt before upload", encrypt) {
                    if (it && Prefs(c).encPass.length < 8) toast(c, "Save a passphrase in Settings first")
                    else { encrypt = it; Prefs(c).encOn = it }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (pickFiles) FilePicker(title = "Pick files to back up", actionLabel = "Back up", onClose = { pickFiles = false }) { items -> pickFiles = false; queuePicked(items) }
    if (pickFolder) FolderPicker("Back up folder", "", storageRoots(c), { dir ->
        pickFolder = false; folders = folders + dir.path; cfg.folders = folders; changed++
    }, { pickFolder = false })
}

@Composable private fun Choices(options: List<Pair<Int, String>>, selected: Int, onPick: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, label) -> VChip(selected == value, { onPick(value) }, { Text(label) }) }
    }
}
