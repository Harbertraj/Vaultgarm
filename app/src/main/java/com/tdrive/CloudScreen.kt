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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.Coil
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

@Composable fun CloudThumb(id: String, t: Int) {
    val c = LocalContext.current
    val url by produceState<String?>(null, id) { value = withContext(Dispatchers.IO) { Tg.fileUrl(c, id) } }
    Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant), Alignment.Center) {
        if (url != null) AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(icon(t), null, tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable fun VaultGate(onOpen: () -> Unit) {
    val c = LocalContext.current
    val has = remember { Vault.hasPin(c) }
    var pin by remember { mutableStateOf("") }; var pin2 by remember { mutableStateOf("") }; var err by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        IconBubble(Icons.Rounded.Lock, MaterialTheme.colorScheme.primary, 80.dp)
        Text(if (has) "Private Vault" else "Create your Vault PIN", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text("Vault files are encrypted on your phone before they reach Telegram, and hidden from every other list. The vault locks when you leave the app.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        val kb = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
        OutlinedTextField(pin, { pin = it.filter(Char::isDigit).take(8) }, label = { Text("PIN (4–8 digits)") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = kb)
        if (!has) OutlinedTextField(pin2, { pin2 = it.filter(Char::isDigit).take(8) }, label = { Text("Repeat PIN") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = kb)
        err?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button({
            if (has) { if (Vault.check(c, pin)) onOpen() else err = "Wrong PIN" }
            else if (pin.length >= 4 && pin == pin2) { Vault.setPin(c, pin); onOpen() }
            else err = "PINs must match and be 4–8 digits"
        }) { Text(if (has) "Unlock" else "Create PIN") }
    }
}

private fun joinPath(parent: String, name: String) = if (parent.isEmpty()) name else "$parent/$name"
private val typeNames = listOf("Photo", "Video", "Music", "Document")

@Composable private fun SectionLabel(t: String) {
    Text(t, Modifier.padding(20.dp, 10.dp, 20.dp, 2.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Folder list for "Move to folder" and "Move folder", indented like a tree. [exclude] hides a folder and everything inside it. */
@Composable fun FolderTree(folders: List<String>, exclude: String?, rootLabel: String, onNew: (() -> Unit)? = null, onPick: (String) -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState())) {
        FolderTreeRow(rootLabel, 0, Icons.Rounded.Cloud) { onPick("") }
        folders.filter { exclude == null || (it != exclude && !it.startsWith("$exclude/")) }.forEach { p ->
            FolderTreeRow(Cloud.leafOf(p), Cloud.depthOf(p), Icons.Rounded.Folder) { onPick(p) }
        }
        if (onNew != null) TextButton(onNew) { Icon(Icons.Rounded.CreateNewFolder, null, Modifier.size(18.dp)); Text("  New folder…") }
    }
}

@Composable private fun FolderTreeRow(label: String, depth: Int, icon: ImageVector, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)
        .padding(start = (8 + depth * 16).dp, top = 12.dp, bottom = 12.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Text(label, Modifier.padding(start = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable private fun FolderRow(path: String, files: Int, bytes: Long, showParent: Boolean, onOpen: () -> Unit, onRename: () -> Unit, onMove: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val parent = Cloud.parentOf(path)
    VRow(modifier = Modifier.clickable(onClick = onOpen),
        headlineContent = { Text(Cloud.leafOf(path), maxLines = 1) },
        supportingContent = {
            Text(listOfNotNull(if (showParent && parent.isNotEmpty()) parent else null, "$files file${if (files == 1) "" else "s"}", if (files > 0) size(bytes) else null).joinToString(" · "), maxLines = 1)
        },
        leadingContent = { IconBubble(Icons.Rounded.Folder, Gold, 48.dp) },
        trailingContent = {
            Box {
                IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "Folder options") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Open") }, { menu = false; onOpen() }, leadingIcon = { Icon(Icons.Rounded.FolderOpen, null) })
                    DropdownMenuItem({ Text("Rename") }, { menu = false; onRename() }, leadingIcon = { Icon(Icons.Rounded.Edit, null) })
                    DropdownMenuItem({ Text("Move to…") }, { menu = false; onMove() }, leadingIcon = { Icon(Icons.Rounded.DriveFileMove, null) })
                    DropdownMenuItem({ Text("Delete folder") }, { menu = false; onDelete() }, leadingIcon = { Icon(Icons.Rounded.Delete, null) })
                }
            }
        })
}

@Composable fun CloudTab(tick: Int) {
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    var q by remember { mutableStateOf("") }; var ver by remember { mutableIntStateOf(0) }
    var f by remember { mutableStateOf<String?>(null) }   // null all | #fav | #trash | #vault | u:<folder path> | d:<device folder>
    var sort by remember { mutableIntStateOf(0) }; var sortMenu by remember { mutableStateOf(false) }
    var typeF by remember { mutableIntStateOf(-1) }        // -1 everything, else 0 photos, 1 videos, 2 music, 3 documents
    var sel by remember { mutableStateOf(setOf<String>()) }
    var pending by remember { mutableStateOf(setOf<String>()) }
    var target by remember { mutableStateOf<String?>(null) }   // folder path the open dialog is about
    var uploadTo by remember { mutableStateOf("") }
    var menuId by remember { mutableStateOf<String?>(null) }; var more by remember { mutableStateOf(false) }
    var dlg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var backup by remember { mutableStateOf(false) }
    var pickerOpen by remember { mutableStateOf(false) }
    // the global search sends people here with a search text
    LaunchedEffect(Nav.cloudQuery) { Nav.cloudQuery?.let { q = it; f = null; sel = emptySet(); Nav.cloudQuery = null } }

    val entries = remember(tick, ver) { Cloud.entries(c) }
    val allFolders = remember(tick, ver) { Cloud.folders(c) }
    val rootFolders = Cloud.children(allFolders, "")
    val visible = entries.filter { !it.inTrash && !it.inVault }
    val vaultItems = entries.filter { !it.inTrash && it.inVault }
    val binned = entries.filter { it.inTrash }
    val devFolders = visible.map { it.optString("fo", "Other") }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
    val cur = f
    val curPath = if (cur != null && cur.startsWith("u:")) cur.drop(2) else ""
    val inFolder = curPath.isNotEmpty()
    fun inTree(p: String) = visible.filter { it.cfolder == p || it.cfolder.startsWith("$p/") }

    val base = when {
        cur == "#trash" -> binned
        cur == "#vault" -> if (Vault.open) vaultItems else emptyList()
        cur == "#fav" -> visible.filter { it.fav }
        inFolder -> if (q.isBlank()) visible.filter { it.cfolder == curPath } else inTree(curPath)   // searching looks inside sub-folders too
        cur != null && cur.startsWith("d:") -> visible.filter { it.optString("fo", "Other") == cur.drop(2) }
        else -> visible
    }
    val shown = base.filter { (typeF < 0 || it.optInt("t", 3) == typeF) && (q.isBlank() || it.optString("n").contains(q, true)) }.let { l ->
        when (sort) {
            1 -> l.sortedByDescending { it.optLong("d") }
            2 -> l.sortedBy { it.optLong("d") }
            3 -> l.sortedByDescending { it.optLong("s") }
            4 -> l.sortedBy { it.optString("n").lowercase() }
            else -> l.reversed()
        }
    }
    // folders inside the current place; while searching, every folder below it whose name matches
    val folderRows = when {
        cur != null && !inFolder -> emptyList<String>()
        q.isBlank() -> Cloud.children(allFolders, curPath)
        else -> allFolders.filter { (curPath.isEmpty() || it.startsWith("$curPath/")) && Cloud.leafOf(it).contains(q, true) }
    }
    val chosen = shown.filter { it.cid in sel }
    val df = remember { SimpleDateFormat("d MMM yyyy", Locale.getDefault()) }
    val locked = cur == "#vault" && !Vault.open

    fun setTrash(ids: Set<String>, on: Boolean) {
        Cloud.edit(c, ids) { if (on) { it.put("x", true); it.put("xt", System.currentTimeMillis()) } else { it.remove("x"); it.remove("xt") } }
        sel = emptySet(); ver++
    }
    /** [path] "" = top level (no folder) */
    fun moveTo(ids: Set<String>, path: String) {
        Cloud.edit(c, ids) { if (path.isEmpty()) it.remove("cf") else it.put("cf", path) }
        sel = emptySet(); pending = emptySet(); dlg = null; ver++
        toast(c, if (path.isEmpty()) "Moved to the top level" else "Moved to ${Cloud.leafOf(path)}")
    }
    fun toVault(list: List<JSONObject>, on: Boolean) {
        val ok = if (on) list.filter { it.encrypted } else list
        if (on && ok.size < list.size) toast(c, "Only encrypted files can go in the Vault. Turn on encryption in Settings and back up again.")
        Cloud.edit(c, ok.map { it.cid }.toSet()) { it.put("v", on) }
        sel = emptySet(); ver++
    }
    /** keeps the screen on the same folder after it was renamed or moved */
    fun remapView(old: String, new: String) {
        if (inFolder && (curPath == old || curPath.startsWith("$old/"))) f = "u:" + new + curPath.removePrefix(old)
    }
    fun fetch(list: List<JSONObject>) {
        scope.launch {
            var ok = 0; var where = ""
            for ((i, o) in list.withIndex()) {
                busy = "Downloading ${i + 1}/${list.size}"
                val r = withContext(Dispatchers.IO) { Tg.fetch(c, o) }
                if (r != null) { ok++; where = r }
            }
            busy = null; sel = emptySet()
            toast(c, if (ok == list.size) "Saved to $where" else "$ok of ${list.size} downloaded. Check connection and passphrase")
        }
    }
    val openDir = File(c.cacheDir, "cloud-open")
    /** Downloads (and decrypts) the file to a temporary place, then hands it to another app. */
    fun openCloudFile(o: JSONObject) {
        scope.launch {
            busy = "Opening ${o.optString("n")}…"
            val file = withContext(Dispatchers.IO) { openDir.deleteRecursively(); Tg.download(c, o, openDir) }
            busy = null
            if (file == null) toast(c, "Couldn't open it. Check connection and passphrase") else openExternal(c, file)
        }
    }
    fun share(list: List<JSONObject>) {
        scope.launch {
            withContext(Dispatchers.IO) { openDir.deleteRecursively() }
            val files = mutableListOf<File>()
            for ((i, o) in list.withIndex()) {
                busy = "Preparing ${i + 1}/${list.size}"
                withContext(Dispatchers.IO) { Tg.download(c, o, openDir) }?.let { files += it }
            }
            busy = null; sel = emptySet()
            if (files.isEmpty()) toast(c, "Couldn't prepare the file. Check connection and passphrase")
            else { if (files.size < list.size) toast(c, "${files.size} of ${list.size} could be shared"); shareFiles(c, files) }
        }
    }
    /** Uploads what the in-app picker returned. Picked folders keep their structure: each sub-folder is created in the cloud under [folder]. */
    fun uploadPicked(items: List<Picked>, folder: String) {
        val err = Tg.setupError(c)
        if (err != null) { toast(c, err); return }
        scope.launch {
            var ok = 0
            for ((i, p) in items.withIndex()) {
                busy = "Uploading ${i + 1}/${items.size}"
                val ok1 = withContext(Dispatchers.IO) {
                    val path = joinPath(folder, p.folder)
                    val target = if (path.isEmpty()) "" else ensureCloudFolder(c, path)
                    Tg.upload(c, p.media, false, target)
                }
                if (ok1) ok++
            }
            busy = null; ver++
            toast(c, if (ok == items.size) "$ok file(s) uploaded" else "$ok of ${items.size} uploaded. Check connection and file access")
        }
    }

    BackHandler(enabled = sel.isNotEmpty()) { sel = emptySet() }
    // back goes up one folder, then to "All"
    BackHandler(enabled = sel.isEmpty() && cur != null) {
        val up = Cloud.parentOf(curPath)
        f = if (inFolder && up.isNotEmpty()) "u:$up" else null
    }

    val chips = rememberHideOnScroll(cur)

    Column(Modifier.nestedScroll(chips)) {
        if (sel.isEmpty()) Header("Telegram Cloud", "${visible.size} files · ${size(visible.sumOf { it.optLong("s") })} · any size", chips.visible)
        else SelBar(sel.size, { sel = emptySet() }, { sel = shown.map { it.cid }.toSet() }) {
            if (cur == "#trash") {
                IconButton({ setTrash(sel, false) }) { Icon(Icons.Rounded.Restore, "Restore") }
                IconButton({ pending = sel; dlg = "delForever" }) { Icon(Icons.Rounded.DeleteForever, "Delete forever") }
            } else {
                IconButton({ val on = !chosen.all { it.fav }; Cloud.edit(c, sel) { it.put("fv", on) }; sel = emptySet(); ver++ }) { Icon(Icons.Rounded.Star, "Favourite") }
                IconButton({ pending = sel; dlg = "move" }) { Icon(Icons.Rounded.DriveFileMove, "Move to folder") }
                Box {
                    IconButton({ more = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                    DropdownMenu(more, { more = false }) {
                        DropdownMenuItem({ Text("Download") }, { more = false; fetch(chosen) }, leadingIcon = { Icon(Icons.Rounded.Download, null) })
                        DropdownMenuItem({ Text("Share") }, { more = false; share(chosen) }, leadingIcon = { Icon(Icons.Rounded.Share, null) })
                        if (sel.size == 1) {
                            DropdownMenuItem({ Text("Rename") }, { more = false; pending = sel; dlg = "renameFile" }, leadingIcon = { Icon(Icons.Rounded.Edit, null) })
                            DropdownMenuItem({ Text("Details") }, { more = false; pending = sel; dlg = "info" }, leadingIcon = { Icon(Icons.Rounded.Info, null) })
                        }
                        DropdownMenuItem({ Text(if (cur == "#vault") "Remove from Vault" else "Move to Vault") }, { more = false; toVault(chosen, cur != "#vault") }, leadingIcon = { Icon(Icons.Rounded.Lock, null) })
                        DropdownMenuItem({ Text("Move to trash") }, { more = false; setTrash(sel, true) }, leadingIcon = { Icon(Icons.Rounded.Delete, null) })
                    }
                }
            }
        }
        CollapsingChips(chips.visible) {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { VChip(cur == null, { f = null; sel = emptySet() }, { Text("All") }) }
                item { VChip(cur == "#fav", { f = "#fav"; sel = emptySet() }, { Text("Favourites · ${visible.count { it.fav }}") }, leadingIcon = { Icon(Icons.Rounded.Star, null, Modifier.size(18.dp)) }) }
                item { VChip(cur == "#vault", { f = "#vault"; sel = emptySet() }, { Text(if (Vault.open) "Vault · ${vaultItems.size}" else "Vault") }, leadingIcon = { Icon(if (Vault.open) Icons.Rounded.LockOpen else Icons.Rounded.Lock, null, Modifier.size(18.dp)) }) }
                item { VChip(cur == "#trash", { f = "#trash"; sel = emptySet() }, { Text("Trash · ${binned.size}") }, leadingIcon = { Icon(Icons.Rounded.Delete, null, Modifier.size(18.dp)) }) }
            }
            // top-level folders (sub-folders are listed inside), then the folders the files came from on this device
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { AssistChip({ dlg = "newFolder" }, { Text(if (inFolder) "New subfolder" else "New folder") }, leadingIcon = { Icon(Icons.Rounded.CreateNewFolder, null, Modifier.size(18.dp)) }) }
                items(rootFolders) { n -> VChip(curPath == n || curPath.startsWith("$n/"), { f = "u:$n"; sel = emptySet() }, { Text("$n · ${inTree(n).size}") }, leadingIcon = { Icon(Icons.Rounded.Folder, null, Modifier.size(18.dp)) }) }
                items(devFolders) { e -> VChip(cur == "d:${e.key}", { f = "d:${e.key}"; sel = emptySet() }, { Text("${e.key} · ${e.value}") }, leadingIcon = { Icon(Icons.Rounded.PhoneAndroid, null, Modifier.size(18.dp)) }) }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 16.dp + LocalDockPad.current)) {
            item {
                if (sel.isEmpty()) HeroCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.CloudDone, null, Modifier.size(36.dp))
                        Column(Modifier.padding(start = 14.dp)) {
                            Text(size(visible.sumOf { it.optLong("s") }), style = MaterialTheme.typography.headlineMedium)
                            Text("stored in your Telegram channel", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    HeroButton("Backup & sync", Icons.Rounded.CloudUpload) { backup = true }
                }
                SearchBar(q, { q = it }, if (inFolder) "Search in ${Cloud.leafOf(curPath)}" else "Search your cloud") {
                    Box {
                        IconButton({ sortMenu = true }) { Icon(Icons.Rounded.FilterList, "Sort and filter") }
                        DropdownMenu(sortMenu, { sortMenu = false }) {
                            Text("Sort by", Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            listOf("Recently backed up", "Newest files", "Oldest files", "Largest", "Name").forEachIndexed { i, s ->
                                DropdownMenuItem({ Text(s) }, { sort = i; sortMenu = false }, leadingIcon = if (sort == i) ({ Icon(Icons.Rounded.Check, null) }) else null)
                            }
                            Text("Show", Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            listOf(-1 to "Everything", 0 to "Photos", 1 to "Videos", 2 to "Music", 3 to "Documents").forEach { (k, s) ->
                                DropdownMenuItem({ Text(s) }, { typeF = k; sortMenu = false }, leadingIcon = if (typeF == k) ({ Icon(Icons.Rounded.Check, null) }) else null)
                            }
                        }
                    }
                }
                if (inFolder) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ f = null; sel = emptySet() }) { Icon(Icons.Rounded.Cloud, null, Modifier.size(18.dp)); Text("  Cloud") }
                    val parts = curPath.split('/')
                    parts.forEachIndexed { i, name ->
                        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton({ f = "u:" + parts.take(i + 1).joinToString("/"); sel = emptySet() }) {
                            Text(name, fontWeight = if (i == parts.lastIndex) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
                        }
                    }
                }
                val tools = sel.isEmpty() && (cur == null || inFolder)
                if (tools || (sel.isEmpty() && typeF >= 0)) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (tools) {
                        AssistChip({ uploadTo = curPath; pickerOpen = true }, { Text(if (inFolder) "Upload here" else "Upload files") }, leadingIcon = { Icon(Icons.Rounded.UploadFile, null, Modifier.size(18.dp)) })
                        AssistChip({ dlg = "newFolder" }, { Text(if (inFolder) "New subfolder" else "New folder") }, leadingIcon = { Icon(Icons.Rounded.CreateNewFolder, null, Modifier.size(18.dp)) })
                        if (inFolder) {
                            AssistChip({ target = curPath; dlg = "renameFolder" }, { Text("Rename") }, leadingIcon = { Icon(Icons.Rounded.Edit, null, Modifier.size(18.dp)) })
                            AssistChip({ target = curPath; dlg = "moveFolder" }, { Text("Move") }, leadingIcon = { Icon(Icons.Rounded.DriveFileMove, null, Modifier.size(18.dp)) })
                            AssistChip({ target = curPath; dlg = "deleteFolder" }, { Text("Delete") }, leadingIcon = { Icon(Icons.Rounded.Delete, null, Modifier.size(18.dp)) })
                        }
                    }
                    if (typeF >= 0) AssistChip({ typeF = -1 }, { Text("Only ${listOf("photos", "videos", "music", "documents")[typeF.coerceIn(0, 3)]}") }, trailingIcon = { Icon(Icons.Rounded.Close, "Clear filter", Modifier.size(16.dp)) })
                }
                if (cur == "#trash") Row(Modifier.padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Trash only hides items here and is emptied after ${Cloud.TRASH_DAYS} days. The copy stays in your Telegram channel; delete it there to remove it fully.", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (binned.isNotEmpty()) TextButton({ pending = binned.map { it.cid }.toSet(); dlg = "delForever" }) { Text("Empty") }
                }
                if (cur == "#vault" && Vault.open) TextButton({ Vault.open = false }, Modifier.padding(horizontal = 8.dp)) { Icon(Icons.Rounded.Lock, null, Modifier.size(18.dp)); Text("  Lock now") }
                Busy(busy)
            }
            if (locked) item { VaultGate { Vault.open = true; ver++ } }
            else {
                if (folderRows.isNotEmpty() && sel.isEmpty()) {
                    item { SectionLabel("Folders · ${folderRows.size}") }
                    items(folderRows, key = { "folder:$it" }) { p ->
                        val inside = inTree(p)
                        FolderRow(p, inside.size, inside.sumOf { it.optLong("s") }, q.isNotBlank(),
                            onOpen = { f = "u:$p"; q = ""; sel = emptySet() },
                            onRename = { target = p; dlg = "renameFolder" },
                            onMove = { target = p; dlg = "moveFolder" },
                            onDelete = { target = p; dlg = "deleteFolder" })
                    }
                    if (shown.isNotEmpty()) item { SectionLabel("Files · ${shown.size}") }
                }
                if (shown.isEmpty() && folderRows.isEmpty()) item {
                    when {
                        q.isNotBlank() || typeF >= 0 -> EmptyState(Icons.Rounded.Search, "Nothing matches", "Clear the search or the type filter.")
                        cur == "#fav" -> EmptyState(Icons.Rounded.Star, "No favourites yet", "Star a file to see it here.")
                        cur == "#trash" -> EmptyState(Icons.Rounded.Delete, "Trash is empty")
                        cur == "#vault" -> EmptyState(Icons.Rounded.Lock, "Nothing in the Vault yet", "In Photos, select items and choose Move to Vault.")
                        inFolder -> EmptyState(Icons.Rounded.FolderOpen, "This folder is empty", "Tap Upload here, create a subfolder, or select files and use Move to folder.")
                        else -> EmptyState(Icons.Rounded.CloudUpload, "No files here yet", "Tap Upload files or Backup & sync and your files appear here.")
                    }
                }
                items(shown, key = { it.cid }) { o ->
                    val id = o.cid; val picked = id in sel; val th = o.optString("th"); val t = o.optInt("t", 3)
                    VRow(modifier = Modifier.tapLong({
                            if (sel.isNotEmpty()) { sel = if (picked) sel - id else sel + id }
                            else if (cur == "#trash") { menuId = id }
                            else openCloudFile(o)
                        }, { sel = sel + id }),
                        selected = picked,
                        headlineContent = { Text(o.optString("n"), maxLines = 1) },
                        supportingContent = {
                            Text(listOfNotNull(o.cfolder.ifEmpty { o.optString("fo", "Other") }, size(o.optLong("s")), df.format(Date(o.optLong("d"))), if (o.encrypted) "encrypted" else null).joinToString(" · "), maxLines = 1)
                        },
                        leadingContent = {
                            if (sel.isNotEmpty()) Checkbox(picked, null, Modifier.size(48.dp))
                            else if (th.isNotEmpty()) CloudThumb(th, t)
                            else IconBubble(if (o.encrypted) Icons.Rounded.Lock else icon(t), MaterialTheme.colorScheme.primary, 48.dp)
                        },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (cur != "#trash" && sel.isEmpty()) IconButton({ Cloud.edit(c, setOf(id)) { it.put("fv", !it.fav) }; ver++ }) {
                                    Icon(if (o.fav) Icons.Rounded.Star else Icons.Rounded.StarBorder, "Favourite", tint = if (o.fav) Gold else MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Box {
                                    if (sel.isEmpty()) IconButton({ menuId = id }) { Icon(Icons.Rounded.MoreVert, "More") }
                                    DropdownMenu(menuId == id, { menuId = null }) {
                                        if (cur == "#trash") {
                                            DropdownMenuItem({ Text("Restore") }, { menuId = null; setTrash(setOf(id), false) }, leadingIcon = { Icon(Icons.Rounded.Restore, null) })
                                            DropdownMenuItem({ Text("Delete forever") }, { menuId = null; pending = setOf(id); dlg = "delForever" }, leadingIcon = { Icon(Icons.Rounded.DeleteForever, null) })
                                        } else {
                                            DropdownMenuItem({ Text("Open") }, { menuId = null; openCloudFile(o) }, leadingIcon = { Icon(Icons.Rounded.OpenInNew, null) })
                                            DropdownMenuItem({ Text("Download") }, { menuId = null; fetch(listOf(o)) }, leadingIcon = { Icon(Icons.Rounded.Download, null) })
                                            DropdownMenuItem({ Text("Share") }, { menuId = null; share(listOf(o)) }, leadingIcon = { Icon(Icons.Rounded.Share, null) })
                                            DropdownMenuItem({ Text("Rename") }, { menuId = null; pending = setOf(id); dlg = "renameFile" }, leadingIcon = { Icon(Icons.Rounded.Edit, null) })
                                            DropdownMenuItem({ Text("Move to folder…") }, { menuId = null; pending = setOf(id); dlg = "move" }, leadingIcon = { Icon(Icons.Rounded.DriveFileMove, null) })
                                            DropdownMenuItem({ Text("Details") }, { menuId = null; pending = setOf(id); dlg = "info" }, leadingIcon = { Icon(Icons.Rounded.Info, null) })
                                            DropdownMenuItem({ Text(if (o.inVault) "Remove from Vault" else "Move to Vault") }, { menuId = null; toVault(listOf(o), !o.inVault) }, leadingIcon = { Icon(Icons.Rounded.Lock, null) })
                                            DropdownMenuItem({ Text("Move to trash") }, { menuId = null; setTrash(setOf(id), true) }, leadingIcon = { Icon(Icons.Rounded.Delete, null) })
                                        }
                                    }
                                }
                            }
                        })
                }
            }
        }
    }

    if (backup) BackupScreen { backup = false; ver++ }
    if (pickerOpen) FilePicker(
        title = if (uploadTo.isEmpty()) "Upload to Cloud" else "Upload to ${Cloud.leafOf(uploadTo)}",
        onClose = { pickerOpen = false }
    ) { items -> pickerOpen = false; uploadPicked(items, uploadTo) }

    when (dlg) {
        "newFolder", "newFolderMove" -> {
            val mv = dlg == "newFolderMove"
            val parent = if (mv) "" else curPath
            NameDialog(if (parent.isEmpty()) "New folder" else "New folder in ${Cloud.leafOf(parent)}", "", "Create", { n ->
                val path = joinPath(parent, n)
                if (Cloud.addFolder(c, path)) { if (mv) moveTo(pending, path) else { dlg = null; ver++ } }
                else toast(c, "Name is empty, too long, already used, or contains /")
            }, { dlg = null })
        }
        "renameFolder" -> target?.let { old ->
            NameDialog("Rename folder", Cloud.leafOf(old), "Rename", { n ->
                if (Cloud.renameFolder(c, old, n)) { remapView(old, joinPath(Cloud.parentOf(old), n)); dlg = null; ver++ }
                else toast(c, "Name is empty, too long, already used, or contains /")
            }, { dlg = null })
        }
        "moveFolder" -> target?.let { src ->
            AlertDialog(onDismissRequest = { dlg = null }, title = { Text("Move “${Cloud.leafOf(src)}” to") },
                text = {
                    Box(Modifier.heightIn(max = 380.dp)) {
                        FolderTree(allFolders, src, "Top level") { dest ->
                            if (Cloud.moveFolder(c, src, dest)) { remapView(src, joinPath(dest, Cloud.leafOf(src))); dlg = null; ver++; toast(c, "Folder moved") }
                            else toast(c, "Can't move it there. A folder with that name may already exist, or it would be nested too deep.")
                        }
                    }
                }, confirmButton = {}, dismissButton = { TextButton({ dlg = null }) { Text("Cancel") } })
        }
        "deleteFolder" -> target?.let { p ->
            val files = inTree(p).size; val subs = allFolders.count { it.startsWith("$p/") }; val up = Cloud.parentOf(p)
            val text = "$files file(s) are kept in your cloud and move to ${if (up.isEmpty()) "the top level" else "“${Cloud.leafOf(up)}”"}." +
                if (subs > 0) " The $subs folder(s) inside it are removed too." else ""
            Confirm("Delete “${Cloud.leafOf(p)}”?", text, "Delete", {
                Cloud.deleteFolder(c, p)
                if (inFolder && (curPath == p || curPath.startsWith("$p/"))) f = if (up.isEmpty()) null else "u:$up"
                dlg = null; ver++
            }, { dlg = null })
        }
        "move" -> AlertDialog(onDismissRequest = { dlg = null }, title = { Text("Move to folder") },
            text = {
                Box(Modifier.heightIn(max = 380.dp)) {
                    FolderTree(allFolders, null, "No folder (top level)", onNew = { dlg = "newFolderMove" }) { dest -> moveTo(pending, dest) }
                }
            }, confirmButton = {}, dismissButton = { TextButton({ dlg = null }) { Text("Cancel") } })
        "renameFile" -> entries.firstOrNull { it.cid in pending }?.let { o ->
            NameDialog("Rename file", o.optString("n"), "Rename", { n ->
                if (Cloud.renameFile(c, o.cid, n)) { pending = emptySet(); sel = emptySet(); dlg = null; ver++ }
                else toast(c, "Name is empty, too long, or contains /")
            }, { dlg = null })
        }
        "info" -> entries.firstOrNull { it.cid in pending }?.let { o ->
            AlertDialog(onDismissRequest = { dlg = null }, title = { Text(o.optString("n"), maxLines = 2) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            "Type" to typeNames.getOrElse(o.optInt("t", 3)) { "Document" },
                            "Size" to size(o.optLong("s")),
                            "File date" to df.format(Date(o.optLong("d"))),
                            "Cloud folder" to o.cfolder.ifEmpty { "None (top level)" },
                            "Came from" to o.optString("fo", "Other"),
                            "Encrypted" to if (o.encrypted) "Yes" else "No",
                            "Telegram parts" to "${o.optJSONArray("f")?.length() ?: 1}"
                        ).forEach { (k, v) ->
                            Row {
                                Text(k, Modifier.weight(0.4f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(v, Modifier.weight(0.6f))
                            }
                        }
                    }
                }, confirmButton = { TextButton({ dlg = null }) { Text("Close") } })
        }
        "delForever" -> Confirm("Delete forever?", "${pending.size} item(s) are removed from TDrive. The copy stays in your Telegram channel; delete it there to remove it fully.", "Delete", {
            Cloud.remove(c, pending); pending = emptySet(); sel = emptySet(); dlg = null; ver++
        }, { dlg = null })
    }
}
