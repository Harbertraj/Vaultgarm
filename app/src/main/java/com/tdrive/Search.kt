package com.tdrive

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Opened by the search pill in the bottom bar. Looks through photos and videos, other files on the phone, and the Telegram cloud. */
@Composable fun GlobalSearch(onClose: () -> Unit) {
    HideDockWhileShown()
    val c = LocalContext.current
    var q by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    var viewer by remember { mutableStateOf<Pair<List<Media>, Int>?>(null) }
    val visual by produceState<List<Media>>(emptyList()) { value = withContext(Dispatchers.IO) { Repo.loadVisual(c) } }
    val others by produceState<List<Media>>(emptyList()) { value = withContext(Dispatchers.IO) { Repo.load(c, 3) + Repo.load(c, 2) } }
    val cloud by produceState<List<JSONObject>>(emptyList()) { value = withContext(Dispatchers.IO) { Cloud.entries(c) } }
    val fav = remember { Favs.keys(c) }
    val done = remember { Prefs(c).backed() }

    val term = q.trim()
    val pics = remember(term, visual) {
        val k = term.lowercase()
        if (k.isEmpty()) emptyList() else visual.filter {
            when (k) {
                "video", "videos" -> it.type == 1
                "photo", "photos", "image", "images" -> it.type == 0
                else -> it.name.contains(k, true) || it.folder.contains(k, true)
            }
        }.take(240)
    }
    val files = remember(term, others) { if (term.isEmpty()) emptyList() else others.filter { it.name.contains(term, true) }.take(60) }
    val inCloud = remember(term, cloud) {
        if (term.isEmpty()) emptyList() else cloud.filter { !it.inTrash && !it.inVault && it.optString("n").contains(term, true) }.take(60)
    }
    LaunchedEffect(Unit) { focus.requestFocus() }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().imePadding()) {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClose) { Icon(Icons.Rounded.ArrowBack, "Back") }
                    SearchBar(q, { q = it }, "Search photos, files and cloud", Modifier.weight(1f).focusRequester(focus)) {
                        if (q.isNotEmpty()) IconButton({ q = "" }) { Icon(Icons.Rounded.Close, "Clear") }
                    }
                }
                LazyVerticalGrid(GridCells.Adaptive(96.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (term.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                        EmptyState(Icons.Rounded.Search, "Search everything", "Photos and videos by name or folder, files on this phone, and your Telegram cloud. Try \"videos\" or \"screenshots\".")
                    } else if (pics.isEmpty() && files.isEmpty() && inCloud.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                        EmptyState(Icons.Rounded.SearchOff, "No results", "Nothing matches \"$term\".")
                    }
                    if (pics.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle("Photos & videos · ${pics.size}") }
                        items(pics, key = { "p:" + it.key }) { m ->
                            Thumb(m, m.key in fav, m.key in done, false, { viewer = pics to pics.indexOf(m) }, {})
                        }
                    }
                    if (inCloud.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle("Cloud · ${inCloud.size}") }
                        items(inCloud, key = { "c:" + it.cid }, span = { GridItemSpan(maxLineSpan) }) { o ->
                            val th = o.optString("th"); val t = o.optInt("t", 3)
                            VRow(modifier = Modifier.clickable { Nav.cloudQuery = term; Nav.tab = 2; onClose() },
                                headlineContent = { Text(o.optString("n"), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                supportingContent = { Text(size(o.optLong("s")) + if (o.encrypted) " · encrypted" else "") },
                                leadingContent = { if (th.isNotEmpty()) CloudThumb(th, t) else IconBubble(icon(t), MaterialTheme.colorScheme.primary, 48.dp) })
                        }
                    }
                    if (files.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle("On this phone · ${files.size}") }
                        items(files, key = { "f:" + it.key }, span = { GridItemSpan(maxLineSpan) }) { m ->
                            VRow(modifier = Modifier.clickable { openMedia(c, m) },
                                headlineContent = { Text(m.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                supportingContent = { Text(size(m.size) + " · " + m.folder, maxLines = 1) },
                                leadingContent = { IconBubble(icon(m.type), MaterialTheme.colorScheme.primary, 48.dp) })
                        }
                    }
                }
            }
        }
    }
    viewer?.let { (list, i) -> Viewer(list, i, { viewer = null }) { reload -> if (reload) viewer = null } }
}
