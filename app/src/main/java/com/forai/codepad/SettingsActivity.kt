package com.forai.codepad

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.security.MessageDigest

class SettingsActivity : AppCompatActivity() {

    private lateinit var cfg: AppSettings
    private lateinit var theme0: EditorTheme
    private lateinit var content: LinearLayout
    private lateinit var cards: Ui.Cards

    private val exportLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) doExport(uri)
        }

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) doImport(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        theme0 = Ui.resolveTheme(this)
        Ui.syncNightMode(theme0)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        cfg = AppSettings(this)
        val screen = Ui.screen(this, theme0, "Settings")
        content = screen.content
        render()
    }

    private fun dp(v: Int): Int = Ui.dp(this, v)

    // ------------------------------------------------------------------ screen

    private var query = ""
    private var emptyNote: TextView? = null

    private fun addSearchBox() {
        val box = EditText(this)
        box.hint = "Search settings"
        box.setSingleLine()
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        box.setTextColor(theme0.fg)
        box.setHintTextColor(Ui.alpha(theme0.fg, 0x88))
        box.background = Ui.rounded(this, theme0.gutterBg, 14)
        box.setPadding(dp(16), dp(12), dp(16), dp(12))
        box.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        box.setText(query)
        box.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                query = s?.toString() ?: ""
                applyFilter()
            }
        })
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(8)
        content.addView(box, lp)
    }

    private fun textOf(v: android.view.View): String {
        if (v is TextView) return v.text.toString()
        if (v is android.view.ViewGroup) {
            val sb = StringBuilder()
            for (i in 0 until v.childCount) sb.append(textOf(v.getChildAt(i))).append(' ')
            return sb.toString()
        }
        return ""
    }

    /** Hides every row that does not match the search text, and the sections left empty. */
    private fun applyFilter() {
        val q = query.trim().lowercase()
        var header: TextView? = null
        var headerText = ""
        var anyShown = false
        for (i in 1 until content.childCount) {
            val v = content.getChildAt(i)
            if (v === emptyNote) continue
            if (v is TextView) {
                if (v.typeface?.isBold == true) {
                    header = v
                    headerText = v.text.toString().lowercase()
                } else {
                    v.visibility = if (q.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
                }
            } else if (v is LinearLayout) {
                var any = false
                for (j in 0 until v.childCount) {
                    val c = v.getChildAt(j)
                    if (c !is TextView && c !is android.view.ViewGroup) {
                        c.visibility = if (q.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
                    } else {
                        val hit = q.isEmpty() || headerText.contains(q) || textOf(c).lowercase().contains(q)
                        c.visibility = if (hit) android.view.View.VISIBLE else android.view.View.GONE
                        if (hit) any = true
                    }
                }
                val vis = if (any) android.view.View.VISIBLE else android.view.View.GONE
                v.visibility = vis
                header?.visibility = vis
                if (any) anyShown = true
            }
        }
        emptyNote?.visibility = if (q.isNotEmpty() && !anyShown) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun render() {
        content.removeAllViews()
        addSearchBox()
        cards = Ui.Cards(this, theme0, content)

        cards.header("Extensions")
        cards.clickRow("Plugins", "Runners, snippets, commands and scripts") {
            startActivity(Intent(this, PluginsActivity::class.java))
        }

        cards.header("Appearance")
        cards.clickRow("Theme", cfg.theme ?: "Automatic (follows system)") { pickTheme() }
        cards.clickRow("Starting zoom", "${cfg.startZoom}% - where every file starts (100% is normal)") {
            pickNumber("Starting zoom", cfg.startZoom, 10, 500) { cfg.startZoom = it; render() }
        }
        cards.clickRow("Zoom step", "${cfg.zoomStep}% per tap of the zoom buttons") {
            pickNumber("Zoom step", cfg.zoomStep, 1, 100) { cfg.zoomStep = it; render() }
        }
        cards.switchRow("Word wrap", null, cfg.wrap) { cfg.wrap = it }
        cards.switchRow("Line numbers", null, cfg.lines) { cfg.lines = it }
        cards.switchRow("Indent guides", "Vertical lines at each indentation level", cfg.guides) { cfg.guides = it }
        cards.switchRow("Show whitespace", "Dots for spaces, arrows for tabs", cfg.showWhitespace) { cfg.showWhitespace = it }
        cards.switchRow("Smooth caret", "The caret glides between positions (Android 10+)", cfg.smoothCaret) { cfg.smoothCaret = it }
        cards.switchRow("Smooth selection", "Selections grow and shrink with an animation", cfg.smoothSelection) { cfg.smoothSelection = it }

        cards.header("Editing")
        cards.clickRow("Indentation", indentationLabel()) { pickIndentation() }
        cards.switchRow("Auto-indent", "Keep indentation on Enter, expand {|} blocks", cfg.autoIndent) { cfg.autoIndent = it }
        cards.switchRow("Bracket matching", "Highlight the partner of the bracket at the cursor", cfg.bracketMatch) { cfg.bracketMatch = it }

        cards.header("Saving")
        cards.switchRow("Auto-save on exit", "Write modified files when you leave the app", cfg.autosave) { cfg.autosave = it }
        cards.switchRow("Trim trailing spaces on save", null, cfg.trimOnSave) { cfg.trimOnSave = it }
        cards.switchRow("Add final newline on save", null, cfg.finalNewline) { cfg.finalNewline = it }

        cards.header("Auto-close")
        cards.switchRow("Auto-close pairs", "Typing a trigger inserts its completion. Selected text gets wrapped.", cfg.autoClose) {
            cfg.autoClose = it
        }
        cards.switchRow("Smart backspace", "Backspace between a pair deletes both characters", cfg.pairBackspace) { cfg.pairBackspace = it }
        val list = cfg.pairs
        for (p in list) pairRow(p)
        if (list.isEmpty()) cards.note("No pairs yet.")
        cards.clickRow("+ Add pair", "Trigger and completion, e.g.  <  →  >") { addPairDialog() }
        cards.clickRow("Reset pairs to default", "( )  [ ]  { }  \" \"  ' '  ` `") {
            cfg.pairs = AppSettings.DEFAULT_PAIRS
            render()
        }

        cards.header("Backup")
        cards.clickRow("Export settings", "Save every preference as a JSON file") {
            exportLauncher.launch("codepad-settings.json")
        }
        cards.clickRow("Import settings", "Load a JSON file made by Export") {
            importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }
        cards.clickRow("Reset all settings", "Back to factory defaults") {
            MaterialAlertDialogBuilder(this)
                .setTitle("Reset all settings?")
                .setMessage("Your files are not touched.")
                .setPositiveButton("Reset") { _, _ ->
                    cfg.resetAll()
                    render()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        cards.header("About")
        cards.clickRow("CodePad", aboutLine()) { showAbout() }

        val none = TextView(this)
        none.text = "No settings match your search."
        none.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        none.setTextColor(Ui.alpha(theme0.fg, 0x99))
        none.setPadding(dp(8), dp(24), dp(8), dp(8))
        none.visibility = android.view.View.GONE
        content.addView(none)
        emptyNote = none
        applyFilter()
    }

    private fun indentationLabel(): String =
        if (!cfg.spaces) "Tabs" else cfg.tabSize.toString() + " spaces"

    private fun aboutLine(): String = try {
        val pi = packageManager.getPackageInfo(packageName, 0)
        "Version " + pi.versionName + " (build " + pi.longVersionCode + ")"
    } catch (e: Exception) {
        "Version unknown"
    }

    private fun showAbout() {
        val text = try {
            val pi = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val sig = pi.signingInfo?.apkContentsSigners?.firstOrNull()
            val fp = if (sig != null) {
                MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString(":") { "%02X".format(it) }
            } else {
                "unknown"
            }
            "Version " + pi.versionName + " (build " + pi.longVersionCode + ")\n\nSigning key (SHA-256):\n" + fp +
                    "\n\nIf this fingerprint is the same in every build, new APKs install over old ones and keep your data."
        } catch (e: Exception) {
            "Could not read app info: " + e.message
        }
        MaterialAlertDialogBuilder(this).setTitle("About CodePad").setMessage(text).setPositiveButton("Close", null).show()
    }

    private fun shown(s: String): String = s.replace("\n", "⏎").replace("\t", "⇥").replace(" ", "␣")

    private fun pairRow(p: PairDef) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(16), dp(4), dp(6), dp(4))

        val label = TextView(this)
        label.text = shown(p.open) + "   →   " + shown(p.close)
        label.typeface = Typeface.MONOSPACE
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        label.setTextColor(theme0.fg)
        row.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val del = TextView(this)
        del.text = "✕"
        del.gravity = Gravity.CENTER
        del.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        del.setTextColor(Ui.alpha(theme0.fg, 0xAA))
        del.setPadding(dp(14), dp(12), dp(14), dp(12))
        del.setOnClickListener {
            cfg.pairs = cfg.pairs.filter { it.open != p.open }
            render()
        }
        row.addView(del)
        cards.add(row)
    }

    // ------------------------------------------------------------------ dialogs

    private fun pickTheme() {
        val names = (listOf("Automatic (follows system)") + Themes.all.map { it.name }).toTypedArray()
        val cur = if (cfg.theme == null) 0 else Themes.all.indexOfFirst { it.name == cfg.theme } + 1
        MaterialAlertDialogBuilder(this)
            .setTitle("Theme")
            .setSingleChoiceItems(names, cur) { dlg, which ->
                cfg.theme = if (which == 0) null else Themes.all[which - 1].name
                dlg.dismiss()
                recreate()
            }
            .show()
    }

    private fun pickNumber(title: String, current: Int, min: Int, max: Int, onOk: (Int) -> Unit) {
        val input = EditText(this)
        input.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        input.filters = arrayOf(android.text.InputFilter.LengthFilter(3))
        input.hint = "$min - $max"
        input.setText(current.toString())
        input.setSelection(input.text.length)
        val box = android.widget.FrameLayout(this)
        box.setPadding(dp(24), dp(8), dp(24), 0)
        box.addView(input)
        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle("$title ($min% - $max%)")
            .setView(box)
            .setPositiveButton("OK") { _, _ ->
                val v = input.text.toString().trim().toIntOrNull()
                if (v != null) onOk(v.coerceIn(min, max))
            }
            .setNegativeButton("Cancel", null)
            .create()
        dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dlg.show()
    }

    private fun pickIndentation() {
        val names = arrayOf("2 spaces", "4 spaces", "8 spaces", "Tabs")
        MaterialAlertDialogBuilder(this)
            .setTitle("Indentation")
            .setItems(names) { _, which ->
                when (which) {
                    0 -> { cfg.spaces = true; cfg.tabSize = 2 }
                    1 -> { cfg.spaces = true; cfg.tabSize = 4 }
                    2 -> { cfg.spaces = true; cfg.tabSize = 8 }
                    else -> { cfg.spaces = false; cfg.tabSize = 4 }
                }
                render()
            }
            .show()
    }

    private fun addPairDialog() {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)

        val trigger = EditText(this)
        trigger.hint = "Trigger  (e.g.  <  or  <!--)"
        trigger.typeface = Typeface.MONOSPACE
        trigger.setSingleLine()
        box.addView(trigger)

        val completion = EditText(this)
        completion.hint = "Completes with  (e.g.  >  or  -->)"
        completion.typeface = Typeface.MONOSPACE
        completion.setSingleLine()
        box.addView(completion)

        MaterialAlertDialogBuilder(this)
            .setTitle("Add auto-close pair")
            .setView(box)
            .setPositiveButton("Add") { _, _ ->
                val t = trigger.text.toString()
                val c = completion.text.toString()
                if (t.isEmpty() || c.isEmpty()) {
                    toast("Both fields are required")
                } else {
                    val kept = cfg.pairs.filter { it.open != t }
                    cfg.pairs = kept + PairDef(t, c)
                    render()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ------------------------------------------------------------------ backup

    private fun doExport(uri: Uri) {
        try {
            val out = contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException("Cannot write file")
            out.use { it.write(cfg.exportJson().toByteArray(Charsets.UTF_8)) }
            toast("Settings exported")
        } catch (e: Exception) {
            toast("Export failed: " + (e.message ?: "unknown error"))
        }
    }

    private fun doImport(uri: Uri) {
        try {
            val ins = contentResolver.openInputStream(uri) ?: throw java.io.IOException("Cannot read file")
            val text = ins.use { String(it.readBytes(), Charsets.UTF_8) }
            val n = cfg.importJson(text)
            toast("Imported $n settings")
            recreate()
        } catch (e: Exception) {
            toast("Import failed: " + (e.message ?: "invalid file"))
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
