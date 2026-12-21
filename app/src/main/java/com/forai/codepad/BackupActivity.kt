package com.forai.codepad

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.FileProvider
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.radiobutton.MaterialRadioButton
import java.io.File
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/** Backup & restore: export your data, restore it, and set up automatic backups. */
class BackupActivity : PageActivity() {

    private lateinit var t: EditorTheme
    private lateinit var content: LinearLayout
    private val worker = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private val errorColor = 0xFFE5534B.toInt()

    private class ExportRequest(val zip: Boolean, val parts: Parts, val password: CharArray?)

    private var pendingSave: ExportRequest? = null

    private val saveLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            val r = pendingSave
            pendingSave = null
            if (uri != null && r != null) runExport(r, uri)
        }

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) readImportFile(uri)
        }

    private val folderLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) onFolderPicked(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        t = Ui.resolveTheme(this)
        Ui.syncNightMode(t)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val screen = Ui.screen(this, t, "Backup & restore")
        content = screen.content
        cleanTemp(0L)
        render()
    }

    override fun onDestroy() {
        cleanTemp(10 * 60_000L)
        super.onDestroy()
    }

    private fun dp(v: Int): Int = Ui.dp(this, v)

    private fun toast(msg: String, kind: UndoToast.Kind? = null) {
        UndoToast.toast(this, msg, kind)
    }

    // ------------------------------------------------------------------ the three cards

    private fun render() {
        content.removeAllViews()

        card(
            R.drawable.ic_save, "Export", "Save a copy of your settings, plugins and unsaved files",
            emptyList(), "Back up / Export", { showExportSheet() }, null, null
        )
        card(
            R.drawable.ic_open, "Import", "Restore from a backup made by CodePad",
            emptyList(), "Restore", { importLauncher.launch(arrayOf("*/*")) }, null, null
        )

        val extras = ArrayList<String>()
        val mode = AutoBackup.mode(this)
        extras.add("Schedule: " + when (mode) {
            AutoBackup.DAILY -> "daily"
            AutoBackup.WEEKLY -> "weekly"
            else -> "off"
        })
        val folder = AutoBackup.folder(this)
        extras.add("Folder: " + (if (folder == null) "not chosen" else Recents.prettyPath(folder, true).ifEmpty { "chosen" }))
        extras.add("Keeps the last " + AutoBackup.keep(this) + " files")
        val last = AutoBackup.lastSaved(this)
        extras.add("Last automatic backup: " + (if (last > 0L) BackupFormat.whenText(last) else "none yet"))
        card(
            R.drawable.ic_refresh, "Automatic backups",
            "Saves a backup into a folder you choose when you open CodePad. Not password protected.",
            extras, "Set up", { showAutoDialog() }, "Choose folder", { folderLauncher.launch(null) },
            AutoBackup.lastError(this), "Keep last " + AutoBackup.keep(this), { showKeepDialog() }
        )
    }

    private fun card(
        icon: Int, title: String, desc: String, extras: List<String>,
        primary: String, onPrimary: () -> Unit,
        second: String?, onSecond: (() -> Unit)?,
        error: String? = null, third: String? = null, onThird: (() -> Unit)? = null
    ) {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.background = Ui.rounded(this, t.gutterBg, 14)
        c.setPadding(dp(16), dp(16), dp(16), dp(16))

        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val iv = ImageView(this)
        iv.setImageResource(icon)
        iv.setColorFilter(t.accent)
        iv.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        head.addView(iv, LinearLayout.LayoutParams(dp(24), dp(24)))
        val tv = TextView(this)
        tv.text = title
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        tv.typeface = android.graphics.Typeface.DEFAULT_BOLD
        tv.setTextColor(t.fg)
        val tlp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        tlp.leftMargin = dp(12)
        head.addView(tv, tlp)
        c.addView(head)

        val d = TextView(this)
        d.text = desc
        d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        d.setTextColor(Ui.alpha(t.fg, 0xB0))
        d.setPadding(0, dp(6), 0, 0)
        c.addView(d)

        for (x in extras) {
            val e = TextView(this)
            e.text = x
            e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            e.setTextColor(Ui.alpha(t.fg, 0x99))
            e.setPadding(0, dp(4), 0, 0)
            c.addView(e)
        }
        if (error != null) {
            val e = TextView(this)
            e.text = error
            e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            e.setTextColor(errorColor)
            e.setPadding(0, dp(6), 0, 0)
            c.addView(e)
        }

        val b = Ui.primaryButton(this, t, primary)
        b.setOnClickListener { onPrimary() }
        val blp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        blp.topMargin = dp(14)
        c.addView(b, blp)

        if (second != null && onSecond != null) {
            val b2 = Ui.outlinedButton(this, t, second)
            b2.setOnClickListener { onSecond() }
            val lp2 = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp2.topMargin = dp(8)
            c.addView(b2, lp2)
        }
        if (third != null && onThird != null) {
            val b3 = Ui.outlinedButton(this, t, third)
            b3.setOnClickListener { onThird() }
            val lp3 = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp3.topMargin = dp(8)
            c.addView(b3, lp3)
        }

        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(12)
        content.addView(c, lp)
    }

    // ------------------------------------------------------------------ small view helpers

    private class MaxHeightScrollView(ctx: android.content.Context, private val maxH: Int) : ScrollView(ctx) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val mode = MeasureSpec.getMode(heightSpec)
            val size = MeasureSpec.getSize(heightSpec)
            val cap = if (mode == MeasureSpec.UNSPECIFIED) maxH else min(maxH, size)
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST))
        }
    }

    private fun sheetBackground(): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(t.bg)
        val r = dp(20).toFloat()
        g.cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        return g
    }

    private fun label(text: String): TextView {
        val h = TextView(this)
        h.text = text.uppercase()
        h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        h.typeface = android.graphics.Typeface.DEFAULT_BOLD
        h.setTextColor(t.accent)
        h.setPadding(0, dp(16), 0, dp(4))
        return h
    }

    private fun checkBox(text: String, checked: Boolean, enabled: Boolean = true): MaterialCheckBox {
        val c = MaterialCheckBox(this)
        c.text = text
        c.isChecked = checked
        c.isEnabled = enabled
        c.setTextColor(t.fg)
        c.buttonTintList = ColorStateList.valueOf(t.accent)
        c.minHeight = dp(48)
        return c
    }

    private fun lineView(text: String): TextView {
        val v = TextView(this)
        v.text = text
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        v.setPadding(0, dp(3), 0, dp(3))
        val color = when {
            text.startsWith("+") -> 0xFF2E9E5B.toInt()
            text.startsWith("!") -> errorColor
            else -> Ui.alpha(t.fg, 0xAA)
        }
        v.setTextColor(color)
        return v
    }

    /** A bottom sheet with a scrolling body and a footer that stays in view. */
    private fun sheet(body: View, footer: View): BottomSheetDialog {
        val dlg = BottomSheetDialog(this)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.background = sheetBackground()
        val scroll = MaxHeightScrollView(this, (resources.displayMetrics.heightPixels * 0.6f).toInt())
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val line = View(this)
        line.setBackgroundColor(Ui.alpha(t.fg, 0x22))
        root.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
        root.addView(footer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        dlg.setContentView(root)
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dlg.setOnShowListener {
            val s = dlg.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            if (s != null) {
                s.setBackgroundColor(Color.TRANSPARENT)
                val b = BottomSheetBehavior.from(s)
                b.skipCollapsed = true
                b.state = BottomSheetBehavior.STATE_EXPANDED
            }
        }
        return dlg
    }

    private fun footerBox(): LinearLayout {
        val f = LinearLayout(this)
        f.orientation = LinearLayout.VERTICAL
        f.setPadding(dp(20), dp(12), dp(20), dp(16))
        return f
    }

    private fun plural(n: Int, one: String, many: String): String = if (n == 1) "$n $one" else "$n $many"

    // ------------------------------------------------------------------ export

    private fun showExportSheet() {
        val counts = try {
            BackupData.counts(this)
        } catch (e: Exception) {
            Counts(0, 0, 0L)
        }

        val body = LinearLayout(this)
        body.orientation = LinearLayout.VERTICAL
        body.setPadding(dp(20), dp(20), dp(20), dp(8))

        val title = TextView(this)
        title.text = "Back up / Export"
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        title.typeface = android.graphics.Typeface.DEFAULT_BOLD
        title.setTextColor(t.fg)
        body.addView(title)

        body.addView(label("Format"))
        val group = MaterialButtonToggleGroup(this)
        group.isSingleSelection = true
        group.isSelectionRequired = true
        val fBackup = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        fBackup.id = View.generateViewId()
        fBackup.text = "Backup (.json)"
        fBackup.isAllCaps = false
        val fZip = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        fZip.id = View.generateViewId()
        fZip.text = "Readable (.zip)"
        fZip.isAllCaps = false
        for (b in listOf(fBackup, fZip)) {
            b.setTextColor(t.accent)
            b.minimumHeight = dp(48)
            group.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        group.check(fBackup.id)
        body.addView(group, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val formatNote = TextView(this)
        formatNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        formatNote.setTextColor(Ui.alpha(t.fg, 0x99))
        formatNote.setPadding(0, dp(6), 0, 0)
        body.addView(formatNote)

        body.addView(label("What to include"))
        val cbSettings = checkBox("Settings", true)
        val cbPlugins = checkBox(
            if (counts.plugins > 0) "Plugins (" + counts.plugins + ")" else "Plugins (none)", counts.plugins > 0, counts.plugins > 0
        )
        val cbDrafts = checkBox(
            if (counts.drafts > 0) "Unsaved files (" + counts.drafts + ", " + BackupFormat.sizeText(counts.draftBytes) + ")"
            else "Unsaved files (none)",
            counts.drafts > 0, counts.drafts > 0
        )
        body.addView(cbSettings)
        body.addView(cbPlugins)
        body.addView(cbDrafts)

        val pwBox = LinearLayout(this)
        pwBox.orientation = LinearLayout.VERTICAL
        pwBox.addView(label("Password"))
        val pwSwitch = SwitchCompat(this)
        pwSwitch.text = "Protect with a password"
        pwSwitch.setTextColor(t.fg)
        Ui.styleSwitch(pwSwitch, t)
        pwBox.addView(pwSwitch)
        val pwField = EditText(this)
        pwField.hint = "Password"
        pwField.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        pwField.setTextColor(t.fg)
        pwField.setHintTextColor(Ui.alpha(t.fg, 0x88))
        pwField.visibility = View.GONE
        pwBox.addView(pwField)
        val pwWarn = TextView(this)
        pwWarn.text = "A lost password cannot be recovered."
        pwWarn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        pwWarn.setTextColor(errorColor)
        pwWarn.setPadding(0, dp(4), 0, 0)
        pwWarn.visibility = View.GONE
        pwBox.addView(pwWarn)
        body.addView(pwBox)

        val footer = footerBox()
        val summary = TextView(this)
        summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        summary.setTextColor(t.fg)
        summary.typeface = android.graphics.Typeface.DEFAULT_BOLD
        footer.addView(summary)
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        val share = Ui.outlinedButton(this, t, "Share")
        val save = Ui.primaryButton(this, t, "Save")
        val slp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        slp.rightMargin = dp(8)
        row.addView(share, slp)
        row.addView(save, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val rlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        rlp.topMargin = dp(10)
        footer.addView(row, rlp)

        val dlg = sheet(body, footer)

        fun isZip(): Boolean = group.checkedButtonId == fZip.id
        fun parts(): Parts = Parts(cbSettings.isChecked, cbPlugins.isChecked, cbDrafts.isChecked)
        fun refresh() {
            val zip = isZip()
            formatNote.text = if (zip) "Plain files in a zip, easy to read. Cannot be restored into CodePad."
            else "One file that restores everything exactly."
            pwBox.visibility = if (zip) View.GONE else View.VISIBLE
            pwField.visibility = if (pwSwitch.isChecked && !zip) View.VISIBLE else View.GONE
            pwWarn.visibility = pwField.visibility
            val p = parts()
            val items = ArrayList<String>()
            if (p.settings) items.add("settings")
            if (p.plugins) items.add(plural(counts.plugins, "plugin", "plugins"))
            if (p.drafts) items.add(plural(counts.drafts, "unsaved file", "unsaved files"))
            val needPw = !zip && pwSwitch.isChecked && pwField.text.isEmpty()
            val ok = items.isNotEmpty() && !needPw
            summary.text = when {
                items.isEmpty() -> "Nothing selected. Tick at least one item."
                needPw -> "Type a password, or switch it off."
                else -> items.joinToString(", ")
            }
            share.isEnabled = ok
            save.isEnabled = ok
        }
        group.addOnButtonCheckedListener { _, _, _ -> refresh() }
        for (c in listOf(cbSettings, cbPlugins, cbDrafts)) c.setOnCheckedChangeListener { _, _ -> refresh() }
        pwSwitch.setOnCheckedChangeListener { _, _ -> refresh() }
        pwField.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                refresh()
            }
        })

        fun request(): ExportRequest {
            val zip = isZip()
            val pw = if (!zip && pwSwitch.isChecked) pwField.text.toString().toCharArray() else null
            return ExportRequest(zip, parts(), pw)
        }
        share.setOnClickListener {
            val r = request()
            dlg.dismiss()
            runExport(r, null)
        }
        save.setOnClickListener {
            val r = request()
            dlg.dismiss()
            pendingSave = r
            saveLauncher.launch(exportFileName(r))
        }
        refresh()
        dlg.show()
    }

    private fun exportFileName(r: ExportRequest): String {
        val now = System.currentTimeMillis()
        return if (r.zip) BackupFormat.fileName("export", "zip", now)
        else BackupFormat.fileName("backup", if (r.password != null) "json.enc" else "json", now)
    }

    private fun cleanTemp(olderThanMs: Long) {
        try {
            val dir = File(cacheDir, "exports")
            val now = System.currentTimeMillis()
            dir.listFiles()?.forEach { if (now - it.lastModified() >= olderThanMs) it.delete() }
        } catch (e: Exception) {
            // best effort
        }
    }

    /** A small progress dialog that only appears if the work takes a moment, with a Cancel button. */
    private class Progress(val dialog: androidx.appcompat.app.AlertDialog, val bar: LinearProgressIndicator, val text: TextView)

    private fun progressDialog(title: String, cancel: AtomicBoolean): Progress {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(24), dp(8), dp(24), 0)
        val text = TextView(this)
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        box.addView(text)
        val bar = LinearProgressIndicator(this)
        bar.isIndeterminate = false
        bar.max = 100
        bar.setIndicatorColor(t.accent)
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(10)
        box.addView(bar, lp)
        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("Cancel") { _, _ -> cancel.set(true) }
            .create()
        return Progress(dlg, bar, text)
    }

    private fun runExport(req: ExportRequest, dest: Uri?) {
        val cancel = AtomicBoolean(false)
        val pg = progressDialog(if (req.zip) "Exporting" else "Backing up", cancel)
        val showRun = Runnable { if (!isFinishing) pg.dialog.show() }
        ui.postDelayed(showRun, 400L)
        cleanTemp(0L)

        worker.execute {
            val now = System.currentTimeMillis()
            var tempFile: File? = null
            var items = 0
            try {
                val snap = BackupData.collect(this, req.parts)
                items = (if (snap.settings != null) 1 else 0) + (snap.plugins?.size ?: 0) + (snap.drafts?.size ?: 0)

                val out: OutputStream
                if (dest != null) {
                    out = contentResolver.openOutputStream(dest, "wt") ?: throw java.io.IOException("Cannot write the file")
                } else {
                    val dir = File(cacheDir, "exports")
                    dir.mkdirs()
                    val f = File(dir, exportFileName(req))
                    tempFile = f
                    out = f.outputStream()
                }
                out.use {
                    if (req.zip) {
                        BackupFormat.writeReadableZip(snap, it, cancel) { done, total ->
                            ui.post {
                                pg.bar.progress = if (total == 0) 100 else done * 100 / total
                                pg.text.text = "Exporting $done of $total"
                            }
                        }
                    } else {
                        ui.post { pg.text.text = if (req.password != null) "Encrypting" else "Saving" }
                        var bytes = BackupFormat.stamp(this, BackupFormat.body(snap), now).toByteArray(Charsets.UTF_8)
                        if (req.password != null) bytes = BackupFormat.encrypt(bytes, req.password)
                        if (cancel.get()) throw CancelledException()
                        it.write(bytes)
                    }
                }
                if (cancel.get()) throw CancelledException()
                if (!req.zip) BackupFormat.markBackupDone(this)
                val sf = tempFile
                ui.post {
                    finishProgress(showRun, pg)
                    if (sf != null) {
                        shareTemp(sf, req)
                    } else {
                        toast(if (req.zip) "Exported " + plural(items, "item", "items") else "Backup saved (" + plural(items, "item", "items") + ")", UndoToast.Kind.SUCCESS)
                    }
                    render()
                }
            } catch (e: CancelledException) {
                try {
                    if (dest != null) DocumentsContract.deleteDocument(contentResolver, dest)
                    tempFile?.delete()
                } catch (e2: Exception) {
                    // ignore
                }
                ui.post {
                    finishProgress(showRun, pg)
                    toast("Export cancelled", UndoToast.Kind.INFO)
                }
            } catch (e: Exception) {
                try {
                    if (dest != null) DocumentsContract.deleteDocument(contentResolver, dest)
                    tempFile?.delete()
                } catch (e2: Exception) {
                    // ignore
                }
                ui.post {
                    finishProgress(showRun, pg)
                    toast("Export failed. Check the folder and try again.", UndoToast.Kind.ERROR)
                }
            }
        }
    }

    private fun finishProgress(showRun: Runnable, pg: Progress) {
        ui.removeCallbacks(showRun)
        if (pg.dialog.isShowing) pg.dialog.dismiss()
    }

    private fun shareTemp(f: File, req: ExportRequest) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
            val i = Intent(Intent.ACTION_SEND)
            i.type = if (req.zip) "application/zip" else if (req.password != null) "application/octet-stream" else "application/json"
            i.putExtra(Intent.EXTRA_STREAM, uri)
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, "Share"))
        } catch (e: Exception) {
            toast("Could not share the file.", UndoToast.Kind.ERROR)
        }
    }

    // ------------------------------------------------------------------ import

    private fun readImportFile(uri: Uri) {
        val name = FileIO.displayName(contentResolver, uri)
        worker.execute {
            try {
                val size = contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
                if (size > 64L * 1024L * 1024L) throw ImportError("This file is too large to be a backup.")
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw ImportError("The file could not be read.")
                if (bytes.size > 64 * 1024 * 1024) throw ImportError("This file is too large to be a backup.")
                if (BackupFormat.isEncrypted(bytes)) {
                    ui.post { askPassword(bytes, name, false) }
                } else {
                    prepare(String(bytes, Charsets.UTF_8), name)
                }
            } catch (e: ImportError) {
                ui.post { toast(e.message ?: "The file could not be read.", UndoToast.Kind.ERROR) }
            } catch (e: Exception) {
                ui.post { toast("The file could not be read.", UndoToast.Kind.ERROR) }
            }
        }
    }

    private fun askPassword(data: ByteArray, name: String, retry: Boolean) {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(24), dp(8), dp(24), 0)
        val field = EditText(this)
        field.hint = "Password"
        field.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        box.addView(field)
        MaterialAlertDialogBuilder(this)
            .setTitle(if (retry) "Wrong password" else "Password needed")
            .setMessage("This backup is protected with a password.")
            .setView(box)
            .setPositiveButton("Unlock") { _, _ ->
                val pw = field.text.toString().toCharArray()
                worker.execute {
                    try {
                        val plain = BackupFormat.decrypt(data, pw)
                        prepare(String(plain, Charsets.UTF_8), name)
                    } catch (e: WrongPasswordException) {
                        ui.post {
                            toast("Wrong password. Try again.", UndoToast.Kind.ERROR)
                            askPassword(data, name, true)
                        }
                    } catch (e: ImportError) {
                        ui.post { toast(e.message ?: "The file is damaged.", UndoToast.Kind.ERROR) }
                    } catch (e: Exception) {
                        ui.post { toast("The file could not be read.", UndoToast.Kind.ERROR) }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Runs on the worker: checks the file, reads the current data, then shows the preview. */
    private fun prepare(text: String, name: String) {
        try {
            val parsed = BackupFormat.parse(text)
            val session = ImportSession(this, parsed)
            ui.post { showPreview(session, name) }
        } catch (e: ImportError) {
            ui.post { toast(e.message ?: "The file is damaged.", UndoToast.Kind.ERROR) }
        } catch (e: Exception) {
            ui.post { toast("The file is damaged.", UndoToast.Kind.ERROR) }
        }
    }

    private fun showPreview(session: ImportSession, fileName: String) {
        val parsed = session.parsed

        val body = LinearLayout(this)
        body.orientation = LinearLayout.VERTICAL
        body.setPadding(dp(20), dp(20), dp(20), dp(8))

        val title = TextView(this)
        title.text = "Restore from backup"
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        title.typeface = android.graphics.Typeface.DEFAULT_BOLD
        title.setTextColor(t.fg)
        body.addView(title)

        val sub = TextView(this)
        sub.text = fileName + (if (parsed.exportedAtMs > 0L) "  ·  " + BackupFormat.whenText(parsed.exportedAtMs)
        else if (parsed.legacy) "  ·  settings file" else "")
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        sub.setTextColor(Ui.alpha(t.fg, 0x99))
        sub.setPadding(0, dp(4), 0, 0)
        body.addView(sub)

        body.addView(label("What will change"))
        val lines = LinearLayout(this)
        lines.orientation = LinearLayout.VERTICAL
        body.addView(lines)

        body.addView(label("Restore these parts"))
        val cbSettings = checkBox("Settings", true, parsed.settingsJson != null)
        val pl = parsed.plugins
        val dr = parsed.drafts
        val cbPlugins = checkBox("Plugins (" + (pl?.size ?: 0) + ")", pl != null && pl.isNotEmpty(), pl != null && pl.isNotEmpty())
        val cbDrafts = checkBox("Unsaved files (" + (dr?.size ?: 0) + ")", dr != null && dr.isNotEmpty(), dr != null && dr.isNotEmpty())
        if (parsed.settingsJson != null) body.addView(cbSettings)
        if (pl != null) body.addView(cbPlugins)
        if (dr != null) body.addView(cbDrafts)

        body.addView(label("How"))
        val radios = RadioGroup(this)
        val rMerge = MaterialRadioButton(this)
        rMerge.id = View.generateViewId()
        rMerge.text = "Merge (recommended): adds what is missing, skips duplicates"
        rMerge.setTextColor(t.fg)
        rMerge.buttonTintList = ColorStateList.valueOf(t.accent)
        val rReplace = MaterialRadioButton(this)
        rReplace.id = View.generateViewId()
        rReplace.text = "Replace everything"
        rReplace.setTextColor(errorColor)
        rReplace.buttonTintList = ColorStateList.valueOf(errorColor)
        radios.addView(rMerge)
        radios.addView(rReplace)
        radios.check(rMerge.id)
        body.addView(radios)
        val warn = TextView(this)
        warn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        warn.setTextColor(errorColor)
        warn.setPadding(dp(8), dp(4), 0, 0)
        warn.visibility = View.GONE
        body.addView(warn)

        val footer = footerBox()
        val confirm = Ui.primaryButton(this, t, "Restore")
        val cancel = Ui.outlinedButton(this, t, "Cancel")
        footer.addView(confirm, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val clp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        clp.topMargin = dp(8)
        footer.addView(cancel, clp)

        val dlg = sheet(body, footer)

        var current: Plan = session.plan(false, Parts(true, true, true))
        fun isReplace(): Boolean = radios.checkedRadioButtonId == rReplace.id
        fun refresh() {
            val parts = Parts(
                cbSettings.isChecked && parsed.settingsJson != null,
                cbPlugins.isChecked && pl != null,
                cbDrafts.isChecked && dr != null
            )
            val replace = isReplace()
            val p = session.plan(replace, parts)
            current = p
            lines.removeAllViews()
            for (l in p.lines()) lines.addView(lineView(l))
            if (replace) {
                warn.visibility = View.VISIBLE
                warn.text = "Replace removes what is not in the backup. A safety copy is saved first. Open tabs are not touched."
            } else {
                warn.visibility = View.GONE
            }
            val n = p.itemCount
            confirm.text = when {
                n == 0 && !(replace && p.pluginsRemoved > 0) -> "Nothing to restore"
                replace -> "Replace and restore " + plural(n, "item", "items")
                else -> "Restore " + plural(n, "item", "items")
            }
            confirm.isEnabled = n > 0 || (replace && p.pluginsRemoved > 0)
        }
        radios.setOnCheckedChangeListener { _, _ -> refresh() }
        for (c in listOf(cbSettings, cbPlugins, cbDrafts)) c.setOnCheckedChangeListener { _, _ -> refresh() }
        cancel.setOnClickListener { dlg.dismiss() }
        confirm.setOnClickListener {
            val p = current
            if (p.replace) {
                MaterialAlertDialogBuilder(this)
                    .setTitle("Replace everything?")
                    .setMessage(p.lines().joinToString("\n") + "\n\nA safety copy is saved first.")
                    .setPositiveButton("Replace") { _, _ ->
                        dlg.dismiss()
                        doRestore(session, p)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            } else {
                dlg.dismiss()
                doRestore(session, p)
            }
        }
        refresh()
        dlg.show()
    }

    private fun doRestore(session: ImportSession, plan: Plan) {
        val count = plan.itemCount
        worker.execute {
            try {
                val undo = Restorer.apply(this, session.parsed, plan)
                ui.post {
                    render()
                    UndoToast.show("Restored " + plural(count, "item", "items"), { undoRestore(undo) }, UndoToast.Kind.SUCCESS)
                }
            } catch (e: Throwable) {
                ui.post { toast("Restore failed. Nothing was changed.", UndoToast.Kind.ERROR) }
            }
        }
    }

    private fun undoRestore(undo: Restorer.Undo) {
        worker.execute {
            try {
                Restorer.undo(this, undo)
                ui.post {
                    render()
                    toast("Restore undone", UndoToast.Kind.SUCCESS)
                }
            } catch (e: Throwable) {
                ui.post { toast("Could not undo the restore.", UndoToast.Kind.ERROR) }
            }
        }
    }

    // ------------------------------------------------------------------ automatic backups

    private fun showAutoDialog() {
        val names = arrayOf("Off", "Daily", "Weekly")
        var chosen = when (AutoBackup.mode(this)) {
            AutoBackup.DAILY -> 1
            AutoBackup.WEEKLY -> 2
            else -> 0
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Automatic backups")
            .setSingleChoiceItems(names, chosen) { _, which -> chosen = which }
            .setPositiveButton("OK") { _, _ ->
                val mode = when (chosen) {
                    1 -> AutoBackup.DAILY
                    2 -> AutoBackup.WEEKLY
                    else -> AutoBackup.OFF
                }
                AutoBackup.setMode(this, mode)
                if (mode != AutoBackup.OFF && AutoBackup.folder(this) == null) {
                    folderLauncher.launch(null)
                } else if (mode != AutoBackup.OFF) {
                    runAutoNow()
                }
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showKeepDialog() {
        val options = intArrayOf(3, 5, 10, 20)
        val names = Array(options.size) { "Keep the last " + options[it] }
        val cur = options.indexOf(AutoBackup.keep(this))
        MaterialAlertDialogBuilder(this)
            .setTitle("How many backups to keep")
            .setSingleChoiceItems(names, cur) { dlg, which ->
                AutoBackup.setKeep(this, options[which])
                dlg.dismiss()
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun onFolderPicked(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (e: Exception) {
            toast("Could not keep access to that folder. Choose it again.", UndoToast.Kind.ERROR)
            return
        }
        AutoBackup.setFolder(this, uri.toString())
        render()
        if (AutoBackup.mode(this) != AutoBackup.OFF) runAutoNow()
    }

    /** First run right after setting up, so a wrong folder shows up at once. */
    private fun runAutoNow() {
        val app = applicationContext
        worker.execute {
            val r = AutoBackup.runIfDue(app)
            ui.post {
                render()
                when (r) {
                    AutoBackup.Outcome.SAVED -> toast("Backup saved", UndoToast.Kind.SUCCESS)
                    AutoBackup.Outcome.FAILED -> toast("Backup failed. Check the folder.", UndoToast.Kind.ERROR)
                    else -> {}
                }
            }
        }
    }
}
