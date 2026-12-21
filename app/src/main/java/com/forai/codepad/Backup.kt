package com.forai.codepad

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

// ---------------------------------------------------------------------------------------------------------------
// What CodePad stores that the person created: settings, installed plugins, and unsaved text (drafts).
// Caches and anything that can be rebuilt (recent lists, open-tab positions) are left out.
// ---------------------------------------------------------------------------------------------------------------

class PluginEntry(val id: String, val json: String, val enabled: Boolean)

class DraftEntry(val id: String, val name: String, val text: String, val modified: Long)

/** Which parts of the data a backup, export or restore touches. */
class Parts(val settings: Boolean, val plugins: Boolean, val drafts: Boolean)

/** Data read from the app. A null part was not asked for. */
class Snapshot(val settings: String?, val plugins: List<PluginEntry>?, val drafts: List<DraftEntry>?)

class Counts(val plugins: Int, val drafts: Int, val draftBytes: Long)

/** A problem with a file the person picked. The message is shown as it is. */
class ImportError(message: String) : Exception(message)

class WrongPasswordException : Exception("Wrong password")

class CancelledException : Exception("Cancelled")

object BackupData {
    private val SAFE_ID = Regex("^[A-Za-z0-9_-]{1,64}$")

    class DraftRef(val id: String, val name: String, val file: File)

    fun isSafeId(id: String): Boolean = SAFE_ID.matches(id)

    /** Unsaved text kept by the editor's session store. Throws if the session file is unreadable (e.g. being written). */
    fun draftRefs(ctx: Context): List<DraftRef> {
        val sf = File(ctx.filesDir, "session.json")
        if (!sf.exists()) return emptyList()
        val root = JSONObject(sf.readText(Charsets.UTF_8))
        val arr = root.optJSONArray("docs") ?: return emptyList()
        val out = ArrayList<DraftRef>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (!o.optBoolean("draft", false)) continue
            val id = o.optString("id", "")
            if (!isSafeId(id)) continue
            val f = File(File(ctx.filesDir, "drafts"), "$id.txt")
            if (f.exists()) out.add(DraftRef(id, o.optString("name", "Untitled"), f))
        }
        return out
    }

    fun counts(ctx: Context): Counts {
        val mgr = PluginManager(ctx)
        mgr.reload()
        val refs = try {
            draftRefs(ctx)
        } catch (e: Exception) {
            emptyList()
        }
        var bytes = 0L
        for (r in refs) bytes += r.file.length()
        return Counts(mgr.plugins.size, refs.size, bytes)
    }

    fun collect(ctx: Context, parts: Parts): Snapshot {
        val settings = if (parts.settings) AppSettings(ctx).exportJson() else null
        var plugins: List<PluginEntry>? = null
        if (parts.plugins) {
            val mgr = PluginManager(ctx)
            mgr.reload()
            plugins = mgr.plugins.map { PluginEntry(it.id, it.json, mgr.isEnabled(it.id)) }
        }
        var drafts: List<DraftEntry>? = null
        if (parts.drafts) {
            drafts = draftRefs(ctx).map { DraftEntry(it.id, it.name, it.file.readText(Charsets.UTF_8), it.file.lastModified()) }
        }
        return Snapshot(settings, plugins, drafts)
    }

    fun sha256(text: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return d.joinToString("") { "%02x".format(it) }
    }
}

// ---------------------------------------------------------------------------------------------------------------
// The backup file
// ---------------------------------------------------------------------------------------------------------------

object BackupFormat {
    const val FORMAT = "codepad-backup"
    const val VERSION = 1
    const val APP_ID = "com.forai.codepad"
    private const val CRYPT_VERSION = 1
    private val MAGIC = byteArrayOf(0x43, 0x50, 0x42, 0x4B) // "CPBK"
    private const val ITERATIONS = 120_000

    /** The file content without any time or version stamp (so two backups of the same data compare equal). */
    fun body(snap: Snapshot): JSONObject {
        val o = JSONObject()
        o.put("format", FORMAT)
        o.put("formatVersion", VERSION)
        o.put("app", "CodePad")
        o.put("appId", APP_ID)
        val s = snap.settings
        if (s != null) o.put("settings", JSONObject(s))
        val pl = snap.plugins
        if (pl != null) {
            val a = JSONArray()
            for (p in pl) {
                val e = JSONObject()
                e.put("id", p.id)
                e.put("enabled", p.enabled)
                e.put("manifest", p.json)
                a.put(e)
            }
            o.put("plugins", a)
        }
        val dr = snap.drafts
        if (dr != null) {
            val a = JSONArray()
            for (d in dr) {
                val e = JSONObject()
                e.put("id", d.id)
                e.put("name", d.name)
                e.put("modified", d.modified)
                e.put("text", d.text)
                a.put(e)
            }
            o.put("drafts", a)
        }
        return o
    }

    fun appVersion(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }

    private fun iso(ms: Long): String {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(Date(ms))
    }

    /** Adds the version stamps and returns the finished file text. */
    fun stamp(ctx: Context, body: JSONObject, nowMs: Long): String {
        body.put("appVersion", appVersion(ctx))
        body.put("exportedAt", iso(nowMs))
        body.put("exportedAtMs", nowMs)
        return body.toString(2)
    }

    fun fileName(kind: String, ext: String, ms: Long): String =
        "codepad-" + kind + "-" + SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date(ms)) + "." + ext

    // ------------------------------------------------------------------ password protection (AES-256-GCM)

    private fun key(password: CharArray, salt: ByteArray): SecretKeySpec {
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val raw = f.generateSecret(PBEKeySpec(password, salt, ITERATIONS, 256)).encoded
        return SecretKeySpec(raw, "AES")
    }

    fun isEncrypted(b: ByteArray): Boolean {
        if (b.size < 5 + 16 + 12 + 16) return false
        for (i in MAGIC.indices) if (b[i] != MAGIC[i]) return false
        return true
    }

    fun encrypt(plain: ByteArray, password: CharArray): ByteArray {
        val rnd = SecureRandom()
        val salt = ByteArray(16)
        val iv = ByteArray(12)
        rnd.nextBytes(salt)
        rnd.nextBytes(iv)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv))
        val ct = c.doFinal(plain)
        return MAGIC + byteArrayOf(CRYPT_VERSION.toByte()) + salt + iv + ct
    }

    /** Throws [WrongPasswordException] when the password is wrong (or the file was changed). */
    fun decrypt(data: ByteArray, password: CharArray): ByteArray {
        if (!isEncrypted(data)) throw ImportError("The file is damaged.")
        if (data[4].toInt() != CRYPT_VERSION) throw ImportError("This file is from a newer version. Update the app.")
        val salt = data.copyOfRange(5, 21)
        val iv = data.copyOfRange(21, 33)
        val ct = data.copyOfRange(33, data.size)
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv))
            return c.doFinal(ct)
        } catch (e: AEADBadTagException) {
            throw WrongPasswordException()
        }
    }

    // ------------------------------------------------------------------ reading a backup

    class Parsed(
        val legacy: Boolean,
        val settingsJson: String?,
        val settingsValues: Int,
        val plugins: List<PluginEntry>?,
        val invalidPlugins: Int,
        val drafts: List<DraftEntry>?,
        val exportedAtMs: Long
    )

    /** Checks that [text] is a CodePad backup (or an old settings-only file) and reads it. Changes nothing. */
    fun parse(text: String): Parsed {
        val o: JSONObject = try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw ImportError("The file is damaged or is not a backup.")
        }
        val fmt = o.optString("format", "")
        if (fmt.isEmpty()) {
            if (o.optString("app", "") == "CodePad") {
                val n = try {
                    AppSettings.countKnown(text)
                } catch (e: Exception) {
                    0
                }
                if (n == 0) throw ImportError("This file has no CodePad settings in it.")
                return Parsed(true, text, n, null, 0, null, 0L)
            }
            throw ImportError("This looks like a different app's backup.")
        }
        if (fmt != FORMAT || o.optString("appId", APP_ID) != APP_ID) throw ImportError("This looks like a different app's backup.")
        val ver = o.optInt("formatVersion", 0)
        if (ver > VERSION) throw ImportError("This file is from a newer version. Update the app.")
        if (ver < 1) throw ImportError("The file is damaged.")
        try {
            var settings: String? = null
            var values = 0
            val so = o.optJSONObject("settings")
            if (so != null) {
                values = AppSettings.countKnown(so.toString())
                if (values > 0) settings = so.toString()
            }

            var plugins: List<PluginEntry>? = null
            var invalid = 0
            val pa = o.optJSONArray("plugins")
            if (pa != null) {
                val list = ArrayList<PluginEntry>()
                for (i in 0 until pa.length()) {
                    val e = pa.optJSONObject(i)
                    if (e == null) {
                        invalid++
                        continue
                    }
                    val manifest = e.optString("manifest", "")
                    try {
                        val p = PluginParser.parse(manifest)
                        if (list.none { it.id == p.id }) list.add(PluginEntry(p.id, manifest, e.optBoolean("enabled", true)))
                    } catch (ex: Exception) {
                        invalid++
                    }
                }
                plugins = list
            }

            var drafts: List<DraftEntry>? = null
            val da = o.optJSONArray("drafts")
            if (da != null) {
                val list = ArrayList<DraftEntry>()
                for (i in 0 until da.length()) {
                    val e = da.optJSONObject(i) ?: continue
                    var id = e.optString("id", "")
                    if (!BackupData.isSafeId(id) || list.any { it.id == id }) id = UUID.randomUUID().toString()
                    list.add(DraftEntry(id, e.optString("name", "Untitled").take(120), e.optString("text", ""), e.optLong("modified", 0L)))
                }
                drafts = list
            }
            return Parsed(false, settings, values, plugins, invalid, drafts, o.optLong("exportedAtMs", 0L))
        } catch (e: JSONException) {
            throw ImportError("The file is damaged.")
        }
    }

    // ------------------------------------------------------------------ readable export

    private fun safeFileName(n: String): String {
        val s = n.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().take(80)
        return if (s.isEmpty() || s == "." || s == "..") "file" else s
    }

    /** A zip with plain files: settings.json, plugins/<id>.json, unsaved/<name>. For people, not for restoring. */
    fun writeReadableZip(snap: Snapshot, out: OutputStream, cancel: AtomicBoolean, progress: (Int, Int) -> Unit) {
        val total = (if (snap.settings != null) 1 else 0) + (snap.plugins?.size ?: 0) + (snap.drafts?.size ?: 0)
        var done = 0
        val zip = ZipOutputStream(out)
        val used = HashSet<String>()

        fun put(name: String, text: String, time: Long) {
            if (cancel.get()) throw CancelledException()
            val e = ZipEntry(name)
            if (time > 0L) e.time = time
            zip.putNextEntry(e)
            zip.write(text.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            done++
            progress(done, total)
        }

        progress(0, total)
        snap.settings?.let { put("settings.json", it, 0L) }
        snap.plugins?.let { list -> for (p in list) put("plugins/" + safeFileName(p.id) + ".json", p.json, 0L) }
        snap.drafts?.let { list ->
            for (d in list) {
                var base = safeFileName(d.name)
                if (!base.contains('.')) base += ".txt"
                var name = base
                var n = 2
                while (!used.add(name)) {
                    name = base.substringBeforeLast('.') + " (" + n + ")" + (if (base.contains('.')) "." + base.substringAfterLast('.') else "")
                    n++
                }
                put("unsaved/$name", d.text, d.modified)
            }
        }
        zip.finish()
        zip.flush()
    }

    // ------------------------------------------------------------------ small helpers for the screens

    fun sizeText(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> (bytes / 1024L).toString() + " KB"
        else -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
    }

    private fun dayNumber(ms: Long): Long = (ms + TimeZone.getDefault().getOffset(ms)) / 86_400_000L

    /** "today, 15:30", "yesterday, 15:30" or "12 Dec 2026, 15:30". */
    fun whenText(ms: Long): String {
        val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
        val diff = dayNumber(System.currentTimeMillis()) - dayNumber(ms)
        return when (diff) {
            0L -> "today, $time"
            1L -> "yesterday, $time"
            else -> SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(ms))
        }
    }

    /** Subtitle for Settings: when the last backup (manual or automatic) was made. */
    fun lastBackupText(ctx: Context): String {
        val t = ctx.getSharedPreferences("codepad", Context.MODE_PRIVATE).getLong("bk_last", 0L)
        return if (t <= 0L) "No backup yet" else "Last backup: " + whenText(t)
    }

    fun markBackupDone(ctx: Context) {
        ctx.getSharedPreferences("codepad", Context.MODE_PRIVATE).edit().putLong("bk_last", System.currentTimeMillis()).apply()
    }
}

// ---------------------------------------------------------------------------------------------------------------
// Restoring
// ---------------------------------------------------------------------------------------------------------------

/** What a restore would do, worked out before anything changes. */
class Plan(
    val replace: Boolean,
    val applySettings: Boolean,
    val settingsValues: Int,
    val clearPlugins: Boolean,
    val pluginsToInstall: List<PluginEntry>,
    val pluginsSkipped: Int,
    val pluginsRemoved: Int,
    val pluginsInvalid: Int,
    val draftsToAdd: List<DraftEntry>,
    val draftsSkipped: Int
) {
    val itemCount: Int get() = (if (applySettings) 1 else 0) + pluginsToInstall.size + draftsToAdd.size

    private fun plural(n: Int, one: String, many: String): String = if (n == 1) "$n $one" else "$n $many"

    /** Short lines for the preview: + added, = skipped, ! warning. */
    fun lines(): List<String> {
        val out = ArrayList<String>()
        if (applySettings) out.add("+ Restores settings (" + plural(settingsValues, "value", "values") + ")")
        if (pluginsToInstall.isNotEmpty()) {
            out.add("+ " + (if (replace) "Installs " else "Adds ") + plural(pluginsToInstall.size, "plugin", "plugins"))
        }
        if (pluginsSkipped > 0) out.add("= Skips " + plural(pluginsSkipped, "plugin", "plugins") + " you already have")
        if (pluginsRemoved > 0) out.add("! Removes " + plural(pluginsRemoved, "plugin", "plugins") + " that are not in the backup")
        if (pluginsInvalid > 0) out.add("! " + plural(pluginsInvalid, "plugin in the file is", "plugins in the file are") + " not valid and skipped")
        if (draftsToAdd.isNotEmpty()) out.add("+ Opens " + plural(draftsToAdd.size, "unsaved file", "unsaved files") + " in new tabs")
        if (draftsSkipped > 0) out.add("= Skips " + plural(draftsSkipped, "unsaved file", "unsaved files") + " you already have")
        if (out.isEmpty()) out.add("= Nothing to restore")
        return out
    }
}

/** The current state of the app, read once so the preview can be recalculated quickly. */
class ImportSession(ctx: Context, val parsed: BackupFormat.Parsed) {
    val existingPlugins: Map<String, String>
    private val existingDraftIds: Set<String>
    private val existingDraftHashes: Set<String>

    init {
        val mgr = PluginManager(ctx)
        mgr.reload()
        existingPlugins = mgr.plugins.associate { it.id to it.json }
        val ids = HashSet<String>()
        val hashes = HashSet<String>()
        val refs = try {
            BackupData.draftRefs(ctx)
        } catch (e: Exception) {
            emptyList()
        }
        for (r in refs) {
            ids.add(r.id)
            hashes.add(BackupData.sha256(r.file.readText(Charsets.UTF_8)))
        }
        for (p in IncomingDrafts.pending(ctx)) {
            ids.add(p.id)
            hashes.add(BackupData.sha256(p.text))
        }
        existingDraftIds = ids
        existingDraftHashes = hashes
    }

    fun plan(replace: Boolean, parts: Parts): Plan {
        val p = parsed
        val applySettings = parts.settings && p.settingsJson != null
        val install = ArrayList<PluginEntry>()
        var skipped = 0
        var removed = 0
        var clear = false
        val pl = p.plugins
        if (parts.plugins && pl != null) {
            if (replace) {
                clear = true
                install.addAll(pl)
                removed = existingPlugins.keys.count { id -> pl.none { it.id == id } }
            } else {
                for (e in pl) {
                    if (existingPlugins.containsKey(e.id)) skipped++ else install.add(e)
                }
            }
        }
        val add = ArrayList<DraftEntry>()
        var dskip = 0
        val dr = p.drafts
        if (parts.drafts && dr != null) {
            val seen = HashSet<String>()
            for (d in dr) {
                val h = BackupData.sha256(d.text)
                if (d.id in existingDraftIds || h in existingDraftHashes || !seen.add(h)) dskip++ else add.add(d)
            }
        }
        return Plan(
            replace, applySettings, p.settingsValues, clear, install, skipped, removed,
            if (parts.plugins) p.invalidPlugins else 0, add, dskip
        )
    }
}

/** Unsaved files from a restore wait here until the editor opens them as new tabs. */
object IncomingDrafts {
    private fun dir(ctx: Context) = File(ctx.filesDir, "incoming")

    private fun readIndex(d: File): JSONArray = try {
        JSONArray(File(d, "index.json").readText(Charsets.UTF_8))
    } catch (e: Exception) {
        JSONArray()
    }

    @Synchronized
    fun add(ctx: Context, list: List<DraftEntry>) {
        if (list.isEmpty()) return
        val d = dir(ctx)
        d.mkdirs()
        val idx = readIndex(d)
        for (e in list) {
            File(d, e.id + ".txt").writeText(e.text, Charsets.UTF_8)
            val o = JSONObject()
            o.put("id", e.id)
            o.put("name", e.name)
            idx.put(o)
        }
        File(d, "index.json").writeText(idx.toString(), Charsets.UTF_8)
    }

    /** What is waiting (name and text). Nothing is deleted: call [clear] after the tabs are saved. */
    @Synchronized
    fun pending(ctx: Context): List<DraftEntry> {
        val d = dir(ctx)
        val idx = readIndex(d)
        val out = ArrayList<DraftEntry>()
        for (i in 0 until idx.length()) {
            val o = idx.optJSONObject(i) ?: continue
            val id = o.optString("id", "")
            if (!BackupData.isSafeId(id)) continue
            val f = File(d, "$id.txt")
            if (!f.exists()) continue
            out.add(DraftEntry(id, o.optString("name", "Untitled"), f.readText(Charsets.UTF_8), f.lastModified()))
        }
        return out
    }

    @Synchronized
    fun clear(ctx: Context) {
        dir(ctx).deleteRecursively()
    }

    @Synchronized
    fun remove(ctx: Context, ids: List<String>) {
        if (ids.isEmpty()) return
        val d = dir(ctx)
        val idx = readIndex(d)
        val keep = JSONArray()
        for (i in 0 until idx.length()) {
            val o = idx.optJSONObject(i) ?: continue
            if (o.optString("id", "") !in ids) keep.put(o)
        }
        for (id in ids) if (BackupData.isSafeId(id)) File(d, "$id.txt").delete()
        if (keep.length() == 0) d.deleteRecursively() else File(d, "index.json").writeText(keep.toString(), Charsets.UTF_8)
    }
}

object Restorer {

    class Undo(val snapshot: String, val addedDraftIds: List<String>)

    private fun clearPluginFiles(ctx: Context) {
        File(ctx.filesDir, "plugins").listFiles()?.forEach { if (it.name.endsWith(".json")) it.delete() }
    }

    private fun writeSafetyCopy(ctx: Context) {
        val dir = File(ctx.filesDir, "safety")
        dir.mkdirs()
        val now = System.currentTimeMillis()
        val text = BackupFormat.stamp(ctx, BackupFormat.body(BackupData.collect(ctx, Parts(true, true, true))), now)
        File(dir, BackupFormat.fileName("safety", "json", now)).writeText(text, Charsets.UTF_8)
        val old = (dir.listFiles() ?: emptyArray()).sortedByDescending { it.name }.drop(3)
        for (f in old) f.delete()
    }

    /**
     * Applies [plan]. All or nothing: if anything fails the old state is put back and the error is thrown.
     * Open tabs are never removed; unsaved files are only added.
     */
    fun apply(ctx: Context, parsed: BackupFormat.Parsed, plan: Plan): Undo {
        val now = System.currentTimeMillis()
        val before = BackupFormat.stamp(ctx, BackupFormat.body(BackupData.collect(ctx, Parts(true, true, false))), now)
        if (plan.replace) writeSafetyCopy(ctx)
        val added = ArrayList<String>()
        try {
            val sj = parsed.settingsJson
            if (plan.applySettings && sj != null) AppSettings(ctx).importJson(sj)
            if (plan.clearPlugins || plan.pluginsToInstall.isNotEmpty()) {
                if (plan.clearPlugins) clearPluginFiles(ctx)
                val mgr = PluginManager(ctx)
                for (e in plan.pluginsToInstall) {
                    mgr.install(e.json)
                    mgr.setEnabled(e.id, e.enabled)
                }
            }
            if (plan.draftsToAdd.isNotEmpty()) {
                for (d in plan.draftsToAdd) added.add(d.id)
                IncomingDrafts.add(ctx, plan.draftsToAdd)
            }
        } catch (t: Throwable) {
            try {
                undo(ctx, Undo(before, added))
            } catch (e2: Throwable) {
                // nothing more we can do
            }
            throw t
        }
        return Undo(before, added)
    }

    /** Puts settings and plugins back as they were before [apply], and drops unsaved files that were not opened yet. */
    fun undo(ctx: Context, u: Undo) {
        val p = BackupFormat.parse(u.snapshot)
        val cfg = AppSettings(ctx)
        cfg.resetAll()
        p.settingsJson?.let { cfg.importJson(it) }
        clearPluginFiles(ctx)
        val mgr = PluginManager(ctx)
        val keep = p.plugins ?: emptyList()
        for (e in keep) mgr.install(e.json)
        val disabled = HashSet<String>()
        for (e in keep) if (!e.enabled) disabled.add(e.id)
        ctx.getSharedPreferences("codepad", Context.MODE_PRIVATE).edit().putStringSet("plugins_disabled", disabled).apply()
        IncomingDrafts.remove(ctx, u.addedDraftIds)
    }
}

// ---------------------------------------------------------------------------------------------------------------
// Automatic backups. They run when CodePad is opened (no background service, so no battery use and no
// notification): once a day or a week, into a folder the person picked, keeping the newest few files.
// ---------------------------------------------------------------------------------------------------------------

object AutoBackup {
    const val OFF = "off"
    const val DAILY = "daily"
    const val WEEKLY = "weekly"
    const val DEFAULT_KEEP = 5
    private const val PREFIX = "codepad-auto-backup-"

    enum class Outcome { SKIPPED, SAVED, UNCHANGED, FAILED }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("codepad", Context.MODE_PRIVATE)

    fun mode(ctx: Context): String = prefs(ctx).getString("ab_mode", OFF) ?: OFF

    fun folder(ctx: Context): String? = prefs(ctx).getString("ab_folder", null)

    fun keep(ctx: Context): Int = prefs(ctx).getInt("ab_keep", DEFAULT_KEEP).coerceIn(1, 30)

    fun lastSaved(ctx: Context): Long = prefs(ctx).getLong("ab_last", 0L)

    fun lastError(ctx: Context): String? = prefs(ctx).getString("ab_error", null)

    fun setMode(ctx: Context, mode: String) {
        // a new schedule is checked right away on the next run
        prefs(ctx).edit().putString("ab_mode", mode).putLong("ab_checked", 0L).putLong("ab_try", 0L).apply()
    }

    fun setFolder(ctx: Context, uri: String) {
        prefs(ctx).edit().putString("ab_folder", uri).putLong("ab_checked", 0L).putLong("ab_try", 0L).remove("ab_error").apply()
    }

    fun setKeep(ctx: Context, n: Int) {
        prefs(ctx).edit().putInt("ab_keep", n.coerceIn(1, 30)).apply()
    }

    /** Run off the main thread. Does nothing unless a backup is due. */
    @Synchronized
    fun runIfDue(ctx: Context): Outcome {
        val p = prefs(ctx)
        val mode = mode(ctx)
        val folder = folder(ctx)
        if (mode == OFF || folder == null) return Outcome.SKIPPED
        val now = System.currentTimeMillis()
        val period = if (mode == DAILY) 24L * 3600_000L else 7L * 24L * 3600_000L
        if (now - p.getLong("ab_checked", 0L) < period) return Outcome.SKIPPED
        // after a failure, try again at most once an hour
        if (p.getString("ab_error", null) != null && now - p.getLong("ab_try", 0L) < 3600_000L) return Outcome.SKIPPED
        p.edit().putLong("ab_try", now).apply()
        try {
            val body = BackupFormat.body(BackupData.collect(ctx, Parts(true, true, true)))
            val hash = BackupData.sha256(body.toString())
            if (hash == p.getString("ab_hash", null)) {
                p.edit().putLong("ab_checked", now).remove("ab_error").apply()
                return Outcome.UNCHANGED
            }
            val text = BackupFormat.stamp(ctx, body, now)
            val tree = Uri.parse(folder)
            writeToFolder(ctx, tree, BackupFormat.fileName("auto-backup", "json", now), text)
            prune(ctx, tree)
            p.edit().putLong("ab_checked", now).putLong("ab_last", now).putLong("bk_last", now)
                .putString("ab_hash", hash).remove("ab_error").apply()
            return Outcome.SAVED
        } catch (t: Throwable) {
            val msg = if (t is SecurityException) "CodePad can no longer write to the backup folder. Choose it again."
            else "The backup could not be saved. Check the backup folder."
            p.edit().putString("ab_error", msg).apply()
            return Outcome.FAILED
        }
    }

    private fun parentUri(tree: Uri): Uri =
        DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    private fun writeToFolder(ctx: Context, tree: Uri, name: String, text: String) {
        val cr = ctx.contentResolver
        val doc = DocumentsContract.createDocument(cr, parentUri(tree), "application/json", name)
            ?: throw IOException("Cannot create the backup file")
        val out = cr.openOutputStream(doc, "wt") ?: throw IOException("Cannot write the backup file")
        out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }

    /** Keeps the newest [keep] automatic backups in the folder and deletes older ones. */
    private fun prune(ctx: Context, tree: Uri) {
        val cr = ctx.contentResolver
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val found = ArrayList<Pair<String, String>>() // display name, document id
        cr.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val name = c.getString(1)
                if (id != null && name != null && name.startsWith(PREFIX) && name.endsWith(".json")) found.add(Pair(name, id))
            }
        }
        val old = found.sortedByDescending { it.first }.drop(keep(ctx))
        for (f in old) {
            try {
                DocumentsContract.deleteDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, f.second))
            } catch (e: Exception) {
                // an old file that cannot be deleted is not worth failing the backup for
            }
        }
    }
}
