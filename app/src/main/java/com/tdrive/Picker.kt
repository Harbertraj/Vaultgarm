package com.tdrive

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*
import java.io.File

/** One file chosen in the picker. [folder] is the cloud sub-folder it belongs in when a whole folder was picked ("" otherwise). */
class Picked(val media: Media, val folder: String)

/** Makes sure the cloud folder [path] exists. Returns the folder to use: [path], or the deepest parent that could be created ("" = top level). */
fun ensureCloudFolder(c: Context, path: String): String {
    var p = path
    while (p.isNotEmpty()) {
        Cloud.addFolder(c, p)
        Cloud.folders(c).firstOrNull { it.equals(p, true) }?.let { return it }
        p = Cloud.parentOf(p)
    }
    return ""
}

private fun openAllFilesSettings(c: Context) {
    try {
        if (Build.VERSION.SDK_INT >= 30) c.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${c.packageName}")))
        else c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${c.packageName}")))
    } catch (_: Exception) {
        try { if (Build.VERSION.SDK_INT >= 30) c.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } catch (_: Exception) {}
    }
}

/** Every file below [dir], with the cloud sub-folder it should land in (the picked folder's name, then its own sub-folders). */
private fun expandFolder(dir: File): List<Picked> {
    val root = dir.parentFile ?: dir
    return dir.walkTopDown()
        .onEnter { d -> d == dir || (!d.name.startsWith(".") && !d.path.endsWith("/Android/data") && !d.path.endsWith("/Android/obb")) }
        .filter { it.isFile && !it.name.startsWith(".") && it.length() > 0 }
        .take(5000)
        .map { f -> Picked(mediaOf(f), (f.parentFile ?: dir).relativeTo(root).path) }
        .toList()
}

/**
 * Our own file chooser, shown instead of Android's file manager. Gallery tab: photos, videos, music and documents known to Android.
 * Files tab: every folder on the phone. Folders can be picked as a whole.
 */
@Composable fun FilePicker(title: String = "Choose what to upload", actionLabel: String = "Upload", onClose: () -> Unit, onPick: (List<Picked>) -> Unit) {
    HideDockWhileShown()
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    val roots = remember { storageRoots(c) }
    val quick = remember { quickAccess() }
    var tab by remember { mutableIntStateOf(0) }                 // 0 gallery, 1 files and folders
    var kind by remember { mutableIntStateOf(0) }                // gallery: 0 photos & videos, 1 music, 2 documents
    var sub by remember { mutableIntStateOf(-1) }                // photos & videos: -1 all, 0 photos, 1 videos
    var bucket by remember { mutableStateOf<String?>(null) }
    var path by remember { mutableStateOf("") }                  // "" = list of storages
    var granted by remember { mutableStateOf(hasAllFiles(c)) }
    var working by remember { mutableStateOf(false) }
    val gallerySel = remember { mutableStateMapOf<String, Media>() }
    val fileSel = remember { mutableStateMapOf<String, File>() }
    val backed = remember { Prefs(c).backed() }
    LaunchedEffect(granted) { while (!granted) { delay(1000); granted = hasAllFiles(c) } }
    LaunchedEffect(kind) { sub = -1; bucket = null }

    val media by produceState<List<Media>?>(null, kind) {
        value = null
        value = withContext(Dispatchers.IO) { when (kind) { 0 -> Repo.loadVisual(c); 1 -> Repo.load(c, 2); else -> Repo.load(c, 3) } }
    }
    val dirItems by produceState<List<FItem>?>(null, path, granted) {
        value = null
        value = if (path.isEmpty() || !granted) emptyList() else withContext(Dispatchers.IO) { listDir(File(path), false, 0, true) }
    }
    val buckets = remember(media) { media?.groupingBy { it.folder }?.eachCount()?.entries?.sortedByDescending { it.value } ?: emptyList() }
    val shownMedia = remember(media, sub, bucket) { media?.filter { (sub < 0 || it.type == sub) && (bucket == null || it.folder == bucket) } }

    fun up() { path = if (roots.any { it.second.path == path }) "" else (File(path).parent ?: "") }
    fun toggleMedia(m: Media) { if (gallerySel.remove(m.key) == null) gallerySel[m.key] = m }
    fun toggleFile(f: File) { if (fileSel.remove(f.path) == null) fileSel[f.path] = f }
    val count = gallerySel.size + fileSel.size

    fun confirm() {
        working = true
        scope.launch {
            val out = withContext(Dispatchers.IO) {
                buildList<Picked> {
                    gallerySel.values.forEach { add(Picked(it, "")) }
                    fileSel.values.forEach { f -> if (f.isFile) add(Picked(mediaOf(f), "")) else addAll(expandFolder(f)) }
                }
            }
            working = false
            if (out.isEmpty()) toast(c, "Nothing to upload in the selection") else onPick(out)
        }
    }

    BackHandler { if (tab == 1 && granted && path.isNotEmpty()) up() else onClose() }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClose) { Icon(Icons.Rounded.Close, "Close") }
                        Column(Modifier.weight(1f)) {
                            Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1)
                            Text(if (count == 0) "Tap to select" else "$count selected", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (count > 0) TextButton({ gallerySel.clear(); fileSel.clear() }) { Text("Clear") }
                    }
                    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        VChip(tab == 0, { tab = 0 }, { Text("Gallery") }, leadingIcon = { Icon(Icons.Rounded.PhotoLibrary, null, Modifier.size(18.dp)) })
                        VChip(tab == 1, { tab = 1 }, { Text("Files & folders") }, leadingIcon = { Icon(Icons.Rounded.Folder, null, Modifier.size(18.dp)) })
                    }
                    Spacer(Modifier.height(8.dp))

                    if (tab == 0) Column(Modifier.fillMaxSize()) {
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item { VChip(kind == 0, { kind = 0 }, { Text("Photos & videos") }) }
                            item { VChip(kind == 1, { kind = 1 }, { Text("Music") }) }
                            item { VChip(kind == 2, { kind = 2 }, { Text("Documents") }) }
                        }
                        if (kind == 0) LazyRow(Modifier.padding(top = 6.dp), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item { VChip(sub < 0, { sub = -1 }, { Text("All") }) }
                            item { VChip(sub == 0, { sub = 0 }, { Text("Photos") }, leadingIcon = { Icon(Icons.Rounded.Image, null, Modifier.size(18.dp)) }) }
                            item { VChip(sub == 1, { sub = 1 }, { Text("Videos") }, leadingIcon = { Icon(Icons.Rounded.Videocam, null, Modifier.size(18.dp)) }) }
                            items(buckets.take(30)) { b ->
                                VChip(bucket == b.key, { bucket = if (bucket == b.key) null else b.key }, { Text("${b.key} · ${b.value}") },
                                    leadingIcon = { Icon(Icons.Rounded.Folder, null, Modifier.size(18.dp)) })
                            }
                        }
                        val sm = shownMedia
                        when {
                            sm == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                            sm.isEmpty() -> EmptyState(Icons.Rounded.PhotoLibrary, "Nothing here", "Nothing of this kind was found on the phone.")
                            kind == 0 -> LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize().padding(top = 6.dp),
                                contentPadding = PaddingValues(start = 6.dp, end = 6.dp, bottom = 120.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                items(sm, key = { it.key }) { m -> Thumb(m, false, m.key in backed, m.key in gallerySel, { toggleMedia(m) }, { toggleMedia(m) }) }
                            }
                            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 6.dp, bottom = 120.dp)) {
                                items(sm, key = { it.key }) { m ->
                                    val on = m.key in gallerySel
                                    VRow(modifier = Modifier.clickable { toggleMedia(m) },
                                        headlineContent = { Text(m.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                        supportingContent = { Text(size(m.size)) },
                                        leadingContent = { IconBubble(icon(m.type), MaterialTheme.colorScheme.primary, 44.dp) },
                                        trailingContent = { Checkbox(on, { toggleMedia(m) }) }, selected = on)
                                }
                            }
                        }
                    } else when {
                        !granted -> Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                            IconBubble(Icons.Rounded.FolderOpen, MaterialTheme.colorScheme.primary, 96.dp)
                            Text("Allow access to all files", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text("TDrive needs this to show every folder on your phone so you can pick files here. Nothing leaves your phone until you upload.",
                                Modifier.padding(vertical = 12.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Button({ openAllFilesSettings(c) }) { Text("Open permission settings") }
                        }
                        path.isEmpty() -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 120.dp)) {
                            item { SectionTitle("Storage") }
                            items(roots) { (name, f) ->
                                VRow(modifier = Modifier.clickable { path = f.path }, headlineContent = { Text(name) }, supportingContent = { Text(f.path, maxLines = 1) },
                                    leadingContent = { IconBubble(if (name.startsWith("SD")) Icons.Rounded.SdStorage else Icons.Rounded.PhoneAndroid, MaterialTheme.colorScheme.primary, 44.dp) },
                                    trailingContent = { Icon(Icons.Rounded.ChevronRight, null) })
                            }
                            if (quick.isNotEmpty()) item { SectionTitle("Quick access") }
                            items(quick) { (name, f) ->
                                VRow(modifier = Modifier.clickable { path = f.path }, headlineContent = { Text(name) }, supportingContent = { Text(f.path, maxLines = 1) },
                                    leadingContent = { IconBubble(Icons.Rounded.Folder, Gold, 44.dp) }, trailingContent = { Icon(Icons.Rounded.ChevronRight, null) })
                            }
                        }
                        else -> Column(Modifier.fillMaxSize()) {
                            val shownPath = roots.firstOrNull { path.startsWith(it.second.path) }?.let { r -> r.first + path.removePrefix(r.second.path) } ?: path
                            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                IconButton({ up() }) { Icon(Icons.Rounded.ArrowBack, "Up") }
                                Text(shownPath, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                TextButton({
                                    val l = dirItems ?: emptyList()
                                    if (l.isNotEmpty() && l.all { it.f.path in fileSel }) l.forEach { fileSel.remove(it.f.path) } else l.forEach { fileSel[it.f.path] = it.f }
                                }) { Text("Select all") }
                            }
                            val di = dirItems
                            when {
                                di == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                                di.isEmpty() -> EmptyState(Icons.Rounded.FolderOpen, "This folder is empty")
                                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 4.dp, bottom = 120.dp)) {
                                    items(di, key = { e -> e.f.path }) { e ->
                                        val on = e.f.path in fileSel
                                        VRow(modifier = Modifier.clickable { if (e.dir) path = e.f.path else toggleFile(e.f) },
                                            headlineContent = { Text(e.f.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                            supportingContent = { Text(if (e.dir) "Folder · tap to open, tick to upload it all" else size(e.size), maxLines = 1) },
                                            leadingContent = { FileGlyph(e.f, e.dir, 44) },
                                            trailingContent = { Checkbox(on, { toggleFile(e.f) }) }, selected = on)
                                    }
                                }
                            }
                        }
                    }
                }

                AnimatedVisibility(count > 0, Modifier.align(Alignment.BottomCenter),
                    enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
                    Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 14.dp), horizontalArrangement = Arrangement.Center) {
                        Row(Modifier.glass(CircleShape).padding(start = 22.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("$count selected", Modifier.padding(end = 16.dp), fontWeight = FontWeight.SemiBold)
                            Button({ confirm() }, enabled = !working) {
                                Icon(Icons.Rounded.CloudUpload, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                                Text(if (working) "Preparing…" else actionLabel)
                            }
                        }
                    }
                }
            }
        }
    }
}
