package com.tdrive

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import jcifs.CIFSContext
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbFile
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.Properties
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** "/a/b/old.txt" + "new.txt" -> "/a/b/new.txt" (keeps a trailing slash on folders). */
fun siblingPath(path: String, name: String): String {
    val dir = path.endsWith("/"); val t = path.trimEnd('/')
    return t.substringBeforeLast('/') + "/" + name + if (dir) "/" else ""
}

fun localIp(): String? = try {
    Collections.list(NetworkInterface.getNetworkInterfaces()).flatMap { Collections.list(it.inetAddresses) }
        .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }?.hostAddress
} catch (_: Exception) { null }

private val dHttp = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(3, TimeUnit.MINUTES).writeTimeout(3, TimeUnit.MINUTES).build()

private fun streamBody(ins: InputStream, len: Long): RequestBody = object : RequestBody() {
    override fun contentType(): MediaType? = "application/octet-stream".toMediaType()
    override fun contentLength() = len
    override fun writeTo(sink: BufferedSink) { val b = ByteArray(65536); while (true) { val n = ins.read(b); if (n < 0) break; sink.write(b, 0, n) } }
}

// ------------------------------------------------------------------ SFTP (JSch)

/** Password login. Host keys are not pinned, so use it on networks you trust. */
class SftpRemote(private val host: String, private val port: Int, private val user: String, private val pass: String) : Remote {
    private var session: Session? = null
    private var ch: ChannelSftp? = null

    @Synchronized private fun ready(): ChannelSftp {
        ch?.let { if (it.isConnected) return it }
        val s = JSch().getSession(user, host, port)
        s.setPassword(pass); s.setConfig("StrictHostKeyChecking", "no"); s.connect(20000)
        val c = s.openChannel("sftp") as ChannelSftp
        c.connect(20000)
        session = s; ch = c
        return c
    }

    override fun list(path: String): List<RItem> = synchronized(this) {
        val out = mutableListOf<RItem>()
        for (e in ready().ls(path)) {
            val le = e as ChannelSftp.LsEntry
            if (le.filename == "." || le.filename == "..") continue
            val dir = le.attrs.isDir || le.attrs.isLink
            out += RItem(le.filename, path.trimEnd('/') + "/" + le.filename + (if (dir) "/" else ""), dir, le.attrs.size)
        }
        out.sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
    }
    override fun download(path: String, out: OutputStream) { synchronized(this) { ready().get(path, out) } }
    override fun upload(path: String, ins: InputStream, len: Long) { synchronized(this) { ready().put(ins, path) } }
    override fun delete(path: String, dir: Boolean) { synchronized(this) { if (dir) ready().rmdir(path.trimEnd('/')) else ready().rm(path) } }
    override fun mkdir(path: String) { synchronized(this) { ready().mkdir(path) } }
    override fun rename(path: String, newName: String) { synchronized(this) { ready().rename(path.trimEnd('/'), siblingPath(path, newName).trimEnd('/')) } }
    override fun close() { try { ch?.disconnect(); session?.disconnect() } catch (_: Exception) {} }
}

// ------------------------------------------------------------------ SMB (jcifs-ng)

/** [base] like smb://192.168.1.5/share/ . Paths are full smb:// URLs. */
class SmbRemote(base: String, user: String, pass: String, domain: String) : Remote {
    val start: String = base.trim().let { if (it.endsWith("/")) it else "$it/" }
    private val ctx: CIFSContext = BaseContext(PropertyConfiguration(Properties().apply {
        setProperty("jcifs.smb.client.minVersion", "SMB202"); setProperty("jcifs.smb.client.maxVersion", "SMB311")
    })).let { if (user.isBlank()) it.withAnonymousCredentials() else it.withCredentials(NtlmPasswordAuthenticator(domain, user, pass)) }

    private fun f(p: String) = SmbFile(p, ctx)

    override fun list(path: String): List<RItem> {
        val out = f(if (path.endsWith("/")) path else "$path/").listFiles().map { s ->
            val dir = s.isDirectory
            RItem(s.name.trimEnd('/'), s.path.trimEnd('/') + (if (dir) "/" else ""), dir, if (dir) 0L else s.length())
        }
        return out.sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
    }
    override fun download(path: String, out: OutputStream) { f(path).inputStream.use { it.copyTo(out) } }
    override fun upload(path: String, ins: InputStream, len: Long) { f(path).outputStream.use { ins.copyTo(it) } }
    override fun delete(path: String, dir: Boolean) { f(path).delete() }
    override fun mkdir(path: String) { f(path.trimEnd('/') + "/").mkdir() }
    override fun rename(path: String, newName: String) { f(path).renameTo(f(siblingPath(path, newName))) }
}

// ------------------------------------------------------------------ root (su)

/** Browses the whole file system through `su`. Needs a rooted phone; Android asks you to allow root. */
class RootRemote : Remote {
    private var verified = false
    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"
    private fun sh(cmd: String): Pair<Int, String> {
        val p = ProcessBuilder("su", "-c", cmd).start()
        val out = p.inputStream.bufferedReader().readText()
        p.errorStream.bufferedReader().readText()
        return p.waitFor() to out
    }
    private fun check() { if (!verified) { if (!sh("id").second.contains("uid=0")) throw Exception("Root access denied or not available"); verified = true } }

    override fun list(path: String): List<RItem> {
        check()
        val dir = path.trimEnd('/').ifEmpty { "/" }
        val (_, o) = sh("cd ${q(dir)} 2>/dev/null && stat -L -c '%F|%s|%Y|%n' ./* ./.[!.]* 2>/dev/null")
        val out = mutableListOf<RItem>()
        for (line in o.lines()) {
            val p = line.split('|', limit = 4)
            if (p.size < 4) continue
            val name = p[3].removePrefix("./")
            val isDir = p[0].contains("directory")
            out += RItem(name, dir.trimEnd('/') + "/" + name + (if (isDir) "/" else ""), isDir, p[1].toLongOrNull() ?: 0L)
        }
        return out.sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
    }
    override fun download(path: String, out: OutputStream) {
        check()
        val p = ProcessBuilder("su", "-c", "cat ${q(path)}").start()
        p.inputStream.use { it.copyTo(out) }
        if (p.waitFor() != 0) throw Exception("read failed")
    }
    override fun upload(path: String, ins: InputStream, len: Long) {
        check()
        val p = ProcessBuilder("su", "-c", "cat > ${q(path)}").start()
        p.outputStream.use { ins.copyTo(it) }
        if (p.waitFor() != 0) throw Exception("write failed")
    }
    override fun delete(path: String, dir: Boolean) { check(); if (sh("rm -rf ${q(path.trimEnd('/'))}").first != 0) throw Exception("delete failed") }
    override fun mkdir(path: String) { check(); if (sh("mkdir -p ${q(path)}").first != 0) throw Exception("mkdir failed") }
    override fun rename(path: String, newName: String) { check(); if (sh("mv ${q(path.trimEnd('/'))} ${q(siblingPath(path, newName).trimEnd('/'))}").first != 0) throw Exception("rename failed") }
}

// ------------------------------------------------------------------ OAuth sign-in (Dropbox, Google Drive, OneDrive)

object OAuth {
    const val PORT = 53682
    const val REDIRECT = "http://localhost:53682/"

    class Prov(val label: String, val auth: String, val token: String, val scope: String, val extra: Map<String, String>, val needsSecret: Boolean, val help: String)

    val provs = linkedMapOf(
        "dropbox" to Prov("Dropbox", "https://www.dropbox.com/oauth2/authorize", "https://api.dropboxapi.com/oauth2/token", "", mapOf("token_access_type" to "offline"), false,
            "Create an app at dropbox.com/developers/apps (scoped access, full Dropbox). Enable files.metadata.read/write and files.content.read/write, add redirect URI $REDIRECT and paste the App key below."),
        "gdrive" to Prov("Google Drive", "https://accounts.google.com/o/oauth2/v2/auth", "https://oauth2.googleapis.com/token", "https://www.googleapis.com/auth/drive https://www.googleapis.com/auth/photospicker.mediaitems.readonly", mapOf("access_type" to "offline", "prompt" to "consent"), true,
            "In Google Cloud Console enable the Google Drive API and the Google Photos Picker API, create an OAuth client of type Desktop app and paste its client ID and secret below. Allow both permissions when Google asks."),
        "onedrive" to Prov("OneDrive", "https://login.microsoftonline.com/common/oauth2/v2.0/authorize", "https://login.microsoftonline.com/common/oauth2/v2.0/token", "Files.ReadWrite offline_access", emptyMap(), false,
            "In Azure Portal register an app (personal + work accounts), add a Mobile/desktop redirect URI $REDIRECT, allow public client flows and paste the Application (client) ID below.")
    )

    private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)

    /** Blocks until the browser sign-in finishes (3 min max). Returns the saved-connection JSON, or null. */
    fun authorize(c: Context, kind: String, clientId: String, secret: String): JSONObject? {
        val p = provs[kind] ?: return null
        val verifier = b64(ByteArray(48).also { SecureRandom().nextBytes(it) })
        val challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val state = Crypto.randomHex(8)
        var server: ServerSocket? = null
        try {
            server = ServerSocket(PORT)
            val ub = Uri.parse(p.auth).buildUpon().appendQueryParameter("client_id", clientId).appendQueryParameter("response_type", "code")
                .appendQueryParameter("redirect_uri", REDIRECT).appendQueryParameter("code_challenge", challenge)
                .appendQueryParameter("code_challenge_method", "S256").appendQueryParameter("state", state)
            if (p.scope.isNotEmpty()) ub.appendQueryParameter("scope", p.scope)
            p.extra.forEach { (k, v) -> ub.appendQueryParameter(k, v) }
            c.startActivity(Intent(Intent.ACTION_VIEW, ub.build()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            server.soTimeout = 180000
            val s = server.accept()
            var code: String? = null
            s.use {
                val line = it.getInputStream().bufferedReader().readLine() ?: ""
                val q = Uri.parse("http://localhost" + line.split(" ").getOrElse(1) { "/" })
                it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nConnection: close\r\n\r\n<html><body style='font-family:sans-serif;padding:24px'><h3>TDrive is connected.</h3>You can close this tab and return to the app.</body></html>".toByteArray())
                if (q.getQueryParameter("state") == state) code = q.getQueryParameter("code")
            }
            val cd = code ?: return null
            val form = FormBody.Builder().add("grant_type", "authorization_code").add("code", cd).add("redirect_uri", REDIRECT).add("code_verifier", verifier)
            val j = tokenCall(p, clientId, secret, form) ?: return null
            return JSONObject().put("t", kind).put("h", p.label).put("cid", clientId).put("sec", secret)
                .put("at", j.getString("access_token")).put("rt", j.optString("refresh_token")).put("exp", System.currentTimeMillis() + j.optLong("expires_in", 3600) * 1000)
                .put("sc", j.optString("scope")).put("em", if (kind == "gdrive") googleEmail(j.getString("access_token")) else "")
        } catch (_: Exception) {
            return null
        } finally { try { server?.close() } catch (_: Exception) {} }
    }

    /** The Google account's e-mail address (shown as the connection's name). Empty when it can't be read. */
    private fun googleEmail(token: String): String = try {
        val r = Request.Builder().url("https://www.googleapis.com/drive/v3/about?fields=user(emailAddress)").header("Authorization", "Bearer $token").build()
        dHttp.newCall(r).execute().use { JSONObject(it.body!!.string()).optJSONObject("user")?.optString("emailAddress") ?: "" }
    } catch (_: Exception) { "" }

    fun tokenCall(p: Prov, clientId: String, secret: String, form: FormBody.Builder): JSONObject? = try {
        form.add("client_id", clientId)
        if (secret.isNotBlank()) form.add("client_secret", secret)
        val t = dHttp.newCall(Request.Builder().url(p.token).post(form.build()).build()).execute().use { it.body!!.string() }
        JSONObject(t).takeIf { it.has("access_token") }
    } catch (_: Exception) { null }
}

abstract class OAuthRemote(protected val ctx: Context, protected val conn: JSONObject) : Remote {
    protected val http = dHttp

    protected fun token(): String = synchronized(this) {
        if (System.currentTimeMillis() > conn.optLong("exp") - 60000) {
            val p = OAuth.provs[conn.optString("t")] ?: throw Exception("unknown provider")
            val form = FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", conn.optString("rt"))
            val j = OAuth.tokenCall(p, conn.optString("cid"), conn.optString("sec"), form) ?: throw Exception("Session expired. Remove and add this account again.")
            conn.put("at", j.getString("access_token")).put("exp", System.currentTimeMillis() + j.optLong("expires_in", 3600) * 1000)
            if (j.optString("refresh_token").isNotEmpty()) conn.put("rt", j.getString("refresh_token"))
            Net.update(ctx, conn)
        }
        conn.optString("at")
    }

    /** A valid access token (refreshed and saved when it has expired). */
    fun accessToken(): String = token()

    protected fun req(url: String): Request.Builder = Request.Builder().url(url).header("Authorization", "Bearer " + token())
    protected fun json(o: JSONObject) = o.toString().toRequestBody("application/json".toMediaType())
    protected fun call(r: Request): String = http.newCall(r).execute().use {
        val t = it.body?.string() ?: ""
        if (!it.isSuccessful) throw Exception("HTTP ${it.code}: ${t.take(140)}")
        t
    }
    protected fun enc(p: String) = p.split("/").joinToString("/") { Uri.encode(it) }
}

class DropboxRemote(c: Context, conn: JSONObject) : OAuthRemote(c, conn) {
    private fun api(p: String) = if (p == "/" || p.isEmpty()) "" else p.trimEnd('/')
    private fun ascii(s: String) = buildString { for (ch in s) if (ch.code > 127) append("\\u%04x".format(ch.code)) else append(ch) }
    private fun rpc(path: String, body: JSONObject) = JSONObject(call(req("https://api.dropboxapi.com/2/$path").post(json(body)).build()))

    override fun list(path: String): List<RItem> {
        val out = mutableListOf<RItem>()
        var r = rpc("files/list_folder", JSONObject().put("path", api(path)).put("limit", 2000))
        while (true) {
            val a = r.getJSONArray("entries")
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i); val dir = e.optString(".tag") == "folder"
                out += RItem(e.getString("name"), e.optString("path_display") + (if (dir) "/" else ""), dir, e.optLong("size"))
            }
            if (!r.optBoolean("has_more")) break
            r = rpc("files/list_folder/continue", JSONObject().put("cursor", r.getString("cursor")))
        }
        return out.sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
    }
    override fun download(path: String, out: OutputStream) {
        val r = req("https://content.dropboxapi.com/2/files/download").header("Dropbox-API-Arg", ascii(JSONObject().put("path", api(path)).toString())).post("".toRequestBody()).build()
        http.newCall(r).execute().use { if (!it.isSuccessful) throw Exception("HTTP ${it.code}"); it.body!!.byteStream().copyTo(out) }
    }
    override fun upload(path: String, ins: InputStream, len: Long) {
        val arg = JSONObject().put("path", api(path)).put("mode", "overwrite")
        val r = req("https://content.dropboxapi.com/2/files/upload").header("Dropbox-API-Arg", ascii(arg.toString())).post(streamBody(ins, len)).build()
        http.newCall(r).execute().use { if (!it.isSuccessful) throw Exception("HTTP ${it.code} (files over 150 MB aren't supported)") }
    }
    override fun delete(path: String, dir: Boolean) { rpc("files/delete_v2", JSONObject().put("path", api(path))) }
    override fun mkdir(path: String) { rpc("files/create_folder_v2", JSONObject().put("path", api(path))) }
    override fun rename(path: String, newName: String) { rpc("files/move_v2", JSONObject().put("from_path", api(path)).put("to_path", api(siblingPath(path, newName)))) }
}

/** Google Drive uses file IDs as paths. The root is "root". */
class DriveRemote(c: Context, conn: JSONObject) : OAuthRemote(c, conn) {
    private val api = "https://www.googleapis.com/drive/v3/files"
    private val folder = "application/vnd.google-apps.folder"

    override fun list(path: String): List<RItem> {
        val out = mutableListOf<RItem>(); var page: String? = null
        do {
            val u = api.toHttpUrl().newBuilder().addQueryParameter("q", "'${path.trimEnd('/')}' in parents and trashed=false")
                .addQueryParameter("fields", "nextPageToken,files(id,name,mimeType,size)").addQueryParameter("pageSize", "1000")
            page?.let { u.addQueryParameter("pageToken", it) }
            val j = JSONObject(call(req(u.build().toString()).get().build()))
            val a = j.optJSONArray("files") ?: JSONArray()
            for (i in 0 until a.length()) { val e = a.getJSONObject(i); val dir = e.optString("mimeType") == folder; out += RItem(e.getString("name"), e.getString("id"), dir, e.optString("size", "0").toLongOrNull() ?: 0L) }
            page = j.optString("nextPageToken").ifEmpty { null }
        } while (page != null)
        return out.sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
    }
    override fun download(path: String, out: OutputStream) {
        http.newCall(req("$api/${path.trimEnd('/')}?alt=media").get().build()).execute().use {
            if (!it.isSuccessful) throw Exception("HTTP ${it.code} (Google Docs files can't be downloaded directly)")
            it.body!!.byteStream().copyTo(out)
        }
    }
    override fun upload(path: String, ins: InputStream, len: Long) {
        val parent = path.substringBeforeLast('/').ifEmpty { "root" }; val name = path.substringAfterLast('/')
        val id = JSONObject(call(req(api).post(json(JSONObject().put("name", name).put("parents", JSONArray().put(parent)))).build())).getString("id")
        call(req("https://www.googleapis.com/upload/drive/v3/files/$id?uploadType=media").patch(streamBody(ins, len)).build())
    }
    override fun delete(path: String, dir: Boolean) { call(req("$api/${path.trimEnd('/')}").delete().build()) }
    override fun mkdir(path: String) {
        val parent = path.substringBeforeLast('/').ifEmpty { "root" }; val name = path.substringAfterLast('/')
        call(req(api).post(json(JSONObject().put("name", name).put("mimeType", folder).put("parents", JSONArray().put(parent)))).build())
    }
    override fun rename(path: String, newName: String) { call(req("$api/${path.trimEnd('/')}").patch(json(JSONObject().put("name", newName))).build()) }
}

class OneDriveRemote(c: Context, conn: JSONObject) : OAuthRemote(c, conn) {
    private val g = "https://graph.microsoft.com/v1.0/me/drive"
    private fun item(path: String): String { val t = path.trimEnd('/'); return if (t.isEmpty()) "root" else "root:" + enc(t) + ":" }

    override fun list(path: String): List<RItem> {
        val out = mutableListOf<RItem>(); var url: String? = "$g/${item(path)}/children?\$top=200"
        while (url != null) {
            val j = JSONObject(call(req(url).get().build()))
            val a = j.optJSONArray("value") ?: JSONArray()
            for (i in 0 until a.length()) { val e = a.getJSONObject(i); val dir = e.has("folder"); out += RItem(e.getString("name"), path.trimEnd('/') + "/" + e.getString("name") + (if (dir) "/" else ""), dir, e.optLong("size")) }
            url = j.optString("@odata.nextLink").ifEmpty { null }
        }
        return out.sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
    }
    override fun download(path: String, out: OutputStream) {
        http.newCall(req("$g/${item(path)}/content").get().build()).execute().use { if (!it.isSuccessful) throw Exception("HTTP ${it.code}"); it.body!!.byteStream().copyTo(out) }
    }
    override fun upload(path: String, ins: InputStream, len: Long) {
        http.newCall(req("$g/${item(path)}/content").put(streamBody(ins, len)).build()).execute().use { if (!it.isSuccessful) throw Exception("HTTP ${it.code} (files over 250 MB aren't supported)") }
    }
    override fun delete(path: String, dir: Boolean) { call(req("$g/${item(path)}").delete().build()) }
    override fun mkdir(path: String) {
        val parent = path.substringBeforeLast('/'); val name = path.substringAfterLast('/')
        call(req("$g/${item(parent)}/children").post(json(JSONObject().put("name", name).put("folder", JSONObject()).put("@microsoft.graph.conflictBehavior", "fail"))).build())
    }
    override fun rename(path: String, newName: String) { call(req("$g/${item(path)}").patch(json(JSONObject().put("name", newName))).build()) }
}

// ------------------------------------------------------------------ FTP server

/** Small FTP server (passive mode only) that serves [root]. Login is required. */
class SimpleFtpServer(private val root: File, val port: Int, val user: String, val pass: String) {
    @Volatile private var server: ServerSocket? = null
    private val rootPath = root.canonicalPath
    private val fmt = SimpleDateFormat("MMM dd HH:mm", Locale.US)

    fun start(): Boolean = try {
        val s = ServerSocket(port); server = s
        thread(isDaemon = true) { while (!s.isClosed) { try { val sock = s.accept(); thread(isDaemon = true) { session(sock) } } catch (_: Exception) { break } } }
        true
    } catch (_: Exception) { false }

    fun stop() { try { server?.close() } catch (_: Exception) {}; server = null }
    val running get() = server?.isClosed == false

    private fun listing(f: File) = "${if (f.isDirectory) "d" else "-"}rwxr-xr-x 1 tdrive tdrive ${f.length()} ${fmt.format(Date(f.lastModified()))} ${f.name}\r\n"

    private fun session(sock: Socket) {
        sock.use {
            try {
                val rd = sock.getInputStream().bufferedReader(Charsets.UTF_8)
                val out = sock.getOutputStream()
                fun say(s: String) { out.write((s + "\r\n").toByteArray()); out.flush() }
                var cwd = "/"; var userOk = false; var authed = false; var pasv: ServerSocket? = null; var rnfr: File? = null
                fun resolve(p: String): File? {
                    val f = File(root, if (p.startsWith("/")) p else "$cwd/$p").canonicalFile
                    return if (f.path == rootPath || f.path.startsWith(rootPath + File.separator)) f else null
                }
                fun virt(f: File) = f.path.removePrefix(rootPath).ifEmpty { "/" }
                fun data(): Socket? {
                    val ps = pasv ?: return null; pasv = null
                    return try { ps.soTimeout = 15000; ps.accept() } catch (_: Exception) { null } finally { try { ps.close() } catch (_: Exception) {} }
                }
                say("220 TDrive FTP ready")
                while (true) {
                    val line = rd.readLine() ?: break
                    val cmd = line.substringBefore(' ').uppercase(); val arg = line.substringAfter(' ', "").trim()
                    when (cmd) {
                        "USER" -> { userOk = arg == user; say("331 Password required") }
                        "PASS" -> if (userOk && arg == pass) { authed = true; say("230 Logged in") } else say("530 Login incorrect")
                        "QUIT" -> { say("221 Bye"); break }
                        "SYST" -> say("215 UNIX Type: L8")
                        "FEAT" -> say("211-Features:\r\n SIZE\r\n PASV\r\n211 End")
                        "NOOP", "OPTS", "TYPE", "MODE", "STRU" -> say("200 OK")
                        else -> if (!authed) say("530 Please login first") else when (cmd) {
                            "PWD", "XPWD" -> say("257 \"$cwd\"")
                            "CWD" -> { val f = resolve(arg); if (f != null && f.isDirectory) { cwd = virt(f); say("250 OK") } else say("550 No such directory") }
                            "CDUP" -> { val f = resolve(".."); if (f != null) { cwd = virt(f); say("250 OK") } else say("550 Denied") }
                            "PASV" -> {
                                try { pasv?.close() } catch (_: Exception) {}
                                val ps = ServerSocket(0); pasv = ps
                                val ip = sock.localAddress.address
                                if (ip.size != 4) say("425 IPv6 not supported")
                                else say("227 Entering Passive Mode (${ip.joinToString(",") { (it.toInt() and 255).toString() }},${ps.localPort / 256},${ps.localPort % 256})")
                            }
                            "LIST", "NLST" -> {
                                val t = resolve(if (arg.isEmpty() || arg.startsWith("-")) "." else arg); val ds = data()
                                if (t == null || ds == null) say("425 Can't open data connection") else {
                                    say("150 Listing")
                                    ds.use { s ->
                                        val w = s.getOutputStream().bufferedWriter()
                                        (if (t.isDirectory) (t.listFiles()?.toList() ?: emptyList()) else listOf(t)).forEach { f -> w.write(if (cmd == "NLST") f.name + "\r\n" else listing(f)) }
                                        w.flush()
                                    }
                                    say("226 Done")
                                }
                            }
                            "RETR" -> {
                                val f = resolve(arg); val ds = data()
                                if (f == null || !f.isFile || ds == null) say("550 Can't read file") else {
                                    say("150 Sending")
                                    try { ds.use { s -> f.inputStream().use { it.copyTo(s.getOutputStream()) } }; say("226 Done") } catch (_: Exception) { say("426 Transfer aborted") }
                                }
                            }
                            "STOR" -> {
                                val f = resolve(arg); val ds = data()
                                if (f == null || ds == null || f.isDirectory) say("550 Can't write file") else {
                                    say("150 Receiving")
                                    try { ds.use { s -> f.outputStream().use { o -> s.getInputStream().copyTo(o) } }; say("226 Done") } catch (_: Exception) { say("426 Transfer aborted") }
                                }
                            }
                            "SIZE" -> { val f = resolve(arg); if (f != null && f.isFile) say("213 ${f.length()}") else say("550 No such file") }
                            "DELE" -> { val f = resolve(arg); if (f != null && f.isFile && f.delete()) say("250 Deleted") else say("550 Can't delete") }
                            "MKD", "XMKD" -> { val f = resolve(arg); if (f != null && f.mkdirs()) say("257 \"${virt(f)}\" created") else say("550 Can't create folder") }
                            "RMD", "XRMD" -> { val f = resolve(arg); if (f != null && f.isDirectory && f != root.canonicalFile && f.delete()) say("250 Removed") else say("550 Can't remove (folder must be empty)") }
                            "RNFR" -> { rnfr = resolve(arg); if (rnfr?.exists() == true) say("350 Ready for RNTO") else say("550 No such file") }
                            "RNTO" -> { val to = resolve(arg); val from = rnfr; rnfr = null; if (from != null && to != null && !to.exists() && from.renameTo(to)) say("250 Renamed") else say("550 Rename failed") }
                            else -> say("502 Command not implemented")
                        }
                    }
                }
            } catch (_: Exception) {}
        }
    }
}
