package com.vaultgram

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
import androidx.work.*
import okhttp3.*
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.TimeUnit

/** type: 0 photo, 1 video, 2 audio, 3 document */
data class Media(
    val id: Long, val uri: Uri, val name: String, val type: Int, val size: Long, val date: Long,
    val folder: String = "Other", val trashed: Boolean = false
) {
    val key get() = "$type:$id"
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
    private const val CH = 19L * 1024 * 1024 // bot download limit is 20 MB, so big files are split into 19 MB parts
    private val urls = java.util.concurrent.ConcurrentHashMap<String, String>()
    private fun api(p: Prefs, m: String) = "https://api.telegram.org/bot${p.token}/$m"

    /** Returns a human readable reason why uploading can't work yet, or null when all is set up. */
    fun setupError(c: Context, vault: Boolean = false): String? {
        val p = Prefs(c)
        return when {
            p.token.isBlank() || p.chat.isBlank() -> "Add your bot token and channel ID in Settings first"
            (vault || p.encOn) && p.encPass.length < 8 -> "Set an encryption passphrase (8+ characters) in Settings first"
            else -> null
        }
    }

    /** Streams [ins] to Telegram in 19 MB parts. Returns (file ids, thumbnail id) or null on failure. */
    private fun sendParts(p: Prefs, ins: InputStream, size: Long, name: String): Pair<JSONArray, String>? {
        val n = ((size + CH - 1) / CH).toInt()
        val ids = JSONArray(); var th = ""
        for (i in 0 until n) {
            val len = minOf(CH, size - i * CH)
            val body = object : RequestBody() {
                override fun contentType(): MediaType? = null
                override fun contentLength() = len
                override fun writeTo(sink: BufferedSink) {
                    val buf = ByteArray(65536); var left = len
                    while (left > 0) { val r = ins.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (r < 0) break; sink.write(buf, 0, r); left -= r }
                }
            }
            val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("chat_id", p.chat)
                .addFormDataPart("document", if (n == 1) name else "$name.part${"%03d".format(i)}", body).build()
            val ok = http.newCall(Request.Builder().url(api(p, "sendDocument")).post(form).build()).execute().use { r ->
                val j = JSONObject(r.body!!.string())
                if (!j.optBoolean("ok")) false else {
                    val d = j.getJSONObject("result").getJSONObject("document")
                    ids.put(d.getString("file_id"))
                    if (i == 0) th = d.optJSONObject("thumbnail")?.optString("file_id") ?: ""
                    true
                }
            }
            if (!ok) return null
        }
        return ids to th
    }

    /**
     * Uploads as documents (original quality). Files of any size are split into parts and joined on download.
     * With encryption on (or [vault] = true) the file is AES-256-GCM encrypted on the phone first, and
     * the Telegram side only sees a random "vg-xxxx.enc" blob.
     */
    fun upload(c: Context, m: Media, vault: Boolean = false): Boolean {
        val p = Prefs(c)
        if (p.token.isBlank() || p.chat.isBlank() || m.size <= 0) return false
        val enc = vault || (p.encOn && p.encPass.isNotBlank())
        if (enc && p.encPass.isBlank()) return false
        var tmp: File? = null
        try {
            val res: Pair<JSONArray, String>? = if (enc) {
                val t = File.createTempFile("enc", ".bin", c.cacheDir); tmp = t
                c.contentResolver.openInputStream(m.uri)!!.use { i -> t.outputStream().buffered().use { o -> Crypto.encrypt(i, o, p.encPass) } }
                t.inputStream().use { sendParts(p, it, t.length(), "vg-${UUID.randomUUID().toString().take(8)}.enc") }
            } else {
                c.contentResolver.openInputStream(m.uri)!!.use { sendParts(p, it, m.size, m.name) }
            }
            if (res == null) return false
            Cloud.add(c, JSONObject().put("n", m.name).put("t", m.type).put("s", m.size).put("d", m.date)
                .put("f", res.first).put("th", if (enc) "" else res.second).put("fo", m.folder)
                .put("k", m.key).put("e", enc).put("v", vault))
            p.markBacked(m.key)
            return true
        } catch (_: Exception) {
            return false
        } finally {
            tmp?.delete()
        }
    }

    fun fileUrl(c: Context, id: String): String? = urls[id] ?: try {
        val p = Prefs(c)
        val j = JSONObject(http.newCall(Request.Builder().url(api(p, "getFile?file_id=$id")).build()).execute().use { it.body!!.string() })
        "https://api.telegram.org/file/bot${p.token}/${j.getJSONObject("result").getString("file_path")}".also { urls[id] = it }
    } catch (_: Exception) { null }

    private fun unique(dir: File, name: String): File {
        var f = File(dir, name)
        var i = 1
        while (f.exists()) { f = File(dir, "${f.nameWithoutExtension} ($i)${if (f.extension.isEmpty()) "" else "." + f.extension}"); i++ }
        return f
    }

    /** Downloads, joins the parts and (if needed) decrypts into the app's Downloads folder. */
    fun download(c: Context, o: JSONObject): File? {
        val p = Prefs(c)
        val dir = c.getExternalFilesDir("Downloads") ?: c.filesDir
        val tmp = File.createTempFile("dl", ".part", c.cacheDir)
        var dest: File? = null
        return try {
            tmp.outputStream().buffered().use { out ->
                val a = o.getJSONArray("f")
                for (i in 0 until a.length()) {
                    val u = fileUrl(c, a.getString(i)) ?: throw Exception("url")
                    http.newCall(Request.Builder().url(u).build()).execute().use { r ->
                        if (!r.isSuccessful) throw Exception("http ${r.code}")
                        r.body!!.byteStream().copyTo(out)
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
            0 -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "Pictures/Vaultgram"
            1 -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "Movies/Vaultgram"
            2 -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to "Music/Vaultgram"
            else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to "Download/Vaultgram"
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


    // ---- first-run setup helpers (bot API) ----
    private fun getJson(url: String): JSONObject? = try {
        JSONObject(http.newCall(Request.Builder().url(url).build()).execute().use { it.body!!.string() })
    } catch (_: Exception) { null }

    /** Bot username if the token is valid, else null. */
    fun getMe(token: String): String? {
        val j = getJson("https://api.telegram.org/bot${token.trim()}/getMe") ?: return null
        return if (j.optBoolean("ok")) j.getJSONObject("result").optString("username") else null
    }

    /** Looks through recent bot updates for the channel the bot was added to. Returns (chatId, title). */
    fun findChannel(token: String): Pair<String, String>? {
        val j = getJson("https://api.telegram.org/bot${token.trim()}/getUpdates?limit=100") ?: return null
        if (!j.optBoolean("ok")) return null
        val a = j.optJSONArray("result") ?: return null
        var found: Pair<String, String>? = null
        for (i in 0 until a.length()) {
            val u = a.getJSONObject(i)
            val chat = u.optJSONObject("channel_post")?.optJSONObject("chat") ?: u.optJSONObject("my_chat_member")?.optJSONObject("chat")
                ?: u.optJSONObject("message")?.optJSONObject("chat")
            if (chat != null && chat.optString("type") in listOf("channel", "supergroup", "group")) found = chat.optLong("id").toString() to chat.optString("title")
        }
        return found
    }

    fun sendTest(token: String, chat: String): Boolean = try {
        val body = FormBody.Builder().add("chat_id", chat.trim()).add("text", "Vaultgram is connected.").build()
        http.newCall(Request.Builder().url("https://api.telegram.org/bot${token.trim()}/sendMessage").post(body).build()).execute().use { JSONObject(it.body!!.string()).optBoolean("ok") }
    } catch (_: Exception) { false }

    /** Sends the cloud index to the Telegram channel as a document (encrypted if a passphrase is set). */
    fun sendIndex(c: Context): Boolean {
        val p = Prefs(c)
        if (p.token.isBlank() || p.chat.isBlank()) return false
        return try {
            val name = if (p.encPass.isBlank()) "vaultgram-index.json" else "vaultgram-index.json.enc"
            val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("chat_id", p.chat)
                .addFormDataPart("document", name, Cloud.exportBytes(c).toRequestBody()).build()
            http.newCall(Request.Builder().url(api(p, "sendDocument")).post(form).build()).execute().use { JSONObject(it.body!!.string()).optBoolean("ok") }
        } catch (_: Exception) { false }
    }
}

class BackupWorker(c: Context, p: WorkerParameters) : Worker(c, p) {
    override fun doWork(): Result {
        val ctx = applicationContext
        val done = Prefs(ctx).backed()
        val todo = (Repo.load(ctx, 0) + Repo.load(ctx, 1)).filter { it.key !in done }
        for (m in todo) if (!Tg.upload(ctx, m)) return Result.retry()
        return Result.success()
    }
}

private val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
fun backupNow(c: Context) = WorkManager.getInstance(c).enqueueUniqueWork("bk", ExistingWorkPolicy.KEEP,
    OneTimeWorkRequestBuilder<BackupWorker>().setConstraints(net).build())
fun autoBackup(c: Context, on: Boolean) {
    val w = WorkManager.getInstance(c)
    if (on) w.enqueueUniquePeriodicWork("auto", ExistingPeriodicWorkPolicy.UPDATE,
        PeriodicWorkRequestBuilder<BackupWorker>(6, TimeUnit.HOURS).setConstraints(net).build())
    else w.cancelUniqueWork("auto")
}
