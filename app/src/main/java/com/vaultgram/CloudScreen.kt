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

@Composable fun CloudTab(tick: Int) {
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    var q by remember { mutableStateOf("") }; var ver by remember { mutableIntStateOf(0) }
    var f by remember { mutableStateOf<String?>(null) }   // null all | #fav | #trash | #vault | u:<my folder> | d:<device folder>
    var sort by remember { mutableIntStateOf(0) }; var sortMenu by remember { mutableStateOf(false) }
    var sel by remember { mutableStateOf(setOf<String>()) }
    var pending by remember { mutableStateOf(setOf<String>()) }
    var menuId by remember { mutableStateOf<String?>(null) }; var more by remember { mutableStateOf(false) }
    var dlg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }

    val entries = remember(tick, ver) { Cloud.entries(c) }
    val myFolders = remember(ver) { Cloud.folders(c) }
    val visible = entries.filter { !it.inTrash && !it.inVault }
    val vaultItems = entries.filter { !it.inTrash && it.inVault }
    val binned = entries.filter { it.inTrash }
    val devFolders = visible.map { it.optString("fo", "Other") }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
    val cur = f
    val base = when {
        cur == "#trash" -> binned
        cur == "#vault" -> if (Vault.open) vaultItems else emptyList()
        cur == "#fav" -> visible.filter { it.fav }
        cur != null && cur.startsWith("u:") -> visible.filter { it.cfolder == cur.drop(2) }
        cur != null && cur.startsWith("d:") -> visible.filter { it.optString("fo", "Other") == cur.drop(2) }
        else -> visible
    }
    val shown = base.filter { q.isBlank() || it.optString("n").contains(q, true) }.let { l ->
        when (sort) {
            1 -> l.sortedByDescending { it.optLong("d") }
            2 -> l.sortedBy { it.optLong("d") }
            3 -> l.sortedByDescending { it.optLong("s") }
            4 -> l.sortedBy { it.optString("n").lowercase() }
            else -> l.reversed()
        }
    }
    val chosen = shown.filter { it.cid in sel }
    val df = remember { SimpleDateFormat("d MMM yyyy", Locale.getDefault()) }
    val locked = cur == "#vault" && !Vault.open

    fun setTrash(ids: Set<String>, on: Boolean) {
        Cloud.edit(c, ids) { if (on) { it.put("x", true); it.put("xt", System.currentTimeMillis()) } else { it.remove("x"); it.remove("xt") } }
        sel = emptySet(); ver++
    }
    fun moveTo(ids: Set<String>, name: String?) {
        Cloud.edit(c, ids) { if (name == null) it.remove("cf") else it.put("cf", name) }
        sel = emptySet(); pending = emptySet(); dlg = null; ver++
        toast(c, if (name == null) "Removed from folder" else "Moved to $name")
    }
    fun toVault(list: List<JSONObject>, on: Boolean) {
        val ok = if (on) list.filter { it.encrypted } else list
        if (on && ok.size < list.size) toast(c, "Only encrypted files can go in the Vault. Turn on encryption in Settings and back up again.")
        Cloud.edit(c, ok.map { it.cid }.toSet()) { it.put("v", on) }
        sel = emptySet(); ver++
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
    BackHandler(enabled = sel.isNotEmpty()) { sel = emptySet() }

    Column {
        if (sel.isEmpty()) Header("Telegram Cloud", "${visible.size} files · ${size(visible.sumOf { it.optLong("s") })} · any size")
        else SelBar(sel.size, { sel = emptySet() }, { sel = shown.map { it.cid }.toSet() }) {
            if (cur == "#trash") {
                IconButton({ setTrash(sel, false) }) { Icon(Icons.Rounded.Restore, "Restore") }
                IconButton({ pending = sel; dlg = "delForever" }) { Icon(Icons.Rounded.DeleteForever, "Delete forever") }
            } else {
                IconButton({ val on = !chosen.all { it.fav }; Cloud.edit(c, sel) { it.put("fv", on) }; sel = emptySet(); ver++ }) { Icon(Icons.Rounded.Star, "Favourite") }
                IconButton({ pending = sel; dlg = "move" }) { Icon(Icons.Rounded.FolderOpen, "Move to folder") }
                Box {
                    IconButton({ more = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                    DropdownMenu(more, { more = false }) {
                        DropdownMenuItem({ Text("Download") }, { more = false; fetch(chosen) }, leadingIcon = { Icon(Icons.Rounded.Download, null) })
                        DropdownMenuItem({ Text(if (cur == "#vault") "Remove from Vault" else "Move to Vault") }, { more = false; toVault(chosen, cur != "#vault") }, leadingIcon = { Icon(Icons.Rounded.Lock, null) })
                        DropdownMenuItem({ Text("Move to trash") }, { more = false; setTrash(sel, true) }, leadingIcon = { Icon(Icons.Rounded.Delete, null) })
                    }
                }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 16.dp)) {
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
            HeroButton("Back up photos & videos", Icons.Rounded.CloudUpload) { val e = Tg.setupError(c); if (e != null) toast(c, e) else { backupNow(c); toast(c, "Backup started in background") } }
        }
        SearchBar(q, { q = it }, "Search your cloud") {
            Box {
                IconButton({ sortMenu = true }) { Icon(Icons.Rounded.FilterList, "Sort") }
                DropdownMenu(sortMenu, { sortMenu = false }) {
                    listOf("Recently backed up", "Newest files", "Oldest files", "Largest", "Name").forEachIndexed { i, s ->
                        DropdownMenuItem({ Text(s) }, { sort = i; sortMenu = false }, leadingIcon = if (sort == i) ({ Icon(Icons.Rounded.Check, null) }) else null)
                    }
                }
            }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { VChip(cur == null, { f = null; sel = emptySet() }, { Text("All") }) }
            item { VChip(cur == "#fav", { f = "#fav"; sel = emptySet() }, { Text("Favourites · ${visible.count { it.fav }}") }, leadingIcon = { Icon(Icons.Rounded.Star, null, Modifier.size(18.dp)) }) }
            item { VChip(cur == "#vault", { f = "#vault"; sel = emptySet() }, { Text(if (Vault.open) "Vault · ${vaultItems.size}" else "Vault") }, leadingIcon = { Icon(if (Vault.open) Icons.Rounded.LockOpen else Icons.Rounded.Lock, null, Modifier.size(18.dp)) }) }
            item { VChip(cur == "#trash", { f = "#trash"; sel = emptySet() }, { Text("Trash · ${binned.size}") }, leadingIcon = { Icon(Icons.Rounded.Delete, null, Modifier.size(18.dp)) }) }
        }
        Text("My folders", Modifier.padding(20.dp, 12.dp, 20.dp, 2.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { AssistChip({ dlg = "newFolder" }, { Text("New folder") }, leadingIcon = { Icon(Icons.Rounded.CreateNewFolder, null, Modifier.size(18.dp)) }) }
            items(myFolders) { n -> VChip(cur == "u:$n", { f = "u:$n"; sel = emptySet() }, { Text("$n · ${visible.count { it.cfolder == n }}") }, leadingIcon = { Icon(Icons.Rounded.Folder, null, Modifier.size(18.dp)) }) }
        }
        if (devFolders.isNotEmpty()) {
            Text("From your device", Modifier.padding(20.dp, 12.dp, 20.dp, 2.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(devFolders) { e -> VChip(cur == "d:${e.key}", { f = "d:${e.key}"; sel = emptySet() }, { Text("${e.key} · ${e.value}") }, leadingIcon = { Icon(Icons.Rounded.Folder, null, Modifier.size(18.dp)) }) }
            }
        }
        if (cur != null && cur.startsWith("u:")) Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(cur.drop(2), Modifier.padding(start = 8.dp).weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 1)
            TextButton({ dlg = "renameFolder" }) { Text("Rename") }
            TextButton({ dlg = "deleteFolder" }) { Text("Delete") }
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
            if (shown.isEmpty()) item {
                when (cur) {
                    "#fav" -> EmptyState(Icons.Rounded.Star, "No favourites yet", "Star a file to see it here.")
                    "#trash" -> EmptyState(Icons.Rounded.Delete, "Trash is empty")
                    "#vault" -> EmptyState(Icons.Rounded.Lock, "Nothing in the Vault yet", "In Photos, select items and choose Move to Vault.")
                    else -> EmptyState(Icons.Rounded.CloudUpload, "No files here yet", "Back up photos or any file and it appears here.")
                }
            }
            items(shown, key = { it.cid }) { o ->
                val id = o.cid; val picked = id in sel; val th = o.optString("th"); val t = o.optInt("t", 3)
                VRow(modifier = Modifier.tapLong({ if (sel.isNotEmpty()) sel = if (picked) sel - id else sel + id else menuId = id }, { sel = sel + id }),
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
                                        DropdownMenuItem({ Text("Download") }, { menuId = null; fetch(listOf(o)) }, leadingIcon = { Icon(Icons.Rounded.Download, null) })
                                        DropdownMenuItem({ Text("Move to folder…") }, { menuId = null; pending = setOf(id); dlg = "move" }, leadingIcon = { Icon(Icons.Rounded.FolderOpen, null) })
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

    when (dlg) {
        "newFolder", "newFolderMove" -> {
            val mv = dlg == "newFolderMove"
            NameDialog("New folder", "", "Create", { n ->
                if (Cloud.addFolder(c, n)) { if (mv) moveTo(pending, n) else { dlg = null; ver++ } }
                else toast(c, "Name already used or invalid")
            }, { dlg = null })
        }
        "renameFolder" -> NameDialog("Rename folder", cur?.drop(2) ?: "", "Rename", { n ->
            val old = cur?.drop(2)
            if (old != null && Cloud.renameFolder(c, old, n)) { f = "u:$n"; dlg = null; ver++ } else toast(c, "Name already used or invalid")
        }, { dlg = null })
        "deleteFolder" -> Confirm("Delete folder?", "Files stay in your cloud. They just leave this folder.", "Delete", {
            cur?.drop(2)?.let { Cloud.deleteFolder(c, it) }; f = null; dlg = null; ver++
        }, { dlg = null })
        "move" -> AlertDialog(onDismissRequest = { dlg = null }, title = { Text("Move to folder") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    TextButton({ moveTo(pending, null) }) { Text("No folder") }
                    myFolders.forEach { n -> TextButton({ moveTo(pending, n) }) { Text(n) } }
                    TextButton({ dlg = "newFolderMove" }) { Text("+ New folder…") }
                }
            }, confirmButton = {}, dismissButton = { TextButton({ dlg = null }) { Text("Cancel") } })
        "delForever" -> Confirm("Delete forever?", "${pending.size} item(s) are removed from Vaultgram. The copy stays in your Telegram channel; delete it there to remove it fully.", "Delete", {
            Cloud.remove(c, pending); pending = emptySet(); sel = emptySet(); dlg = null; ver++
        }, { dlg = null })
    }
}
