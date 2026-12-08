package com.vaultgram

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

class FileTask(val label: String) {
    var done by mutableLongStateOf(0L)
    var total by mutableLongStateOf(0L)
    @Volatile var cancel = false
}

data class FItem(val f: File, val dir: Boolean, val size: Long, val mod: Long)

fun hasAllFiles(c: Context): Boolean =
    if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
    else c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

fun uriFor(c: Context, f: File): Uri = FileProvider.getUriForFile(c, c.packageName + ".files", f)

fun openExternal(c: Context, f: File) {
    try { c.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uriFor(c, f), FType.mime(f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
    catch (_: Exception) { toast(c, "No app can open this") }
}

fun shareFiles(c: Context, files: List<File>) {
    try {
        val uris = ArrayList(files.map { uriFor(c, it) })
        val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]).setType(FType.mime(files[0]))
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris).setType("*/*")
        c.startActivity(Intent.createChooser(i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share"))
    } catch (_: Exception) { toast(c, "Can't share this") }
}

fun storageRoots(c: Context): List<Pair<String, File>> {
    val main = Environment.getExternalStorageDirectory()
    val out = mutableListOf("Internal storage" to main)
    c.getExternalFilesDirs(null).drop(1).filterNotNull().forEach { d ->
        val p = d.path.substringBefore("/Android")
        if (p != main.path && out.none { it.second.path == p }) out += "SD card / USB" to File(p)
    }
    return out
}

fun quickAccess(): List<Pair<String, File>> = listOf(
    "Downloads" to Environment.DIRECTORY_DOWNLOADS, "DCIM" to Environment.DIRECTORY_DCIM, "Pictures" to Environment.DIRECTORY_PICTURES,
    "Movies" to Environment.DIRECTORY_MOVIES, "Music" to Environment.DIRECTORY_MUSIC, "Documents" to Environment.DIRECTORY_DOCUMENTS
).map { it.first to Environment.getExternalStoragePublicDirectory(it.second) }.filter { it.second.exists() } +
    listOf("Telegram" to File(Environment.getExternalStorageDirectory(), "Telegram"), "WhatsApp" to File(Environment.getExternalStorageDirectory(), "Android/media/com.whatsapp/WhatsApp/Media"))
        .filter { it.second.exists() }

fun listDir(dir: File, hidden: Boolean, sort: Int, asc: Boolean): List<FItem> {
    val fs = dir.listFiles() ?: return emptyList()
    val items = fs.filter { hidden || !it.name.startsWith(".") }.map { FItem(it, it.isDirectory, if (it.isFile) it.length() else 0L, it.lastModified()) }
    val cmp: Comparator<FItem> = when (sort) {
        1 -> compareBy<FItem> { it.size }
        2 -> compareBy<FItem> { it.mod }
        3 -> compareBy<FItem> { it.f.extension.lowercase() }
        else -> compareBy<FItem> { it.f.name.lowercase() }
    }
    val sorted = items.sortedWith(if (asc) cmp else cmp.reversed())
    return sorted.filter { it.dir } + sorted.filter { !it.dir }
}

fun mediaOf(f: File): Media {
    val k = FType.kind(f)
    return Media(f.absolutePath.hashCode().toLong(), Uri.fromFile(f), f.name, if (k <= 2) k else 3, f.length(), f.lastModified(), f.parentFile?.name ?: "Other")
}

@Composable fun FileGlyph(f: File, dir: Boolean, sizeDp: Int) {
    val k = if (dir) -1 else FType.kind(f)
    Box(Modifier.size(sizeDp.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant), Alignment.Center) {
        if (k == 0 || k == 1) AsyncImage(f, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(when (k) { -1 -> Icons.Rounded.Folder; 2 -> Icons.Rounded.MusicNote; 3 -> Icons.Rounded.Description; 4 -> Icons.Rounded.FolderZip; 5 -> Icons.Rounded.Android; else -> Icons.Rounded.InsertDriveFile },
            null, Modifier.size((sizeDp * 0.55f).dp), if (dir) Gold else MaterialTheme.colorScheme.primary)
    }
}

@Composable fun PropsDialog(files: List<File>, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val total by produceState(0L to 0, files) {
        value = withContext(Dispatchers.IO) {
            var s = 0L; var n = 0
            files.forEach { f -> if (f.isFile) { s += f.length(); n++ } else f.walkTopDown().forEach { if (it.isFile) { s += it.length(); n++ } } }
            s to n
        }
    }
    var hashes by remember { mutableStateOf(mapOf<String, String>()) }
    val df = remember { SimpleDateFormat("d MMM yyyy, HH:mm:ss", Locale.getDefault()) }
    val one = files.singleOrNull()
    AlertDialog(onDismissRequest = onClose, title = { Text(one?.name ?: "${files.size} items", maxLines = 2) },
        text = {
            SelectionContainer {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (one != null) {
                        Text("Path: ${one.parent}")
                        Text("Type: " + if (one.isDirectory) "Folder" else (one.extension.ifEmpty { "file" } + " · " + FType.names[FType.kind(one)]))
                        Text("Modified: ${df.format(Date(one.lastModified()))}")
                        Text("Permissions: ${if (one.canRead()) "r" else "-"}${if (one.canWrite()) "w" else "-"}${if (one.canExecute()) "x" else "-"}${if (one.isHidden) " · hidden" else ""}")
                    }
                    Text("Size: ${size(total.first)} (${total.first} bytes)")
                    Text("Files: ${total.second}")
                    if (one != null && one.isFile) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf("MD5", "SHA-1", "SHA-256").forEach { a ->
                                OutlinedButton({ scope.launch { val h = withContext(Dispatchers.IO) { try { FileOps.hash(one, a) } catch (_: Exception) { "error" } }; hashes = hashes + (a to h) } }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text(a) }
                            }
                        }
                        hashes.forEach { (a, h) -> Text("$a\n$h", style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }, confirmButton = { TextButton(onClose) { Text("Close") } })
}

@Composable fun PermissionGate(onGrant: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Icon(Icons.Rounded.FolderOpen, null, Modifier.size(64.dp), MaterialTheme.colorScheme.primary)
        Text("Allow access to all files", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text("The file manager needs this to browse, copy, move and delete files in any folder. Files never leave your phone unless you back them up.",
            Modifier.padding(vertical = 12.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onGrant) { Text("Open permission settings") }
    }
}

@Composable fun Explorer(tick: Int) {
    val c = LocalContext.current
    var granted by remember { mutableStateOf(hasAllFiles(c)) }
    LaunchedEffect(granted, tick) { while (!granted) { delay(1000); granted = hasAllFiles(c) } }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted = hasAllFiles(c) }
    if (!granted) PermissionGate {
        if (Build.VERSION.SDK_INT >= 30) { try { c.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${c.packageName}"))) } catch (_: Exception) { c.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } }
        else ask.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
    } else ExplorerBody(tick)
}

@Composable fun ExplorerBody(tick: Int) {
    val c = LocalContext.current; val scope = rememberCoroutineScope(); val sp = remember { Prefs(c).sp }
    val roots = remember { storageRoots(c) }
    var tabs by remember { mutableStateOf(listOf("")) }; var cur by remember { mutableIntStateOf(0) }
    var sel by remember { mutableStateOf(setOf<String>()) }
    var clip by remember { mutableStateOf<Pair<List<File>, Boolean>?>(null) }
    var ver by remember { mutableIntStateOf(0) }
    var task by remember { mutableStateOf<FileTask?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var dlg by remember { mutableStateOf<String?>(null) }
    var tool by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf<String?>(null) }       // sort | more | selmore
    var hidden by remember { mutableStateOf(sp.getBoolean("ex_h", false)) }
    var grid by remember { mutableStateOf(sp.getBoolean("ex_g", false)) }
    var sort by remember { mutableIntStateOf(sp.getInt("ex_s", 0)) }
    var asc by remember { mutableStateOf(sp.getBoolean("ex_a", true)) }
    var bookmarks by remember { mutableStateOf(sp.getStringSet("bm", emptySet())!!.toSet()) }
    var recents by remember { mutableStateOf(try { JSONArray(sp.getString("rc", "[]")).let { a -> (0 until a.length()).map { a.getString(it) } } } catch (_: Exception) { emptyList<String>() }) }
    var editor by remember { mutableStateOf<File?>(null) }; var pdf by remember { mutableStateOf<File?>(null) }
    var audio by remember { mutableStateOf<File?>(null) }; var video by remember { mutableStateOf<File?>(null) }
    var gallery by remember { mutableStateOf<Pair<List<File>, Int>?>(null) }
    var archive by remember { mutableStateOf<File?>(null) }; var props by remember { mutableStateOf<List<File>?>(null) }
    var batchPattern by remember { mutableStateOf("File_{n}") }; var batchStart by remember { mutableStateOf("1") }

    val path = tabs[cur]
    val listing by produceState(emptyList<FItem>(), path, ver, hidden, sort, asc) {
        value = if (path.isEmpty()) emptyList() else withContext(Dispatchers.IO) { listDir(File(path), hidden, sort, asc) }
    }
    val selFiles = listing.filter { it.f.path in sel }.map { it.f }
    val df = remember { SimpleDateFormat("d MMM yyyy HH:mm", Locale.getDefault()) }
    val useRecycle = sp.getBoolean("ex_rb", true)

    fun go(p: String) { tabs = tabs.toMutableList().also { it[cur] = p }; sel = emptySet(); menu = null }
    fun up() {
        val f = File(path)
        if (roots.any { it.second.path == path }) go("") else go(f.parent ?: "")
    }
    fun setPref(k: String, v: Boolean) { sp.edit().putBoolean(k, v).apply() }
    fun runTask(label: String, work: (FileTask) -> Unit, after: () -> Unit = {}) {
        val t = FileTask(label); task = t
        scope.launch(Dispatchers.IO) {
            try { work(t) } catch (e: Exception) { withContext(Dispatchers.Main) { toast(c, "$label failed: ${e.message}") } }
            withContext(Dispatchers.Main) { task = null; ver++; sel = emptySet(); after() }
        }
    }
    fun paste() {
        val (files, cut) = clip ?: return
        val dest = File(path)
        runTask(if (cut) "Moving" else "Copying", { t ->
            t.total = files.sumOf { FileOps.size(it) }
            for (f in files) {
                if (t.cancel) break
                if (f.isDirectory && dest.canonicalPath.startsWith(f.canonicalPath)) continue
                val target = FileOps.unique(dest, f.name)
                if (cut) FileOps.move(f, target, { t.done += it }, { t.cancel }) else FileOps.copy(f, target, { t.done += it }, { t.cancel })
            }
        }, { clip = null })
    }
    fun delete(files: List<File>, mode: Int) { // 0 recycle bin, 1 permanent, 2 secure
        var failed = 0
        runTask("Deleting", { t ->
            t.total = files.size.toLong()
            for (f in files) {
                when (mode) {
                    0 -> if (!Recycle.put(c, f)) failed++
                    1 -> if (!f.deleteRecursively()) failed++
                    else -> FileOps.secureDelete(f)
                }
                t.done += 1
            }
        }, { toast(c, if (failed > 0) "$failed item(s) couldn't be deleted" else if (mode == 0) "Moved to Recycle Bin" else "Deleted") })
    }
    fun extract(f: File, dest: File) {
        runTask("Extracting", { t ->
            t.total = f.length()
            val ext = f.extension.lowercase()
            Archive.extract(f, dest, { t.done += it }, { t.cancel })
        }, { toast(c, "Extracted to ${dest.name}") })
    }
    fun toTelegram(files: List<File>) {
        val list = files.filter { it.isFile }
        val err = Tg.setupError(c)
        if (err != null) { toast(c, err); return }
        if (list.isEmpty()) { toast(c, "Select files (folders aren't uploaded)"); return }
        scope.launch {
            var ok = 0
            for ((i, f) in list.withIndex()) { busy = "Backing up ${i + 1}/${list.size}"; if (withContext(Dispatchers.IO) { Tg.upload(c, mediaOf(f)) }) ok++ }
            busy = null; sel = emptySet(); toast(c, "$ok of ${list.size} backed up")
        }
    }
    fun pushRecent(f: File) {
        recents = (listOf(f.path) + recents.filter { it != f.path }).take(20)
        sp.edit().putString("rc", JSONArray(recents).toString()).apply()
    }
    fun openFile(f: File) {
        pushRecent(f)
        val ext = f.extension.lowercase()
        when {
            FType.kind(f) == 0 && ext != "heic" && ext != "heif" -> {
                val imgs = listing.map { it.f }.filter { FType.kind(it) == 0 }.ifEmpty { listOf(f) }
                gallery = imgs to imgs.indexOf(f).coerceAtLeast(0)
            }
            FType.kind(f) == 1 -> video = f
            FType.kind(f) == 2 -> audio = f
            ext == "pdf" -> pdf = f
            Archive.supported(f) -> archive = f
            FType.isText(f) -> editor = f
            else -> openExternal(c, f)
        }
    }
    fun toggleBookmark(p: String) {
        bookmarks = if (p in bookmarks) bookmarks - p else bookmarks + p
        sp.edit().putStringSet("bm", bookmarks).apply()
        toast(c, if (p in bookmarks) "Bookmarked" else "Bookmark removed")
    }
    fun toolRoot(): File = if (path.isEmpty()) roots.first().second else File(path)

    BackHandler(enabled = sel.isNotEmpty() || path.isNotEmpty()) { if (sel.isNotEmpty()) sel = emptySet() else up() }

    Column(Modifier.fillMaxSize()) {
        if (sel.isNotEmpty()) SelBar(sel.size, { sel = emptySet() }, { sel = listing.map { it.f.path }.toSet() }) {
            IconButton({ clip = selFiles to false; sel = emptySet(); toast(c, "Copied. Open a folder and tap Paste") }) { Icon(Icons.Rounded.ContentCopy, "Copy") }
            IconButton({ clip = selFiles to true; sel = emptySet(); toast(c, "Cut. Open a folder and tap Paste") }) { Icon(Icons.Rounded.ContentCut, "Cut") }
            IconButton({ dlg = "delete" }) { Icon(Icons.Rounded.Delete, "Delete") }
            Box {
                IconButton({ menu = "selmore" }) { Icon(Icons.Rounded.MoreVert, "More") }
                DropdownMenu(menu == "selmore", { menu = null }) {
                    if (selFiles.size == 1) DropdownMenuItem({ Text("Rename") }, { menu = null; dlg = "rename" })
                    else DropdownMenuItem({ Text("Batch rename") }, { menu = null; dlg = "batch" })
                    DropdownMenuItem({ Text("Compress to ZIP") }, { menu = null; dlg = "compress" })
                    if (selFiles.none { it.isDirectory }) DropdownMenuItem({ Text("Share") }, { menu = null; shareFiles(c, selFiles) })
                    if (selFiles.size == 1 && selFiles[0].isFile) DropdownMenuItem({ Text("Open with…") }, { menu = null; openExternal(c, selFiles[0]) })
                    DropdownMenuItem({ Text("Back up to Telegram") }, { menu = null; toTelegram(selFiles) })
                    if (selFiles.size == 1 && selFiles[0].isDirectory) DropdownMenuItem({ Text(if (selFiles[0].path in bookmarks) "Remove bookmark" else "Bookmark") }, { menu = null; toggleBookmark(selFiles[0].path); sel = emptySet() })
                    DropdownMenuItem({ Text("Properties & hashes") }, { menu = null; props = selFiles })
                    DropdownMenuItem({ Text("Delete permanently") }, { menu = null; dlg = "perm" })
                    DropdownMenuItem({ Text("Secure delete (overwrite)") }, { menu = null; dlg = "secure" })
                }
            }
        } else if (path.isEmpty()) Header("Files", "File manager · ${roots.size} storage")
        else Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 4.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ up() }) { Icon(Icons.Rounded.ArrowBack, "Up") }
            val base = roots.firstOrNull { path.startsWith(it.second.path) }
            val crumbs = remember(path) {
                val l = mutableListOf<Pair<String, String>>()
                if (base != null) {
                    l += base.first to base.second.path
                    var p = base.second.path
                    path.removePrefix(base.second.path).split("/").filter { it.isNotEmpty() }.forEach { s -> p = "$p/$s"; l += s to p }
                } else l += path to path
                l
            }
            LazyRow(Modifier.weight(1f)) {
                items(crumbs) { (n, p) -> Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ go(p) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text(n, maxLines = 1, fontWeight = if (p == path) FontWeight.Bold else FontWeight.Normal) }
                    if (p != path) Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } }
            }
            IconButton({ grid = !grid; setPref("ex_g", grid) }) { Icon(if (grid) Icons.Rounded.ViewList else Icons.Rounded.GridView, "View") }
            Box {
                IconButton({ menu = "sort" }) { Icon(Icons.Rounded.FilterList, "Sort") }
                DropdownMenu(menu == "sort", { menu = null }) {
                    listOf("Name", "Size", "Date", "Type").forEachIndexed { i, s ->
                        DropdownMenuItem({ Text(s) }, { sort = i; sp.edit().putInt("ex_s", i).apply() }, leadingIcon = if (sort == i) ({ Icon(Icons.Rounded.Check, null) }) else null)
                    }
                    HorizontalDivider()
                    DropdownMenuItem({ Text(if (asc) "Ascending" else "Descending") }, { asc = !asc; setPref("ex_a", asc) })
                }
            }
            Box {
                IconButton({ menu = "more" }) { Icon(Icons.Rounded.MoreVert, "More") }
                DropdownMenu(menu == "more", { menu = null }) {
                    DropdownMenuItem({ Text("New folder") }, { menu = null; dlg = "newFolder" }, leadingIcon = { Icon(Icons.Rounded.CreateNewFolder, null) })
                    DropdownMenuItem({ Text("New file") }, { menu = null; dlg = "newFile" }, leadingIcon = { Icon(Icons.Rounded.NoteAdd, null) })
                    DropdownMenuItem({ Text(if (path in bookmarks) "Remove bookmark" else "Bookmark this folder") }, { menu = null; toggleBookmark(path) }, leadingIcon = { Icon(Icons.Rounded.Star, null) })
                    DropdownMenuItem({ Text(if (hidden) "Hide hidden files" else "Show hidden files") }, { menu = null; hidden = !hidden; setPref("ex_h", hidden) }, leadingIcon = { Icon(Icons.Rounded.Visibility, null) })
                    DropdownMenuItem({ Text("Search here") }, { menu = null; tool = "search" }, leadingIcon = { Icon(Icons.Rounded.Search, null) })
                    DropdownMenuItem({ Text("Analyze this folder") }, { menu = null; tool = "analyzer" }, leadingIcon = { Icon(Icons.Rounded.PieChart, null) })
                    DropdownMenuItem({ Text("Share folder over Wi-Fi") }, { menu = null; tool = "share" }, leadingIcon = { Icon(Icons.Rounded.Wifi, null) })
                    DropdownMenuItem({ Text("Folder properties") }, { menu = null; props = listOf(File(path)) }, leadingIcon = { Icon(Icons.Rounded.Info, null) })
                    DropdownMenuItem({ Text("Select all") }, { menu = null; sel = listing.map { it.f.path }.toSet() }, leadingIcon = { Icon(Icons.Rounded.SelectAll, null) })
                }
            }
        }
        // tab strip
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            itemsIndexed(tabs) { i, p ->
                FilterChip(cur == i, { cur = i; sel = emptySet() }, { Text(if (p.isEmpty()) "Home" else File(p).name.ifEmpty { "Storage" }, maxLines = 1) },
                    trailingIcon = if (tabs.size > 1) ({ Icon(Icons.Rounded.Close, "Close tab", Modifier.size(16.dp).clickable {
                        tabs = tabs.filterIndexed { j, _ -> j != i }; cur = cur.coerceAtMost(tabs.size - 1).let { if (i < cur) it - 1 else it }.coerceAtLeast(0); sel = emptySet()
                    }) }) else null)
            }
            item { IconButton({ tabs = tabs + path; cur = tabs.size - 1 }, Modifier.size(34.dp)) { Icon(Icons.Rounded.Add, "New tab") } }
        }
        Busy(busy)

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (path.isEmpty()) {
                val qa = remember { quickAccess() }
                val tools = listOf(Triple("search", "Search", Icons.Rounded.Search), Triple("analyzer", "Storage analyzer", Icons.Rounded.PieChart),
                    Triple("dups", "Duplicate finder", Icons.Rounded.ContentCopy), Triple("apps", "Apps", Icons.Rounded.Android),
                    Triple("recycle", "Recycle bin", Icons.Rounded.Delete), Triple("share", "Wi-Fi share", Icons.Rounded.Wifi),
                    Triple("net", "Network & cloud drives", Icons.Rounded.Dns), Triple("ftpd", "FTP server", Icons.Rounded.Upload),
                    Triple("cleaner", "Media & free up space", Icons.Rounded.CleaningServices))
                LazyColumn(Modifier.fillMaxSize()) {
                    items(roots) { (name, f) ->
                        val st = remember(f) { try { StatFs(f.path) } catch (_: Exception) { null } }
                        val total = st?.totalBytes ?: 0L; val used = total - (st?.availableBytes ?: 0L)
                        Card(Modifier.padding(16.dp, 6.dp).fillMaxWidth().clickable { go(f.path) }, shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceVariant)) {
                            Column(Modifier.padding(18.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Rounded.Storage, null, tint = MaterialTheme.colorScheme.primary); Text("  $name", fontWeight = FontWeight.SemiBold) }
                                Spacer(Modifier.height(10.dp))
                                if (total > 0) LinearProgressIndicator(progress = { used / total.toFloat() }, Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(8.dp)))
                                Text("${size(used)} of ${size(total)} used", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    item { Text("Quick access", Modifier.padding(20.dp, 14.dp, 20.dp, 4.dp), fontWeight = FontWeight.SemiBold) }
                    item { LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(qa) { (n, f) -> AssistChip({ go(f.path) }, { Text(n) }, leadingIcon = { Icon(Icons.Rounded.Folder, null, Modifier.size(18.dp)) }) }
                    } }
                    if (bookmarks.isNotEmpty()) {
                        item { Text("Bookmarks", Modifier.padding(20.dp, 18.dp, 20.dp, 0.dp), fontWeight = FontWeight.SemiBold) }
                        items(bookmarks.toList()) { p ->
                            ListItem(modifier = Modifier.clickable { go(p) }, colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                headlineContent = { Text(File(p).name.ifEmpty { p }, maxLines = 1) }, supportingContent = { Text(p, maxLines = 1) },
                                leadingContent = { Icon(Icons.Rounded.Star, null, tint = Gold) },
                                trailingContent = { IconButton({ toggleBookmark(p) }) { Icon(Icons.Rounded.Close, "Remove") } })
                        }
                    }
                    val rec = recents.map { File(it) }.filter { it.exists() }.take(6)
                    if (rec.isNotEmpty()) {
                        item { Text("Recent", Modifier.padding(20.dp, 18.dp, 20.dp, 0.dp), fontWeight = FontWeight.SemiBold) }
                        items(rec) { f ->
                            ListItem(modifier = Modifier.clickable { go(f.parent ?: ""); openFile(f) }, colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                headlineContent = { Text(f.name, maxLines = 1) }, supportingContent = { Text("${f.parent}", maxLines = 1) }, leadingContent = { FileGlyph(f, false, 44) })
                        }
                    }
                    item { Text("Tools", Modifier.padding(20.dp, 18.dp, 20.dp, 6.dp), fontWeight = FontWeight.SemiBold) }
                    items(tools.chunked(2)) { row ->
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { (id, label, ic) ->
                                Card(Modifier.weight(1f).clickable { tool = id }, shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceVariant)) {
                                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) { Icon(ic, null, tint = MaterialTheme.colorScheme.primary); Text("  $label", style = MaterialTheme.typography.bodyMedium, maxLines = 2) }
                                }
                            }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            } else if (listing.isEmpty()) {
                Text("This folder is empty.", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (grid) {
                LazyVerticalGrid(GridCells.Adaptive(96.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(listing, key = { it.f.path }) { it ->
                        val picked = it.f.path in sel
                        Column(Modifier.clip(RoundedCornerShape(14.dp)).background(if (picked) MaterialTheme.colorScheme.primary.copy(.18f) else Color.Transparent).padding(6.dp)
                            .tapLong({ if (sel.isNotEmpty()) sel = if (picked) sel - it.f.path else sel + it.f.path else if (it.dir) go(it.f.path) else openFile(it.f) }, { sel = sel + it.f.path }),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            FileGlyph(it.f, it.dir, 80)
                            Text(it.f.name, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium, maxLines = 2, textAlign = TextAlign.Center)
                        }
                    }
                }
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(listing, key = { it.f.path }) { it ->
                        val picked = it.f.path in sel
                        ListItem(modifier = Modifier.tapLong({ if (sel.isNotEmpty()) sel = if (picked) sel - it.f.path else sel + it.f.path else if (it.dir) go(it.f.path) else openFile(it.f) }, { sel = sel + it.f.path }),
                            colors = ListItemDefaults.colors(containerColor = if (picked) MaterialTheme.colorScheme.primary.copy(.14f) else Color.Transparent),
                            headlineContent = { Text(it.f.name, maxLines = 1) },
                            supportingContent = { Text(if (it.dir) "${it.f.list()?.size ?: 0} items · ${df.format(Date(it.mod))}" else "${size(it.size)} · ${df.format(Date(it.mod))}", maxLines = 1) },
                            leadingContent = { if (sel.isNotEmpty()) Box(Modifier.size(44.dp), Alignment.Center) { Checkbox(picked, null) } else FileGlyph(it.f, it.dir, 44) })
                    }
                }
            }
        }

        task?.let { t ->
            Surface(tonalElevation = 3.dp) {
                Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${t.label}…", style = MaterialTheme.typography.labelLarge)
                        if (t.total > 0) LinearProgressIndicator(progress = { (t.done / t.total.toFloat()).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 4.dp))
                        else LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                    }
                    TextButton({ t.cancel = true }) { Text("Cancel") }
                }
            }
        }
        val cb = clip
        if (cb != null && path.isNotEmpty() && task == null) Surface(tonalElevation = 3.dp) {
            Row(Modifier.fillMaxWidth().padding(16.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${cb.first.size} item(s) to ${if (cb.second) "move" else "copy"}", Modifier.weight(1f))
                TextButton({ clip = null }) { Text("Cancel") }
                Button({ paste() }) { Text("Paste here") }
            }
        }
    }

    // ---- dialogs
    when (dlg) {
        "newFolder" -> NameDialog("New folder", "", "Create", { n -> dlg = null; if (!File(path, n).mkdirs()) toast(c, "Couldn't create folder"); ver++ }, { dlg = null })
        "newFile" -> NameDialog("New file", "", "Create", { n -> dlg = null; try { File(path, n).createNewFile() } catch (_: Exception) { toast(c, "Couldn't create file") }; ver++ }, { dlg = null })
        "rename" -> selFiles.singleOrNull()?.let { f ->
            NameDialog("Rename", f.name, "Rename", { n -> dlg = null; if (n.contains("/") || !f.renameTo(File(f.parentFile, n))) toast(c, "Couldn't rename"); sel = emptySet(); ver++ }, { dlg = null })
        }
        "batch" -> AlertDialog(onDismissRequest = { dlg = null }, title = { Text("Batch rename ${selFiles.size} items") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(batchPattern, { batchPattern = it }, singleLine = true, label = { Text("Pattern") })
                OutlinedTextField(batchStart, { batchStart = it.filter(Char::isDigit).take(6) }, singleLine = true, label = { Text("Start number") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                Text("Tokens: {n} counter, {name} original name, {ext} extension. The extension is kept automatically.", style = MaterialTheme.typography.bodySmall)
            } },
            confirmButton = { TextButton({
                val ok = FileOps.batchRename(selFiles.sortedBy { it.name.lowercase() }, batchPattern, batchStart.toIntOrNull() ?: 1)
                toast(c, "Renamed $ok of ${selFiles.size}"); dlg = null; sel = emptySet(); ver++
            }) { Text("Rename") } }, dismissButton = { TextButton({ dlg = null }) { Text("Cancel") } })
        "compress" -> NameDialog("Compress to ZIP", (selFiles.singleOrNull()?.nameWithoutExtension ?: "Archive") + ".zip", "Compress", { n ->
            dlg = null
            val files = selFiles; val out = FileOps.unique(File(path), if (n.endsWith(".zip")) n else "$n.zip")
            runTask("Compressing", { t -> t.total = files.sumOf { FileOps.size(it) }; Archive.zip(files, out, { t.done += it }, { t.cancel }) })
        }, { dlg = null })
        "delete" -> Confirm(if (useRecycle) "Move to Recycle Bin?" else "Delete permanently?",
            if (useRecycle) "${selFiles.size} item(s) can be restored from the Recycle Bin for ${Recycle.DAYS} days." else "${selFiles.size} item(s) will be deleted permanently.", "Delete",
            { dlg = null; delete(selFiles, if (useRecycle) 0 else 1) }, { dlg = null })
        "perm" -> Confirm("Delete permanently?", "${selFiles.size} item(s) will be deleted and can't be restored.", "Delete", { dlg = null; delete(selFiles, 1) }, { dlg = null })
        "secure" -> Confirm("Secure delete?", "Contents of ${selFiles.size} item(s) are overwritten with random data, then deleted. This can't be undone.", "Overwrite & delete", { dlg = null; delete(selFiles, 2) }, { dlg = null })
    }
    props?.let { PropsDialog(it) { props = null } }
    editor?.let { TextEditor(it) { editor = null; ver++ } }
    pdf?.let { PdfViewer(it) { pdf = null } }
    audio?.let { AudioPlayer(it) { audio = null } }
    video?.let { VideoPlayer(it) { video = null } }
    gallery?.let { (l, i) -> ImageGallery(l, i) { gallery = null } }
    archive?.let { a -> ArchiveDialog(a, { dest -> archive = null; extract(a, dest) }, { archive = null }) }
    tool?.let { t ->
        val close: () -> Unit = { tool = null; ver++ }
        val open: (File) -> Unit = { f -> tool = null; if (f.isDirectory) go(f.path) else { go(f.parent ?: ""); openFile(f) } }
        when (t) {
            "search" -> SearchTool(toolRoot(), open, close)
            "analyzer" -> AnalyzerTool(toolRoot(), open, close)
            "dups" -> DuplicatesTool(toolRoot(), close)
            "apps" -> AppsTool(close)
            "recycle" -> RecycleTool(close)
            "share" -> ShareTool(toolRoot(), close)
            "net" -> NetworkTool(close)
            "ftpd" -> FtpServerTool(toolRoot(), close)
            "cleaner" -> FullDialog("Media & free up space", close) { Files(tick) { ver++ } }
        }
    }
}
