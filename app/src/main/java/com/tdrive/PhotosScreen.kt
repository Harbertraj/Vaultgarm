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
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.state.ToggleableState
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

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable fun Photos(tick: Int) {
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    var view by remember { mutableStateOf("lib") }            // lib | albums | fav | trash
    var folder by remember { mutableStateOf<String?>(null) }
    var album by remember { mutableStateOf<String?>(null) }
    var sel by remember { mutableStateOf(setOf<String>()) }
    var viewer by remember { mutableStateOf<Pair<List<Media>, Int>?>(null) }
    var ver by remember { mutableIntStateOf(0) }; var rl by remember { mutableIntStateOf(0) }
    var dlg by remember { mutableStateOf<String?>(null) }
    var target by remember { mutableStateOf<String?>(null) }
    var cardMenu by remember { mutableStateOf<String?>(null) }
    var more by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    var filterSheet by remember { mutableStateOf(false) }

    var kind by remember { mutableIntStateOf(-1) }            // -1 photos and videos, 0 photos only, 1 videos only
    val all = remember(tick, rl) { Repo.loadVisual(c) }
    val bin = remember(tick, rl) { Repo.loadTrashed(c) }
    val done = remember(tick, ver) { Prefs(c).backed() }
    val fav = remember(ver) { Favs.keys(c) }
    val albums = remember(ver) { Albums.all(c) }
    val folders = remember(all) { all.groupingBy { it.folder }.eachCount().entries.sortedByDescending { it.value } }
    val a = album
    val pics = when {
        view == "fav" -> all.filter { it.key in fav }
        view == "trash" -> bin
        view == "albums" && a != null -> all.filter { it.key in (albums[a] ?: emptySet()) }
        view == "albums" -> emptyList()
        else -> all.filter { (folder == null || it.folder == folder) && (kind < 0 || it.type == kind) }
    }
    val chosen = pics.filter { it.key in sel }
    val memories = remember(all) {
        val now = Calendar.getInstance(); val cal = Calendar.getInstance()
        all.mapNotNull { m ->
            cal.timeInMillis = m.date
            val yrs = now.get(Calendar.YEAR) - cal.get(Calendar.YEAR)
            if (yrs > 0 && cal.get(Calendar.MONTH) == now.get(Calendar.MONTH) && cal.get(Calendar.DAY_OF_MONTH) == now.get(Calendar.DAY_OF_MONTH)) m to yrs else null
        }
    }
    val fmt = remember { SimpleDateFormat("EEE, d MMM yyyy", Locale.getDefault()) }
    val groups = remember(pics) { pics.groupBy { fmt.format(Date(it.date)) } }

    val req = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { sel = emptySet(); viewer = null; rl++ }
    fun requestMedia(list: List<Media>, mode: Int) {
        val r = mediaRequest(c, list.map { it.uri }, mode)
        if (r != null) req.launch(r) else toast(c, "This needs Android 11 or newer")
    }
    fun go(v: String) { view = v; album = null; folder = null; sel = emptySet() }
    fun runBackup(list: List<Media>, vault: Boolean) {
        val err = Tg.setupError(c, vault)
        if (err != null) { toast(c, err); return }
        scope.launch {
            val ok = mutableListOf<Media>()
            for ((i, m) in list.withIndex()) {
                busy = (if (vault) "Securing " else "Backing up ") + "${i + 1}/${list.size}"
                if (withContext(Dispatchers.IO) { Tg.upload(c, m, vault) }) ok += m
            }
            busy = null; sel = emptySet(); ver++
            toast(c, "${ok.size} of ${list.size} ${if (vault) "secured in Vault" else "backed up"}")
            if (vault && ok.isNotEmpty()) { if (Build.VERSION.SDK_INT >= 30) requestMedia(ok, 0) else toast(c, "Remove the originals manually (auto-removal needs Android 11+)") }
        }
    }
    BackHandler(enabled = sel.isNotEmpty() || (view == "albums" && album != null)) { if (sel.isNotEmpty()) sel = emptySet() else album = null }

    val chips = rememberHideOnScroll(view, folder, album)

    Column(Modifier.nestedScroll(chips)) {
        if (sel.isEmpty()) {
            val title = when { view == "albums" -> a ?: "Albums"; view == "fav" -> "Favourites"; view == "trash" -> "Trash"; else -> "Photos" }
            val sub = when {
                view == "lib" -> "${all.count { it.type == 0 }} photos · ${all.count { it.type == 1 }} videos · ${all.count { it.key in done }} backed up"
                view == "albums" && a == null -> "${albums.size} albums · long-press to edit"
                view == "trash" -> "${bin.size} items · Android keeps them 30 days"
                else -> "${pics.size} items"
            }
            Header(title, sub, chips.visible)
        } else SelBar(sel.size, { sel = emptySet() }, { sel = pics.map { it.key }.toSet() }) {
            if (view == "trash") {
                IconButton({ requestMedia(chosen, 1) }) { Icon(Icons.Rounded.Restore, "Restore") }
                IconButton({ dlg = "delForever" }) { Icon(Icons.Rounded.DeleteForever, "Delete forever") }
            } else {
                IconButton({ Favs.toggle(c, sel); sel = emptySet(); ver++ }) { Icon(Icons.Rounded.Favorite, "Favourite") }
                IconButton({ dlg = "pickAlbum" }) { Icon(Icons.Rounded.PlaylistAdd, "Add to album") }
                IconButton({ runBackup(chosen, false) }) { Icon(Icons.Rounded.CloudUpload, "Back up") }
                Box {
                    IconButton({ more = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                    DropdownMenu(more, { more = false }) {
                        DropdownMenuItem({ Text("Move to Vault") }, { more = false; dlg = "vault" }, leadingIcon = { Icon(Icons.Rounded.Lock, null) })
                        if (Build.VERSION.SDK_INT >= 30) DropdownMenuItem({ Text("Move to trash") }, { more = false; requestMedia(chosen, 0) }, leadingIcon = { Icon(Icons.Rounded.Delete, null) })
                        if (view == "albums" && a != null) DropdownMenuItem({ Text("Remove from album") }, { more = false; Albums.removeFrom(c, a, sel); sel = emptySet(); ver++ }, leadingIcon = { Icon(Icons.Rounded.RemoveCircleOutline, null) })
                    }
                }
            }
        }
        CollapsingChips(chips.visible) {
            // one slim row: the views, plus a single Filter chip that opens type + folder options
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { VChip(view == "lib", { go("lib") }, { Text("Library") }) }
                item { VChip(view == "albums", { go("albums") }, { Text("Albums") }) }
                item { VChip(view == "fav", { go("fav") }, { Text("Favourites") }) }
                if (Build.VERSION.SDK_INT >= 30) item { VChip(view == "trash", { go("trash") }, { Text("Trash") }) }
                if (view == "lib") item {
                    val n = (if (kind >= 0) 1 else 0) + (if (folder != null) 1 else 0)
                    VChip(n > 0, { filterSheet = true }, { Text(if (n > 0) "Filter · $n" else "Filter") },
                        leadingIcon = { Icon(Icons.Rounded.FilterList, null, Modifier.size(18.dp)) })
                }
            }
        }
        if (view == "albums" && a != null) Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({ target = a; dlg = "renameAlbum" }) { Text("Rename") }
            TextButton({ target = a; dlg = "deleteAlbum" }) { Text("Delete album") }
        }
        Busy(busy)
        if (view == "albums" && a == null) {
            LazyVerticalGrid(GridCells.Fixed(2), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 16.dp + LocalDockPad.current), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Card(Modifier.fillMaxWidth().aspectRatio(1f).clickable { dlg = "newAlbum" }, shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
                        Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
                            Icon(Icons.Rounded.CreateNewFolder, null, Modifier.size(40.dp), MaterialTheme.colorScheme.primary)
                            Text("New album", Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                items(albums.keys.toList()) { n ->
                    val keys = albums[n] ?: emptySet()
                    val cover = all.firstOrNull { it.key in keys }
                    val count = all.count { it.key in keys }
                    Box {
                        Card(Modifier.fillMaxWidth().tapLong({ album = n }, { cardMenu = n }), shape = RoundedCornerShape(24.dp)) {
                            Box(Modifier.fillMaxWidth().aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant)) {
                                if (cover != null) AsyncImage(cover.uri, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                else Icon(Icons.Rounded.PhotoAlbum, null, Modifier.align(Alignment.Center).size(40.dp), MaterialTheme.colorScheme.primary)
                                Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.65f)))).padding(12.dp)) {
                                    Text(n, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1)
                                    Text("$count items", color = Color.White.copy(.8f), style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                        DropdownMenu(cardMenu == n, { cardMenu = null }) {
                            DropdownMenuItem({ Text("Rename") }, { cardMenu = null; target = n; dlg = "renameAlbum" }, leadingIcon = { Icon(Icons.Rounded.Edit, null) })
                            DropdownMenuItem({ Text("Delete album") }, { cardMenu = null; target = n; dlg = "deleteAlbum" }, leadingIcon = { Icon(Icons.Rounded.Delete, null) })
                        }
                    }
                }
            }
        } else {
            LazyVerticalGrid(GridCells.Adaptive(112.dp), Modifier.fillMaxSize().padding(top = 6.dp), contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = LocalDockPad.current), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (view == "lib" && folder == null && sel.isEmpty() && memories.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        Text("On this day", Modifier.padding(8.dp, 10.dp, 8.dp, 10.dp), style = MaterialTheme.typography.titleMedium)
                        LazyRow(contentPadding = PaddingValues(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(memories.take(30)) { (m, yrs) ->
                                Box(Modifier.size(width = 132.dp, height = 176.dp).clip(RoundedCornerShape(22.dp)).clickable { viewer = memories.map { it.first } to memories.indexOfFirst { it.first.key == m.key } }) {
                                    AsyncImage(m.uri, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                    Text(if (yrs == 1) "1 year ago" else "$yrs years ago", Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.7f)))).padding(12.dp), Color.White, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
                if (view == "trash") item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Tap to select. Items are removed by Android after 30 days.", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (bin.isNotEmpty()) TextButton({ dlg = "emptyTrash" }) { Text("Empty") }
                    }
                }
                if (pics.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    when (view) {
                        "fav" -> EmptyState(Icons.Rounded.Favorite, "No favourites yet", "Tap the heart on a photo to add it here.")
                        "trash" -> EmptyState(Icons.Rounded.Delete, "Trash is empty")
                        "albums" -> EmptyState(Icons.Rounded.PhotoAlbum, "This album is empty", "Select photos and use Add to album.")
                        else -> EmptyState(Icons.Rounded.PhotoLibrary, "No photos found", "Photos and videos on this phone show up here.")
                    }
                }
                groups.forEach { (day, list) ->
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(day, Modifier.weight(1f).padding(8.dp, 14.dp, 8.dp, 6.dp), style = MaterialTheme.typography.titleMedium)
                            // while selecting, a check box at the right end selects or clears that whole day
                            if (sel.isNotEmpty()) {
                                val keys = list.map { it.key }
                                val n = keys.count { it in sel }
                                TriStateCheckbox(
                                    state = when { n == 0 -> ToggleableState.Off; n == keys.size -> ToggleableState.On; else -> ToggleableState.Indeterminate },
                                    onClick = { sel = if (n == keys.size) sel - keys.toSet() else sel + keys })
                            }
                        }
                    }
                    items(list, key = { it.key }) { m ->
                        Thumb(m, m.key in fav, m.key in done, m.key in sel,
                            { if (sel.isNotEmpty() || view == "trash") sel = if (m.key in sel) sel - m.key else sel + m.key else viewer = pics to pics.indexOf(m) },
                            { sel = sel + m.key })
                    }
                }
            }
        }
    }

    viewer?.let { (list, i) -> Viewer(list, i, { viewer = null }) { reload -> ver++; if (reload) { rl++; viewer = null } } }

    if (filterSheet) ModalBottomSheet({ filterSheet = false }) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Type", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VChip(kind < 0, { kind = -1 }, { Text("All") })
                VChip(kind == 0, { kind = 0 }, { Text("Photos · ${all.count { it.type == 0 }}") }, leadingIcon = { Icon(Icons.Rounded.Image, null, Modifier.size(18.dp)) })
                VChip(kind == 1, { kind = 1 }, { Text("Videos · ${all.count { it.type == 1 }}") }, leadingIcon = { Icon(Icons.Rounded.Videocam, null, Modifier.size(18.dp)) })
            }
            Text("Folder", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VChip(folder == null, { folder = null }, { Text("All folders") })
                folders.forEach { f -> VChip(folder == f.key, { folder = f.key }, { Text("${f.key} · ${f.value}") }, leadingIcon = { Icon(Icons.Rounded.Folder, null, Modifier.size(18.dp)) }) }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton({ kind = -1; folder = null }, enabled = kind >= 0 || folder != null) { Text("Reset") }
                Button({ filterSheet = false }) { Text("Done") }
            }
        }
    }

    when (dlg) {
        "newAlbum" -> NameDialog("New album", "", "Create", { n -> if (!Albums.create(c, n)) toast(c, "Name already used"); dlg = null; ver++ }, { dlg = null })
        "newAlbumAdd" -> NameDialog("New album", "", "Create & add", { n -> Albums.create(c, n); Albums.add(c, n, sel); toast(c, "Added to $n"); dlg = null; sel = emptySet(); ver++ }, { dlg = null })
        "renameAlbum" -> NameDialog("Rename album", target ?: "", "Rename", { n ->
            val old = target
            if (old != null && Albums.rename(c, old, n)) { if (album == old) album = n } else toast(c, "Name already used")
            dlg = null; ver++
        }, { dlg = null })
        "deleteAlbum" -> Confirm("Delete album?", "Photos stay on your phone; only the album is removed.", "Delete", {
            target?.let { Albums.delete(c, it) }; album = null; dlg = null; ver++
        }, { dlg = null })
        "pickAlbum" -> AlertDialog(onDismissRequest = { dlg = null }, title = { Text("Add to album") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    albums.keys.forEach { n -> TextButton({ Albums.add(c, n, sel); toast(c, "Added to $n"); dlg = null; sel = emptySet(); ver++ }) { Text(n) } }
                    TextButton({ dlg = "newAlbumAdd" }) { Text("+ New album…") }
                }
            }, confirmButton = {}, dismissButton = { TextButton({ dlg = null }) { Text("Cancel") } })
        "vault" -> Confirm("Move to Vault?", "Encrypts ${chosen.size} item(s), uploads them to Telegram and moves the originals to your device Trash (kept 30 days). Open them later from Cloud → Vault.", "Move", { dlg = null; runBackup(chosen, true) }, { dlg = null })
        "delForever" -> Confirm("Delete forever?", "${chosen.size} item(s) will be permanently deleted from this phone.", "Delete", { dlg = null; requestMedia(chosen, 2) }, { dlg = null })
        "emptyTrash" -> Confirm("Empty trash?", "${bin.size} item(s) will be permanently deleted from this phone.", "Empty", { dlg = null; requestMedia(bin, 2) }, { dlg = null })
    }
}
