package com.vaultgram

import android.content.Context
import androidx.compose.runtime.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID

val JSONObject.cid: String get() = optString("id")
val JSONObject.inTrash: Boolean get() = optBoolean("x")
val JSONObject.fav: Boolean get() = optBoolean("fv")
val JSONObject.inVault: Boolean get() = optBoolean("v")
val JSONObject.encrypted: Boolean get() = optBoolean("e")
/** user folder name, "" when none */
val JSONObject.cfolder: String get() = optString("cf")

private fun firstId(o: JSONObject) = o.optJSONArray("f")?.optString(0) ?: ""

/** The index of everything uploaded to Telegram, plus user folders. All writes are serialized. */
object Cloud {
    const val TRASH_DAYS = 30
    private const val DAY = 24L * 60 * 60 * 1000
    private val lock = Any()

    /** All entries. Assigns ids to legacy entries and purges trash older than 30 days. */
    fun entries(c: Context): List<JSONObject> = synchronized(lock) {
        val p = Prefs(c); val a = p.index; val keep = JSONArray()
        val now = System.currentTimeMillis(); var dirty = false
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if (!o.has("id")) { o.put("id", UUID.randomUUID().toString()); dirty = true }
            if (o.optBoolean("x")) {
                if (o.optLong("xt", 0L) == 0L) { o.put("xt", now); dirty = true }
                if (now - o.optLong("xt") > TRASH_DAYS * DAY) { dirty = true; continue }
            }
            keep.put(o)
        }
        if (dirty) p.index = keep
        (0 until keep.length()).map { keep.getJSONObject(it) }
    }

    fun add(c: Context, o: JSONObject) {
        synchronized(lock) {
            val p = Prefs(c)
            o.put("id", UUID.randomUUID().toString())
            p.index = p.index.put(o)
        }
    }

    fun edit(c: Context, ids: Set<String>, block: (JSONObject) -> Unit) {
        synchronized(lock) {
            val p = Prefs(c); val a = p.index
            for (i in 0 until a.length()) { val o = a.getJSONObject(i); if (o.optString("id") in ids) block(o) }
            p.index = a
        }
    }

    fun remove(c: Context, ids: Set<String>) {
        synchronized(lock) {
            val p = Prefs(c); val a = p.index; val keep = JSONArray()
            for (i in 0 until a.length()) { val o = a.getJSONObject(i); if (o.optString("id") !in ids) keep.put(o) }
            p.index = keep
        }
    }

    // ---- user folders: nested, stored as paths such as "Work/2025" ----
    const val MAX_DEPTH = 6
    fun leafOf(path: String) = path.substringAfterLast('/')
    fun parentOf(path: String) = path.substringBeforeLast('/', "")
    fun depthOf(path: String) = if (path.isEmpty()) 0 else path.count { it == '/' } + 1
    private fun validName(n: String) = n.isNotEmpty() && n.length <= 40 && '/' !in n
    private fun join(parent: String, name: String) = if (parent.isEmpty()) name else "$parent/$name"

    /** Parents first, then their children, each level sorted by name. */
    private val pathOrder = Comparator<String> { x, y ->
        val a = x.split('/'); val b = y.split('/')
        for (i in 0 until minOf(a.size, b.size)) { val r = a[i].compareTo(b[i], true); if (r != 0) return@Comparator r }
        a.size - b.size
    }

    private fun stored(c: Context): List<String> = Prefs(c).cfolders.let { a -> (0 until a.length()).map { a.getString(it) } }

    /** Every folder path, including parents that were never stored on their own. */
    fun folders(c: Context): List<String> {
        val out = HashMap<String, String>()
        for (raw in stored(c)) {
            val parts = raw.split('/').map { it.trim() }.filter { it.isNotEmpty() }
            for (k in 1..parts.size) { val p = parts.take(k).joinToString("/"); out.putIfAbsent(p.lowercase(), p) }
        }
        return out.values.sortedWith(pathOrder)
    }

    /** Direct sub-folders of [under] ("" = top level). */
    fun children(all: List<String>, under: String): List<String> = all.filter { parentOf(it) == under }

    /** [path] may be nested ("Work/2025"); the parent must already exist or is created with it. */
    fun addFolder(c: Context, path: String): Boolean = synchronized(lock) {
        val parts = path.split('/').map { it.trim() }
        if (parts.size > MAX_DEPTH || parts.any { !validName(it) }) return@synchronized false
        val clean = parts.joinToString("/")
        if (folders(c).any { it.equals(clean, true) }) return@synchronized false
        Prefs(c).cfolders = JSONArray(stored(c) + clean)
        true
    }

    /** Moves a folder (and everything below it) to [dest], and re-files the cloud entries inside. */
    private fun relocate(c: Context, old: String, dest: String): Boolean {
        if (dest == old) return true
        val all = folders(c)
        if (old !in all) return false
        if (dest.startsWith("$old/", true)) return false
        if (!dest.equals(old, true) && all.any { it.equals(dest, true) }) return false
        val deepest = all.filter { it.startsWith("$old/") }.maxOfOrNull { depthOf(it) - depthOf(old) } ?: 0
        if (depthOf(dest) + deepest > MAX_DEPTH) return false
        fun remap(p: String) = when { p == old -> dest; p.startsWith("$old/") -> dest + p.substring(old.length); else -> p }
        val p = Prefs(c)
        p.cfolders = JSONArray(all.map { remap(it) })
        val a = p.index
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i); val cf = o.optString("cf")
            if (cf.isNotEmpty() && remap(cf) != cf) o.put("cf", remap(cf))
        }
        p.index = a
        return true
    }

    fun renameFolder(c: Context, old: String, newName: String): Boolean = synchronized(lock) {
        val n = newName.trim()
        if (!validName(n)) false else relocate(c, old, join(parentOf(old), n))
    }

    /** [newParent] "" means top level. */
    fun moveFolder(c: Context, path: String, newParent: String): Boolean = synchronized(lock) {
        if (newParent == path || newParent.startsWith("$path/")) return@synchronized false
        if (newParent.isNotEmpty() && newParent !in folders(c)) return@synchronized false
        relocate(c, path, join(newParent, leafOf(path)))
    }

    /** Removes the folder and the folders inside it. Files are kept and move up to the parent folder. */
    fun deleteFolder(c: Context, path: String) {
        synchronized(lock) {
            val p = Prefs(c)
            val up = parentOf(path)
            p.cfolders = JSONArray(folders(c).filter { it != path && !it.startsWith("$path/") })
            val a = p.index
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i); val cf = o.optString("cf")
                if (cf == path || cf.startsWith("$path/")) { if (up.isEmpty()) o.remove("cf") else o.put("cf", up) }
            }
            p.index = a
        }
    }

    /** Only the name shown in Vaultgram changes. The first original name is kept in "on" so "free up space" still matches. */
    fun renameFile(c: Context, id: String, newName: String): Boolean {
        val n = newName.trim()
        if (n.isEmpty() || n.length > 120 || '/' in n) return false
        edit(c, setOf(id)) { if (!it.has("on")) it.put("on", it.optString("n")); it.put("n", n) }
        return true
    }

    // ---- disaster recovery ----
    /** Index + folders as JSON bytes; AES-GCM encrypted when an encryption passphrase is set. */
    fun exportBytes(c: Context): ByteArray {
        val p = Prefs(c)
        val raw = JSONObject().put("app", "vaultgram").put("v", 2).put("index", p.index).put("folders", p.cfolders)
            .toString().toByteArray()
        if (p.encPass.isBlank()) return raw
        val out = ByteArrayOutputStream()
        Crypto.encrypt(ByteArrayInputStream(raw), out, p.encPass)
        return out.toByteArray()
    }

    /** Merges an exported index. Returns number of new files, -1 invalid file, -2 passphrase needed. */
    fun importBytes(c: Context, data: ByteArray): Int {
        try {
            val p = Prefs(c)
            val raw = if (Crypto.isEncrypted(data)) {
                if (p.encPass.isBlank()) return -2
                ByteArrayOutputStream().also { Crypto.decrypt(ByteArrayInputStream(data), it, p.encPass) }.toByteArray()
            } else data
            val j = JSONObject(String(raw))
            if (j.optString("app") != "vaultgram") return -1
            return synchronized(lock) {
                val a = p.index; val have = HashSet<String>()
                for (i in 0 until a.length()) have += firstId(a.getJSONObject(i))
                val inc = j.optJSONArray("index") ?: JSONArray()
                var added = 0
                for (i in 0 until inc.length()) {
                    val o = inc.getJSONObject(i); val fid = firstId(o)
                    if (fid.isNotEmpty() && fid !in have && o.has("n") && o.has("s") && o.has("t")) {
                        o.put("id", UUID.randomUUID().toString()); a.put(o); have += fid; added++
                    }
                }
                p.index = a
                val fl = j.optJSONArray("folders")
                if (fl != null) for (i in 0 until fl.length()) addFolder(c, fl.optString(i))
                added
            }
        } catch (_: Exception) { return -1 }
    }
}

/** User-created local albums (name -> media keys). */
object Albums {
    fun all(c: Context): Map<String, Set<String>> {
        val o = Prefs(c).albums; val m = LinkedHashMap<String, Set<String>>()
        o.keys().forEach { n -> val a = o.optJSONArray(n) ?: JSONArray(); m[n] = (0 until a.length()).map { a.getString(it) }.toSet() }
        return m
    }

    private fun save(c: Context, m: Map<String, Set<String>>) {
        val o = JSONObject(); m.forEach { (n, s) -> o.put(n, JSONArray(s.toList())) }
        Prefs(c).albums = o
    }

    fun create(c: Context, name: String): Boolean {
        val n = name.trim(); val m = LinkedHashMap(all(c))
        if (n.isEmpty() || n.length > 40 || m.keys.any { it.equals(n, true) }) return false
        m[n] = emptySet(); save(c, m); return true
    }

    fun rename(c: Context, old: String, new: String): Boolean {
        val n = new.trim(); val m = all(c)
        if (n.isEmpty() || n.length > 40 || m.keys.any { it.equals(n, true) && it != old }) return false
        val out = LinkedHashMap<String, Set<String>>()
        m.forEach { (k, v) -> out[if (k == old) n else k] = v }
        save(c, out); return true
    }

    fun delete(c: Context, name: String) { save(c, all(c).filterKeys { it != name }) }

    fun add(c: Context, name: String, keys: Collection<String>) {
        val m = LinkedHashMap(all(c)); m[name] = (m[name] ?: emptySet()) + keys; save(c, m)
    }

    fun removeFrom(c: Context, name: String, keys: Collection<String>) {
        val m = LinkedHashMap(all(c)); m[name] = (m[name] ?: emptySet()) - keys.toSet(); save(c, m)
    }
}

object Favs {
    fun keys(c: Context): Set<String> = Prefs(c).set("fav")

    /** If every key is already a favourite they are all removed, otherwise all are added. */
    fun toggle(c: Context, keys: Collection<String>) {
        val cur = keys(c)
        Prefs(c).put("fav", if (cur.containsAll(keys)) cur - keys.toSet() else cur + keys)
    }
}

/** PIN gate for the private vault. Data protection comes from the encryption passphrase, not the PIN. */
object Vault {
    var open by mutableStateOf(false)
    fun hasPin(c: Context) = Prefs(c).pinHash.isNotEmpty()
    fun setPin(c: Context, pin: String) {
        val p = Prefs(c); val salt = Crypto.randomHex(16)
        p.pinSalt = salt; p.pinHash = Crypto.hashPin(pin, salt)
    }
    fun check(c: Context, pin: String): Boolean {
        val p = Prefs(c)
        return p.pinHash.isNotEmpty() && Crypto.same(Crypto.hashPin(pin, p.pinSalt), p.pinHash)
    }
}
