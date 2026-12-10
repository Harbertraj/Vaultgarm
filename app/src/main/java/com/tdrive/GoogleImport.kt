package com.tdrive

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker.Result
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** What to bring in from a Google account. */
enum class GKind(val label: String) { ALL("Everything"), PHOTOS("Photos"), VIDEOS("Videos"), SONGS("Songs"), FILES("Files") }

/** One file in the Google account. [base] is only used for Google Photos, [exportMime] for Google Docs/Sheets/Slides. */
class GItem(
    val id: String, val name: String, val mime: String, val size: Long, val date: Long,
    val base: String = "", val video: Boolean = false, val ready: Boolean = true, val exportMime: String = ""
)

/**
 * Reads files from a connected Google account:
 *  - My Drive through the Drive API (Google Docs, Sheets and Slides are exported as Word, Excel and PowerPoint files),
 *  - Google Photos through the Photos Picker API (Google only lets an app see the photos the user picks), and
 *  - the whole Google Photos library through a Google Takeout export, at original quality and with the real dates.
 */
object GImport {
    private const val DRIVE = "https://www.googleapis.com/drive/v3/files"
    private const val PICKER = "https://photospicker.googleapis.com/v1"
    private const val NATIVE = "application/vnd.google-apps."

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(3, TimeUnit.MINUTES).writeTimeout(3, TimeUnit.MINUTES).build()

    class HttpFail(val code: Int, body: String) : Exception("HTTP $code: ${body.take(300)}")

    /** false for rejected requests (bad permission, missing file); true for network and server trouble worth retrying. */
    fun retryable(e: Exception) = e !is HttpFail || e.code == 429 || e.code >= 500

    /** A message the user can act on instead of a raw HTTP error. */
    fun explain(e: Exception): String {
        val m = e.message ?: ""
        return when {
            m.contains("SERVICE_DISABLED") || m.contains("accessNotConfigured") || m.contains("has not been used in project") ->
                "Google says an API is switched off for your Google Cloud project. Turn on both \"Google Drive API\" and \"Google Photos Picker API\" there, wait a minute and try again."
            m.contains("INSUFFICIENT", true) || m.contains("insufficientPermissions") ->
                "This account is missing a Google permission. Tap \"Allow Google permissions\" below and accept everything Google asks."
            e is HttpFail && e.code == 401 -> "Google sign-in expired. Tap \"Allow Google permissions\" below."
            else -> m.ifBlank { "Something went wrong" }
        }
    }

    /** Accounts added before the Photos permission existed have no such scope and must sign in again. */
    fun hasPhotos(conn: JSONObject) = conn.optString("sc").contains("photospicker")
    fun title(conn: JSONObject) = conn.optString("em").ifBlank { conn.optString("n") }

    /** Signs in again with the saved client details to get every permission, keeping the same connection. Blocks: call off the main thread. */
    fun reauthorize(c: Context, conn: JSONObject): Boolean {
        val fresh = OAuth.authorize(c.applicationContext, "gdrive", conn.optString("cid"), conn.optString("sec"), conn.optString("em")) ?: return false
        conn.put("at", fresh.optString("at")).put("exp", fresh.optLong("exp")).put("sc", fresh.optString("sc"))
        if (fresh.optString("rt").isNotEmpty()) conn.put("rt", fresh.optString("rt"))
        if (fresh.optString("em").isNotEmpty()) conn.put("em", fresh.optString("em"))
        Net.update(c, conn)
        return true
    }

    /** Media.type: 0 photo, 1 video, 2 audio, 3 document / anything else */
    fun typeOf(mime: String) = when {
        mime.startsWith("image/") -> 0
        mime.startsWith("video/") -> 1
        mime.startsWith("audio/") -> 2
        else -> 3
    }

    private fun iso(s: String): Long = try { java.time.Instant.parse(s).toEpochMilli() } catch (_: Exception) { 0L }
    private fun exif(s: String): Long = try { SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(s)?.time ?: 0L } catch (_: Exception) { 0L }

    private fun get(api: OAuthRemote, url: String): JSONObject {
        val r = Request.Builder().url(url).header("Authorization", "Bearer " + api.accessToken()).build()
        http.newCall(r).execute().use {
            val t = it.body?.string() ?: ""
            if (!it.isSuccessful) throw HttpFail(it.code, t)
            return JSONObject(t)
        }
    }

    /** Streams [url] into [dst]. */
    fun download(api: OAuthRemote, url: String, dst: File) {
        val r = Request.Builder().url(url).header("Authorization", "Bearer " + api.accessToken()).build()
        http.newCall(r).execute().use { resp ->
            if (!resp.isSuccessful) throw HttpFail(resp.code, resp.body?.string() ?: "")
            resp.body!!.byteStream().use { i -> dst.outputStream().buffered().use { o -> i.copyTo(o) } }
        }
    }

    fun driveUrl(id: String) = "$DRIVE/$id?alt=media"
    fun exportUrl(id: String, mime: String) = "$DRIVE/$id/export?mimeType=" + Uri.encode(mime)

    // ---------------------------------------------------------------- Google Drive

    /** Google's own document types can't be downloaded as they are, so they are exported as an Office file (mime to extension). */
    private fun exportOf(mime: String): Pair<String, String>? = when (mime) {
        NATIVE + "document" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to ".docx"
        NATIVE + "spreadsheet" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to ".xlsx"
        NATIVE + "presentation" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation" to ".pptx"
        NATIVE + "drawing" -> "application/pdf" to ".pdf"
        else -> null
    }

    private fun driveQuery(kind: GKind, shared: Boolean): String {
        val real = "not mimeType contains '$NATIVE'"
        val docs = "(mimeType='${NATIVE}document' or mimeType='${NATIVE}spreadsheet' or mimeType='${NATIVE}presentation' or mimeType='${NATIVE}drawing')"
        val other = "not mimeType contains 'image/' and not mimeType contains 'video/' and not mimeType contains 'audio/'"
        val what = when (kind) {
            GKind.ALL -> "($real or $docs)"
            GKind.PHOTOS -> "$real and mimeType contains 'image/'"
            GKind.VIDEOS -> "$real and mimeType contains 'video/'"
            GKind.SONGS -> "$real and mimeType contains 'audio/'"
            GKind.FILES -> "(($real and $other) or $docs)"
        }
        return "trashed=false" + (if (shared) "" else " and 'me' in owners") + " and " + what
    }

    /**
     * The account's files. The date is when the photo was taken, otherwise the file's modified time
     * (Drive keeps the original date of an uploaded file there), never the date it was uploaded to Drive.
     * With [shared] the files other people shared with the account are included.
     */
    fun driveItems(api: OAuthRemote, kind: GKind, shared: Boolean): List<GItem> {
        val out = ArrayList<GItem>(); var page: String? = null
        do {
            val u = DRIVE.toHttpUrl().newBuilder().addQueryParameter("q", driveQuery(kind, shared))
                .addQueryParameter("fields", "nextPageToken,files(id,name,mimeType,size,modifiedTime,createdTime,imageMediaMetadata(time))")
                .addQueryParameter("pageSize", "1000")
            page?.let { u.addQueryParameter("pageToken", it) }
            val j = get(api, u.build().toString())
            val a = j.optJSONArray("files") ?: JSONArray()
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i)
                val taken = exif(e.optJSONObject("imageMediaMetadata")?.optString("time") ?: "")
                val date = if (taken > 0) taken else iso(e.optString("modifiedTime")).takeIf { it > 0 } ?: iso(e.optString("createdTime"))
                val mime = e.optString("mimeType"); val ex = exportOf(mime)
                val raw = e.optString("name").ifBlank { e.getString("id") }
                val name = if (ex != null && !raw.endsWith(ex.second, true)) raw + ex.second else raw
                out.add(GItem(e.getString("id"), name, ex?.first ?: mime, e.optString("size", "0").toLongOrNull() ?: 0L, date, exportMime = ex?.first ?: ""))
            }
            page = j.optString("nextPageToken").ifEmpty { null }
        } while (page != null)
        return out
    }

    // ---------------------------------------------------------------- Google Photos (Picker API)

    class Session(val id: String, val pickerUri: String, val pollMs: Long, val timeoutMs: Long)

    private fun seconds(s: String, fallbackMs: Long): Long = s.removeSuffix("s").toDoubleOrNull()?.let { (it * 1000).toLong() } ?: fallbackMs

    fun createSession(api: OAuthRemote): Session {
        val r = Request.Builder().url("$PICKER/sessions").header("Authorization", "Bearer " + api.accessToken())
            .post("{}".toRequestBody("application/json".toMediaType())).build()
        http.newCall(r).execute().use {
            val t = it.body?.string() ?: ""
            if (!it.isSuccessful) throw HttpFail(it.code, t)
            val j = JSONObject(t); val pc = j.optJSONObject("pollingConfig")
            return Session(j.getString("id"), j.getString("pickerUri"),
                seconds(pc?.optString("pollInterval") ?: "", 5000L), seconds(pc?.optString("timeoutIn") ?: "", 15 * 60_000L))
        }
    }

    /** Waits until the user has finished choosing in Google Photos. false = timed out. */
    suspend fun waitForPick(api: OAuthRemote, s: Session): Boolean {
        val end = System.currentTimeMillis() + s.timeoutMs
        while (System.currentTimeMillis() < end) {
            try {
                val j = withContext(Dispatchers.IO) { get(api, "$PICKER/sessions/${s.id}") }
                if (j.optBoolean("mediaItemsSet")) return true
            } catch (e: CancellationException) { throw e } catch (e: Exception) { if (!retryable(e)) throw e }
            delay(maxOf(s.pollMs, 2000L))
        }
        return false
    }

    /** The photos and videos the user picked. Their download links last about an hour, so the list is re-read when one expires. */
    fun photoItems(api: OAuthRemote, session: String, kind: GKind): List<GItem> {
        val out = ArrayList<GItem>(); var page: String? = null
        do {
            val u = "$PICKER/mediaItems".toHttpUrl().newBuilder().addQueryParameter("sessionId", session).addQueryParameter("pageSize", "100")
            page?.let { u.addQueryParameter("pageToken", it) }
            val j = get(api, u.build().toString())
            val a = j.optJSONArray("mediaItems") ?: JSONArray()
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i); val f = e.optJSONObject("mediaFile") ?: continue
                val mime = f.optString("mimeType")
                val video = e.optString("type") == "VIDEO" || mime.startsWith("video/")
                if (kind == GKind.PHOTOS && video || kind == GKind.VIDEOS && !video || kind == GKind.SONGS || kind == GKind.FILES) continue
                val status = f.optJSONObject("mediaFileMetadata")?.optJSONObject("videoMetadata")?.optString("processingStatus") ?: ""
                val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: if (video) "mp4" else "jpg"
                out.add(GItem(e.getString("id"), f.optString("filename").ifBlank { "google-${e.getString("id").take(12)}.$ext" }, mime, 0L,
                    iso(e.optString("createTime")), f.optString("baseUrl"), video, !video || status.isEmpty() || status == "READY"))
            }
            page = j.optString("nextPageToken").ifEmpty { null }
        } while (page != null)
        return out
    }

    /** Photos: "=d" is the original with its metadata (without location), "=dv" a full-quality video. */
    fun photoUrl(g: GItem, base: String) = base + if (g.video) "=dv" else "=d"

    fun deleteSession(api: OAuthRemote, id: String) {
        try { http.newCall(Request.Builder().url("$PICKER/sessions/$id").header("Authorization", "Bearer " + api.accessToken()).delete().build()).execute().close() } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- Google Takeout (whole Google Photos library)

    private val imageExt = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "tif", "tiff", "dng", "raw", "arw", "cr2", "nef", "orf", "rw2", "mp")
    private val videoExt = setOf("mp4", "mov", "m4v", "3gp", "avi", "mkv", "webm", "mts", "m2ts", "mpg", "mpeg", "wmv")

    /** 0 photo, 1 video, -1 not a photo or video (the .json side files and the like). */
    fun takeoutType(name: String): Int = when (name.substringAfterLast('.', "").lowercase()) {
        in imageExt -> 0
        in videoExt -> 1
        else -> -1
    }

    /** Takeout archives that Google delivered to Drive (takeout-2025….-001.zip). */
    fun takeoutZips(api: OAuthRemote): List<GItem> {
        val out = ArrayList<GItem>(); var page: String? = null
        do {
            val u = DRIVE.toHttpUrl().newBuilder()
                .addQueryParameter("q", "trashed=false and 'me' in owners and name contains 'takeout' and mimeType contains 'zip'")
                .addQueryParameter("fields", "nextPageToken,files(id,name,mimeType,size,modifiedTime)").addQueryParameter("pageSize", "200")
            page?.let { u.addQueryParameter("pageToken", it) }
            val j = get(api, u.build().toString())
            val a = j.optJSONArray("files") ?: JSONArray()
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i); val n = e.optString("name")
                if (n.lowercase().startsWith("takeout") && n.lowercase().endsWith(".zip"))
                    out.add(GItem(e.getString("id"), n, e.optString("mimeType"), e.optString("size", "0").toLongOrNull() ?: 0L, iso(e.optString("modifiedTime"))))
            }
            page = j.optString("nextPageToken").ifEmpty { null }
        } while (page != null)
        return out.sortedBy { it.name }
    }

    /** Takeout keeps the real time a photo was taken in a .json file beside it. Key = folder + "/" + file name, value = milliseconds. */
    fun takeoutDates(zip: ZipFile): Map<String, Long> {
        val m = HashMap<String, Long>()
        val dup = Regex("^(.*)\\.([A-Za-z0-9]+)\\((\\d+)\\)$")
        for (e in zip.entries().asSequence()) {
            if (e.isDirectory || !e.name.endsWith(".json") || e.size > 1_000_000) continue
            try {
                val j = JSONObject(zip.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) })
                val sec = j.optJSONObject("photoTakenTime")?.optString("timestamp")?.toLongOrNull()
                    ?: j.optJSONObject("creationTime")?.optString("timestamp")?.toLongOrNull() ?: continue
                val dir = e.name.substringBeforeLast('/', "")
                val title = j.optString("title")
                if (title.isNotEmpty()) m["$dir/$title"] = sec * 1000
                // "IMG_1.jpg(1).json" describes "IMG_1(1).jpg"
                dup.matchEntire(e.name.substringAfterLast('/').removeSuffix(".json"))?.let { m["$dir/${it.groupValues[1]}(${it.groupValues[3]}).${it.groupValues[2]}"] = sec * 1000 }
            } catch (_: Exception) {}
        }
        return m
    }

    /** The taken-at time from the .json file; for an edited copy the original's; else the time stored in the archive. */
    fun takeoutDate(dates: Map<String, Long>, e: ZipEntry): Long {
        val dir = e.name.substringBeforeLast('/', ""); val file = e.name.substringAfterLast('/')
        return dates["$dir/$file"] ?: dates["$dir/${file.replace("-edited", "")}"] ?: e.time.takeIf { it > 0 } ?: 0L
    }
}

/** Downloads each chosen file from Google, then sends it to the Telegram cloud with its original date. */
class GoogleImportWorker(c: Context, params: WorkerParameters) : Worker(c, params) {
    private fun fail(e: Exception): Result =
        if (GImport.retryable(e) && runAttemptCount < 3) Result.retry() else Result.failure(workDataOf("error" to GImport.explain(e)))

    /** Sends one finished download to the cloud. The file keeps its own date, so the cloud lists it by that and not by today. */
    private fun send(ctx: Context, f: File, name: String, type: Int, date: Long, label: String, key: String): Boolean {
        val d = if (date > 0) date else System.currentTimeMillis()
        f.setLastModified(d)
        return Tg.upload(ctx, Media(0L, Uri.fromFile(f), name, type, f.length(), d, label, stableKey = key), false, label)
    }

    override fun doWork(): Result {
        val ctx = applicationContext
        Tg.setupError(ctx)?.let { return Result.failure(workDataOf("error" to it)) }
        val src = inputData.getString("src") ?: "drive"
        val kind = try { GKind.valueOf(inputData.getString("kind") ?: "ALL") } catch (_: Exception) { GKind.ALL }
        val conn = Net.all(ctx).firstOrNull { it.optString("id") == inputData.getString("conn") }
            ?: return Result.failure(workDataOf("error" to "This Google account was removed."))
        val api = DriveRemote(ctx, conn)
        return if (src == "takeout") takeout(ctx, api, kind) else listed(ctx, api, src == "photos", kind)
    }

    /** Google Drive, or the photos chosen in the Google Photos picker. */
    private fun listed(ctx: Context, api: DriveRemote, photos: Boolean, kind: GKind): Result {
        val session = inputData.getString("session") ?: ""
        val items = try { if (photos) GImport.photoItems(api, session, kind) else GImport.driveItems(api, kind, inputData.getBoolean("shared", false)) }
        catch (e: Exception) { return fail(e) }

        val label = if (photos) "Google Photos" else "Google Drive"
        val prefix = if (photos) "gp:" else "gd:"
        Cloud.addFolder(ctx, label)
        // anything already imported (even if it is in the trash now) is not downloaded again
        val have = Cloud.entries(ctx).map { it.optString("k") }.toHashSet()
        val todo = items.filter { prefix + it.id !in have }
        val bases = HashMap<String, String>().apply { items.forEach { put(it.id, it.base) } }
        val already = items.size - todo.size
        var ok = 0; var failed = 0; var skipped = 0; var failedInARow = 0

        fun refreshLinks() { GImport.photoItems(api, session, GKind.ALL).forEach { bases[it.id] = it.base } }
        fun fetch(g: GItem, dst: File) {
            if (!photos) { GImport.download(api, if (g.exportMime.isNotEmpty()) GImport.exportUrl(g.id, g.exportMime) else GImport.driveUrl(g.id), dst); return }
            try { GImport.download(api, GImport.photoUrl(g, bases[g.id] ?: g.base), dst) }
            catch (e: GImport.HttpFail) {
                if (e.code !in listOf(401, 403, 404, 410)) throw e
                refreshLinks()
                GImport.download(api, GImport.photoUrl(g, bases[g.id] ?: g.base), dst)
            }
        }

        for ((i, g) in todo.withIndex()) {
            if (isStopped) break
            setProgressAsync(workDataOf("done" to i, "total" to todo.size, "name" to g.name))
            notifyProgress(ctx, "Importing ${i + 1} of ${todo.size}", g.name, i, todo.size)
            if (!g.ready || (!photos && g.size <= 0L && g.exportMime.isEmpty())) { skipped++; continue }
            val dir = File(ctx.cacheDir, "gimp/${UUID.randomUUID()}").apply { mkdirs() }
            try {
                val f = File(dir, "item.bin")
                fetch(g, f)
                if (f.length() <= 0L) { skipped++; continue }
                val type = if (g.video) 1 else GImport.typeOf(g.mime)
                if (send(ctx, f, g.name, type, g.date, label, prefix + g.id)) { ok++; failedInARow = 0 } else { failed++; if (++failedInARow >= 3) break }
            } catch (e: GImport.HttpFail) {
                // Google refuses to export a document over 10 MB; that file is skipped, the rest go on
                if (g.exportMime.isNotEmpty() && e.code == 403) skipped++ else { failed++; if (++failedInARow >= 3) break }
            } catch (e: Exception) {
                failed++
                if (++failedInARow >= 3) break
            } finally { dir.deleteRecursively() }
        }
        if (isStopped) return Result.success()
        // a retry skips what already arrived, so only the failures are tried again
        if (failed > 0 && runAttemptCount < 2) return Result.retry()
        if (photos && session.isNotEmpty()) GImport.deleteSession(api, session)
        return Result.success(workDataOf("ok" to ok, "dup" to already, "failed" to failed, "skipped" to skipped))
    }

    /** The whole Google Photos library from Takeout .zip files (in Drive, or one zip chosen on the phone), one archive at a time. */
    private fun takeout(ctx: Context, api: DriveRemote, kind: GKind): Result {
        val label = "Google Photos"
        Cloud.addFolder(ctx, label)
        val local = inputData.getString("zipUri") ?: ""
        val zips: List<GItem> = if (local.isNotEmpty()) listOf(GItem("local", "Takeout zip", "application/zip", 0L, 0L))
        else try { GImport.takeoutZips(api) } catch (e: Exception) { return fail(e) }
        if (zips.isEmpty()) return Result.failure(workDataOf("error" to "No Takeout .zip files were found in your Google Drive. In Google Takeout choose only Google Photos, deliver it with \"Add to Drive\" as .zip files, wait for Google's e-mail and try again."))

        val have = Cloud.entries(ctx).map { it.optString("k") }.toHashSet()
        var ok = 0; var failed = 0; var dup = 0; var failedInARow = 0; var stop = false

        for ((zi, z) in zips.withIndex()) {
            if (isStopped || stop) break
            val dir = File(ctx.cacheDir, "gimp/${UUID.randomUUID()}").apply { mkdirs() }
            var zip: ZipFile? = null
            try {
                val tag = "archive ${zi + 1} of ${zips.size}"
                setProgressAsync(workDataOf("done" to 0, "total" to 0, "name" to "Downloading $tag"))
                notifyProgress(ctx, "Takeout $tag", "Downloading…", 0, 0)
                val zf = File(dir, "takeout.zip")
                if (local.isNotEmpty()) ctx.contentResolver.openInputStream(Uri.parse(local))!!.use { i -> zf.outputStream().buffered().use { o -> i.copyTo(o) } }
                else GImport.download(api, GImport.driveUrl(z.id), zf)
                val opened = ZipFile(zf); zip = opened
                val dates = GImport.takeoutDates(opened)
                val media = opened.entries().asSequence().filter { e ->
                    val t = if (e.isDirectory) -1 else GImport.takeoutType(e.name)
                    t == 0 && (kind == GKind.ALL || kind == GKind.PHOTOS) || t == 1 && (kind == GKind.ALL || kind == GKind.VIDEOS)
                }.toList()
                for ((i, e) in media.withIndex()) {
                    if (isStopped) break
                    val name = e.name.substringAfterLast('/')
                    setProgressAsync(workDataOf("done" to i, "total" to media.size, "name" to "$name · $tag"))
                    notifyProgress(ctx, "Takeout $tag: ${i + 1} of ${media.size}", name, i, media.size)
                    val key = "gt:${e.name}|${e.size}"
                    if (key in have) { dup++; continue }
                    val f = File(dir, "item.bin")
                    opened.getInputStream(e).use { s -> f.outputStream().buffered().use { o -> s.copyTo(o) } }
                    if (f.length() <= 0L) { f.delete(); continue }
                    val sent = send(ctx, f, name, GImport.takeoutType(name), GImport.takeoutDate(dates, e), label, key)
                    f.delete()
                    if (sent) { ok++; have.add(key); failedInARow = 0 } else { failed++; if (++failedInARow >= 3) { stop = true; break } }
                }
            } catch (e: Exception) {
                failed++
                if (++failedInARow >= 3) stop = true
            } finally {
                try { zip?.close() } catch (_: Exception) {}
                dir.deleteRecursively()
            }
        }
        if (isStopped) return Result.success()
        return Result.success(workDataOf("ok" to ok, "dup" to dup, "failed" to failed, "skipped" to 0))
    }

    /** Keeps a long import alive with a progress notification. If Android refuses, the job still runs. */
    private fun notifyProgress(ctx: Context, title: String, text: String, done: Int, total: Int) {
        try {
            val id = "gimport"
            if (Build.VERSION.SDK_INT >= 26) ctx.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(id, "Google import progress", NotificationManager.IMPORTANCE_LOW))
            val n = NotificationCompat.Builder(ctx, id).setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title).setContentText(text)
                .setProgress(total, done, total == 0).setOngoing(true).setOnlyAlertOnce(true).build()
            setForegroundAsync(
                if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(42, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(42, n)
            )
        } catch (_: Exception) {}
    }
}

/**
 * Queues the import. [src] is "drive", "photos" (the Google Photos picker, with its [session]) or "takeout"
 * (the Takeout archives in Drive, or the one on the phone at [zipUri]). Follows the Wi-Fi setting of Backup.
 */
fun startGoogleImport(c: Context, conn: JSONObject, src: String, kind: GKind, session: String = "", zipUri: String = "", shared: Boolean = false) {
    val net = if (BackupConfig(c).wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
    WorkManager.getInstance(c).enqueueUniqueWork("gimport", ExistingWorkPolicy.REPLACE,
        OneTimeWorkRequestBuilder<GoogleImportWorker>()
            .setInputData(workDataOf("conn" to conn.optString("id"), "src" to src, "kind" to kind.name, "session" to session, "zipUri" to zipUri, "shared" to shared))
            .addTag("gi:" + conn.optString("id"))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(net).build()).build())
}

/** Pick Drive, Google Photos or a Takeout export, a type filter, and start. Shown right after a Google account is added, and from Settings. */
@Composable fun GoogleImportDialog(conn: JSONObject, onClose: () -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    var src by remember { mutableStateOf("drive") }               // drive | photos (picker) | takeout
    var kind by remember { mutableStateOf(GKind.ALL) }
    var shared by remember { mutableStateOf(false) }
    var waiting by remember { mutableStateOf<String?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var pick by remember { mutableStateOf<Job?>(null) }
    var photosOk by remember { mutableStateOf(GImport.hasPhotos(conn)) }
    val manager = remember { WorkManager.getInstance(c) }
    val infos by remember { manager.getWorkInfosForUniqueWorkFlow("gimport") }.collectAsState(emptyList())
    val mine = infos.firstOrNull { ("gi:" + conn.optString("id")) in it.tags }
    val active = mine?.state == WorkInfo.State.RUNNING || mine?.state == WorkInfo.State.ENQUEUED || mine?.state == WorkInfo.State.BLOCKED
    val mediaOnly = src != "drive"

    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try { c.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            startGoogleImport(c, conn, "takeout", kind, zipUri = uri.toString())
        }
    }

    fun start() {
        err = null
        val problem = Tg.setupError(c)
        if (problem != null) { err = problem; return }
        when (src) {
            "drive" -> startGoogleImport(c, conn, "drive", kind, shared = shared)
            "takeout" -> startGoogleImport(c, conn, "takeout", kind)
            else -> pick = scope.launch {
                try {
                    waiting = "Opening Google Photos…"
                    val api = DriveRemote(c.applicationContext, conn)
                    val s = withContext(Dispatchers.IO) { GImport.createSession(api) }
                    c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(s.pickerUri + "/autoclose")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    waiting = "Choose the photos and videos to import in Google Photos, then come back here."
                    if (GImport.waitForPick(api, s)) startGoogleImport(c, conn, "photos", kind, session = s.id) else err = "Nothing was chosen in time. Try again."
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { err = GImport.explain(e) }
                finally { waiting = null }
            }
        }
    }

    fun allow() {
        err = null
        pick = scope.launch {
            try {
                waiting = "Finish signing in in your browser…"
                val done = withContext(Dispatchers.IO) { GImport.reauthorize(c, conn) }
                photosOk = GImport.hasPhotos(conn)
                err = if (!done) "Sign-in failed or timed out." else if (!photosOk) "Google didn't give Photos access. Tick the Google Photos permission when asked." else null
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { err = GImport.explain(e) }
            finally { waiting = null }
        }
    }

    FullDialog("Import from Google", onClose) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(GImport.title(conn), style = MaterialTheme.typography.titleMedium)
            Text("Copies your files into your TDrive cloud. Each file keeps its own date (when it was taken or last changed), not the day you import it.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)

            Text("From", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VChip(src == "drive", { src = "drive" }, { Text("Google Drive") })
                VChip(src == "takeout", { src = "takeout"; if (kind == GKind.SONGS || kind == GKind.FILES) kind = GKind.ALL }, { Text("All of Google Photos") })
                VChip(src == "photos", { src = "photos"; if (kind == GKind.SONGS || kind == GKind.FILES) kind = GKind.ALL }, { Text("Pick from Google Photos") })
            }
            Text("Import", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GKind.entries.filter { !mediaOnly || it == GKind.ALL || it == GKind.PHOTOS || it == GKind.VIDEOS }.forEach { k ->
                    val ic = when (k) {
                        GKind.PHOTOS -> Icons.Rounded.Image
                        GKind.VIDEOS -> Icons.Rounded.Videocam
                        GKind.SONGS -> Icons.Rounded.MusicNote
                        GKind.FILES -> Icons.Rounded.InsertDriveFile
                        GKind.ALL -> null
                    }
                    if (ic == null) VChip(kind == k, { kind = k }, { Text(k.label) })
                    else VChip(kind == k, { kind = k }, { Text(k.label) }, leadingIcon = { Icon(ic, null, Modifier.size(18.dp)) })
                }
            }
            when (src) {
                "drive" -> {
                    SwitchRow("Include files shared with me", shared) { shared = it }
                    Text("Google Docs, Sheets and Slides are saved as Word, Excel and PowerPoint files (Google allows up to 10 MB each).",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                "takeout" -> Text("This brings in your whole Google Photos library at original quality, with the real dates. First go to takeout.google.com, choose only Google Photos, " +
                    "pick \"Add to Drive\" and .zip files of 2 GB, and wait for Google's e-mail. Then tap Start (it reads the archives from your Drive), or choose an archive you downloaded. " +
                    "Each archive needs free space on this phone while it is processed.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> Text("Google only shows an app the photos you pick yourself. Tap the button, choose items in Google Photos, and the import runs in the background. Videos arrive as Google's full-quality copy; use \"All of Google Photos\" for untouched originals.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            val state = mine?.state
            val prog = mine?.progress; val out = mine?.outputData
            when {
                waiting != null -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Text(waiting ?: "", Modifier.weight(1f))
                    }
                    OutlinedButton({ pick?.cancel(); waiting = null }, Modifier.fillMaxWidth()) { Text("Cancel") }
                }
                state == WorkInfo.State.RUNNING -> {
                    val total = prog?.getInt("total", 0) ?: 0; val done = prog?.getInt("done", 0) ?: 0
                    Text(if (total == 0) (prog?.getString("name") ?: "Reading your Google account…") else "Importing ${done + 1} of $total", style = MaterialTheme.typography.labelLarge)
                    if (total > 0) LinearProgressIndicator(progress = { done / total.toFloat() }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (total > 0) Text(prog?.getString("name") ?: "", maxLines = 1, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton({ manager.cancelUniqueWork("gimport") }, Modifier.fillMaxWidth()) { Text("Stop import") }
                }
                active -> {
                    Text("Waiting for ${if (BackupConfig(c).wifiOnly) "Wi-Fi" else "a network connection"}…")
                    OutlinedButton({ manager.cancelUniqueWork("gimport") }, Modifier.fillMaxWidth()) { Text("Cancel") }
                }
                else -> {
                    if (state == WorkInfo.State.SUCCEEDED) {
                        val o = out ?: androidx.work.Data.EMPTY
                        Text("Done: ${o.getInt("ok", 0)} imported" + (if (o.getInt("dup", 0) > 0) " · ${o.getInt("dup", 0)} already in your cloud" else "") +
                            (if (o.getInt("skipped", 0) > 0) " · ${o.getInt("skipped", 0)} skipped" else "") + (if (o.getInt("failed", 0) > 0) " · ${o.getInt("failed", 0)} failed" else ""),
                            color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    }
                    if (state == WorkInfo.State.FAILED) Text(out?.getString("error") ?: "Import failed", color = MaterialTheme.colorScheme.error)
                    if (src == "photos" && !photosOk) {
                        Text("This account was added before Google Photos was supported, or Photos access was not allowed.", color = MaterialTheme.colorScheme.error)
                        Button({ allow() }, Modifier.fillMaxWidth()) { Text("Allow Google permissions") }
                    } else {
                        Button({ start() }, Modifier.fillMaxWidth()) { Text(if (src == "photos") "Choose in Google Photos" else "Start import") }
                        if (src == "takeout") OutlinedButton({ zipPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }, Modifier.fillMaxWidth()) { Text("Choose a Takeout .zip on this phone") }
                    }
                }
            }
            err?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (waiting == null && !active) TextButton({ allow() }) { Text("Allow Google permissions again") }
        }
    }
}
