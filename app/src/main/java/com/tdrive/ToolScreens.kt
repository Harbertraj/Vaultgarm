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

import android.content.pm.PackageManager
import android.provider.Settings
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.core.content.FileProvider
import org.json.JSONArray
import java.io.File

import android.content.pm.ApplicationInfo
import android.provider.OpenableColumns

private val kindColors = listOf(Color(0xFF00C2B8), Color(0xFF5B6CFF), Color(0xFFFF5C7A), Color(0xFFFFB300), Color(0xFF9C6BFF), Color(0xFF4CAF50), Color(0xFF8D9BB8))

@Composable fun ToolChips(labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(labels) { i, l -> VChip(selected == i, { onPick(i) }, { Text(l) }) }
    }
}

@Composable fun SearchTool(root: File, onOpen: (File) -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var q by remember { mutableStateOf("") }; var type by remember { mutableIntStateOf(0) }
    var minI by remember { mutableIntStateOf(0) }; var ageI by remember { mutableIntStateOf(0) }
    var res by remember { mutableStateOf<List<File>?>(null) }; var running by remember { mutableStateOf(false) }
    val mins = listOf(0L, 1_000_000L, 10_000_000L, 100_000_000L); val ages = listOf(0L, 1L, 7L, 30L)
    val df = remember { SimpleDateFormat("d MMM yyyy", Locale.getDefault()) }
    fun run() {
        scope.launch {
            running = true
            res = withContext(Dispatchers.IO) {
                val cutoff = if (ages[ageI] == 0L) 0L else System.currentTimeMillis() - ages[ageI] * 24L * 3600 * 1000
                root.walkTopDown().onEnter { it.canRead() }.filter { f ->
                    ensureActive()
                    f != root && (q.isBlank() || f.name.contains(q, true)) &&
                        (type == 0 || (f.isFile && FType.kind(f) == type - 1)) &&
                        (mins[minI] == 0L || (f.isFile && f.length() >= mins[minI])) &&
                        (cutoff == 0L || f.lastModified() >= cutoff)
                }.take(500).toList()
            }
            running = false
        }
    }
    FullDialog("Search in ${root.name.ifEmpty { "storage" }}", onClose) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(q, { q = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text("File or folder name") }, shape = RoundedCornerShape(28.dp))
                IconButton({ run() }) { Icon(Icons.Rounded.Search, "Search") }
            }
            ToolChips(listOf("Any type") + FType.names, type) { type = it }
            Spacer(Modifier.height(4.dp))
            ToolChips(listOf("Any size", "> 1 MB", "> 10 MB", "> 100 MB"), minI) { minI = it }
            Spacer(Modifier.height(4.dp))
            ToolChips(listOf("Any date", "Today", "7 days", "30 days"), ageI) { ageI = it }
            if (running) LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
            val r = res
            if (r != null) {
                Text("${r.size}${if (r.size == 500) "+" else ""} results", Modifier.padding(16.dp, 10.dp, 16.dp, 2.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyColumn { items(r, key = { it.path }) { f ->
                    VRow(modifier = Modifier.clickable { onOpen(f) },                        headlineContent = { Text(f.name, maxLines = 1) },
                        supportingContent = { Text("${f.parent} · ${if (f.isFile) size(f.length()) + " · " else ""}${df.format(Date(f.lastModified()))}", maxLines = 1) },
                        leadingContent = { FileGlyph(f, f.isDirectory, 44) })
                } }
            }
        }
    }
}

class Scan(val bytes: LongArray, val top: List<Pair<File, Long>>, val files: Int)

@Composable fun AnalyzerTool(root: File, onOpen: (File) -> Unit, onClose: () -> Unit) {
    val scan by produceState<Scan?>(null, root) {
        value = withContext(Dispatchers.IO) {
            val bytes = LongArray(7); val heap = ArrayList<Pair<File, Long>>(); var n = 0
            root.walkTopDown().onEnter { it.canRead() }.forEach { f ->
                ensureActive()
                if (f.isFile) {
                    n++; val l = f.length(); bytes[FType.kind(f)] += l; heap.add(f to l)
                    if (heap.size > 400) { heap.sortByDescending { p -> p.second }; while (heap.size > 40) heap.removeAt(heap.size - 1) }
                }
            }
            heap.sortByDescending { p -> p.second }
            Scan(bytes, heap.take(30), n)
        }
    }
    FullDialog("Storage analyzer", onClose) {
        val s = scan
        if (s == null) Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) { CircularProgressIndicator(); Text("Scanning ${root.path}…", Modifier.padding(16.dp)) }
        else LazyColumn(Modifier.fillMaxSize()) {
            val total = s.bytes.sum()
            item {
                Column(Modifier.padding(16.dp)) {
                    Text("${size(total)} in ${s.files} files", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp).height(18.dp).clip(RoundedCornerShape(9.dp))) {
                        s.bytes.forEachIndexed { i, b -> if (b > 0) Box(Modifier.weight(b.toFloat()).fillMaxHeight().background(kindColors[i])) }
                    }
                    s.bytes.forEachIndexed { i, b ->
                        Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(kindColors[i]))
                            Text("  ${FType.names[i]}", Modifier.weight(1f)); Text(size(b))
                        }
                    }
                    Text("Largest files", Modifier.padding(top = 18.dp), fontWeight = FontWeight.SemiBold)
                }
            }
            items(s.top, key = { it.first.path }) { (f, l) ->
                VRow(modifier = Modifier.clickable { onOpen(f) },                    headlineContent = { Text(f.name, maxLines = 1) }, supportingContent = { Text(f.parent ?: "", maxLines = 1) },
                    leadingContent = { FileGlyph(f, false, 44) }, trailingContent = { Text(size(l)) })
            }
        }
    }
}

@Composable fun DuplicatesTool(root: File, onClose: () -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    var ver by remember { mutableIntStateOf(0) }; var del by remember { mutableStateOf(setOf<String>()) }; var ask by remember { mutableStateOf(false) }
    val groups by produceState<List<List<File>>?>(null, root, ver) {
        value = null
        value = withContext(Dispatchers.IO) {
            val bySize = HashMap<Long, MutableList<File>>(); var n = 0
            root.walkTopDown().onEnter { it.canRead() }.forEach { f ->
                ensureActive()
                if (f.isFile && f.length() > 0 && n < 100000) { n++; bySize.getOrPut(f.length()) { mutableListOf() }.add(f) }
            }
            val out = mutableListOf<List<File>>()
            for ((_, l) in bySize) {
                if (l.size < 2) continue
                val byHash = HashMap<String, MutableList<File>>()
                for (f in l) {
                    ensureActive()
                    val h = try { FileOps.hash(f, "MD5") } catch (_: Exception) { continue }
                    byHash.getOrPut(h) { mutableListOf() }.add(f)
                }
                byHash.values.filter { it.size > 1 }.forEach { out.add(it) }
            }
            out.sortedByDescending { it[0].length() * (it.size - 1) }
        }
    }
    FullDialog("Duplicate finder", onClose, {
        TextButton({ del = groups.orEmpty().flatMap { g -> g.drop(1).map { it.path } }.toSet() }) { Text("Select extras") }
    }) {
        val g = groups
        if (g == null) Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) { CircularProgressIndicator(); Text("Comparing files…", Modifier.padding(16.dp)) }
        else if (g.isEmpty()) EmptyState(Icons.Rounded.CheckCircle, "No duplicates found", root.path)
        else Column(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.weight(1f)) {
                g.forEachIndexed { gi, files ->
                    item { Text("${files.size} copies · ${size(files[0].length())} each", Modifier.padding(16.dp, 14.dp, 16.dp, 2.dp), fontWeight = FontWeight.SemiBold) }
                    items(files, key = { "$gi:${it.path}" }) { f ->
                        VRow(modifier = Modifier.clickable { del = if (f.path in del) del - f.path else del + f.path },                            headlineContent = { Text(f.name, maxLines = 1) }, supportingContent = { Text(f.parent ?: "", maxLines = 1) },
                            leadingContent = { Checkbox(f.path in del, null) }, trailingContent = { FileGlyph(f, false, 40) })
                    }
                }
            }
            val reclaim = g.flatten().filter { it.path in del }.sumOf { it.length() }
            Button({ ask = true }, Modifier.fillMaxWidth().padding(16.dp), enabled = del.isNotEmpty()) { Text("Move ${del.size} to Recycle Bin (${size(reclaim)})") }
        }
    }
    if (ask) Confirm("Remove duplicates?", "${del.size} file(s) go to the Recycle Bin for ${Recycle.DAYS} days. Keep at least one copy of each.", "Remove", {
        ask = false
        val files = del.map { File(it) }
        scope.launch { val ok = withContext(Dispatchers.IO) { files.count { Recycle.put(c, it) } }; toast(c, "Removed $ok file(s)"); del = emptySet(); ver++ }
    }, { ask = false })
}

class AppRow(val label: String, val pkg: String, val ver: String, val apk: File, val system: Boolean)

@Composable fun AppsTool(onClose: () -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope(); val pm = c.packageManager
    var q by remember { mutableStateOf("") }; var sys by remember { mutableStateOf(false) }; var menu by remember { mutableStateOf<String?>(null) }
    val apps by produceState<List<AppRow>?>(null) {
        value = withContext(Dispatchers.IO) {
            pm.getInstalledApplications(0).map { ai ->
                AppRow(pm.getApplicationLabel(ai).toString(), ai.packageName, try { pm.getPackageInfo(ai.packageName, 0).versionName ?: "" } catch (_: Exception) { "" },
                    File(ai.sourceDir), (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0)
            }.sortedBy { it.label.lowercase() }
        }
    }
    FullDialog("Apps", onClose) {
        Column(Modifier.fillMaxSize()) {
            SearchBar(q, { q = it }, "Search apps")
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Show system apps", Modifier.weight(1f)); Switch(sys, { sys = it })
            }
            val l = apps?.filter { (sys || !it.system) && (q.isBlank() || it.label.contains(q, true) || it.pkg.contains(q, true)) }
            if (l == null) Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { CircularProgressIndicator() }
            else LazyColumn { items(l, key = { it.pkg }) { a ->
                VRow(modifier = Modifier.clickable { menu = a.pkg },                    headlineContent = { Text(a.label, maxLines = 1) }, supportingContent = { Text("${a.pkg} · ${a.ver} · ${size(a.apk.length())}", maxLines = 1) },
                    leadingContent = { val ic = remember(a.pkg) { try { pm.getApplicationIcon(a.pkg) } catch (_: Exception) { null }; }; AsyncImage(ic, null, Modifier.size(44.dp)) },
                    trailingContent = { Box {
                        Icon(Icons.Rounded.MoreVert, null)
                        DropdownMenu(menu == a.pkg, { menu = null }) {
                            pm.getLaunchIntentForPackage(a.pkg)?.let { li -> DropdownMenuItem({ Text("Open") }, { menu = null; c.startActivity(li) }) }
                            DropdownMenuItem({ Text("Back up APK") }, {
                                menu = null
                                scope.launch {
                                    val dst = withContext(Dispatchers.IO) { try {
                                        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TDrive APKs").apply { mkdirs() }
                                        FileOps.unique(dir, "${a.label.replace(Regex("[^A-Za-z0-9 ._-]"), "")}_${a.ver}.apk").also { a.apk.copyTo(it, overwrite = true) }
                                    } catch (_: Exception) { null } }
                                    toast(c, if (dst != null) "Saved to Download/TDrive APKs" else "Backup failed")
                                }
                            })
                            DropdownMenuItem({ Text("App info") }, { menu = null; c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.pkg}"))) })
                            if (!a.system) DropdownMenuItem({ Text("Uninstall") }, { menu = null; c.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${a.pkg}"))) })
                        }
                    } })
            } }
        }
    }
}

@Composable fun RecycleTool(onClose: () -> Unit) {
    val c = LocalContext.current
    var ver by remember { mutableIntStateOf(0) }; var sel by remember { mutableStateOf(setOf<String>()) }; var ask by remember { mutableStateOf<String?>(null) }
    val list = remember(ver) { Recycle.entries(c) }
    val df = remember { SimpleDateFormat("d MMM yyyy", Locale.getDefault()) }
    FullDialog("Recycle bin", onClose, { if (list.isNotEmpty()) TextButton({ ask = "empty" }) { Text("Empty") } }) {
        Column(Modifier.fillMaxSize()) {
            Text("Deleted files stay here for ${Recycle.DAYS} days. Uninstalling the app clears the bin.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (list.isEmpty()) EmptyState(Icons.Rounded.Delete, "The bin is empty")
            LazyColumn(Modifier.weight(1f)) { items(list, key = { it.optString("id") }) { o ->
                val id = o.optString("id"); val orig = File(o.optString("orig"))
                VRow(modifier = Modifier.clickable { sel = if (id in sel) sel - id else sel + id },                    headlineContent = { Text(o.optString("name"), maxLines = 1) },
                    supportingContent = { Text("${orig.parent} · ${size(o.optLong("size"))} · ${df.format(Date(o.optLong("t")))}", maxLines = 1) },
                    leadingContent = { Checkbox(id in sel, null) })
            } }
            if (sel.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ val n = Recycle.restore(c, sel); toast(c, "Restored $n item(s)"); sel = emptySet(); ver++ }, Modifier.weight(1f)) { Text("Restore ${sel.size}") }
                OutlinedButton({ ask = "delete" }, Modifier.weight(1f)) { Text("Delete forever") }
            }
        }
    }
    when (ask) {
        "delete" -> Confirm("Delete forever?", "${sel.size} item(s) can't be restored afterwards.", "Delete", { Recycle.remove(c, sel); sel = emptySet(); ask = null; ver++ }, { ask = null })
        "empty" -> Confirm("Empty the bin?", "${list.size} item(s) will be deleted forever.", "Empty", { Recycle.remove(c, list.map { it.optString("id") }.toSet()); sel = emptySet(); ask = null; ver++ }, { ask = null })
    }
}

object ShareState { var server by mutableStateOf<HttpShare?>(null) }

@Composable fun ShareTool(root: File, onClose: () -> Unit) {
    val c = LocalContext.current
    val s = ShareState.server
    FullDialog("Wi-Fi share", onClose) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            IconBubble(Icons.Rounded.Wifi, MaterialTheme.colorScheme.primary, 72.dp)
            Text("Open this phone's files in a browser on any device on the same Wi-Fi. Read-only. The link has a random code, so only people you give it to can browse.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (s == null || !s.running) {
                Text("Folder: ${root.path}", fontWeight = FontWeight.SemiBold)
                Button({
                    var started: HttpShare? = null
                    for (port in 8080..8085) { val h = HttpShare(root, port); if (h.start()) { started = h; break } }
                    if (started == null) toast(c, "Couldn't start the server") else ShareState.server = started
                }, Modifier.fillMaxWidth()) { Text("Start sharing") }
            } else {
                val url = s.url()
                if (url == null) Text("No Wi-Fi network found. Connect to Wi-Fi first.", color = MaterialTheme.colorScheme.error)
                else { Text("Open on your computer:"); SelectionContainerText(url) }
                Text("Sharing stays on while the app is open.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button({ s.stop(); ShareState.server = null }, Modifier.fillMaxWidth()) { Text("Stop sharing") }
            }
        }
    }
}

object FtpState { var server by mutableStateOf<SimpleFtpServer?>(null) }

@Composable fun FtpServerTool(root: File, onClose: () -> Unit) {
    val c = LocalContext.current
    val s = FtpState.server
    var user by remember { mutableStateOf("vault") }
    var pass by remember { mutableStateOf(Crypto.randomHex(3)) }
    FullDialog("FTP server", onClose) {
        Column(Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            IconBubble(Icons.Rounded.Upload, MaterialTheme.colorScheme.primary, 72.dp)
            Text("Let a computer read and write this phone's files over Wi-Fi with any FTP client (FileZilla, Windows Explorer, Finder). Login is required; traffic is not encrypted, so only use it on a network you trust.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (s == null || !s.running) {
                Text("Folder: ${root.path}", fontWeight = FontWeight.SemiBold)
                OutlinedTextField(user, { user = it.filter { ch -> ch.isLetterOrDigit() } }, singleLine = true, label = { Text("Username") })
                OutlinedTextField(pass, { pass = it.filter { ch -> ch.isLetterOrDigit() } }, singleLine = true, label = { Text("Password") })
                Button({
                    if (user.isBlank() || pass.length < 4) toast(c, "Use a username and a password of at least 4 characters") else {
                        var started: SimpleFtpServer? = null
                        for (port in listOf(2121, 2221, 2323, 8021)) { val h = SimpleFtpServer(root, port, user, pass); if (h.start()) { started = h; break } }
                        if (started == null) toast(c, "Couldn't start the server") else FtpState.server = started
                    }
                }, Modifier.fillMaxWidth()) { Text("Start server") }
            } else {
                val ip = localIp()
                if (ip == null) Text("No Wi-Fi network found. Connect to Wi-Fi first.", color = MaterialTheme.colorScheme.error)
                else { Text("Connect your computer to:"); SelectionContainerText("ftp://$ip:${s.port}") }
                Text("Username: ${s.user}\nPassword: ${s.pass}", fontWeight = FontWeight.SemiBold)
                Text("Stays on while the app is open.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button({ s.stop(); FtpState.server = null }, Modifier.fillMaxWidth()) { Text("Stop server") }
            }
        }
    }
}

@Composable fun SelectionContainerText(t: String) {
    SelectionContainer { Text(t, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold) }
}

@Composable fun NetworkTool(onClose: () -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    var ver by remember { mutableIntStateOf(0) }; var add by remember { mutableStateOf(false) }; var open by remember { mutableStateOf<JSONObject?>(null) }
    var importFor by remember { mutableStateOf<JSONObject?>(null) }   // Google account to import from
    val list = remember(ver) { Net.all(c) }
    var type by remember { mutableStateOf("webdav") }; var name by remember { mutableStateOf("") }; var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("21") }; var user by remember { mutableStateOf("") }; var pass by remember { mutableStateOf("") }; var start by remember { mutableStateOf("") }
    var domain by remember { mutableStateOf("") }; var cid by remember { mutableStateOf("") }; var secret by remember { mutableStateOf("") }; var signing by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf("") }
    val types = listOf("webdav", "ftp", "sftp", "smb", "root", "dropbox", "gdrive")
    val cloud = OAuth.provs[type]
    fun reset() { name = ""; host = ""; user = ""; pass = ""; start = ""; domain = ""; cid = ""; secret = ""; hint = ""; add = false; ver++ }
    FullDialog("Network & cloud", onClose, { IconButton({ add = true }) { Icon(Icons.Rounded.Add, "Add connection") } }) {
        Column(Modifier.fillMaxSize()) {
            Text("FTP, SFTP, SMB, WebDAV, Dropbox, Google Drive and the root file system (rooted phones). Passwords and sign-in tokens are stored on this phone only.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (list.isEmpty()) EmptyState(Icons.Rounded.Dns, "No connections yet", "Tap + to add one.")
            LazyColumn { items(list, key = { it.optString("id") }) { o ->
                VRow(modifier = Modifier.clickable { open = o },                    headlineContent = { Text(o.optString("n"), maxLines = 1) }, supportingContent = { Text(Net.label(o.optString("t")) + if (o.optString("h").isNotEmpty() && OAuth.provs[o.optString("t")] == null) " · " + o.optString("h") else "", maxLines = 1) },
                    leadingContent = { Icon(Icons.Rounded.Dns, null, tint = MaterialTheme.colorScheme.primary) },
                    trailingContent = { Row {
                        if (o.optString("t") == "gdrive") IconButton({ importFor = o }) { Icon(Icons.Rounded.CloudDownload, "Import from Google") }
                        IconButton({ Net.remove(c, o.optString("id")); ver++ }) { Icon(Icons.Rounded.Delete, "Remove") }
                    } })
            } }
        }
    }
    if (add) AlertDialog(onDismissRequest = { if (!signing) add = false }, title = { Text("New connection") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                types.forEach { k -> VChip(type == k, { type = k; port = if (k == "sftp") "22" else "21" }, { Text(Net.label(k)) }) }
            }
            OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") })
            if (type == "root") Text("Needs a rooted phone. Android will ask you to grant root the first time you open it.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            else if (cloud != null) {
                if (OAuth.builtIn(type) != null) {
                    // normal account login: the provider's own page opens, where the user signs in (and may add a second step)
                    Text(when (type) {
                        "gdrive" -> "Tap Sign in. Google's page opens: sign in with your Gmail address or phone number and password, then allow access. TDrive never sees your password."
                        else -> "Tap Sign in. Dropbox's page opens: sign in with your e-mail and password (or with Google), then allow access. TDrive never sees your password."
                    }, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(cloud.help, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(cid, { cid = it.trim() }, singleLine = true, label = { Text("Client ID / App key") })
                    if (cloud.needsSecret) OutlinedTextField(secret, { secret = it.trim() }, singleLine = true, label = { Text("Client secret") })
                }
                if (type == "gdrive") OutlinedTextField(hint, { hint = it.trim() }, singleLine = true, label = { Text("Gmail address (optional, fills in the login page)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
            } else {
                OutlinedTextField(host, { host = it }, singleLine = true, label = { Text(when (type) { "ftp", "sftp" -> "Host (192.168.1.5)"; "smb" -> "smb://192.168.1.5/share/"; else -> "URL (https://host/remote.php/dav/files/me/)" }) })
                if (type == "ftp" || type == "sftp") OutlinedTextField(port, { port = it.filter(Char::isDigit) }, singleLine = true, label = { Text("Port") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                if (type == "smb") OutlinedTextField(domain, { domain = it }, singleLine = true, label = { Text("Domain (optional)") })
                OutlinedTextField(user, { user = it }, singleLine = true, label = { Text("Username (optional)") })
                OutlinedTextField(pass, { pass = it }, singleLine = true, label = { Text("Password") }, visualTransformation = PasswordVisualTransformation())
                if (type != "smb") OutlinedTextField(start, { start = it }, singleLine = true, label = { Text("Start folder (optional)") })
            }
            if (signing) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Text("Finish signing in in your browser…") }
        } },
        confirmButton = { TextButton({
            if (signing) return@TextButton
            if (type == "root") { Net.add(c, JSONObject().put("t", "root").put("n", name.ifBlank { "Root file system" })); reset() }
            else if (cloud != null) {
                val built = OAuth.builtIn(type)
                val useId = built?.first ?: cid; val useSecret = built?.second ?: secret
                if (useId.isBlank() || (cloud.needsSecret && useSecret.isBlank())) toast(c, "Enter the client details first") else {
                    signing = true
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { OAuth.authorize(c.applicationContext, type, useId, useSecret, hint) }
                        signing = false
                        if (r == null) toast(c, "Sign-in failed or timed out") else {
                            Net.add(c, r.put("n", name.ifBlank { r.optString("em").ifBlank { cloud.label } }))
                            // a Google account can be imported from right away (Drive and Google Photos)
                            if (type == "gdrive") importFor = r
                            reset()
                        }
                    }
                }
            }
            else if (host.isBlank()) toast(c, "Enter a host") else {
                Net.add(c, JSONObject().put("t", type).put("n", name.ifBlank { host }).put("h", host.trim()).put("p", port.toIntOrNull() ?: 21).put("u", user).put("w", pass).put("d", start).put("dom", domain))
                reset()
            }
        }) { Text(if (cloud != null) "Sign in" else "Save") } }, dismissButton = { TextButton({ if (!signing) add = false }) { Text("Cancel") } })
    open?.let { RemoteBrowser(it) { open = null } }
    importFor?.let { GoogleImportDialog(it) { importFor = null } }
}

@Composable fun RemoteBrowser(conn: JSONObject, onClose: () -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    val pair = remember(conn) { try { Net.open(c, conn) } catch (_: Exception) { null } }
    if (pair == null) { FullDialog(conn.optString("n"), onClose) { Text("Invalid connection settings.", Modifier.padding(24.dp)) }; return }
    val remote = pair.first
    var stack by remember { mutableStateOf(listOf(pair.second)) }; val path = stack.last(); var ver by remember { mutableIntStateOf(0) }
    var err by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<RItem?>(null) }; var menu by remember { mutableStateOf<String?>(null) }; var newDir by remember { mutableStateOf(false) }
    DisposableEffect(remote) { onDispose { Thread { remote.close() }.start() } }
    val list by produceState<List<RItem>?>(null, path, ver) {
        value = null; err = null
        value = withContext(Dispatchers.IO) { try { remote.list(path) } catch (e: Exception) { err = e.message ?: "Connection failed"; emptyList() } }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = "Uploading…"
            val ok = withContext(Dispatchers.IO) { try {
                var nm = "upload"; var len = -1L
                c.contentResolver.query(uri, null, null, null, null)?.use { q -> if (q.moveToFirst()) { nm = q.getString(q.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) ?: nm; len = q.getLong(q.getColumnIndexOrThrow(OpenableColumns.SIZE)) } }
                c.contentResolver.openInputStream(uri)!!.use { remote.upload(path.trimEnd('/') + "/" + nm, it, len) }
                true
            } catch (_: Exception) { false } }
            busy = null; toast(c, if (ok) "Uploaded" else "Upload failed"); ver++
        }
    }
    FullDialog(conn.optString("n"), onClose, {
        IconButton({ pick.launch(arrayOf("*/*")) }) { Icon(Icons.Rounded.CloudUpload, "Upload") }
        IconButton({ newDir = true }) { Icon(Icons.Rounded.CreateNewFolder, "New folder") }
        IconButton({ ver++ }) { Icon(Icons.Rounded.Refresh, "Refresh") }
    }) {
        Column(Modifier.fillMaxSize()) {
            Text(if (conn.optString("t") == "gdrive") (if (stack.size == 1) "My Drive" else "My Drive / … (${stack.size - 1} deep)") else path, Modifier.padding(16.dp, 4.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            Busy(busy)
            err?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
            val l = list
            if (l == null) Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { CircularProgressIndicator() }
            else LazyColumn {
                if (stack.size > 1) item { VRow(modifier = Modifier.clickable { stack = stack.dropLast(1) }, headlineContent = { Text("..") }, leadingContent = { Icon(Icons.Rounded.Folder, null, tint = Gold) }) }
                items(l, key = { it.path }) { it ->
                    VRow(modifier = Modifier.clickable { if (it.dir) stack = stack + it.path else menu = it.path },                        headlineContent = { Text(it.name, maxLines = 1) }, supportingContent = { Text(if (it.dir) "Folder" else size(it.size)) },
                        leadingContent = { Icon(if (it.dir) Icons.Rounded.Folder else Icons.Rounded.Description, null, tint = if (it.dir) Gold else MaterialTheme.colorScheme.primary) },
                        trailingContent = { Box {
                            IconButton({ menu = it.path }) { Icon(Icons.Rounded.MoreVert, "More") }
                            DropdownMenu(menu == it.path, { menu = null }) {
                                if (!it.dir) DropdownMenuItem({ Text("Download") }, {
                                    menu = null
                                    scope.launch {
                                        busy = "Downloading ${it.name}…"
                                        val dst = withContext(Dispatchers.IO) { try {
                                            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TDrive").apply { mkdirs() }
                                            FileOps.unique(dir, it.name).also { f -> f.outputStream().buffered().use { o -> remote.download(it.path, o) } }
                                        } catch (_: Exception) { null } }
                                        busy = null; toast(c, if (dst != null) "Saved to Download/TDrive" else "Download failed")
                                    }
                                })
                                DropdownMenuItem({ Text("Rename") }, { menu = null; renaming = it }, leadingIcon = { Icon(Icons.Rounded.Edit, null) })
                                DropdownMenuItem({ Text("Delete") }, {
                                    menu = null
                                    scope.launch { val ok = withContext(Dispatchers.IO) { try { remote.delete(it.path, it.dir); true } catch (_: Exception) { false } }; toast(c, if (ok) "Deleted" else "Delete failed"); ver++ }
                                })
                            }
                        } })
                }
            }
        }
    }
    renaming?.let { r -> NameDialog("Rename", r.name, "Rename", { n ->
        renaming = null
        scope.launch { val ok = withContext(Dispatchers.IO) { try { remote.rename(r.path, n); true } catch (_: Exception) { false } }; toast(c, if (ok) "Renamed" else "Rename failed"); ver++ }
    }, { renaming = null }) }
    if (newDir) NameDialog("New folder", "", "Create", { n ->
        newDir = false
        scope.launch { val ok = withContext(Dispatchers.IO) { try { remote.mkdir(path.trimEnd('/') + "/" + n); true } catch (_: Exception) { false } }; toast(c, if (ok) "Folder created" else "Couldn't create folder"); ver++ }
    }, { newDir = false })
}
