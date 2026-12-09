package com.tdrive

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.TimeUnit

/** type: 0 photo, 1 video, 2 audio, 3 document */
data class Media(
    val id: Long, val uri: Uri, val name: String, val type: Int, val size: Long, val date: Long,
    val folder: String = "Other", val trashed: Boolean = false, val stableKey: String? = null
) {
    val key get() = stableKey ?: "$type:$id"
    /** name+size signature used to match a local file with its cloud copy */
    val sig get() = "$name|$size"
}

private val prefLock = Any()

class Prefs(c: Context) {
    val sp: SharedPreferences = c.applicationContext.getSharedPreferences("vg", 0)
    var token: String get() = sp.getString("t", "")!!; set(v) { sp.edit().putString("t", v).apply() }
    var chat: String get() = sp.getString("c", "")!!; set(v) { sp.edit().putString("c", v).apply() }
    var index: JSONArray get() = JSONArray(sp.getString("i", "[]")); set(v) { sp.edit().putString("i", v.toString()).apply() }
    fun set(k: String): Set<String> = sp.getStringSet(k, emptySet())!!.toSet()
    fun put(k: String, s: Set<String>) { sp.edit().putStringSet(k, s).apply() }
    var albums: JSONObject get() = JSONObject(sp.getString("al", "{}")); set(v) { sp.edit().putString("al", v.toString()).apply() }
    fun backed(): Set<String> = sp.getStringSet("b", emptySet())!!.toSet()
    fun markBacked(k: String) { synchronized(prefLock) { sp.edit().putStringSet("b", backed() + k).apply() } }

    /** user-created cloud folders */
    var cfolders: JSONArray get() = JSONArray(sp.getString("cf", "[]")); set(v) { sp.edit().putString("cf", v.toString()).apply() }

    /** client-side encryption */
    var encOn: Boolean get() = sp.getBoolean("eo", false); set(v) { sp.edit().putBoolean("eo", v).apply() }
    var encPass: String get() = sp.getString("ep", "")!!; set(v) { sp.edit().putString("ep", v).apply() }

    /** vault PIN (salted PBKDF2 hash only) */
    var pinHash: String get() = sp.getString("ph", "")!!; set(v) { sp.edit().putString("ph", v).apply() }
    var pinSalt: String get() = sp.getString("ps", "")!!; set(v) { sp.edit().putString("ps", v).apply() }
}

object Repo {
    private val cols = arrayOf("_id", "_display_name", "_size", "date_added", "bucket_display_name")

    private fun contentUri(type: Int): Uri = when (type) {
        0 -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        1 -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        2 -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        else -> MediaStore.Files.getContentUri("external")
    }

    fun load(c: Context, type: Int): List<Media> {
        val uri = contentUri(type)
        val sel = if (type == 3) "media_type=0 AND _size>0" else null
        val out = mutableListOf<Media>()
        try {
            c.contentResolver.query(uri, cols, sel, null, "date_added DESC")?.use { q ->
                while (q.moveToNext()) {
                    val id = q.getLong(0)
                    out += Media(id, ContentUris.withAppendedId(uri, id), q.getString(1) ?: "file", type, q.getLong(2), q.getLong(3) * 1000, q.getString(4) ?: "Other")
                }
            }
        } catch (_: Exception) {}
        return out
    }

    /**
     * Photos and videos together, newest first. Reads Android's combined file table and also the separate photo and video tables,
     * so videos show up even if one of the two ways fails on a phone.
     */
    fun loadVisual(c: Context): List<Media> {
        val out = LinkedHashMap<String, Media>()
        try {
            val files = MediaStore.Files.getContentUri("external")
            val fcols = arrayOf("_id", "_display_name", "_size", "date_added", "bucket_display_name", "media_type")
            c.contentResolver.query(files, fcols, "media_type IN (1,3)", null, "date_added DESC")?.use { q ->
                while (q.moveToNext()) {
                    val id = q.getLong(0)
                    val type = if (q.getInt(5) == 3) 1 else 0
                    val base = if (type == 1) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    val m = Media(id, ContentUris.withAppendedId(base, id), q.getString(1) ?: "file", type, q.getLong(2), q.getLong(3) * 1000, q.getString(4) ?: "Other")
                    out[m.key] = m
                }
            }
        } catch (_: Exception) {}
        for (m in load(c, 0) + load(c, 1)) out.putIfAbsent(m.key, m)
        return out.values.sortedByDescending { it.date }
    }

    /** Photos & videos currently in Android's trash (Android 11+). */
    fun loadTrashed(c: Context): List<Media> {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        val out = mutableListOf<Media>()
        for (type in 0..1) {
            val uri = contentUri(type)
            try {
                val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY) }
                c.contentResolver.query(uri, cols, args, null)?.use { q ->
                    while (q.moveToNext()) {
                        val id = q.getLong(0)
                        out += Media(id, ContentUris.withAppendedId(uri, id), q.getString(1) ?: "file", type, q.getLong(2), q.getLong(3) * 1000, q.getString(4) ?: "Other", true)
                    }
                }
            } catch (_: Exception) {}
        }
        return out.sortedByDescending { it.date }
    }
}

object Tg {
    private val http = OkHttpClient.Builder()
        .readTimeout(5, TimeUnit.MINUTES).writeTimeout(5, TimeUnit.MINUTES)
        .retryOnConnectionFailure(false) // a silent retry would re-read an already consumed stream
        .build()
    private const val CH = 1900L * 1024 * 1024 // a Telegram account accepts 2 GB per file, bigger ones are split
    private val urls = java.util.concurrent.ConcurrentHashMap<String, String>()
    private fun api(p: Prefs, m: String) = "https://api.telegram.org/bot${p.token}/$m"

    /** Returns a human readable reason why uploading can't work yet, or null when all is set up. */
    fun setupError(c: Context, vault: Boolean = false): String? {
        val p = Prefs(c)
        return when {
            !p.sp.getBoolean("tg_ok", false) -> "Log in to Telegram in Settings first"
            (vault || p.encOn) && p.encPass.length < 8 -> "Set an encryption passphrase (8+ characters) in Settings first"
            else -> null
        }
    }

    /** Sends [ins] through the signed-in account. Returns (file refs, thumbnail ref) or null on failure. */
    private fun sendParts(c: Context, ins: InputStream, size: Long, name: String): Pair<JSONArray, String>? {
        val n = ((size + CH - 1) / CH).toInt()
        val refs = JSONArray()
        val dir = File(c.cacheDir, "up/${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val buf = ByteArray(65536)
            for (i in 0 until n) {
                var left = minOf(CH, size - i * CH)
                val part = File(dir, if (n == 1) File(name).name else "${File(name).name}.part${"%03d".format(i)}")
                part.outputStream().use { out ->
                    while (left > 0) { val r = ins.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (r < 0) break; out.write(buf, 0, r); left -= r }
                }
                if (left > 0) return null // source ended early
                val ref = TgClient.sendFile(part) ?: return null
                part.delete()
                refs.put(ref)
            }
            return refs to refs.getString(0)
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * Uploads as documents (original quality). Files of any size are split into parts and joined on download.
     * With encryption on (or [vault] = true) the file is AES-256-GCM encrypted on the phone first, and
     * the Telegram side only sees a random "vg-xxxx.enc" blob.
     */
    fun upload(c: Context, m: Media, vault: Boolean = false, cloudFolder: String = ""): Boolean {
        val p = Prefs(c)
        if (m.size <= 0 || !TgClient.awaitReady(c)) return false
        val enc = vault || (p.encOn && p.encPass.isNotBlank())
        if (enc && p.encPass.isBlank()) return false
        var tmp: File? = null
        try {
            val res: Pair<JSONArray, String>? = if (enc) {
                val t = File.createTempFile("enc", ".bin", c.cacheDir); tmp = t
                c.contentResolver.openInputStream(m.uri)!!.use { i -> t.outputStream().buffered().use { o -> Crypto.encrypt(i, o, p.encPass) } }
                t.inputStream().use { sendParts(c, it, t.length(), "vg-${UUID.randomUUID().toString().take(8)}.enc") }
            } else {
                c.contentResolver.openInputStream(m.uri)!!.use { sendParts(c, it, m.size, m.name) }
            }
            if (res == null) return false
            Cloud.add(c, JSONObject().put("n", m.name).put("t", m.type).put("s", m.size).put("d", m.date)
                .put("f", res.first).put("th", if (enc) "" else res.second).put("fo", m.folder)
                .put("k", m.key).put("e", enc).put("v", vault).also { if (cloudFolder.isNotEmpty()) it.put("cf", cloudFolder) })
            p.markBacked(m.key)
            return true
        } catch (_: Exception) {
            return false
        } finally {
            tmp?.delete()
        }
    }

    /** Image source for a thumbnail: a local path for account uploads, a bot URL for older ones. */
    fun fileUrl(c: Context, id: String): String? =
        if (id.startsWith("tg:")) { if (TgClient.awaitReady(c)) TgClient.thumbnail(id) else null } else botUrl(c, id)

    /** Files backed up before account login can only be read with the bot that sent them. */
    private fun botUrl(c: Context, id: String): String? = urls[id] ?: try {
        val p = Prefs(c)
        val j = JSONObject(http.newCall(Request.Builder().url("https://api.telegram.org/bot${p.token}/getFile?file_id=$id").build()).execute().use { it.body!!.string() })
        "https://api.telegram.org/file/bot${p.token}/${j.getJSONObject("result").getString("file_path")}".also { urls[id] = it }
    } catch (_: Exception) { null }

    private fun unique(dir: File, name: String): File {
        var f = File(dir, name)
        var i = 1
        while (f.exists()) { f = File(dir, "${f.nameWithoutExtension} ($i)${if (f.extension.isEmpty()) "" else "." + f.extension}"); i++ }
        return f
    }

    /** Downloads, joins the parts and (if needed) decrypts into the app's Downloads folder. */
    fun download(c: Context, o: JSONObject, into: File? = null): File? {
        val p = Prefs(c)
        val dir = (into ?: c.getExternalFilesDir("Downloads") ?: c.filesDir).apply { mkdirs() }
        val tmp = File.createTempFile("dl", ".part", c.cacheDir)
        var dest: File? = null
        return try {
            tmp.outputStream().buffered().use { out ->
                val a = o.getJSONArray("f")
                for (i in 0 until a.length()) {
                    val ref = a.getString(i)
                    if (ref.startsWith("tg:")) {
                        if (!TgClient.awaitReady(c) || !TgClient.download(ref) { f -> f.inputStream().use { it.copyTo(out) } }) throw Exception("telegram")
                    } else {
                        val u = botUrl(c, ref) ?: throw Exception("url")
                        http.newCall(Request.Builder().url(u).build()).execute().use { r ->
                            if (!r.isSuccessful) throw Exception("http ${r.code}")
                            r.body!!.byteStream().copyTo(out)
                        }
                    }
                }
            }
            val safeName = File(o.optString("n", "file")).name.ifBlank { "file" }
            val d = unique(dir, safeName); dest = d
            if (o.optBoolean("e")) {
                if (p.encPass.isBlank()) throw Exception("no passphrase")
                tmp.inputStream().use { i -> d.outputStream().buffered().use { out -> Crypto.decrypt(i, out, p.encPass) } }
            } else tmp.copyTo(d, overwrite = true)
            d
        } catch (_: Exception) {
            dest?.delete(); null
        } finally {
            tmp.delete()
        }
    }

    /** Copies a file into the public gallery/downloads (Android 10+). Returns the folder label or null. */
    fun saveToGallery(c: Context, f: File, type: Int): String? {
        if (Build.VERSION.SDK_INT < 29) return null
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream"
        val (uri, dir) = when (type) {
            0 -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "Pictures/TDrive"
            1 -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "Movies/TDrive"
            2 -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to "Music/TDrive"
            else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to "Download/TDrive"
        }
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return try {
            val r = c.contentResolver
            val u = r.insert(uri, v) ?: return null
            r.openOutputStream(u)!!.use { out -> f.inputStream().use { it.copyTo(out) } }
            r.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            dir
        } catch (_: Exception) { null }
    }

    /** Download + restore to the gallery. Returns where it landed, or null on failure. */
    fun fetch(c: Context, o: JSONObject): String? {
        val file = download(c, o) ?: return null
        val where = saveToGallery(c, file, o.optInt("t", 3))
        return if (where != null) { file.delete(); where } else file.parent
    }


    /** Sends the cloud index to the storage channel as a document (encrypted if a passphrase is set). */
    fun sendIndex(c: Context): Boolean {
        if (!TgClient.awaitReady(c)) return false
        val name = if (Prefs(c).encPass.isBlank()) "tdrive-index.json" else "tdrive-index.json.enc"
        val file = File(c.cacheDir, name)
        return try { file.writeBytes(Cloud.exportBytes(c)); TgClient.sendFile(file) != null }
        catch (_: Exception) { false }
        finally { file.delete() }
    }
}
