package com.tdrive

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.shape.CircleShape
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

class MainActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge()
        Coil.setImageLoader(ImageLoader.Builder(this).components { add(VideoFrameDecoder.Factory()) }.crossfade(true).build())
        Look.load(this)
        TgClient.start(this)
        pauseUntilAsked(this)
        handleShortcut(intent)
        setContent {
            VaultTheme {
                var onb by remember { mutableStateOf(Prefs(this@MainActivity).sp.getBoolean("onb", false)) }
                if (!onb) Onboarding { Prefs(this@MainActivity).sp.edit().putBoolean("onb", true).apply(); onb = true } else App()
            }
        }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleShortcut(intent) }

    /** A home-screen shortcut asks the file manager to open a folder. */
    private fun handleShortcut(i: Intent?) {
        val p = i?.getStringExtra("vg_path") ?: return
        Nav.path = p; Nav.tab = 1
    }

    /** The private vault locks itself whenever the app leaves the foreground. */
    override fun onStop() { Vault.open = false; super.onStop() }
}

val Teal = Color(0xFF00C2B8); val Indigo = Color(0xFF5B6CFF); val Rose = Color(0xFFFF5C7A); val Gold = Color(0xFFFFB300)

/** User-chosen look: theme mode, accent colour and AMOLED black. */
object Look {
    val accents = listOf("Teal" to Teal, "Indigo" to Indigo, "Rose" to Rose, "Amber" to Gold, "Green" to Color(0xFF4CAF50), "Violet" to Color(0xFF9C6BFF))
    var accent by mutableIntStateOf(0)
    var amoled by mutableStateOf(false)
    var mode by mutableIntStateOf(0) // 0 system, 1 light, 2 dark
    fun load(c: Context) {
        val sp = Prefs(c).sp
        accent = sp.getInt("lk_a", 0).coerceIn(0, accents.size - 1); amoled = sp.getBoolean("lk_b", false); mode = sp.getInt("lk_m", 0)
    }
    fun save(c: Context) { Prefs(c).sp.edit().putInt("lk_a", accent).putBoolean("lk_b", amoled).putInt("lk_m", mode).apply() }
}

fun size(b: Long) = when { b > 1e9 -> "%.1f GB".format(b / 1e9); b > 1e6 -> "%.1f MB".format(b / 1e6); else -> "${b / 1000} KB" }
fun icon(t: Int) = when (t) { 0 -> Icons.Rounded.Image; 1 -> Icons.Rounded.Videocam; 2 -> Icons.Rounded.MusicNote; else -> Icons.Rounded.Description }
fun toast(c: Context, s: String) = Toast.makeText(c, s, Toast.LENGTH_SHORT).show()

/** mode 0 = move to device trash, 1 = restore from trash, 2 = delete forever. One system prompt covers all uris (Android 11+). */
fun mediaRequest(c: Context, uris: List<Uri>, mode: Int): IntentSenderRequest? {
    if (Build.VERSION.SDK_INT < 30 || uris.isEmpty()) return null
    val r = c.contentResolver
    val pi = when (mode) {
        0 -> MediaStore.createTrashRequest(r, uris, true)
        1 -> MediaStore.createTrashRequest(r, uris, false)
        else -> MediaStore.createDeleteRequest(r, uris)
    }
    return IntentSenderRequest.Builder(pi.intentSender).build()
}

/** Tap + long-press that always sees the latest lambdas. */
@Composable fun Modifier.tapLong(onTap: () -> Unit, onLong: () -> Unit): Modifier {
    val t by rememberUpdatedState(onTap); val l by rememberUpdatedState(onLong)
    return pointerInput(Unit) { detectTapGestures(onLongPress = { l() }, onTap = { t() }) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun App() {
    var tab by remember { mutableIntStateOf(0) }
    var tick by remember { mutableIntStateOf(0) }
    val perms = if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO)
    else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
    LaunchedEffect(Unit) { ask.launch(perms) }
    val context = LocalContext.current
    var askBackup by remember { mutableStateOf(!BackupConfig(context).asked) }
    var backupScreen by remember { mutableStateOf(false) }
    // wait for the Telegram sign-in, otherwise the question can't be acted on
    if (askBackup && TgClient.step == TgStep.READY) BackupAsk(
        onSetUp = { BackupConfig(context).asked = true; askBackup = false; backupScreen = true },
        onLater = { BackupConfig(context).asked = true; askBackup = false })
    if (backupScreen) BackupScreen { backupScreen = false; tick++ }
    var prev by remember { mutableIntStateOf(0) }            // tab to return to when leaving Settings
    var search by remember { mutableStateOf(false) }
    fun go(i: Int) { if (i != 3) prev = i; tab = i; tick++ }
    LaunchedEffect(Nav.tab) { Nav.tab?.let { go(it); Nav.tab = null } }
    BackHandler(enabled = tab == 3) { go(prev) }
    // lists reserve this much space at their end so the last row clears the floating bar
    val dockPad = DOCK_HEIGHT + 18.dp + dockBottomInset()
    // a root Box sets no text colour of its own, so everything without a Surface fell back to black
    CompositionLocalProvider(LocalDockPad provides dockPad, LocalOpenSettings provides (if (tab != 3) ({ go(3) }) else null),
        LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            when (tab) { 0 -> Photos(tick); 1 -> Explorer(tick); 2 -> CloudTab(tick); else -> SettingsTab() }
            // soft fade under the floating bar so list text never fights with its icons
            val scrim by animateFloatAsState(if (Dock.gone) 0f else 1f, label = "dockScrim")
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(dockPad + 8.dp).alpha(scrim)
                .background(Brush.verticalGradient(listOf(Color.Transparent, MaterialTheme.colorScheme.background.copy(.94f)))))
            GlassDock(tab, { go(it) }, { search = true }, Modifier.align(Alignment.BottomCenter))
        }
    }
    if (search) GlobalSearch { search = false }
}

/**
 * Screen title. The Settings gear sits at the top right, in a glass button.
 * [visible] false (list scrolled) folds the title away together with the chips, leaving only the status-bar inset, so the list gets the full view.
 */
@Composable fun Header(t: String, s: String, visible: Boolean = true) {
    val openSettings = LocalOpenSettings.current
    Column(Modifier.fillMaxWidth().statusBarsPadding()) {
        AnimatedVisibility(visible,
            enter = expandVertically(tween(240)) + fadeIn(tween(240)),
            exit = shrinkVertically(tween(200)) + fadeOut(tween(120))) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 14.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(t, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(s, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (openSettings != null) GlassIconButton(Icons.Rounded.Settings, "Settings", Modifier.padding(start = 8.dp), onClick = openSettings)
            }
        }
    }
}

/** Replaces the header while items are selected. */
@Composable fun SelBar(count: Int, onClear: () -> Unit, onAll: () -> Unit, actions: @Composable RowScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 10.dp), shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
        Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClear) { Icon(Icons.Rounded.Close, "Clear selection") }
            Text("$count selected", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1)
            IconButton(onAll) { Icon(Icons.Rounded.SelectAll, "Select all") }
            actions()
        }
    }
}

@Composable fun Busy(text: String?) {
    if (text != null) Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(14.dp)) {
            Text(text, style = MaterialTheme.typography.labelLarge)
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp).clip(CircleShape))
        }
    }
}

@Composable fun NameDialog(title: String, initial: String, ok: String, onDone: (String) -> Unit, onCancel: () -> Unit) {
    var v by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = onCancel, title = { Text(title) },
        text = { OutlinedTextField(v, { v = it }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton({ if (v.isNotBlank()) onDone(v.trim()) }) { Text(ok) } },
        dismissButton = { TextButton(onCancel) { Text("Cancel") } })
}

@Composable fun Confirm(title: String, text: String, ok: String, onOk: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(onDismissRequest = onCancel, title = { Text(title) }, text = { Text(text) },
        confirmButton = { TextButton(onOk) { Text(ok) } },
        dismissButton = { TextButton(onCancel) { Text("Cancel") } })
}

fun openMedia(c: Context, m: Media) {
    val mime = when (m.type) { 0 -> "image/*"; 1 -> "video/*"; 2 -> "audio/*"; else -> "*/*" }
    try { c.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(m.uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) } catch (_: Exception) { toast(c, "No app can open this") }
}

/** Hands a photo, video or other media item to the Android share sheet. */
fun shareMedia(c: Context, m: Media) {
    try {
        val mime = when (m.type) { 0 -> "image/*"; 1 -> "video/*"; 2 -> "audio/*"; else -> "*/*" }
        val uri = if (m.uri.scheme == "file") uriFor(c, java.io.File(m.uri.path ?: return)) else m.uri
        c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share"))
    } catch (_: Exception) { toast(c, "Can't share this") }
}

@Composable fun SearchBar(q: String, on: (String) -> Unit, hint: String = "Search", modifier: Modifier = Modifier, trailing: @Composable (() -> Unit)? = null) {
    TextField(q, on, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).then(modifier), placeholder = { Text(hint) },
        leadingIcon = { Icon(Icons.Rounded.Search, null) }, trailingIcon = trailing, singleLine = true, shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
}

@Composable fun Thumb(m: Media, fav: Boolean, done: Boolean, sel: Boolean, onTap: () -> Unit, onLong: () -> Unit) {
    val badge = Modifier.padding(5.dp).size(22.dp).clip(CircleShape).background(Color.Black.copy(.5f)).padding(4.dp)
    Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(10.dp))
        .background(if (sel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant).tapLong(onTap, onLong)) {
        AsyncImage(m.uri, null, Modifier.fillMaxSize().then(if (sel) Modifier.padding(10.dp).clip(RoundedCornerShape(10.dp)) else Modifier), contentScale = ContentScale.Crop)
        if (m.type == 1) Icon(Icons.Rounded.PlayArrow, "Video", Modifier.align(Alignment.BottomStart).then(badge), Color.White)
        if (fav) Icon(Icons.Rounded.Favorite, "Favourite", Modifier.align(Alignment.BottomEnd).then(badge), Rose)
        if (done) Icon(Icons.Rounded.CloudDone, "Backed up", Modifier.align(Alignment.TopEnd).then(badge), Teal)
        if (sel) Icon(Icons.Rounded.CheckCircle, "Selected", Modifier.align(Alignment.TopStart).padding(5.dp), MaterialTheme.colorScheme.primary)
    }
}

@Composable fun Viewer(list: List<Media>, start: Int, onClose: () -> Unit, onChange: (Boolean) -> Unit) {
    HideDockWhileShown()
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    var fav by remember { mutableStateOf(Favs.keys(c)) }
    var done by remember { mutableStateOf(Prefs(c).backed()) }
    var menu by remember { mutableStateOf(false) }; var more by remember { mutableStateOf(false) }
    var newAl by remember { mutableStateOf(false) }; var vaultAsk by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }; var ui by remember { mutableStateOf(true) }
    var uploading by remember { mutableStateOf(false) }
    val df = remember { SimpleDateFormat("d MMM yyyy · HH:mm", Locale.getDefault()) }
    val trash = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { onChange(true) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val st = rememberPagerState(initialPage = start, pageCount = { list.size })
        val cur = list[st.currentPage]
        val backedUp = cur.key in done
        fun addTo(n: String) { Albums.add(c, n, listOf(cur.key)); menu = false; onChange(false); toast(c, "Added to $n") }
        var gap by remember { mutableStateOf(0.dp) }
        Box(Modifier.fillMaxSize().background(Color.Black).trackWindowOverflow { gap = it }) {
            HorizontalPager(st) { i ->
                val m = list[i]
                var sc by remember { mutableFloatStateOf(1f) }
                var off by remember { mutableStateOf(Offset.Zero) }
                Box(Modifier.fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures(onDoubleTap = { sc = if (sc > 1f) 1f else 2.5f; off = Offset.Zero }, onTap = { if (m.type == 1) openMedia(c, m) else ui = !ui }) }
                    .then(if (sc > 1f) Modifier.pointerInput(Unit) { detectDragGestures { ch, d -> ch.consume(); off = off + d } } else Modifier)) {
                    AsyncImage(m.uri, null, Modifier.fillMaxSize().graphicsLayer(scaleX = sc, scaleY = sc, translationX = off.x, translationY = off.y), contentScale = ContentScale.Fit)
                    if (m.type == 1) Icon(Icons.Rounded.PlayCircle, null, Modifier.align(Alignment.Center).size(72.dp), Color.White)
                }
            }

            // top: only back, the date and a menu. Everything else lives in the bar at the bottom.
            AnimatedVisibility(ui, Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
                Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(.6f), Color.Transparent))).statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    GlassIconButton(Icons.Rounded.ArrowBack, "Back", onClick = onClose)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(df.format(Date(cur.date)), color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                        Text(cur.name, color = Color.White.copy(.75f), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (backedUp) Icon(Icons.Rounded.CloudDone, "Backed up", Modifier.padding(end = 10.dp), Teal)
                    Box {
                        GlassIconButton(Icons.Rounded.MoreVert, "More") { more = true }
                        DropdownMenu(more, { more = false }) {
                            DropdownMenuItem({ Text("Details") }, { more = false; info = true }, leadingIcon = { Icon(Icons.Rounded.Info, null) })
                            DropdownMenuItem({ Text("Open with…") }, { more = false; openMedia(c, cur) }, leadingIcon = { Icon(Icons.Rounded.OpenInNew, null) })
                            DropdownMenuItem({ Text("Move to Vault") }, { more = false; vaultAsk = true }, leadingIcon = { Icon(Icons.Rounded.Lock, null) })
                        }
                    }
                }
            }

            // bottom: one glass bar with the actions, like Google Photos
            AnimatedVisibility(ui, Modifier.align(Alignment.BottomCenter), enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 }) {
                Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.6f)))).padding(top = 28.dp, bottom = dockBottomInset() + gap), Alignment.Center) {
                    GlassBar {
                        GlassAction(Icons.Rounded.Share, "Share") { shareMedia(c, cur) }
                        GlassAction(if (cur.key in fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "Favourite", tint = if (cur.key in fav) Rose else Color.Unspecified) {
                            Favs.toggle(c, listOf(cur.key)); fav = Favs.keys(c); onChange(false)
                        }
                        Box {
                            GlassAction(Icons.Rounded.PlaylistAdd, "Album") { menu = true }
                            DropdownMenu(menu, { menu = false }) {
                                Albums.all(c).keys.forEach { n -> DropdownMenuItem({ Text(n) }, { addTo(n) }) }
                                DropdownMenuItem({ Text("New album…") }, { menu = false; newAl = true })
                            }
                        }
                        GlassAction(if (backedUp) Icons.Rounded.CloudDone else Icons.Rounded.CloudUpload, if (uploading) "Sending…" else if (backedUp) "Backed up" else "Back up",
                            enabled = !uploading, tint = if (backedUp) Teal else Color.Unspecified) {
                            if (backedUp) toast(c, "Already backed up") else scope.launch {
                                uploading = true
                                val ok = withContext(Dispatchers.IO) { Tg.upload(c, cur) }
                                uploading = false; done = Prefs(c).backed()
                                toast(c, if (ok) "Backed up" else Tg.setupError(c) ?: "Upload failed"); onChange(false)
                            }
                        }
                        GlassAction(Icons.Rounded.Delete, "Delete") {
                            val rq = mediaRequest(c, listOf(cur.uri), 0)
                            if (rq != null) trash.launch(rq) else toast(c, "Moving to trash needs Android 11 or newer")
                        }
                    }
                }
            }

            if (info) AlertDialog(onDismissRequest = { info = false }, title = { Text(cur.name, maxLines = 2) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Type: ${if (cur.type == 1) "Video" else "Photo"}")
                        Text("Size: ${size(cur.size)}")
                        Text("Date: ${df.format(Date(cur.date))}")
                        Text("Folder: ${cur.folder}")
                        Text("Backup: ${if (backedUp) "In your Telegram cloud" else "Not backed up yet"}")
                    }
                }, confirmButton = { TextButton({ info = false }) { Text("Close") } })
            if (newAl) NameDialog("New album", "", "Create", { n -> newAl = false; Albums.create(c, n); addTo(n) }, { newAl = false })
            if (vaultAsk) Confirm("Move to Vault?", "Encrypts this item, uploads it to Telegram and moves the original to your device Trash (kept 30 days). Open it later from Cloud → Vault.", "Move",
                {
                    vaultAsk = false
                    val err = Tg.setupError(c, true)
                    if (err != null) toast(c, err) else scope.launch {
                        val ok = withContext(Dispatchers.IO) { Tg.upload(c, cur, true) }
                        if (!ok) toast(c, "Upload failed") else {
                            toast(c, "Secured in Vault")
                            val rq = mediaRequest(c, listOf(cur.uri), 0)
                            if (rq != null) trash.launch(rq) else onChange(false)
                        }
                    }
                }, { vaultAsk = false })
        }
    }
}
