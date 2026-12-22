package com.forai.codepad

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextPaint
import android.text.TextWatcher
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.OverScroller
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.max
import kotlin.math.min

/** Parsed delimited file. Kept outside the activity so edits survive rotation. */
class TableData(val docId: String, val name: String, text: String) {
    private val delim: Char = run {
        val ext = name.substringAfterLast('.').lowercase()
        val first = text.substringBefore('\n')
        when (ext) {
            "tsv", "tab" -> '\t'
            "psv" -> '|'
            else -> listOf(',', ';', '\t', '|').maxByOrNull { d -> first.count { it == d } } ?: ','
        }
    }
    private val endsWithNewline = text.endsWith("\n")
    var rows = ArrayList<ArrayList<String>>()
    var header = true
    var changed = false
    private val history = ArrayList<List<List<String>>>()
    val cols: Int get() = rows.firstOrNull()?.size ?: 0

    init {
        var row = ArrayList<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (quoted) {
                if (c != '"') cell.append(c)
                else if (i + 1 < text.length && text[i + 1] == '"') { cell.append('"'); i++ }
                else quoted = false
            } else if (c == '"' && cell.isEmpty()) quoted = true
            else if (c == delim) { row.add(cell.toString()); cell.setLength(0) }
            else if (c == '\n') {
                row.add(cell.toString()); cell.setLength(0)
                rows.add(row); row = ArrayList()
            } else cell.append(c)
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row.add(cell.toString()); rows.add(row) }
        if (rows.isEmpty()) rows.add(arrayListOf(""))
        val width = rows.maxOf { it.size }
        rows.forEach { while (it.size < width) it.add("") }
    }

    fun edit(block: () -> Unit) {
        history.add(rows.map { ArrayList(it) })
        if (history.size > 25) history.removeAt(0)
        block()
        changed = true
    }

    fun undo(): Boolean {
        val last = (if (history.isEmpty()) return false else history.removeAt(history.lastIndex))
        rows = ArrayList(last.map { ArrayList(it) })
        changed = history.isNotEmpty() || changed
        return true
    }

    fun serialize(): String {
        val body = rows.joinToString("\n") { r ->
            r.joinToString(delim.toString()) { v ->
                if (v.any { it == delim || it == '"' || it == '\n' }) "\"" + v.replace("\"", "\"\"") + "\"" else v
            }
        }
        return if (endsWithNewline) body + "\n" else body
    }
}

/** Spreadsheet-style view of CSV / TSV / PSV files. Changes go back to the editor on close. */
class TableActivity : PageActivity() {

    companion object {
        var data: TableData? = null
        /** Doc id and new text, picked up by MainActivity.onResume. */
        var result: Pair<String, String>? = null
        fun handles(name: String): Boolean =
            name.substringAfterLast('.', "").lowercase() in setOf("csv", "tsv", "tab", "psv")
    }

    private lateinit var t: EditorTheme
    private lateinit var grid: Grid
    private lateinit var info: TextView
    private var query = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = data ?: run { finish(); return }
        enableEdgeToEdge()
        t = Ui.resolveTheme(this)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(t.bg)

        fun label(s: String, onTap: () -> Unit) = TextView(this).apply {
            text = s
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(t.accent)
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener { onTap() }
        }
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        val top = LinearLayout(this)
        top.setBackgroundColor(t.bar)
        top.addView(label("‹ Done") { finish() }, LinearLayout.LayoutParams(wrap, dp(52)))
        val title = label(d.name) {}
        title.setTextColor(t.barFg)
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.MIDDLE
        top.addView(title, LinearLayout.LayoutParams(0, dp(52), 1f))
        top.addView(label("Undo") { if (d.undo()) refresh() }, LinearLayout.LayoutParams(wrap, dp(52)))
        top.addView(label("+ Row") { d.edit { d.rows.add(blankRow(d)) }; refresh() }, LinearLayout.LayoutParams(wrap, dp(52)))
        top.addView(label("⋮") { tableMenu(d) }, LinearLayout.LayoutParams(dp(44), dp(52)))
        root.addView(top)

        val search = EditText(this)
        search.hint = "Filter rows…"
        search.isSingleLine = true
        search.textSize = 14f
        search.setTextColor(t.fg)
        search.setHintTextColor(t.gutterFg)
        search.setPadding(dp(14), dp(10), dp(14), dp(10))
        search.background = Ui.rounded(this, t.currentLine, 10)
        search.setText(query)
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { query = s.toString(); refresh() }
        })
        val sp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, wrap)
        sp.setMargins(dp(10), dp(8), dp(10), dp(8))
        root.addView(search, sp)

        grid = Grid(this, d)
        root.addView(grid, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        info = TextView(this)
        info.textSize = 12f
        info.setTextColor(t.gutterFg)
        info.setBackgroundColor(t.bar)
        info.setPadding(dp(14), dp(6), dp(14), dp(6))
        root.addView(info, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, wrap))

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, max(b.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }
        val wic = WindowCompat.getInsetsController(window, root)
        wic.isAppearanceLightStatusBars = t.isLight
        wic.isAppearanceLightNavigationBars = t.isLight
        setContentView(root)
        refresh()
    }

    override fun finish() {
        data?.let { if (it.changed) result = Pair(it.docId, it.serialize()) }
        data = null
        super.finish()
    }

    private fun dp(v: Int) = Ui.dp(this, v)
    private fun blankRow(d: TableData) = ArrayList(List(d.cols) { "" })

    private fun refresh() {
        val d = data ?: return
        grid.reload(query)
        val first = if (d.header) 1 else 0
        info.text = "${grid.shown.size} of ${d.rows.size - first} rows · ${d.cols} columns · tap a cell, column or row number"
    }

    private fun menu(title: String, vararg items: Pair<String, () -> Unit>) {
        MaterialAlertDialogBuilder(this).setTitle(title)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .show()
    }

    private fun tableMenu(d: TableData) = menu(
        d.name,
        (if (d.header) "First row is data" else "First row is a header") to { d.header = !d.header; refresh() },
        "Remove empty rows" to { d.edit { d.rows.removeAll { r -> r.all { it.isBlank() } }; if (d.rows.isEmpty()) d.rows.add(arrayListOf("")) }; refresh() },
        "Trim spaces in all cells" to { d.edit { d.rows.forEach { r -> r.indices.forEach { r[it] = r[it].trim() } } }; refresh() }
    )

    private fun editCell(d: TableData, r: Int, c: Int) {
        val input = EditText(this)
        input.setText(d.rows[r][c])
        input.selectAll()
        MaterialAlertDialogBuilder(this).setTitle("Row ${r + 1}, column ${c + 1}").setView(input)
            .setPositiveButton("Save") { _, _ ->
                val v = input.text.toString()
                if (v != d.rows[r][c]) { d.edit { d.rows[r][c] = v }; refresh() }
            }
            .setNegativeButton("Cancel", null).show()
        input.requestFocus()
    }

    private fun columnMenu(d: TableData, c: Int) {
        val first = if (d.header) 1 else 0
        fun sort(desc: Boolean) {
            d.edit {
                val cmp = Comparator<ArrayList<String>> { a, b ->
                    val x = a[c].trim().toDoubleOrNull()
                    val y = b[c].trim().toDoubleOrNull()
                    if (x != null && y != null) x.compareTo(y)
                    else if (x != null) -1 else if (y != null) 1
                    else a[c].compareTo(b[c], ignoreCase = true)
                }
                val body = d.rows.drop(first).sortedWith(if (desc) cmp.reversed() else cmp)
                d.rows = ArrayList(d.rows.take(first) + body)
            }
            refresh()
        }
        fun stats() {
            val values = grid.shown.map { d.rows[it][c].trim() }
            val nums = values.mapNotNull { it.toDoubleOrNull() }
            var s = "Filled: ${values.count { it.isNotEmpty() }}\nUnique: ${values.toSet().size}"
            if (nums.isNotEmpty()) s += "\nSum: ${nums.sum()}\nAverage: ${nums.average()}\nMin: ${nums.minOrNull()}\nMax: ${nums.maxOrNull()}"
            MaterialAlertDialogBuilder(this).setTitle("Column stats").setMessage(s).setPositiveButton("OK", null).show()
        }
        menu(
            if (d.header) d.rows[0][c] else "Column ${c + 1}",
            "Sort ascending" to { sort(false) },
            "Sort descending" to { sort(true) },
            "Stats (shown rows)" to { stats() },
            "Edit header / first cell" to { editCell(d, 0, c) },
            "Insert column right" to { d.edit { d.rows.forEach { it.add(c + 1, "") } }; refresh() },
            "Delete column" to { if (d.cols > 1) { d.edit { d.rows.forEach { it.removeAt(c) } }; refresh() } }
        )
    }

    private fun rowMenu(d: TableData, r: Int) = menu(
        "Row ${r + 1}",
        "Insert row below" to { d.edit { d.rows.add(r + 1, blankRow(d)) }; refresh() },
        "Duplicate row" to { d.edit { d.rows.add(r + 1, ArrayList(d.rows[r])) }; refresh() },
        "Delete row" to { if (d.rows.size > 1) { d.edit { d.rows.removeAt(r) }; refresh() } }
    )

    /** Draws only the visible cells; header row and row numbers stay pinned. */
    @SuppressLint("ViewConstructor", "ClickableViewAccessibility")
    private inner class Grid(ctx: Context, val d: TableData) : View(ctx) {
        var shown: List<Int> = emptyList()
        private var widths = IntArray(0)
        private val rowH = dp(40)
        private val gutter = dp(52)
        private var sx = 0
        private var sy = 0
        private val scroller = OverScroller(ctx)
        private val fill = Paint()
        private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13f * resources.displayMetrics.scaledDensity }
        private val maxX get() = max(0, gutter + widths.sum() - width)
        private val maxY get() = max(0, rowH * (shown.size + 1) - height)

        private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean { scroller.forceFinished(true); return true }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                sx = (sx + dx.toInt()).coerceIn(0, maxX)
                sy = (sy + dy.toInt()).coerceIn(0, maxY)
                invalidate()
                return true
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                scroller.fling(sx, sy, -vx.toInt(), -vy.toInt(), 0, maxX, 0, maxY)
                invalidate()
                return true
            }
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                val row = if (e.y < rowH) -1 else ((e.y.toInt() - rowH + sy) / rowH)
                if (row >= shown.size) return true
                if (e.x < gutter) { if (row >= 0) rowMenu(d, shown[row]); return true }
                var x = gutter - sx
                for (c in widths.indices) {
                    x += widths[c]
                    if (e.x < x) {
                        if (row < 0) columnMenu(d, c) else editCell(d, shown[row], c)
                        break
                    }
                }
                return true
            }
        })

        fun reload(q: String) {
            val first = if (d.header) 1 else 0
            shown = (first until d.rows.size).filter { i -> q.isEmpty() || d.rows[i].any { it.contains(q, ignoreCase = true) } }
            widths = IntArray(d.cols) { c ->
                var w = 0f
                for (i in 0 until min(d.rows.size, 200)) w = max(w, text.measureText(d.rows[i][c].take(60)))
                (w.toInt() + dp(24)).coerceIn(dp(72), dp(240))
            }
            sx = min(sx, maxX)
            sy = min(sy, maxY)
            invalidate()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean = gestures.onTouchEvent(event)

        override fun computeScroll() {
            if (scroller.computeScrollOffset()) {
                sx = scroller.currX
                sy = scroller.currY
                postInvalidateOnAnimation()
            }
        }

        private fun cell(cv: Canvas, s: String, x: Int, y: Int, w: Int, color: Int, right: Boolean) {
            text.color = color
            val line = s.take(200).replace('\n', ' ')
            val cut = TextUtils.ellipsize(line, text, (w - dp(16)).toFloat(), TextUtils.TruncateAt.END).toString()
            val tx = if (right) x + w - dp(8) - text.measureText(cut) else (x + dp(8)).toFloat()
            cv.drawText(cut, tx, y + rowH / 2f - (text.ascent() + text.descent()) / 2f, text)
        }

        private fun box(cv: Canvas, l: Int, top: Int, w: Int, h: Int, color: Int) {
            fill.color = color
            cv.drawRect(l.toFloat(), top.toFloat(), (l + w).toFloat(), (top + h).toFloat(), fill)
        }

        override fun onDraw(canvas: Canvas) {
            val line = Ui.alpha(t.fg, 0x1F)
            val firstRow = sy / rowH
            val lastRow = min(shown.size - 1, (sy + height) / rowH)
            text.typeface = Typeface.DEFAULT
            for (i in firstRow..lastRow) {
                val y = rowH + i * rowH - sy
                if (i % 2 == 1) box(canvas, 0, y, width, rowH, Ui.alpha(t.fg, 0x0A))
                var x = gutter - sx
                for (c in widths.indices) {
                    if (x + widths[c] > gutter && x < width) {
                        val v = d.rows[shown[i]][c]
                        val num = v.trim().toDoubleOrNull() != null
                        cell(canvas, v, x, y, widths[c], if (num) t.number else t.fg, num)
                        box(canvas, x + widths[c] - 1, y, 1, rowH, line)
                    }
                    x += widths[c]
                }
                box(canvas, 0, y + rowH - 1, width, 1, line)
                box(canvas, 0, y, gutter, rowH, t.gutterBg)
                cell(canvas, (shown[i] + 1).toString(), 0, y, gutter, t.gutterFg, true)
            }
            box(canvas, 0, 0, width, rowH, t.bar)
            text.typeface = Typeface.DEFAULT_BOLD
            var x = gutter - sx
            for (c in widths.indices) {
                val name = if (d.header) d.rows[0][c] else "Column ${c + 1}"
                cell(canvas, name, x, 0, widths[c], t.barFg, false)
                box(canvas, x + widths[c] - 1, 0, 1, rowH, line)
                x += widths[c]
            }
            box(canvas, 0, 0, gutter, rowH, t.bar)
            box(canvas, 0, rowH - 2, width, 2, t.accent)
        }
    }
}
