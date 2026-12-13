package com.forai.codepad

import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import org.json.JSONArray
import org.json.JSONObject

class RecentItem(val uri: String, val name: String, val time: Long)

/** Recently opened files and folders, newest first. */
object Recents {
    private const val FILES = "recent"
    private const val FOLDERS = "recent_folders"
    private const val MAX = 12

    private fun read(prefs: SharedPreferences, key: String): ArrayList<RecentItem> {
        val out = ArrayList<RecentItem>()
        try {
            val arr = JSONArray(prefs.getString(key, "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val u = o.optString("u")
                if (u.isNotEmpty()) out.add(RecentItem(u, o.optString("n", "file"), o.optLong("t", 0L)))
            }
        } catch (e: Exception) {
            // ignore a damaged list
        }
        return out
    }

    private fun write(prefs: SharedPreferences, key: String, list: List<RecentItem>) {
        val arr = JSONArray()
        for (r in list.take(MAX)) {
            val o = JSONObject()
            o.put("u", r.uri)
            o.put("n", r.name)
            o.put("t", r.time)
            arr.put(o)
        }
        prefs.edit().putString(key, arr.toString()).apply()
    }

    private fun add(prefs: SharedPreferences, key: String, uri: String, name: String) {
        val list = read(prefs, key)
        list.removeAll { it.uri == uri }
        list.add(0, RecentItem(uri, name, System.currentTimeMillis()))
        write(prefs, key, list)
    }

    private fun remove(prefs: SharedPreferences, key: String, uri: String) {
        val list = read(prefs, key)
        list.removeAll { it.uri == uri }
        write(prefs, key, list)
    }

    fun files(prefs: SharedPreferences): List<RecentItem> = read(prefs, FILES)
    fun folders(prefs: SharedPreferences): List<RecentItem> = read(prefs, FOLDERS)
    fun addFile(prefs: SharedPreferences, uri: String, name: String) = add(prefs, FILES, uri, name)
    fun addFolder(prefs: SharedPreferences, uri: String, name: String) = add(prefs, FOLDERS, uri, name)
    fun removeFile(prefs: SharedPreferences, uri: String) = remove(prefs, FILES, uri)
    fun removeFolder(prefs: SharedPreferences, uri: String) = remove(prefs, FOLDERS, uri)
    fun clearFiles(prefs: SharedPreferences) = prefs.edit().remove(FILES).apply()
    fun clearFolders(prefs: SharedPreferences) = prefs.edit().remove(FOLDERS).apply()

    fun ago(t: Long): String {
        if (t <= 0L) return ""
        val s = (System.currentTimeMillis() - t) / 1000
        return when {
            s < 60 -> "just now"
            s < 3600 -> (s / 60).toString() + " min ago"
            s < 86400 -> (s / 3600).toString() + " h ago"
            s < 7 * 86400 -> (s / 86400).toString() + " d ago"
            else -> (s / (7 * 86400)).toString() + " w ago"
        }
    }

    /** Human readable location, e.g. "Internal storage › Download › project". */
    fun prettyPath(uriStr: String, folder: Boolean): String {
        return try {
            val u = Uri.parse(uriStr)
            val id = if (folder) DocumentsContract.getTreeDocumentId(u) else DocumentsContract.getDocumentId(u)
            val vol = id.substringBefore(':')
            val path = id.substringAfter(':', "")
            val root = if (vol == "primary") "Internal storage" else vol
            val shown = if (folder) path else path.substringBeforeLast('/', "")
            if (shown.isEmpty()) root else root + " › " + shown.replace("/", " › ")
        } catch (e: Exception) {
            ""
        }
    }
}
