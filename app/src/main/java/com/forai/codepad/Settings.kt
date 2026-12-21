package com.forai.codepad

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** One auto-close rule: typing [open] inserts [close] after it. Both may be several characters. */
class PairDef(val open: String, val close: String)

class AppSettings(ctx: Context) {
    val prefs: SharedPreferences = ctx.getSharedPreferences("codepad", Context.MODE_PRIVATE)

    companion object {
        /** 14 sp is the 100% zoom size. */
        const val BASE_FONT = 14f

        val DEFAULT_PAIRS: List<PairDef> = listOf(
            PairDef("(", ")"),
            PairDef("[", "]"),
            PairDef("{", "}"),
            PairDef("\"", "\""),
            PairDef("'", "'"),
            PairDef("`", "`")
        )

        /** Names of the values in a settings JSON file (see exportJson). */
        private val JSON_KEYS = listOf(
            "theme", "fontSize", "startZoom", "zoomStep", "wordWrap", "lineNumbers", "autoIndent", "tabSize", "useSpaces",
            "autoSaveOnExit", "autoClose", "bracketMatching", "indentGuides", "showWhitespace", "smoothCaret",
            "smoothSelection", "smartBackspace", "trimTrailingOnSave", "finalNewlineOnSave", "autoClosePairs"
        )

        /** How many values in [json] are settings CodePad recognises. Changes nothing. */
        fun countKnown(json: String): Int {
            val o = JSONObject(json)
            var n = 0
            for (k in JSON_KEYS) if (o.has(k)) n++
            return n
        }

        private val KEYS = listOf(
            "theme", "font", "startzoom", "zoomstep", "wrap", "lines", "indent", "tabsize", "spaces", "autosave",
            "autoclose", "bracket", "guides", "trim", "finalnl", "pairs", "ws", "pairbs", "smoothcaret", "smoothsel"
        )
    }

    var theme: String?
        get() = prefs.getString("theme", null)
        set(v) {
            if (v == null) prefs.edit().remove("theme").apply() else prefs.edit().putString("theme", v).apply()
        }

    /** Zoom a file starts at, in percent (10-500). Old installs get their former font size as a percentage. */
    var startZoom: Int
        get() = if (prefs.contains("startzoom")) prefs.getInt("startzoom", 100).coerceIn(10, 500)
        else Math.round(prefs.getFloat("font", BASE_FONT) / BASE_FONT * 100f).coerceIn(10, 500)
        set(v) = prefs.edit().putInt("startzoom", v.coerceIn(10, 500)).apply()

    /** How much the zoom buttons change the zoom per tap, in percent. */
    var zoomStep: Int
        get() = prefs.getInt("zoomstep", 10).coerceIn(1, 100)
        set(v) = prefs.edit().putInt("zoomstep", v.coerceIn(1, 100)).apply()

    var font: Float
        get() = BASE_FONT * startZoom / 100f
        set(v) {
            startZoom = Math.round(v / BASE_FONT * 100f)
        }

    var wrap: Boolean
        get() = prefs.getBoolean("wrap", true)
        set(v) = prefs.edit().putBoolean("wrap", v).apply()

    var lines: Boolean
        get() = prefs.getBoolean("lines", true)
        set(v) = prefs.edit().putBoolean("lines", v).apply()

    var autoIndent: Boolean
        get() = prefs.getBoolean("indent", true)
        set(v) = prefs.edit().putBoolean("indent", v).apply()

    var tabSize: Int
        get() = prefs.getInt("tabsize", 4)
        set(v) = prefs.edit().putInt("tabsize", v).apply()

    var spaces: Boolean
        get() = prefs.getBoolean("spaces", true)
        set(v) = prefs.edit().putBoolean("spaces", v).apply()

    var autosave: Boolean
        get() = prefs.getBoolean("autosave", false)
        set(v) = prefs.edit().putBoolean("autosave", v).apply()

    var autoClose: Boolean
        get() = prefs.getBoolean("autoclose", true)
        set(v) = prefs.edit().putBoolean("autoclose", v).apply()

    var bracketMatch: Boolean
        get() = prefs.getBoolean("bracket", true)
        set(v) = prefs.edit().putBoolean("bracket", v).apply()

    var guides: Boolean
        get() = prefs.getBoolean("guides", true)
        set(v) = prefs.edit().putBoolean("guides", v).apply()

    var showWhitespace: Boolean
        get() = prefs.getBoolean("ws", false)
        set(v) = prefs.edit().putBoolean("ws", v).apply()

    var pairBackspace: Boolean
        get() = prefs.getBoolean("pairbs", true)
        set(v) = prefs.edit().putBoolean("pairbs", v).apply()

    var smoothCaret: Boolean
        get() = prefs.getBoolean("smoothcaret", false)
        set(v) = prefs.edit().putBoolean("smoothcaret", v).apply()

    var smoothSelection: Boolean
        get() = prefs.getBoolean("smoothsel", false)
        set(v) = prefs.edit().putBoolean("smoothsel", v).apply()

    var trimOnSave: Boolean
        get() = prefs.getBoolean("trim", false)
        set(v) = prefs.edit().putBoolean("trim", v).apply()

    var finalNewline: Boolean
        get() = prefs.getBoolean("finalnl", false)
        set(v) = prefs.edit().putBoolean("finalnl", v).apply()

    var pairs: List<PairDef>
        get() {
            val raw = prefs.getString("pairs", null) ?: return DEFAULT_PAIRS
            return try {
                parsePairs(JSONArray(raw))
            } catch (e: Exception) {
                DEFAULT_PAIRS
            }
        }
        set(v) = prefs.edit().putString("pairs", pairsToJson(v).toString()).apply()

    private fun pairsToJson(list: List<PairDef>): JSONArray {
        val arr = JSONArray()
        for (p in list) {
            val o = JSONObject()
            o.put("trigger", p.open)
            o.put("completion", p.close)
            arr.put(o)
        }
        return arr
    }

    private fun parsePairs(arr: JSONArray): List<PairDef> {
        val out = ArrayList<PairDef>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val t = o.optString("trigger", "")
            val c = o.optString("completion", "")
            if (t.isNotEmpty() && c.isNotEmpty() && out.none { it.open == t }) out.add(PairDef(t, c))
        }
        return out
    }

    /** All preferences as pretty JSON (recent-files list and open tabs are not included). */
    fun exportJson(): String {
        val o = JSONObject()
        o.put("app", "CodePad")
        o.put("version", 1)
        theme?.let { o.put("theme", it) }
        o.put("fontSize", font.toDouble())
        o.put("startZoom", startZoom)
        o.put("zoomStep", zoomStep)
        o.put("wordWrap", wrap)
        o.put("lineNumbers", lines)
        o.put("autoIndent", autoIndent)
        o.put("tabSize", tabSize)
        o.put("useSpaces", spaces)
        o.put("autoSaveOnExit", autosave)
        o.put("autoClose", autoClose)
        o.put("bracketMatching", bracketMatch)
        o.put("indentGuides", guides)
        o.put("showWhitespace", showWhitespace)
        o.put("smoothCaret", smoothCaret)
        o.put("smoothSelection", smoothSelection)
        o.put("smartBackspace", pairBackspace)
        o.put("trimTrailingOnSave", trimOnSave)
        o.put("finalNewlineOnSave", finalNewline)
        o.put("autoClosePairs", pairsToJson(pairs))
        return o.toString(2)
    }

    /** Applies every recognised key found in [json]. Returns how many settings were applied. */
    fun importJson(json: String): Int {
        val o = JSONObject(json)
        var n = 0
        if (o.has("theme") && Themes.byName(o.optString("theme")) != null) { theme = o.getString("theme"); n++ }
        if (o.has("fontSize")) { font = o.getDouble("fontSize").toFloat().coerceIn(1.4f, 70f); n++ }
        if (o.has("startZoom")) { startZoom = o.getInt("startZoom"); n++ }
        if (o.has("zoomStep")) { zoomStep = o.getInt("zoomStep"); n++ }
        if (o.has("wordWrap")) { wrap = o.getBoolean("wordWrap"); n++ }
        if (o.has("lineNumbers")) { lines = o.getBoolean("lineNumbers"); n++ }
        if (o.has("autoIndent")) { autoIndent = o.getBoolean("autoIndent"); n++ }
        if (o.has("tabSize")) { tabSize = o.getInt("tabSize").coerceIn(1, 16); n++ }
        if (o.has("useSpaces")) { spaces = o.getBoolean("useSpaces"); n++ }
        if (o.has("autoSaveOnExit")) { autosave = o.getBoolean("autoSaveOnExit"); n++ }
        if (o.has("autoClose")) { autoClose = o.getBoolean("autoClose"); n++ }
        if (o.has("bracketMatching")) { bracketMatch = o.getBoolean("bracketMatching"); n++ }
        if (o.has("indentGuides")) { guides = o.getBoolean("indentGuides"); n++ }
        if (o.has("showWhitespace")) { showWhitespace = o.getBoolean("showWhitespace"); n++ }
        if (o.has("smoothCaret")) { smoothCaret = o.getBoolean("smoothCaret"); n++ }
        if (o.has("smoothSelection")) { smoothSelection = o.getBoolean("smoothSelection"); n++ }
        if (o.has("smartBackspace")) { pairBackspace = o.getBoolean("smartBackspace"); n++ }
        if (o.has("trimTrailingOnSave")) { trimOnSave = o.getBoolean("trimTrailingOnSave"); n++ }
        if (o.has("finalNewlineOnSave")) { finalNewline = o.getBoolean("finalNewlineOnSave"); n++ }
        if (o.has("autoClosePairs")) { pairs = parsePairs(o.getJSONArray("autoClosePairs")); n++ }
        if (n == 0) throw IllegalArgumentException("No CodePad settings found in this file")
        return n
    }

    fun resetAll() {
        val e = prefs.edit()
        for (k in KEYS) e.remove(k)
        e.apply()
    }
}
