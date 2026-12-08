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

@Composable fun Files(tick: Int, refresh: () -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    var cat by remember { mutableIntStateOf(-1) }
    var q by remember { mutableStateOf("") }
    val lists = remember(tick) { (0..3).map { Repo.load(c, it) } }
    val done = remember(tick) { Prefs(c).backed() }
    // only items whose cloud copy still exists (not trashed / deleted) are safe to remove from the phone
    val liveSigs = remember(tick) { Cloud.entries(c).filter { !it.inTrash }.map { "${it.optString("n")}|${it.optLong("s")}" }.toSet() }
    val freeable = remember(lists, done, liveSigs) { (lists[0] + lists[1]).filter { it.key in done && it.sig in liveSigs } }
    val st = remember { StatFs(Environment.getDataDirectory().path) }
    val total = st.totalBytes; val used = total - st.availableBytes
    val names = listOf("Images", "Videos", "Audio", "Documents")
    val base = if (cat < 0) lists.flatten().sortedByDescending { it.date } else lists[cat]
    val shown = base.filter { q.isBlank() || it.name.contains(q, true) || it.folder.contains(q, true) }.take(300)
    val df = remember { SimpleDateFormat("d MMM yyyy", Locale.getDefault()) }
    val req = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { refresh() }
    LazyColumn(Modifier.fillMaxSize()) {
        item { Header("Files", "Everything on your device") }
        item { SearchBar(q, { q = it }) }
        item {
            Card(Modifier.padding(16.dp).fillMaxWidth(), shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(20.dp)) {
                    Text("${size(used)} of ${size(total)} used", fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(progress = { used / total.toFloat() }, Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(8.dp)))
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 30 && freeable.isNotEmpty()) item {
            Card(Modifier.padding(16.dp, 0.dp, 16.dp, 8.dp).fillMaxWidth(), shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.primary.copy(.15f))) {
                Column(Modifier.padding(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.CleaningServices, null, tint = MaterialTheme.colorScheme.primary)
                        Text("  Free up ${size(freeable.sumOf { it.size })}", fontWeight = FontWeight.Bold)
                    }
                    Text("${freeable.size} photos & videos already have a copy in your Telegram cloud. They move to Trash for 30 days, so you can undo.", Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button({ mediaRequest(c, freeable.take(250).map { it.uri }, 0)?.let { req.launch(it) } }) { Text("Free up space") }
                }
            }
        }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(4) { i -> FilterChip(cat == i, { cat = if (cat == i) -1 else i }, { Text("${names[i]} · ${lists[i].size}") }, leadingIcon = { Icon(icon(i), null, Modifier.size(18.dp)) }) }
            }
        }
        item { Text(if (cat < 0) "Recent files" else names[cat], Modifier.padding(20.dp, 18.dp, 20.dp, 4.dp), fontWeight = FontWeight.SemiBold) }
        items(shown, key = { it.key }) { m ->
            ListItem(modifier = Modifier.clickable { openMedia(c, m) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                headlineContent = { Text(m.name, maxLines = 1) },
                supportingContent = { Text("${m.folder} · ${size(m.size)} · ${df.format(Date(m.date))}", maxLines = 1) },
                leadingContent = {
                    Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant), Alignment.Center) {
                        if (m.type <= 1) AsyncImage(m.uri, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        else Icon(icon(m.type), null, tint = MaterialTheme.colorScheme.primary)
                    }
                },
                trailingContent = {
                    if (m.key in done) Icon(Icons.Rounded.CloudDone, null, tint = Teal)
                    else IconButton({ scope.launch { val ok = withContext(Dispatchers.IO) { Tg.upload(c, m) }; toast(c, if (ok) "Backed up" else Tg.setupError(c) ?: "Upload failed"); refresh() } }) { Icon(Icons.Rounded.CloudUpload, "Back up") }
                })
        }
    }
}
