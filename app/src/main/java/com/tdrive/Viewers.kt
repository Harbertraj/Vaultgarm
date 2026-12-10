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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import java.text.SimpleDateFormat
import java.util.*

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.media.MediaPlayer
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File

/**
 * Full-screen page: a round glass back button and the title on top. Actions that belong to the file go in [bottom],
 * shown as one glass bar like the photo viewer. [actions] still adds buttons at the top right.
 */
@Composable fun FullDialog(title: String, onClose: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, bottom: (@Composable RowScope.() -> Unit)? = null, content: @Composable () -> Unit) {
    HideDockWhileShown()
    var gap by remember { mutableStateOf(0.dp) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().trackWindowOverflow { gap = it }, color = MaterialTheme.colorScheme.background) {
            Column {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    GlassIconButton(Icons.Rounded.ArrowBack, "Back", onClick = onClose)
                    Text(title, Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    actions()
                }
                Box(Modifier.weight(1f).fillMaxWidth().then(if (bottom == null) Modifier.navigationBarsPadding() else Modifier)) { content() }
                if (bottom != null) Box(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = dockBottomInset() + gap), Alignment.Center) { GlassBar(content = bottom) }
            }
        }
    }
}

/** Share, open in another app and details for a file on the phone. Goes inside the bottom bar of [FullDialog]. */
@Composable fun FileActions(file: File) {
    val c = LocalContext.current
    var props by remember { mutableStateOf(false) }
    GlassAction(Icons.Rounded.Share, "Share") { shareFiles(c, listOf(file)) }
    GlassAction(Icons.Rounded.OpenInNew, "Open with") { openExternal(c, file) }
    GlassAction(Icons.Rounded.Info, "Details") { props = true }
    if (props) PropsDialog(listOf(file)) { props = false }
}

@Composable fun TextEditor(file: File, onClose: () -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    var tv by remember { mutableStateOf(TextFieldValue("")) }
    var orig by remember { mutableStateOf("") }
    var state by remember { mutableIntStateOf(0) }            // 0 loading, 1 ready, 2 too big / unreadable
    var find by remember { mutableStateOf("") }; var showFind by remember { mutableStateOf(false) }
    var askClose by remember { mutableStateOf(false) }
    LaunchedEffect(file) {
        val s = withContext(Dispatchers.IO) { try { if (file.length() > 2_000_000) null else file.readText() } catch (_: Exception) { null } }
        if (s == null) state = 2 else { orig = s; tv = TextFieldValue(s); state = 1 }
    }
    val dirty = state == 1 && tv.text != orig
    fun save() {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { try { file.writeText(tv.text); true } catch (_: Exception) { false } }
            if (ok) orig = tv.text
            toast(c, if (ok) "Saved" else "Could not save")
        }
    }
    fun next() {
        if (find.isEmpty()) return
        var i = tv.text.indexOf(find, tv.selection.end, true)
        if (i < 0) i = tv.text.indexOf(find, 0, true)
        if (i >= 0) tv = tv.copy(selection = TextRange(i, i + find.length)) else toast(c, "Not found")
    }
    FullDialog((if (dirty) "• " else "") + file.name, { if (dirty) askClose = true else onClose() }, bottom = {
        GlassAction(Icons.Rounded.Search, "Find") { showFind = !showFind }
        GlassAction(Icons.Rounded.Save, "Save", enabled = dirty) { save() }
        FileActions(file)
    }) {
        Column(Modifier.fillMaxSize()) {
            if (showFind) Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(find, { find = it }, Modifier.weight(1f), singleLine = true, label = { Text("Find") })
                TextButton({ next() }) { Text("Next") }
            }
            when (state) {
                0 -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                2 -> Text("This file is too large or can't be read as text (limit 2 MB).", Modifier.padding(24.dp))
                else -> OutlinedTextField(tv, { tv = it }, Modifier.fillMaxSize().padding(8.dp), textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp))
            }
        }
    }
    if (askClose) AlertDialog(onDismissRequest = { askClose = false }, title = { Text("Unsaved changes") }, text = { Text("Save before closing?") },
        confirmButton = { TextButton({ save(); askClose = false; onClose() }) { Text("Save") } },
        dismissButton = { Row { TextButton({ askClose = false; onClose() }) { Text("Discard") }; TextButton({ askClose = false }) { Text("Cancel") } } })
}

private fun renderPdfPage(r: PdfRenderer, i: Int): Bitmap? = try {
    val page = r.openPage(i)
    try {
        val w = 1080; val h = (w.toFloat() / page.width * page.height).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.WHITE)
        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        bmp
    } finally { page.close() }
} catch (_: Exception) { null }

@Composable fun PdfViewer(file: File, onClose: () -> Unit) {
    val renderer = remember(file) { try { PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)) } catch (_: Exception) { null } }
    DisposableEffect(renderer) { onDispose { try { renderer?.close() } catch (_: Exception) {} } }
    FullDialog(file.name, onClose, bottom = { FileActions(file) }) {
        if (renderer == null) Text("Can't open this PDF.", Modifier.padding(24.dp))
        else LazyColumn(Modifier.fillMaxSize().background(Color(0xFF30343C)), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(8.dp)) {
            items(renderer.pageCount) { i ->
                val bmp by produceState<Bitmap?>(null, i) { value = withContext(Dispatchers.IO) { synchronized(renderer) { renderPdfPage(renderer, i) } } }
                val b = bmp
                if (b != null) Image(b.asImageBitmap(), "Page ${i + 1}", Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
                else Box(Modifier.fillMaxWidth().aspectRatio(.75f).background(Color.White), Alignment.Center) { CircularProgressIndicator() }
            }
        }
    }
}

private fun clock(ms: Int): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }

@Composable fun AudioPlayer(file: File, onClose: () -> Unit) {
    val mp = remember(file) { try { MediaPlayer().apply { setDataSource(file.path); prepare() } } catch (_: Exception) { null } }
    var playing by remember { mutableStateOf(false) }; var pos by remember { mutableIntStateOf(0) }
    DisposableEffect(mp) { onDispose { try { mp?.release() } catch (_: Exception) {} } }
    LaunchedEffect(playing) { while (playing && mp != null) { pos = mp.currentPosition; if (!mp.isPlaying) playing = false; delay(300) } }
    FullDialog(file.name, onClose, bottom = { FileActions(file) }) {
        if (mp == null) Text("Can't play this file.", Modifier.padding(24.dp))
        else Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Box(Modifier.size(220.dp).clip(RoundedCornerShape(36.dp)).background(heroBrush()), Alignment.Center) { Icon(Icons.Rounded.MusicNote, null, Modifier.size(96.dp), Color.White) }
            Text(file.nameWithoutExtension, Modifier.padding(vertical = 16.dp), style = MaterialTheme.typography.titleMedium, maxLines = 2, textAlign = TextAlign.Center)
            Slider(pos.toFloat(), { pos = it.toInt(); mp.seekTo(it.toInt()) }, valueRange = 0f..mp.duration.toFloat().coerceAtLeast(1f))
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Text(clock(pos)); Text(clock(mp.duration)) }
            FilledIconButton({ if (mp.isPlaying) { mp.pause(); playing = false } else { mp.start(); playing = true } }, Modifier.padding(top = 16.dp).size(64.dp)) {
                Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pause" else "Play", Modifier.size(36.dp))
            }
        }
    }
}

@Composable fun VideoPlayer(file: File, onClose: () -> Unit) {
    FullDialog(file.name, onClose, bottom = { FileActions(file) }) {
        AndroidView({ ctx ->
            VideoView(ctx).apply {
                setVideoPath(file.path)
                val mc = MediaController(ctx); mc.setAnchorView(this); setMediaController(mc)
                setOnPreparedListener { start() }
            }
        }, Modifier.fillMaxSize().background(Color.Black))
    }
}

@Composable fun ImageGallery(files: List<File>, start: Int, onClose: () -> Unit) {
    HideDockWhileShown()
    val c = LocalContext.current
    var ui by remember { mutableStateOf(true) }; var props by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val st = rememberPagerState(initialPage = start, pageCount = { files.size })
        val cur = files[st.currentPage]
        var gap by remember { mutableStateOf(0.dp) }
        Box(Modifier.fillMaxSize().background(Color.Black).trackWindowOverflow { gap = it }) {
            HorizontalPager(st) { i ->
                var sc by remember { mutableFloatStateOf(1f) }; var off by remember { mutableStateOf(Offset.Zero) }
                Box(Modifier.fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures(onDoubleTap = { sc = if (sc > 1f) 1f else 2.5f; off = Offset.Zero }, onTap = { ui = !ui }) }
                    .then(if (sc > 1f) Modifier.pointerInput(Unit) { detectDragGestures { ch, d -> ch.consume(); off = off + d } } else Modifier)) {
                    AsyncImage(files[i], null, Modifier.fillMaxSize().graphicsLayer(scaleX = sc, scaleY = sc, translationX = off.x, translationY = off.y), contentScale = ContentScale.Fit)
                }
            }
            AnimatedVisibility(ui, Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
                Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(.6f), Color.Transparent))).statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    GlassIconButton(Icons.Rounded.ArrowBack, "Back", onClick = onClose)
                    Text(cur.name, Modifier.weight(1f).padding(horizontal = 12.dp), Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${st.currentPage + 1}/${files.size}", Modifier.padding(end = 6.dp), Color.White)
                }
            }
            AnimatedVisibility(ui, Modifier.align(Alignment.BottomCenter), enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 }) {
                Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.6f)))).padding(top = 28.dp, bottom = dockBottomInset() + gap), Alignment.Center) {
                    GlassBar {
                        GlassAction(Icons.Rounded.Share, "Share") { shareFiles(c, listOf(cur)) }
                        GlassAction(Icons.Rounded.OpenInNew, "Open with") { openExternal(c, cur) }
                        GlassAction(Icons.Rounded.Info, "Details") { props = true }
                    }
                }
            }
            if (props) PropsDialog(listOf(cur)) { props = false }
        }
    }
}

@Composable fun ArchiveDialog(file: File, onExtract: (File) -> Unit, onClose: () -> Unit) {
    val isZip = Archive.canList(file)
    val entries by produceState<List<Triple<String, Long, Boolean>>?>(null, file) {
        value = withContext(Dispatchers.IO) { if (isZip) try { Archive.list(file) } catch (_: Exception) { emptyList() } else emptyList() }
    }
    val folderName = file.name.substringBeforeLast(".tar").let { n -> if (n == file.name) file.nameWithoutExtension else n }.ifEmpty { "extracted" }
    FullDialog(file.name, onClose) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ onExtract(file.parentFile ?: file) }) { Text("Extract here") }
                OutlinedButton({ onExtract(File(file.parentFile, folderName)) }) { Text("Extract to \"$folderName\"") }
            }
            val l = entries
            if (l == null) Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { CircularProgressIndicator() }
            else if (!isZip) Text("Preview isn't available for this archive type, but it can be extracted.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else LazyColumn { items(l) { e -> VRow(headlineContent = { Text(e.first, maxLines = 1) }, supportingContent = { Text(if (e.third) "Folder" else size(e.second)) },
                leadingContent = { Icon(if (e.third) Icons.Rounded.Folder else Icons.Rounded.Description, null) }) } }
        }
    }
}
