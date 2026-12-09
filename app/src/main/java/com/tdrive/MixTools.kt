package com.tdrive

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A shortcut asked for from outside the app (home-screen shortcut). The file manager reads it and jumps there. */
object Nav {
    var path by mutableStateOf<String?>(null)
    var tab by mutableStateOf<Int?>(null)
    /** Set by the global search: the Cloud tab opens with this text in its search box. */
    var cloudQuery by mutableStateOf<String?>(null)
}

// ------------------------------------------------------------------ extra file operations (MiXplorer-style)

object MixOps {
    enum class Fmt(val label: String, val ext: String) { ZIP("ZIP", ".zip"), TAR("TAR", ".tar"), TGZ("TAR.GZ", ".tar.gz"), SEVENZ("7Z", ".7z") }

    fun copyText(c: Context, label: String, text: String) {
        val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    /** Glob match: * and ? wildcards, several patterns separated by comma, space or semicolon, case-insensitive. */
    fun globMatcher(pattern: String): (String) -> Boolean {
        val regs = pattern.split(',', ' ', ';').map { it.trim() }.filter { it.isNotEmpty() }.map { p ->
            Regex(p.map { ch -> when (ch) { '*' -> ".*"; '?' -> "."; else -> Regex.escape(ch.toString()) } }.joinToString(""), RegexOption.IGNORE_CASE)
        }
        return { n -> regs.any { it.matches(n) } }
    }

    /** Name of an archive without its (possibly double) extension. */
    fun archiveBase(f: File): String {
        val n = f.name; val low = n.lowercase()
        val dbl = listOf(".tar.gz", ".tar.bz2", ".tar.xz").firstOrNull { low.endsWith(it) }
        return when {
            dbl != null -> n.dropLast(dbl.length)
            else -> n.substringBeforeLast('.', n)
        }.ifEmpty { n }
    }

    fun duplicate(f: File, onBytes: (Long) -> Unit, cancelled: () -> Boolean): File? {
        val parent = f.parentFile ?: return null
        val dst = FileOps.unique(parent, f.name)
        FileOps.copy(f, dst, onBytes, cancelled)
        return dst
    }

    fun symlink(target: File, link: File): Boolean = try { android.system.Os.symlink(target.absolutePath, link.absolutePath); true } catch (_: Exception) { false }

    /** Adds or removes the leading dot that makes a file hidden. */
    fun toggleHidden(f: File): Boolean {
        val n = if (f.name.startsWith(".")) f.name.removePrefix(".") else "." + f.name
        if (n.isEmpty()) return false
        val d = File(f.parentFile, n)
        return !d.exists() && f.renameTo(d)
    }

    fun hasNoMedia(d: File) = File(d, ".nomedia").exists()

    /** Returns true when the folder is now hidden from gallery and media apps. */
    fun toggleNoMedia(d: File): Boolean {
        val m = File(d, ".nomedia")
        return if (m.exists()) { m.delete(); false } else { try { m.createNewFile() } catch (_: IOException) { }; m.exists() }
    }

    fun applyPerms(f: File, r: Boolean, w: Boolean, x: Boolean, rec: Boolean) {
        fun one(g: File) { g.setReadable(r, true); g.setWritable(w, true); g.setExecutable(x, true) }
        if (rec && f.isDirectory) f.walkTopDown().forEach { one(it) } else one(f)
    }

    fun touch(f: File, ms: Long, rec: Boolean) {
        if (rec && f.isDirectory) f.walkTopDown().forEach { it.setLastModified(ms) } else f.setLastModified(ms)
    }

    fun sameContent(a: File, b: File): Boolean {
        if (a.length() != b.length()) return false
        var same = true
        a.inputStream().buffered().use { x ->
            b.inputStream().buffered().use { y ->
                val bx = ByteArray(65536); val by = ByteArray(65536)
                while (same) {
                    val n = x.read(bx)
                    if (n < 0) { same = y.read() < 0; break }
                    var got = 0
                    while (got < n) { val r = y.read(by, got, n - got); if (r < 0) { same = false; break }; got += r }
                    if (!same) break
                    for (i in 0 until n) if (bx[i] != by[i]) { same = false; break }
                }
            }
        }
        return same
    }

    fun encryptFile(src: File, dst: File, pass: String) {
        src.inputStream().buffered().use { i -> dst.outputStream().buffered().use { o -> Crypto.encrypt(i, o, pass) } }
    }

    fun decryptFile(src: File, dst: File, pass: String) {
        src.inputStream().buffered().use { i -> dst.outputStream().buffered().use { o -> Crypto.decrypt(i, o, pass) } }
    }

    // ---- compress: ZIP, TAR, TAR.GZ, 7Z
    fun compress(fmt: Fmt, files: List<File>, out: File, onBytes: (Long) -> Unit, cancelled: () -> Boolean) {
        try {
            when (fmt) {
                Fmt.ZIP -> Archive.zip(files, out, onBytes, cancelled)
                Fmt.TAR, Fmt.TGZ -> tar(files, out, fmt == Fmt.TGZ, onBytes, cancelled)
                Fmt.SEVENZ -> sevenZ(files, out, onBytes, cancelled)
            }
        } catch (e: Exception) {
            if (!cancelled()) { out.delete(); throw e }
        }
        if (cancelled()) out.delete()
    }

    private fun tar(files: List<File>, out: File, gz: Boolean, onBytes: (Long) -> Unit, cancelled: () -> Boolean) {
        val raw: OutputStream = out.outputStream().buffered()
        val stream: OutputStream = if (gz) GzipCompressorOutputStream(raw) else raw
        TarArchiveOutputStream(stream).use { t ->
            t.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            t.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
            fun add(f: File, base: String) {
                if (cancelled()) throw IOException("cancelled")
                t.putArchiveEntry(TarArchiveEntry(f, if (f.isDirectory) "$base/" else base))
                if (f.isDirectory) {
                    t.closeArchiveEntry()
                    f.listFiles()?.forEach { add(it, "$base/${it.name}") }
                } else {
                    f.inputStream().use { i ->
                        val b = ByteArray(65536)
                        while (true) { if (cancelled()) throw IOException("cancelled"); val n = i.read(b); if (n < 0) break; t.write(b, 0, n); onBytes(n.toLong()) }
                    }
                    t.closeArchiveEntry()
                }
            }
            files.forEach { add(it, it.name) }
        }
    }

    private fun sevenZ(files: List<File>, out: File, onBytes: (Long) -> Unit, cancelled: () -> Boolean) {
        SevenZOutputFile(out).use { z ->
            fun add(f: File, base: String) {
                if (cancelled()) throw IOException("cancelled")
                z.putArchiveEntry(z.createArchiveEntry(f, base))
                if (f.isDirectory) {
                    z.closeArchiveEntry()
                    f.listFiles()?.forEach { add(it, "$base/${it.name}") }
                } else {
                    f.inputStream().use { i ->
                        val b = ByteArray(65536)
                        while (true) { if (cancelled()) throw IOException("cancelled"); val n = i.read(b); if (n < 0) break; z.write(b, 0, n); onBytes(n.toLong()) }
                    }
                    z.closeArchiveEntry()
                }
            }
            files.forEach { add(it, it.name) }
        }
    }

    // ---- open with / set as / shortcuts
    fun openWith(c: Context, f: File, mime: String = FType.mime(f)) {
        try {
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(uriFor(c, f), mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            c.startActivity(Intent.createChooser(i, "Open with"))
        } catch (_: Exception) { toast(c, "No app can open this") }
    }

    fun setAs(c: Context, f: File) {
        try {
            val i = Intent(Intent.ACTION_ATTACH_DATA).setDataAndType(uriFor(c, f), FType.mime(f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            c.startActivity(Intent.createChooser(i, "Set as"))
        } catch (_: Exception) { toast(c, "No app can do this") }
    }

    private fun shortcutBitmap(dir: Boolean): android.graphics.Bitmap {
        val b = android.graphics.Bitmap.createBitmap(192, 192, android.graphics.Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(b)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        p.color = if (dir) 0xFFFFB300.toInt() else 0xFF5B6CFF.toInt()
        cv.drawRoundRect(0f, 0f, 192f, 192f, 48f, 48f, p)
        p.color = android.graphics.Color.WHITE
        if (dir) { cv.drawRoundRect(40f, 70f, 152f, 138f, 12f, 12f, p); cv.drawRoundRect(40f, 54f, 92f, 80f, 10f, 10f, p) }
        else cv.drawRoundRect(56f, 40f, 136f, 152f, 12f, 12f, p)
        return b
    }

    /** Asks the launcher to pin a home-screen shortcut that opens this folder (or the folder of this file) in TDrive. */
    fun pinShortcut(c: Context, f: File): Boolean {
        if (!androidx.core.content.pm.ShortcutManagerCompat.isRequestPinShortcutSupported(c)) return false
        val target = if (f.isDirectory) f.path else (f.parent ?: return false)
        val intent = Intent(c, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra("vg_path", target)
        val info = androidx.core.content.pm.ShortcutInfoCompat.Builder(c, "vg-" + f.path.hashCode())
            .setShortLabel(f.name.ifEmpty { "Storage" }).setIntent(intent)
            .setIcon(androidx.core.graphics.drawable.IconCompat.createWithBitmap(shortcutBitmap(f.isDirectory))).build()
        return androidx.core.content.pm.ShortcutManagerCompat.requestPinShortcut(c, info, null)
    }
}

// ------------------------------------------------------------------ one-tap selection bar

class MixAction(val id: String, val label: String, val icon: ImageVector)

/** Every action for the current selection, one tap each. Scrolls sideways like MiXplorer's selection toolbar. */
fun mixActions(fs: List<File>, bookmarks: Set<String>): List<MixAction> {
    val one = fs.size == 1
    val noDirs = fs.none { it.isDirectory }
    val l = mutableListOf<MixAction>()
    l += MixAction("copy", "Copy", Icons.Rounded.ContentCopy)
    l += MixAction("cut", "Cut", Icons.Rounded.ContentCut)
    l += MixAction("copyTo", "Copy to…", Icons.Rounded.FileCopy)
    l += MixAction("moveTo", "Move to…", Icons.Rounded.DriveFileMove)
    l += MixAction("delete", "Delete", Icons.Rounded.Delete)
    l += if (one) MixAction("rename", "Rename", Icons.Rounded.DriveFileRenameOutline) else MixAction("batch", "Batch rename", Icons.Rounded.DriveFileRenameOutline)
    if (noDirs) l += MixAction("share", "Share", Icons.Rounded.Share)
    l += MixAction("compress", "Compress", Icons.Rounded.FolderZip)
    if (fs.any { Archive.supported(it) }) {
        l += MixAction("extract", "Extract here", Icons.Rounded.Unarchive)
        l += MixAction("extractTo", "Extract to…", Icons.Rounded.Unarchive)
    }
    if (one && noDirs) {
        l += MixAction("openWith", "Open with", Icons.Rounded.OpenInNew)
        l += MixAction("openAs", "Open as", Icons.Rounded.Category)
        if (FType.kind(fs[0]) == 0) l += MixAction("setAs", "Set as", Icons.Rounded.Wallpaper)
    }
    if (one && fs[0].isDirectory) l += MixAction("newTab", "Open in tab", Icons.Rounded.Add)
    l += MixAction("props", "Properties", Icons.Rounded.Info)
    l += MixAction("copyPath", "Copy path", Icons.Rounded.ContentPaste)
    l += MixAction("copyName", "Copy name", Icons.Rounded.TextSnippet)
    l += MixAction("duplicate", "Duplicate", Icons.Rounded.FileCopy)
    if (one) {
        l += MixAction("link", "Create link", Icons.Rounded.Link)
        l += MixAction("shortcut", "Home shortcut", Icons.Rounded.Shortcut)
    }
    if (one && fs[0].isDirectory) {
        l += MixAction("bookmark", if (fs[0].path in bookmarks) "Unbookmark" else "Bookmark", Icons.Rounded.Star)
        l += MixAction("nomedia", if (MixOps.hasNoMedia(fs[0])) "Show in gallery" else "Hide from gallery", Icons.Rounded.VisibilityOff)
    }
    l += MixAction("hide", "Hide / unhide", Icons.Rounded.Visibility)
    l += MixAction("perms", "Permissions", Icons.Rounded.Key)
    l += MixAction("touch", "Change date", Icons.Rounded.Schedule)
    if (fs.size == 2 && noDirs) l += MixAction("compare", "Compare", Icons.Rounded.CompareArrows)
    if (noDirs) l += MixAction("encrypt", "Encrypt", Icons.Rounded.Lock)
    if (noDirs && fs.any { it.name.endsWith(".vgenc") }) l += MixAction("decrypt", "Decrypt", Icons.Rounded.LockOpen)
    l += MixAction("telegram", "To Telegram", Icons.Rounded.CloudUpload)
    l += MixAction("perm", "Delete forever", Icons.Rounded.DeleteForever)
    l += MixAction("secure", "Secure delete", Icons.Rounded.DeleteSweep)
    return l
}

@Composable fun MixActionBar(actions: List<MixAction>, onAction: (String) -> Unit) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        LazyRow(contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            items(actions, key = { it.id }) { a ->
                Column(Modifier.width(76.dp).clip(RoundedCornerShape(14.dp)).clickable { onAction(a.id) }.padding(vertical = 6.dp, horizontal = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(a.icon, a.label, Modifier.size(24.dp))
                    Text(a.label, Modifier.padding(top = 3.dp), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// ------------------------------------------------------------------ dialogs

@Composable fun CompressDialog(initial: String, onDone: (String, MixOps.Fmt) -> Unit, onCancel: () -> Unit) {
    var name by remember { mutableStateOf(initial) }; var fmt by remember { mutableStateOf(MixOps.Fmt.ZIP) }
    AlertDialog(onDismissRequest = onCancel, title = { Text("Compress") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MixOps.Fmt.values().forEach { f -> VChip(fmt == f, { fmt = f }, { Text(f.label) }) }
                }
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Archive name") }, suffix = { Text(fmt.ext) })
            }
        },
        confirmButton = { TextButton({ if (name.isNotBlank()) onDone(name.trim(), fmt) }) { Text("Compress") } },
        dismissButton = { TextButton(onCancel) { Text("Cancel") } })
}

@Composable fun OpenAsDialog(onPick: (String) -> Unit, onCancel: () -> Unit) {
    val opts = listOf("text" to "Text / code", "image" to "Image", "audio" to "Audio", "video" to "Video", "pdf" to "PDF", "archive" to "Archive", "any" to "Other app…")
    AlertDialog(onDismissRequest = onCancel, title = { Text("Open as") },
        text = { Column { opts.forEach { (id, label) -> TextButton({ onPick(id) }, Modifier.fillMaxWidth()) { Text(label, Modifier.fillMaxWidth()) } } } },
        confirmButton = {}, dismissButton = { TextButton(onCancel) { Text("Cancel") } })
}

/** 0 keep both, 1 replace, 2 skip */
@Composable fun ConflictDialog(count: Int, onPick: (Int) -> Unit, onCancel: () -> Unit) {
    AlertDialog(onDismissRequest = onCancel, title = { Text("$count item(s) already exist here") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Choose what to do with items that have the same name. Folders are merged.")
                Button({ onPick(0) }, Modifier.fillMaxWidth()) { Text("Keep both") }
                OutlinedButton({ onPick(1) }, Modifier.fillMaxWidth()) { Text("Replace") }
                OutlinedButton({ onPick(2) }, Modifier.fillMaxWidth()) { Text("Skip") }
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onCancel) { Text("Cancel") } })
}

@Composable fun PatternDialog(sampleExt: String, onApply: (String, Boolean) -> Unit, onCancel: () -> Unit) {
    var p by remember { mutableStateOf(if (sampleExt.isNotEmpty()) "*.$sampleExt" else "*") }
    AlertDialog(onDismissRequest = onCancel, title = { Text("Select by pattern") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(p, { p = it }, singleLine = true, label = { Text("Pattern, e.g. *.jpg or IMG_*") })
                Text("Use * and ? as wildcards. Separate several patterns with commas.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton({ if (p.isNotBlank()) onApply(p, true) }) { Text("Select") } },
        dismissButton = { Row { TextButton({ if (p.isNotBlank()) onApply(p, false) }) { Text("Deselect") }; TextButton(onCancel) { Text("Cancel") } } })
}

@Composable fun PathDialog(initial: String, onGo: (String) -> Unit, onCancel: () -> Unit) {
    var v by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = onCancel, title = { Text("Go to path") },
        text = { OutlinedTextField(v, { v = it }, singleLine = true, label = { Text("Folder path") }) },
        confirmButton = { TextButton({ if (v.isNotBlank()) onGo(v.trim()) }) { Text("Go") } },
        dismissButton = { TextButton(onCancel) { Text("Cancel") } })
}

@Composable fun PermsDialog(files: List<File>, onDone: (Boolean, Boolean, Boolean, Boolean) -> Unit, onCancel: () -> Unit) {
    val f0 = files[0]
    var r by remember { mutableStateOf(f0.canRead()) }; var w by remember { mutableStateOf(f0.canWrite()) }; var x by remember { mutableStateOf(f0.canExecute()) }
    var rec by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onCancel, title = { Text(if (files.size == 1) "Permissions · ${f0.name}" else "Permissions · ${files.size} items") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SwitchRow("Read", r) { r = it }
                SwitchRow("Write", w) { w = it }
                SwitchRow("Execute", x) { x = it }
                if (files.any { it.isDirectory }) SwitchRow("Apply to everything inside", rec) { rec = it }
                Text("Android's shared storage may ignore these. They work in app folders and on rooted phones.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton({ onDone(r, w, x, rec) }) { Text("Apply") } },
        dismissButton = { TextButton(onCancel) { Text("Cancel") } })
}

@Composable fun TouchDialog(files: List<File>, onDone: (Long, Boolean) -> Unit, onCancel: () -> Unit) {
    val fmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }
    var text by remember { mutableStateOf(fmt.format(Date(files[0].lastModified()))) }
    var rec by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onCancel, title = { Text("Change modified date") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it }, singleLine = true, label = { Text("yyyy-MM-dd HH:mm") })
                TextButton({ text = fmt.format(Date()) }) { Text("Set to now") }
                if (files.any { it.isDirectory }) SwitchRow("Apply to everything inside", rec) { rec = it }
            }
        },
        confirmButton = { TextButton({ val t = try { fmt.parse(text)?.time } catch (_: Exception) { null }; if (t != null) onDone(t, rec) }) { Text("Apply") } },
        dismissButton = { TextButton(onCancel) { Text("Cancel") } })
}

@Composable fun CompareDialog(a: File, b: File, onClose: () -> Unit) {
    val df = remember { SimpleDateFormat("d MMM yyyy HH:mm", Locale.getDefault()) }
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<String?>(null) }; var working by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onClose, title = { Text("Compare files") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(a, b).forEach { f ->
                    Column {
                        Text(f.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${size(f.length())} · ${df.format(Date(f.lastModified()))}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(if (a.length() == b.length()) "Same size" else "Different size")
                result?.let { Text(it, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }
                if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton({
                working = true
                scope.launch {
                    result = withContext(Dispatchers.IO) { try { if (MixOps.sameContent(a, b)) "Contents are identical" else "Contents are different" } catch (_: Exception) { "Couldn't read a file" } }
                    working = false
                }
            }, enabled = !working) { Text("Compare contents") }
        },
        dismissButton = { TextButton(onClose) { Text("Close") } })
}

@Composable fun CryptoDialog(encrypt: Boolean, count: Int, onGo: (Boolean) -> Unit, onCancel: () -> Unit) {
    var del by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onCancel, title = { Text(if (encrypt) "Encrypt $count file(s)" else "Decrypt $count file(s)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (encrypt) "Files are locked with AES-256-GCM using the passphrase from Settings and saved next to the original with a .vgenc ending."
                else "Files ending in .vgenc are unlocked with the passphrase from Settings.")
                SwitchRow(if (encrypt) "Delete the originals afterwards" else "Delete the encrypted copies afterwards", del) { del = it }
                if (encrypt) Text("If you lose the passphrase, these files can't be recovered.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton({ onGo(del) }) { Text(if (encrypt) "Encrypt" else "Decrypt") } },
        dismissButton = { TextButton(onCancel) { Text("Cancel") } })
}

/** Pick a destination folder for Copy to… / Move to…. */
@Composable fun FolderPicker(title: String, start: String, roots: List<Pair<String, File>>, onPick: (File) -> Unit, onClose: () -> Unit) {
    var cur by remember { mutableStateOf(start) }
    val kids by produceState(emptyList<File>(), cur) {
        value = withContext(Dispatchers.IO) {
            if (cur.isEmpty()) roots.map { it.second }
            else (File(cur).listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.sortedBy { it.name.lowercase() } ?: emptyList())
        }
    }
    FullDialog(title, onClose) {
        Column(Modifier.fillMaxSize()) {
            Text(if (cur.isEmpty()) "Choose a storage" else cur, Modifier.padding(horizontal = 20.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
            LazyColumn(Modifier.weight(1f)) {
                if (cur.isNotEmpty()) item {
                    VRow(modifier = Modifier.clickable { cur = if (roots.any { it.second.path == cur }) "" else (File(cur).parent ?: "") },
                        headlineContent = { Text("..") }, leadingContent = { Icon(Icons.Rounded.ArrowBack, null) })
                }
                items(kids, key = { it.path }) { d ->
                    VRow(modifier = Modifier.clickable { cur = d.path },
                        headlineContent = { Text(if (cur.isEmpty()) (roots.firstOrNull { it.second == d }?.first ?: d.name) else d.name, maxLines = 1) },
                        leadingContent = { Icon(Icons.Rounded.Folder, null, tint = Gold) })
                }
            }
            Button({ onPick(File(cur)) }, Modifier.fillMaxWidth().padding(16.dp).height(50.dp), enabled = cur.isNotEmpty()) { Text("Select this folder") }
        }
    }
}
