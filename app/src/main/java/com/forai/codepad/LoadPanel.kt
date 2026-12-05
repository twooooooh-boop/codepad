package com.forai.codepad

import android.content.Context
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale

/**
 * Modal progress panel shown while a big file is read and loaded into the editor,
 * so there is no guessing when it becomes editable.
 */
class LoadPanel(
    private val ctx: Context,
    private val title: String,
    private val onCancel: (() -> Unit)?
) {
    private val bar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal)
    private val stage = TextView(ctx)
    private val pct = TextView(ctx)
    private val detail = TextView(ctx)
    private var dialog: AlertDialog? = null
    private var dismissed = false

    /** True when a read phase came first, so building the editor fills the last part of the bar. */
    private var withRead = false

    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    init {
        stage.textSize = 15f
        pct.textSize = 13f
        pct.gravity = Gravity.END
        detail.textSize = 12f
        detail.alpha = 0.7f
        bar.max = 1000
        bar.isIndeterminate = true
    }

    fun show() {
        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(24), dp(8), dp(24), dp(4))
        root.addView(
            stage,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        val barLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        barLp.topMargin = dp(14)
        root.addView(bar, barLp)
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.addView(detail, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(pct, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val rowLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        rowLp.topMargin = dp(6)
        root.addView(row, rowLp)

        stage.text = "Starting…"
        val cb = onCancel
        val b = MaterialAlertDialogBuilder(ctx)
            .setTitle(title)
            .setView(root)
            .setCancelable(cb != null)
        if (cb != null) {
            // The Cancel button and the Back key do the same thing.
            b.setNegativeButton("Cancel") { _, _ -> cb() }
            b.setOnCancelListener { cb() }
        }
        val d = b.create()
        d.setCanceledOnTouchOutside(false)
        d.show()
        dialog = d
    }

    fun dismiss() {
        dismissed = true
        try {
            dialog?.dismiss()
        } catch (e: Exception) {
            // activity may already be gone
        }
    }

    private fun set(label: String, fraction: Float, text: String) {
        if (dismissed) return
        stage.text = label
        if (fraction < 0f) {
            bar.isIndeterminate = true
            pct.text = ""
        } else {
            val f = fraction.coerceIn(0f, 1f)
            bar.isIndeterminate = false
            bar.progress = (f * 1000).toInt()
            pct.text = (f * 100).toInt().toString() + "%"
        }
        detail.text = text
    }

    fun reading(done: Long, total: Long) {
        withRead = true
        if (total > 0) {
            set("Reading file", 0.60f * done / total, bytes(done) + " of " + bytes(total))
        } else {
            set("Reading file", -1f, bytes(done) + " read")
        }
    }

    fun decoding() {
        withRead = true
        set("Decoding text", 0.62f, "")
    }

    fun building(done: Int, total: Int) {
        val f = if (total > 0) done.toFloat() / total else 1f
        val base = if (withRead) 0.65f else 0f
        set("Building editor", base + (1f - base) * f, count(done) + " of " + count(total) + " characters")
    }

    private fun bytes(b: Long): String =
        if (b >= 1024L * 1024L) String.format(Locale.US, "%.1f MB", b / 1048576.0)
        else String.format(Locale.US, "%d KB", (b + 1023L) / 1024L)

    private fun count(n: Int): String =
        if (n >= 1_000_000) String.format(Locale.US, "%.1fM", n / 1_000_000.0)
        else String.format(Locale.US, "%dK", n / 1000)
}
