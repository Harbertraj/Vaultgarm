package com.vaultgram

import android.content.Context
import android.net.Uri
import android.util.Xml
import android.webkit.MimeTypeMap
import okhttp3.Credentials
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

// ------------------------------------------------------------------ file types

object FType {
    private val img = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif")
    private val vid = setOf("mp4", "mkv", "webm", "avi", "mov", "3gp", "m4v", "ts", "flv")
    private val aud = setOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "amr", "wma")
    private val doc = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "txt", "rtf", "epub", "csv", "md")
    private val arc = setOf("zip", "tar", "gz", "tgz", "rar", "7z", "bz2", "xz", "jar")
    val text = setOf("txt", "md", "json", "xml", "html", "htm", "js", "kt", "java", "css", "csv", "log", "ini", "conf", "cfg",
        "yml", "yaml", "sh", "py", "c", "cpp", "h", "srt", "properties", "gradle", "kts", "sql", "toml", "php", "rb", "go", "rs", "gitignore")
    val names = listOf("Images", "Videos", "Audio", "Documents", "Archives", "APKs", "Other")

    fun ext(f: File) = f.extension.lowercase()
    /** 0 image, 1 video, 2 audio, 3 document, 4 archive, 5 apk, 6 other */
    fun kind(f: File): Int { val e = ext(f); return when { e in img -> 0; e in vid -> 1; e in aud -> 2; e in doc -> 3; e in arc -> 4; e == "apk" -> 5; else -> 6 } }
    fun isText(f: File) = ext(f) in text || f.name.startsWith(".") && f.extension.isEmpty()
    fun mime(f: File): String = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext(f)) ?: "*/*"
}

// ------------------------------------------------------------------ file operations

object FileOps {
    fun unique(dir: File, name: String): File {
        var f = File(dir, name); var i = 1
        while (f.exists()) { f = File(dir, "${f.nameWithoutExtension} ($i)${if (f.extension.isEmpty()) "" else "." + f.extension}"); i++ }
        return f
    }

    fun size(f: File): Long = if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun copy(src: File, dst: File, onBytes: (Long) -> Unit, cancelled: () -> Boolean) {
        if (src.isDirectory) {
            dst.mkdirs()
            src.listFiles()?.forEach { if (!cancelled()) copy(it, File(dst, it.name), onBytes, cancelled) }
        } else {
            src.inputStream().use { i ->
                dst.outputStream().use { o ->
                    val b = ByteArray(65536)
                    while (!cancelled()) { val n = i.read(b); if (n < 0) break; o.write(b, 0, n); onBytes(n.toLong()) }
                }
            }
            dst.setLastModified(src.lastModified())
        }
    }

    fun move(src: File, dst: File, onBytes: (Long) -> Unit, cancelled: () -> Boolean) {
        val s = size(src)
        if (src.renameTo(dst)) { onBytes(s); return }
        copy(src, dst, onBytes, cancelled)
        if (!cancelled()) src.deleteRecursively()
    }

    /** Overwrites file contents once with random data, then deletes. Folders are handled recursively. */
    fun secureDelete(f: File) {
        if (f.isDirectory) { f.listFiles()?.forEach { secureDelete(it) }; f.delete(); return }
        try {
            RandomAccessFile(f, "rw").use { r ->
                val len = r.length(); val b = ByteArray(65536); val rnd = SecureRandom(); var left = len
                r.seek(0)
                while (left > 0) { rnd.nextBytes(b); val n = minOf(left, b.size.toLong()).toInt(); r.write(b, 0, n); left -= n }
                r.fd.sync()
            }
        } catch (_: Exception) {}
        f.delete()
    }

    fun hash(f: File, algo: String): String {
        val md = MessageDigest.getInstance(algo)
        f.inputStream().use { i -> val b = ByteArray(65536); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** pattern tokens: {n} counter, {name} original name without extension, {ext} extension */
    fun batchRename(files: List<File>, pattern: String, start: Int): Int {
        var n = start; var ok = 0
        for (f in files) {
            val target = pattern.replace("{n}", n.toString()).replace("{name}", f.nameWithoutExtension).replace("{ext}", f.extension)
            val name = if (pattern.contains("{ext}") || f.extension.isEmpty() || target.endsWith("." + f.extension)) target else target + "." + f.extension
            val dst = File(f.parentFile, name)
            if (name.isNotBlank() && !name.contains("/") && !dst.exists() && f.renameTo(dst)) ok++
            n++
        }
        return ok
    }
}

// ------------------------------------------------------------------ recycle bin

object Recycle {
    private const val DAY = 24L * 60 * 60 * 1000
    const val DAYS = 30
    private fun dir(c: Context) = File(c.getExternalFilesDir(null) ?: c.filesDir, ".recycle").also { it.mkdirs() }
    private val lock = Any()

    fun entries(c: Context): List<JSONObject> = synchronized(lock) {
        val p = Prefs(c); val a = JSONArray(p.sp.getString("rb", "[]")); val keep = JSONArray(); val now = System.currentTimeMillis()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if (now - o.optLong("t") > DAYS * DAY) { File(dir(c), o.optString("id")).deleteRecursively() } else keep.put(o)
        }
        if (keep.length() != a.length()) p.sp.edit().putString("rb", keep.toString()).apply()
        (0 until keep.length()).map { keep.getJSONObject(it) }.sortedByDescending { it.optLong("t") }
    }

    fun put(c: Context, f: File): Boolean = synchronized(lock) {
        try {
            val id = UUID.randomUUID().toString()
            val size = FileOps.size(f); val isDir = f.isDirectory
            FileOps.move(f, File(dir(c), id), {}, { false })
            if (f.exists()) return@synchronized false
            val p = Prefs(c); val a = JSONArray(p.sp.getString("rb", "[]"))
            a.put(JSONObject().put("id", id).put("orig", f.absolutePath).put("name", f.name).put("size", size).put("t", System.currentTimeMillis()).put("d", isDir))
            p.sp.edit().putString("rb", a.toString()).apply()
            true
        } catch (_: Exception) { false }
    }

    private fun save(c: Context, list: List<JSONObject>) { Prefs(c).sp.edit().putString("rb", JSONArray(list).toString()).apply() }

    fun restore(c: Context, ids: Set<String>): Int = synchronized(lock) {
        val all = entries(c); val done = mutableSetOf<String>()
        for (o in all.filter { it.optString("id") in ids }) {
            val orig = File(o.optString("orig")); val parent = orig.parentFile ?: continue
            parent.mkdirs()
            val dst = FileOps.unique(parent, orig.name)
            try { FileOps.move(File(dir(c), o.optString("id")), dst, {}, { false }); done += o.optString("id") } catch (_: Exception) {}
        }
        save(c, all.filter { it.optString("id") !in done })
        done.size
    }

    fun remove(c: Context, ids: Set<String>) {
        synchronized(lock) {
            val all = entries(c)
            all.filter { it.optString("id") in ids }.forEach { File(dir(c), it.optString("id")).deleteRecursively() }
            save(c, all.filter { it.optString("id") !in ids })
        }
    }
}

// ------------------------------------------------------------------ archives

object Archive {
    private fun pump(i: InputStream, o: OutputStream, onBytes: (Long) -> Unit, cancelled: () -> Boolean) {
        val b = ByteArray(65536)
        while (!cancelled()) { val n = i.read(b); if (n < 0) break; o.write(b, 0, n); onBytes(n.toLong()) }
    }

    fun zip(files: List<File>, out: File, onBytes: (Long) -> Unit, cancelled: () -> Boolean) {
        ZipOutputStream(out.outputStream().buffered()).use { z ->
            fun add(f: File, base: String) {
                if (cancelled()) return
                if (f.isDirectory) {
                    val kids = f.listFiles() ?: emptyArray()
                    if (kids.isEmpty()) { z.putNextEntry(ZipEntry("$base/")); z.closeEntry() }
                    kids.forEach { add(it, "$base/${it.name}") }
                } else {
                    val e = ZipEntry(base); e.time = f.lastModified()
                    z.putNextEntry(e)
                    f.inputStream().use { pump(it, z, onBytes, cancelled) }
                    z.closeEntry()
                }
            }
            files.forEach { add(it, it.name) }
        }
    }

    private fun safeTarget(dest: File, name: String): File? {
        val out = File(dest, name)
        return if (out.canonicalPath.startsWith(dest.canonicalPath + File.separator)) out else null // blocks "../" entries
    }

    fun unzip(zip: File, dest: File, onBytes: (Long) -> Unit, cancelled: () -> Boolean) {
        dest.mkdirs()
        ZipInputStream(zip.inputStream().buffered()).use { z ->
            while (!cancelled()) {
                val e = z.nextEntry ?: break
                val out = safeTarget(dest, e.name) ?: continue
                if (e.isDirectory) out.mkdirs() else { out.parentFile?.mkdirs(); out.outputStream().buffered().use { pump(z, it, onBytes, cancelled) } }
            }
        }
    }

    /** name, size, isDir */
    fun listZip(zip: File): List<Triple<String, Long, Boolean>> = ZipFile(zip).use { z ->
        z.entries().toList().map { Triple(it.name, it.size, it.isDirectory) }
    }

    fun isTar(f: File): Boolean { val n = f.name.lowercase(); return n.endsWith(".tar") || n.endsWith(".tar.gz") || n.endsWith(".tgz") }

    private fun readFully(i: InputStream, b: ByteArray): Boolean {
        var n = 0
        while (n < b.size) { val r = i.read(b, n, b.size - n); if (r < 0) return false; n += r }
        return true
    }

    fun untar(f: File, dest: File, onBytes: (Long) -> Unit, cancelled: () -> Boolean) {
        dest.mkdirs()
        val raw = f.inputStream().buffered()
        val ins: InputStream = if (f.name.lowercase().let { it.endsWith(".gz") || it.endsWith(".tgz") }) GZIPInputStream(raw) else raw
        ins.use { s ->
            val h = ByteArray(512)
            while (!cancelled() && readFully(s, h)) {
                if (h.all { it.toInt() == 0 }) break
                val name0 = String(h, 0, 100).trimEnd('\u0000')
                val prefix = String(h, 345, 155).trimEnd('\u0000')
                val name = if (prefix.isNotEmpty()) "$prefix/$name0" else name0
                val size = String(h, 124, 12).trim('\u0000', ' ').ifEmpty { "0" }.toLong(8)
                val type = h[156].toInt().toChar()
                val out = safeTarget(dest, name)
                val padded = (size + 511) / 512 * 512
                if (out != null && (type == '5' || name.endsWith("/"))) { out.mkdirs(); continue }
                if (out != null && (type == '0' || type == '\u0000')) {
                    out.parentFile?.mkdirs()
                    out.outputStream().buffered().use { o ->
                        var left = size; val b = ByteArray(65536)
                        while (left > 0) { val n = s.read(b, 0, minOf(left, b.size.toLong()).toInt()); if (n < 0) break; o.write(b, 0, n); left -= n; onBytes(n.toLong()) }
                    }
                    var skip = padded - size
                    while (skip > 0) { val k = s.skip(skip); if (k <= 0) break; skip -= k }
                } else {
                    var skip = padded
                    while (skip > 0) { val k = s.skip(skip); if (k <= 0) break; skip -= k }
                }
            }
        }
    }

    fun gunzip(f: File, dest: File, onBytes: (Long) -> Unit, cancelled: () -> Boolean) {
        GZIPInputStream(f.inputStream().buffered()).use { i -> dest.outputStream().buffered().use { pump(i, it, onBytes, cancelled) } }
    }

    // ---- 7z, RAR, bz2, xz, tar.bz2, tar.xz ----
    private fun nm(f: File) = f.name.lowercase()
    fun is7z(f: File) = nm(f).endsWith(".7z")
    fun isRar(f: File) = nm(f).endsWith(".rar")
    fun isZipFile(f: File) = f.extension.lowercase().let { it == "zip" || it == "jar" }
    private fun isTarX(f: File) = nm(f).let { it.endsWith(".tar.bz2") || it.endsWith(".tbz2") || it.endsWith(".tbz") || it.endsWith(".tar.xz") || it.endsWith(".txz") }
    private fun isSingle(f: File) = nm(f).let { (it.endsWith(".bz2") || it.endsWith(".xz")) && !isTarX(f) }

    fun supported(f: File) = isZipFile(f) || is7z(f) || isRar(f) || isTar(f) || isTarX(f) || isSingle(f) || nm(f).endsWith(".gz")
    /** Can show a file list before extracting. */
    fun canList(f: File) = isZipFile(f) || is7z(f) || isRar(f)

    /** name, size, isDir */
    fun list(f: File): List<Triple<String, Long, Boolean>> = when {
        isZipFile(f) -> listZip(f)
        is7z(f) -> org.apache.commons.compress.archivers.sevenz.SevenZFile(f).use { z -> z.entries.map { Triple(it.name, it.size, it.isDirectory) } }
        isRar(f) -> com.github.junrar.Archive(f).use { a -> a.fileHeaders.map { Triple(it.fileName.replace('\\', '/'), it.fullUnpackSize, it.isDirectory) } }
        else -> emptyList()
    }

    private fun openTarX(f: File): InputStream {
        val raw = f.inputStream().buffered()
        return if (nm(f).let { it.contains("bz") }) org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream(raw)
        else org.apache.commons.compress.compressors.xz.XZCompressorInputStream(raw)
    }

    /** Extracts any supported format. */
    fun extract(f: File, dest: File, onBytes: (Long) -> Unit, cancelled: () -> Boolean) {
        dest.mkdirs()
        when {
            isZipFile(f) -> unzip(f, dest, onBytes, cancelled)
            is7z(f) -> org.apache.commons.compress.archivers.sevenz.SevenZFile(f).use { z ->
                while (!cancelled()) {
                    val e = z.nextEntry ?: break
                    val out = safeTarget(dest, e.name) ?: continue
                    if (e.isDirectory) out.mkdirs()
                    else { out.parentFile?.mkdirs(); out.outputStream().buffered().use { o -> val b = ByteArray(65536); while (!cancelled()) { val n = z.read(b); if (n < 0) break; o.write(b, 0, n); onBytes(n.toLong()) } } }
                }
            }
            isRar(f) -> com.github.junrar.Archive(f).use { a ->
                for (h in a.fileHeaders) {
                    if (cancelled()) break
                    val out = safeTarget(dest, h.fileName.replace('\\', '/')) ?: continue
                    if (h.isDirectory) out.mkdirs()
                    else { out.parentFile?.mkdirs(); out.outputStream().buffered().use { o -> a.extractFile(h, o) }; onBytes(h.fullUnpackSize) }
                }
            }
            isTarX(f) -> {
                val tmp = File(dest, ".vg-" + System.nanoTime() + ".tar")
                try {
                    openTarX(f).use { i -> tmp.outputStream().buffered().use { pump(i, it, onBytes = { }, cancelled = cancelled) } }
                    untar(tmp, dest, onBytes, cancelled)
                } finally { tmp.delete() }
            }
            isSingle(f) -> {
                val raw = f.inputStream().buffered()
                val i: InputStream = if (nm(f).endsWith(".bz2")) org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream(raw) else org.apache.commons.compress.compressors.xz.XZCompressorInputStream(raw)
                i.use { s -> FileOps.unique(dest, f.nameWithoutExtension).outputStream().buffered().use { pump(s, it, onBytes, cancelled) } }
            }
            isTar(f) -> untar(f, dest, onBytes, cancelled)
            else -> gunzip(f, FileOps.unique(dest, f.nameWithoutExtension), onBytes, cancelled)
        }
    }
}

// ------------------------------------------------------------------ Wi-Fi share (read-only HTTP server)

/** Serves a folder over HTTP. The URL contains a random token so only people you give the link can browse. */
class HttpShare(private val root: File, private val port: Int = 8080) {
    val token: String = UUID.randomUUID().toString().take(6)
    @Volatile private var server: ServerSocket? = null

    fun start(): Boolean = try {
        val s = ServerSocket(port); server = s
        thread(isDaemon = true) {
            while (!s.isClosed) {
                try { val sock = s.accept(); thread(isDaemon = true) { handle(sock) } } catch (_: Exception) { break }
            }
        }
        true
    } catch (_: Exception) { false }

    fun stop() { try { server?.close() } catch (_: Exception) {}; server = null }
    val running get() = server?.isClosed == false

    fun url(): String? {
        val ip = try {
            Collections.list(NetworkInterface.getNetworkInterfaces()).flatMap { Collections.list(it.inetAddresses) }
                .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }?.hostAddress
        } catch (_: Exception) { null }
        return ip?.let { "http://$it:$port/$token/" }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun reply(out: OutputStream, code: String, type: String, body: ByteArray) {
        out.write("HTTP/1.1 $code\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(body); out.flush()
    }

    private fun handle(sock: Socket) {
        sock.use {
            try {
                val rd = sock.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val line = rd.readLine() ?: return
                while (true) { val h = rd.readLine() ?: break; if (h.isEmpty()) break }
                val out = sock.getOutputStream()
                val parts = line.split(" ")
                if (parts.size < 2 || parts[0] != "GET") { reply(out, "405 Method Not Allowed", "text/plain", "read-only".toByteArray()); return }
                val raw = URLDecoder.decode(parts[1].substringBefore('?'), "UTF-8")
                val pre = "/$token"
                if (!raw.startsWith(pre)) { reply(out, "403 Forbidden", "text/plain", "bad link".toByteArray()); return }
                val rel = raw.removePrefix(pre).trimStart('/')
                val f = File(root, rel).canonicalFile
                if (!f.path.startsWith(root.canonicalPath)) { reply(out, "403 Forbidden", "text/plain", "forbidden".toByteArray()); return }
                if (f.isDirectory) {
                    val sb = StringBuilder("<!doctype html><meta name=viewport content='width=device-width'><title>${esc(f.name)}</title><body style='font-family:sans-serif'><h3>/${esc(rel)}</h3><ul>")
                    f.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))?.forEach {
                        val href = "/$token/" + (if (rel.isEmpty()) "" else "$rel/") + java.net.URLEncoder.encode(it.name, "UTF-8").replace("+", "%20")
                        sb.append("<li><a href=\"$href\">${esc(it.name)}${if (it.isDirectory) "/" else ""}</a>${if (it.isFile) " <small>${size(it.length())}</small>" else ""}</li>")
                    }
                    reply(out, "200 OK", "text/html; charset=utf-8", sb.append("</ul>").toString().toByteArray())
                } else if (f.isFile) {
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: ${FType.mime(f).let { if (it == "*/*") "application/octet-stream" else it }}\r\nContent-Length: ${f.length()}\r\nConnection: close\r\n\r\n".toByteArray())
                    f.inputStream().use { it.copyTo(out) }
                    out.flush()
                } else reply(out, "404 Not Found", "text/plain", "not found".toByteArray())
            } catch (_: Exception) {}
        }
    }
}

// ------------------------------------------------------------------ network locations (WebDAV, FTP)

data class RItem(val name: String, val path: String, val dir: Boolean, val size: Long)

interface Remote {
    fun list(path: String): List<RItem>
    fun download(path: String, out: OutputStream)
    fun upload(path: String, ins: InputStream, len: Long)
    fun delete(path: String, dir: Boolean)
    fun mkdir(path: String)
    fun rename(path: String, newName: String) { throw Exception("Rename isn't supported here") }
    fun close() {}
}

private val rHttp = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(2, TimeUnit.MINUTES).writeTimeout(2, TimeUnit.MINUTES).build()

/** [base] like https://host:port/dav/ */
class WebDav(base: String, private val user: String, private val pass: String) : Remote {
    private val u = java.net.URL(base)
    private val origin = "${u.protocol}://${u.host}${if (u.port > 0) ":" + u.port else ""}"
    val startPath: String = u.path.ifEmpty { "/" }

    private fun enc(p: String) = p.split("/").joinToString("/") { Uri.encode(it) }
    private fun req(path: String) = Request.Builder().url(origin + enc(path)).apply { if (user.isNotEmpty()) header("Authorization", Credentials.basic(user, pass)) }

    override fun list(path: String): List<RItem> {
        val xml = """<?xml version="1.0"?><propfind xmlns="DAV:"><prop><getcontentlength/><resourcetype/></prop></propfind>"""
        val r = req(path).header("Depth", "1").method("PROPFIND", xml.toRequestBody(null)).build()
        val text = rHttp.newCall(r).execute().use { if (!it.isSuccessful) throw Exception("HTTP ${it.code}"); it.body!!.string() }
        val p = Xml.newPullParser(); p.setInput(text.reader())
        val out = mutableListOf<RItem>()
        var href = ""; var len = 0L; var dir = false; var tag = ""; var inResp = false
        var ev = p.eventType
        while (ev != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            when (ev) {
                org.xmlpull.v1.XmlPullParser.START_TAG -> {
                    tag = p.name.substringAfter(':').lowercase()
                    if (tag == "response") { inResp = true; href = ""; len = 0; dir = false }
                    if (tag == "collection") dir = true
                }
                org.xmlpull.v1.XmlPullParser.TEXT -> if (inResp) {
                    if (tag == "href") href += p.text.trim()
                    if (tag == "getcontentlength") len = p.text.trim().toLongOrNull() ?: 0L
                }
                org.xmlpull.v1.XmlPullParser.END_TAG -> {
                    if (p.name.substringAfter(':').lowercase() == "response" && inResp) {
                        inResp = false
                        val full = URLDecoder.decode(href.substringAfter(origin).ifEmpty { href }, "UTF-8")
                        val clean = full.trimEnd('/')
                        if (clean != path.trimEnd('/') && clean.isNotEmpty()) out += RItem(clean.substringAfterLast('/'), if (dir) "$clean/" else clean, dir, len)
                    }
                    tag = ""
                }
            }
            ev = p.next()
        }
        return out.sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
    }

    override fun download(path: String, out: OutputStream) {
        rHttp.newCall(req(path).get().build()).execute().use { if (!it.isSuccessful) throw Exception("HTTP ${it.code}"); it.body!!.byteStream().copyTo(out) }
    }

    override fun upload(path: String, ins: InputStream, len: Long) {
        val body = object : RequestBody() {
            override fun contentType(): MediaType? = null
            override fun contentLength() = len
            override fun writeTo(sink: BufferedSink) { val b = ByteArray(65536); while (true) { val n = ins.read(b); if (n < 0) break; sink.write(b, 0, n) } }
        }
        rHttp.newCall(req(path).put(body).build()).execute().use { if (!it.isSuccessful) throw Exception("HTTP ${it.code}") }
    }

    override fun delete(path: String, dir: Boolean) {
        rHttp.newCall(req(path).delete().build()).execute().use { if (!it.isSuccessful) throw Exception("HTTP ${it.code}") }
    }

    override fun mkdir(path: String) {
        rHttp.newCall(req(path).method("MKCOL", null).build()).execute().use { if (!it.isSuccessful) throw Exception("HTTP ${it.code}") }
    }

    override fun rename(path: String, newName: String) {
        val to = origin + enc(siblingPath(path, newName))
        rHttp.newCall(req(path).header("Destination", to).header("Overwrite", "F").method("MOVE", null).build()).execute().use { if (!it.isSuccessful) throw Exception("HTTP ${it.code}") }
    }
}

class FtpRemote(private val host: String, private val port: Int, private val user: String, private val pass: String) : Remote {
    private val ftp = FTPClient()

    @Synchronized private fun ready(): FTPClient {
        if (!ftp.isConnected) {
            ftp.connectTimeout = 20000
            ftp.connect(host, port)
            if (!ftp.login(user.ifEmpty { "anonymous" }, pass.ifEmpty { "vaultgram@" })) throw Exception("login failed")
            ftp.enterLocalPassiveMode(); ftp.setFileType(FTP.BINARY_FILE_TYPE)
        }
        return ftp
    }

    override fun list(path: String): List<RItem> = synchronized(this) {
        ready().listFiles(path).filter { it.name != "." && it.name != ".." }
            .map { RItem(it.name, path.trimEnd('/') + "/" + it.name + (if (it.isDirectory) "/" else ""), it.isDirectory, it.size) }
            .sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
    }
    override fun download(path: String, out: OutputStream) { synchronized(this) { if (!ready().retrieveFile(path, out)) throw Exception("download failed") } }
    override fun upload(path: String, ins: InputStream, len: Long) { synchronized(this) { if (!ready().storeFile(path, ins)) throw Exception("upload failed") } }
    override fun delete(path: String, dir: Boolean) { synchronized(this) { val ok = if (dir) ready().removeDirectory(path.trimEnd('/')) else ready().deleteFile(path); if (!ok) throw Exception("delete failed") } }
    override fun mkdir(path: String) { synchronized(this) { if (!ready().makeDirectory(path)) throw Exception("mkdir failed") } }
    override fun rename(path: String, newName: String) { synchronized(this) { if (!ready().rename(path.trimEnd('/'), siblingPath(path, newName).trimEnd('/'))) throw Exception("rename failed") } }
    override fun close() { try { if (ftp.isConnected) { ftp.logout(); ftp.disconnect() } } catch (_: Exception) {} }
}

/** Saved connections live in prefs as JSON: {id, t: webdav|ftp|sftp|smb|root|dropbox|gdrive|onedrive, n, h, p, u, w, d, ...} */
object Net {
    fun all(c: Context): List<JSONObject> = Prefs(c).sp.getString("net", "[]").let { s -> JSONArray(s).let { a -> (0 until a.length()).map { a.getJSONObject(it) } } }
    private fun save(c: Context, l: List<JSONObject>) { Prefs(c).sp.edit().putString("net", JSONArray(l).toString()).apply() }
    fun add(c: Context, o: JSONObject) { save(c, all(c) + o.put("id", UUID.randomUUID().toString())) }
    fun update(c: Context, o: JSONObject) { save(c, all(c).map { if (it.optString("id") == o.optString("id")) o else it }) }
    fun remove(c: Context, id: String) { save(c, all(c).filter { it.optString("id") != id }) }
    fun label(t: String) = when (t) {
        "webdav" -> "WebDAV"; "ftp" -> "FTP"; "sftp" -> "SFTP"; "smb" -> "SMB / Windows share"; "root" -> "Root file system"
        else -> OAuth.provs[t]?.label ?: t
    }
    /** Returns the remote and its start path. Cloud-drive tokens are refreshed (and saved) as needed. */
    fun open(c: Context, o: JSONObject): Pair<Remote, String> = when (o.optString("t")) {
        "ftp" -> FtpRemote(o.optString("h"), o.optInt("p", 21), o.optString("u"), o.optString("w")) to o.optString("d", "/").ifEmpty { "/" }
        "sftp" -> SftpRemote(o.optString("h"), o.optInt("p", 22), o.optString("u"), o.optString("w")) to o.optString("d", "/").ifEmpty { "/" }
        "smb" -> SmbRemote(o.optString("h"), o.optString("u"), o.optString("w"), o.optString("dom")).let { it to it.start }
        "root" -> RootRemote() to "/"
        "dropbox" -> DropboxRemote(c, o) to "/"
        "gdrive" -> DriveRemote(c, o) to "root"
        "onedrive" -> OneDriveRemote(c, o) to "/"
        else -> WebDav(o.optString("h"), o.optString("u"), o.optString("w")).let { it to (o.optString("d").ifEmpty { it.startPath }) }
    }
}
