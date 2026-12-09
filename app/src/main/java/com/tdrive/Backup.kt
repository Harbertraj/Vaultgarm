package com.tdrive

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.app.NotificationCompat
import androidx.work.*
import java.io.File
import java.util.concurrent.TimeUnit

/** Everything the user chose on the Backup screen. Nothing is uploaded until they turn it on or tap Back up. */
class BackupConfig(c: Context) {
    private val p = Prefs(c)
    private val sp = p.sp

    /** false until the user has answered "do you want to back up?" */
    var asked: Boolean get() = sp.getBoolean("bk_asked", false); set(v) { sp.edit().putBoolean("bk_asked", v).apply() }
    var auto: Boolean get() = sp.getBoolean("auto", false); set(v) { sp.edit().putBoolean("auto", v).apply() }
    /** FType kinds: 0 photos, 1 videos, 2 music, 3 documents, 4 archives, 5 APKs, 6 other */
    var kinds: Set<Int>
        get() = sp.getStringSet("bk_kinds", setOf("0", "1"))!!.mapNotNull { it.toIntOrNull() }.toSet()
        set(v) { p.put("bk_kinds", v.map { it.toString() }.toSet()) }
    /** folders that are backed up completely, whatever they contain */
    var folders: Set<String> get() = p.set("bk_folders"); set(v) { p.put("bk_folders", v) }
    /** device folders switched off for the type-based backup */
    var skipped: Set<String> get() = p.set("bk_skip"); set(v) { p.put("bk_skip", v) }
    var wifiOnly: Boolean get() = sp.getBoolean("bk_wifi", true); set(v) { sp.edit().putBoolean("bk_wifi", v).apply() }
    var charging: Boolean get() = sp.getBoolean("bk_chg", false); set(v) { sp.edit().putBoolean("bk_chg", v).apply() }
    var batteryOk: Boolean get() = sp.getBoolean("bk_bat", true); set(v) { sp.edit().putBoolean("bk_bat", v).apply() }
    var hours: Int get() = sp.getInt("bk_hours", 6); set(v) { sp.edit().putInt("bk_hours", v).apply() }
    /** skip files bigger than this, 0 = no limit */
    var maxMb: Int get() = sp.getInt("bk_max", 0); set(v) { sp.edit().putInt("bk_max", v).apply() }
    /** only files added after this time, 0 = everything */
    var since: Long get() = sp.getLong("bk_since", 0L); set(v) { sp.edit().putLong("bk_since", v).apply() }
    var hidden: Boolean get() = sp.getBoolean("bk_hidden", false); set(v) { sp.edit().putBoolean("bk_hidden", v).apply() }
    /** single files picked by hand, waiting to be uploaded */
    var queue: Set<String> get() = p.set("bk_queue"); set(v) { p.put("bk_queue", v) }
}

/** Key for a file read straight from storage. It changes when the file changes, so edits get backed up again. */
fun fileKey(f: File) = "f:${f.absolutePath}|${f.length()}|${f.lastModified()}"

object BackupScan {
    data class DeviceFolder(val path: String, val count: Int)
    private data class Stored(val media: Media, val path: String)

    /** Photos, videos and music known to Android, with their real paths. */
    private fun mediaStore(c: Context): List<Stored> {
        val out = mutableListOf<Stored>()
        val cols = arrayOf("_id", "_display_name", "_size", "date_added", "bucket_display_name", "_data")
        val sources = listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
        sources.forEachIndexed { type, uri ->
            try {
                c.contentResolver.query(uri, cols, null, null, "date_added DESC")?.use { q ->
                    while (q.moveToNext()) {
                        val id = q.getLong(0)
                        out += Stored(Media(id, Uri.withAppendedPath(uri, id.toString()), q.getString(1) ?: "file", type, q.getLong(2), q.getLong(3) * 1000, q.getString(4) ?: "Other"), q.getString(5) ?: "")
                    }
                }
            } catch (_: Exception) {}
        }
        return out
    }

    /** Device folders holding photos, videos or music, biggest first. */
    fun deviceFolders(c: Context): List<DeviceFolder> = mediaStore(c)
        .filter { it.media.type in BackupConfig(c).kinds }
        .mapNotNull { File(it.path).parent }
        .groupingBy { it }.eachCount()
        .map { DeviceFolder(it.key, it.value) }
        .sortedByDescending { it.count }

    /** Files restored by this app must not be uploaded again. */
    private fun restored(path: String) =
        listOf("/Pictures/TDrive/", "/Movies/TDrive/", "/Music/TDrive/", "/Download/TDrive/").any { it in path }

    private fun walk(root: File, hidden: Boolean) = root.walkTopDown()
        .onEnter { d -> (hidden || d == root || !d.name.startsWith(".")) && !d.path.endsWith("/Android/data") && !d.path.endsWith("/Android/obb") }
        .filter { it.isFile && (hidden || !it.name.startsWith(".")) }

    /** Everything that matches the settings and has no cloud copy yet. Call from a background thread. */
    fun pending(c: Context): List<Media> {
        val cfg = BackupConfig(c)
        val done = Prefs(c).backed()
        val kinds = cfg.kinds
        val skipped = cfg.skipped
        val stored = mediaStore(c)
        val byPath = stored.associateBy { it.path }
        val out = LinkedHashMap<String, Media>()

        fun add(m: Media, path: String) {
            val f = if (path.isEmpty()) null else File(path)
            if (m.size <= 0 || restored(path) || m.key in done) return
            // also honour uploads made from the file manager, which are remembered by path
            if (f != null && (fileKey(f) in done || "${m.type}:${path.hashCode().toLong()}" in done)) return
            if (cfg.maxMb > 0 && m.size > cfg.maxMb * 1_000_000L) return
            if (cfg.since > 0 && m.date < cfg.since) return
            out[m.key] = m
        }

        stored.filter { it.media.type in kinds && File(it.path).parent !in skipped }.forEach { add(it.media, it.path) }

        if (hasAllFiles(c)) {
            val others = kinds.filter { it >= 3 }.toSet()
            if (others.isNotEmpty()) storageRoots(c).forEach { (_, root) ->
                walk(root, cfg.hidden).forEach { f -> if (FType.kind(f) in others && f.parent !in skipped) add(mediaOf(f), f.path) }
            }
            cfg.folders.forEach { dir ->
                walk(File(dir), cfg.hidden).forEach { f -> add(byPath[f.path]?.media ?: mediaOf(f), f.path) }
            }
        }
        return out.values.sortedByDescending { it.date }
    }

    /** A file chosen with the system file picker. */
    fun picked(c: Context, uri: Uri): Media? = try {
        if (uri.scheme == "file") uri.path?.let { File(it) }?.takeIf { it.isFile && it.length() > 0 }?.let { mediaOf(it) }
        else c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { q ->
            if (!q.moveToFirst()) null else {
                val name = q.getString(0) ?: "file"
                val len = q.getLong(1)
                val kind = FType.kind(File(name))
                Media(uri.toString().hashCode().toLong(), uri, name, if (kind <= 2) kind else 3, len, System.currentTimeMillis(), "Picked files",
                    stableKey = "u:$uri|$len")
            }
        }
    } catch (_: Exception) { null }
}

private val uploadLock = Any()

/** Uploads either the picked files ("queue") or everything the settings select. */
class BackupWorker(c: Context, params: WorkerParameters) : Worker(c, params) {
    // one upload run at a time, so the same file is never sent twice
    override fun doWork(): Result = synchronized(uploadLock) { upload() }

    private fun upload(): Result {
        val ctx = applicationContext
        val cfg = BackupConfig(ctx)
        val queueOnly = inputData.getBoolean("queue", false)
        if (isStopped) return Result.success()
        // a periodic job left over from an older version must not upload before the user has agreed
        if (inputData.getBoolean("periodic", false) && !(cfg.asked && cfg.auto)) return Result.success()
        if (Tg.setupError(ctx) != null) return Result.failure(workDataOf("error" to Tg.setupError(ctx)))

        val todo: List<Pair<Media, String?>> =
            if (queueOnly) cfg.queue.mapNotNull { s -> BackupScan.picked(ctx, Uri.parse(s))?.let { it to s } }
            else BackupScan.pending(ctx).map { it to null }
        if (todo.isEmpty()) return Result.success()

        var ok = 0
        var failedInARow = 0
        var failed = 0
        for ((i, pair) in todo.withIndex()) {
            if (isStopped) break
            val (m, queued) = pair
            setProgressAsync(workDataOf("done" to i, "total" to todo.size, "name" to m.name))
            notifyProgress(ctx, i, todo.size, m.name)
            if (Tg.upload(ctx, m)) {
                ok++; failedInARow = 0
                if (queued != null) {
                    cfg.queue = cfg.queue - queued
                    try { ctx.contentResolver.releasePersistableUriPermission(Uri.parse(queued), Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                }
            } else {
                failed++
                // one unreadable file must not block the rest; several in a row usually means no connection
                if (++failedInARow >= 3) break
            }
        }
        return if (failed > 0 && runAttemptCount < 3) Result.retry()
        else Result.success(workDataOf("ok" to ok, "failed" to failed))
    }

    /** Keeps long uploads alive with a progress notification. If Android refuses, the job still runs. */
    private fun notifyProgress(ctx: Context, done: Int, total: Int, name: String) {
        try {
            val id = "backup"
            if (Build.VERSION.SDK_INT >= 26) ctx.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(id, "Backup progress", NotificationManager.IMPORTANCE_LOW))
            val n = NotificationCompat.Builder(ctx, id).setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle("Backing up ${done + 1} of $total").setContentText(name)
                .setProgress(total, done, false).setOngoing(true).setOnlyAlertOnce(true).build()
            setForegroundAsync(
                if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(41, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(41, n)
            )
        } catch (_: Exception) {}
    }
}

private fun network(cfg: BackupConfig) =
    Constraints.Builder().setRequiredNetworkType(if (cfg.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)

/** Manual backup. Follows the Wi-Fi setting, but does not wait for charging. */
fun backupNow(c: Context) {
    WorkManager.getInstance(c).enqueueUniqueWork("bk", ExistingWorkPolicy.REPLACE,
        OneTimeWorkRequestBuilder<BackupWorker>().setConstraints(network(BackupConfig(c)).build()).build())
}

/** Uploads the hand-picked files only. */
fun backupQueue(c: Context) {
    WorkManager.getInstance(c).enqueueUniqueWork("bkq", ExistingWorkPolicy.APPEND_OR_REPLACE,
        OneTimeWorkRequestBuilder<BackupWorker>().setInputData(workDataOf("queue" to true))
            .setConstraints(network(BackupConfig(c)).build()).build())
}

fun stopBackup(c: Context) {
    val w = WorkManager.getInstance(c)
    w.cancelUniqueWork("bk")
    w.cancelUniqueWork("bkq")
    // cancelling also ends a running automatic upload; the schedule is then created again
    w.cancelUniqueWork("auto")
    val cfg = BackupConfig(c)
    cfg.queue = emptySet()
    if (cfg.auto) scheduleAuto(c, delayFirst = true)
}

/** Creates, updates or removes the automatic backup according to the settings. */
fun scheduleAuto(c: Context, delayFirst: Boolean = false) {
    val w = WorkManager.getInstance(c)
    val cfg = BackupConfig(c)
    if (!cfg.auto) { w.cancelUniqueWork("auto"); return }
    val hours = cfg.hours.toLong()
    val req = PeriodicWorkRequestBuilder<BackupWorker>(hours, TimeUnit.HOURS)
        .setInputData(workDataOf("periodic" to true))
        .setConstraints(network(cfg).setRequiresCharging(cfg.charging).setRequiresBatteryNotLow(cfg.batteryOk).build())
    if (delayFirst) req.setInitialDelay(hours, TimeUnit.HOURS)
    w.enqueueUniquePeriodicWork("auto", ExistingPeriodicWorkPolicy.UPDATE, req.build())
}

/** Older versions switched automatic backup on without asking. Turn it off until the user decides. */
fun pauseUntilAsked(c: Context) {
    val cfg = BackupConfig(c)
    if (cfg.asked) return
    cfg.auto = false
    val w = WorkManager.getInstance(c)
    w.cancelUniqueWork("auto")
    w.cancelUniqueWork("bk")
}
