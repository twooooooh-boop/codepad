package com.forai.codepad

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.text.Spanned
import android.util.AttributeSet
import android.util.TypedValue
import android.view.ActionMode
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import android.widget.Toast
import java.util.regex.Pattern
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Read-only CharSequence view of the current text store, so callers can keep a reference across loads. */
class StoreChars(private val src: () -> TextStore) : CharSequence {
    override val length: Int get() = src().length
    override fun get(index: Int): Char = src()[index]
    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = src().substring(startIndex, endIndex)
    override fun toString(): String = src().toString()
}

/**
 * A code editor view written from scratch for big documents. The text lives in a [TextStore] and only the
 * visible lines are laid out and drawn (fixed-width font, no word wrap), so typing and scrolling cost the same
 * whether the file has 1 thousand or 1 million lines. The public members mirror [EditorView].
 */
class FastEditor @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) :
    View(ctx, attrs), FastGlue.MirrorListener, FastGlue.MenuActions {

    var store = TextStore("")
        private set
    private val chars = StoreChars { store }
    val buffer: CharSequence get() = chars

    // ---- settings (same names as EditorView; some are not used by this editor yet) ----
    var wordWrap = true
        set(v) {
            if (field == v) return
            val top = if (height > 0 && lineH > 0) offsetOfRow(sy / lineH) else -1
            field = v
            rowsDirty = true
            if (v) sx = 0
            if (top >= 0) sy = rowOfOffset(top) * lineH
            clampScroll()
            invalidate()
        }
    var tabSize = 4
    var useSpaces = true
    var showLineNumbers = true
        set(v) {
            field = v
            invalidate()
        }
    var autoIndent = true
    var smoothSelection = false
    var smoothCaret = false
    var showWhitespace = false
    var showGuides = true
    var bracketMatch = true
    var smartBackspace = true
    var autoClose = true
    var pairs: List<PairDef> = emptyList()
    var fontSp = 14f
    var edTheme: EditorTheme? = null
        set(v) {
            field = v
            invalidate()
        }
    var tabHook: (() -> Boolean)? = null
    var onZoom: ((Float) -> Unit)? = null
    var onEdited: (() -> Unit)? = null
    var onCaretMoved: (() -> Unit)? = null
    var undoManager: UndoManager = UndoManager()
    var findPattern: Pattern? = null
        set(v) {
            field = v
            invalidate()
        }

    // ---- state ----
    private val density = resources.displayMetrics.density
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gutterPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint()
    private var charW = 10f
    private var lineH = 20
    private var baseline = 15f
    private var sx = 0
    private var sy = 0
    private var anchor = 0
    private var caret = 0
    private var maxCol = 0
    private var curS = -1
    private var curE = -1
    private var caretOn = true
    private var sliceBuf = CharArray(256)
    // word wrap: a logical line is cut into rows of rowsCols characters; rowStarts[i] = rows before line i
    private var rowStarts = IntArray(16)
    private var rowsDirty = true
    private var rowsCols = 80
    private var rowsLines = -1
    private var visLn = IntArray(64)
    private var visSeg = IntArray(64)
    private var scaleAccum = 14f
    private var dragSelecting = false
    private var actionMode: ActionMode? = null
    private val scroller = OverScroller(ctx)

    // keyboard window: the keyboard sees a small copy of the text around the caret
    private var mirror: Editable? = null
    private var wStart = 0
    private var syncing = false

    private val blink = object : Runnable {
        override fun run() {
            caretOn = !caretOn
            invalidate()
            postDelayed(this, 530L)
        }
    }

    private val gestures = GestureDetector(ctx, FastGlue.Gestures(object : FastGlue.GestureTarget {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.abortAnimation()
            return true
        }

        override fun onTap(e: MotionEvent) {
            requestFocus()
            val off = offsetAt(e.x, e.y)
            closeMenu()
            setSelection(off, off)
            showKeyboard()
        }

        override fun onLongPress(e: MotionEvent) {
            requestFocus()
            selectWordAt(offsetAt(e.x, e.y))
            dragSelecting = true
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        }

        override fun onDrag(dx: Float, dy: Float) {
            sx = (sx + dx).roundToInt()
            sy = (sy + dy).roundToInt()
            clampScroll()
            invalidate()
        }

        override fun onFling(vx: Float, vy: Float) {
            scroller.fling(sx, sy, (-vx).toInt(), (-vy).toInt(), 0, maxSx(), 0, maxSy())
            postInvalidateOnAnimation()
        }

        override fun onDoubleTap(e: MotionEvent) {
            selectWordAt(offsetAt(e.x, e.y))
            showMenu()
        }
    }))

    private val scale = ScaleGestureDetector(ctx, FastGlue.Scale(object : FastGlue.ScaleTarget {
        override fun onScaleBegin() {
            scaleAccum = fontSp
        }

        override fun onScale(factor: Float) {
            scaleAccum = (scaleAccum * factor).coerceIn(1.4f, 70f)
            val r = (scaleAccum / 0.14f).roundToInt() * 0.14f
            if (r != fontSp) {
                applyFontSize(r)
                onZoom?.invoke(r)
            }
        }
    }))

    init {
        scale.isQuickScaleEnabled = false
        isFocusable = true
        isFocusableInTouchMode = true
        isSaveEnabled = false
        textPaint.typeface = Typeface.MONOSPACE
        gutterPaint.typeface = Typeface.MONOSPACE
        gutterPaint.textAlign = Paint.Align.RIGHT
        applyFontSize(14f)
    }

    private fun dp(v: Float): Float = v * density

    // ------------------------------------------------------------------ metrics

    fun applyFontSize(sp: Float) {
        val oldLineH = lineH
        val oldCharW = charW
        val topLine = if (oldLineH > 0) sy.toFloat() / oldLineH else 0f
        val leftCol = if (oldCharW > 0f) sx / oldCharW else 0f
        val topOff = if (wordWrap && height > 0 && oldLineH > 0) offsetOfRow(sy / oldLineH) else -1
        fontSp = sp.coerceIn(1.4f, 70f)
        textPaint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, fontSp, resources.displayMetrics)
        gutterPaint.textSize = textPaint.textSize * 0.9f
        charW = textPaint.measureText("0")
        val fm = textPaint.fontMetrics
        val h = fm.descent - fm.ascent
        lineH = ceil(h * 1.12f).toInt()
        baseline = -fm.ascent + (lineH - h) / 2f
        sy = (topLine * lineH).toInt()
        sx = (leftCol * charW).toInt()
        rowsDirty = true
        if (topOff >= 0) {
            sx = 0
            sy = rowOfOffset(topOff) * lineH
        }
        clampScroll()
        invalidate()
    }

    private fun gutterWidth(): Float {
        if (!showLineNumbers) return dp(4f)
        val digits = max(3, store.lineCount.toString().length)
        return digits * gutterPaint.measureText("0") + dp(18f)
    }

    private fun textLeft(): Float = gutterWidth() + dp(4f)

    private fun maxSy(): Int = max(0, totalRows() * lineH - height + lineH * 2)
    private fun maxSx(): Int = if (wordWrap) 0 else max(0, ((maxCol + 4) * charW + textLeft() - width).toInt())

    private fun clampScroll() {
        sy = sy.coerceIn(0, maxSy())
        sx = sx.coerceIn(0, maxSx())
    }

    // ------------------------------------------------------------------ text <-> screen mapping

    private fun colOf(ls: Int, off: Int): Int {
        val st = store
        var col = 0
        var i = ls
        while (i < off) {
            col += if (st[i] == '\t') tabSize - col % tabSize else 1
            i++
        }
        return col
    }

    private fun offsetForCol(ls: Int, le: Int, col: Int): Int {
        val st = store
        var c = 0
        var i = ls
        while (i < le) {
            val w = if (st[i] == '\t') tabSize - c % tabSize else 1
            if (col < c + (w + 1) / 2) return i
            c += w
            i++
        }
        return le
    }

    // ---- word wrap helpers ----

    private fun wrapColsNow(): Int = max(8, ((width - textLeft() - dp(6f)) / charW).toInt())

    private fun ensureRows() {
        if (!wordWrap) return
        if (!rowsDirty && rowsLines == store.lineCount) return
        val cols = wrapColsNow()
        val n = store.lineCount
        if (rowStarts.size < n + 1) rowStarts = IntArray(n + 1 + n / 8)
        var acc = 0
        for (i in 0 until n) {
            rowStarts[i] = acc
            val len = store.lineEnd(i) - store.lineStart(i)
            acc += if (len <= cols) 1 else (len + cols - 1) / cols
        }
        rowStarts[n] = acc
        rowsCols = cols
        rowsLines = n
        rowsDirty = false
    }

    private fun totalRows(): Int {
        if (!wordWrap) return store.lineCount
        ensureRows()
        return rowStarts[store.lineCount]
    }

    private fun lineOfRow(vr: Int): Int {
        var lo = 0
        var hi = store.lineCount - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (rowStarts[mid] <= vr) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** Which row of a line holds [off]. A caret at the very end of the line stays on the last row. */
    private fun segOf(ls: Int, le: Int, off: Int): Int {
        val len = le - ls
        if (len <= rowsCols) return 0
        return if (off >= le) (len - 1) / rowsCols else (off - ls) / rowsCols
    }

    private fun offsetOfRow(vr0: Int): Int {
        if (!wordWrap) return store.lineStart(vr0.coerceIn(0, store.lineCount - 1))
        ensureRows()
        val vr = vr0.coerceIn(0, rowStarts[store.lineCount] - 1)
        val ln = lineOfRow(vr)
        return store.lineStart(ln) + (vr - rowStarts[ln]) * rowsCols
    }

    private fun rowOfOffset(off: Int): Int {
        val ln = store.lineOf(off)
        if (!wordWrap) return ln
        ensureRows()
        val ls = store.lineStart(ln)
        return rowStarts[ln] + segOf(ls, store.lineEnd(ln), off)
    }

    /** Offset where the visual row holding [off] starts. */
    private fun rowStartOf(off: Int): Int {
        val ln = store.lineOf(off)
        val ls = store.lineStart(ln)
        if (!wordWrap) return ls
        ensureRows()
        return ls + segOf(ls, store.lineEnd(ln), off) * rowsCols
    }

    private fun rowEndOf(off: Int): Int {
        val ln = store.lineOf(off)
        val le = store.lineEnd(ln)
        if (!wordWrap) return le
        val s0 = rowStartOf(off)
        val e = min(le, s0 + rowsCols)
        return if (e < le) max(s0, e - 1) else le
    }

    private fun offsetAt(x: Float, y: Float): Int {
        val vr = ((y + sy) / lineH).toInt().coerceIn(0, totalRows() - 1)
        val col = max(0, ((x - textLeft() + sx) / charW + 0.5f).toInt())
        if (!wordWrap) return offsetForCol(store.lineStart(vr), store.lineEnd(vr), col)
        val ln = lineOfRow(vr)
        val le = store.lineEnd(ln)
        val segS = store.lineStart(ln) + (vr - rowStarts[ln]) * rowsCols
        val segE = min(le, segS + rowsCols)
        val o = offsetForCol(segS, segE, col)
        return if (segE < le && o >= segE) max(segS, segE - 1) else o
    }

    // ------------------------------------------------------------------ drawing

    override fun onDraw(canvas: Canvas) {
        val th = edTheme ?: return
        val st = store
        val w = width.toFloat()
        val h = height
        canvas.drawColor(th.bg)
        val wrap = wordWrap
        val lc = st.lineCount
        val total = totalRows()
        val first = max(0, sy / lineH)
        val last = min(total - 1, (sy + h) / lineH)
        val tl = textLeft()
        val c0 = if (wrap) 0 else max(0, (sx / charW).toInt())
        val cols = ((w - tl) / charW).toInt() + 3
        val c1 = c0 + cols
        if (sliceBuf.size < cols + 1) sliceBuf = CharArray(cols + 64)
        val selA = min(anchor, caret)
        val selB = max(anchor, caret)
        val caretRow = rowOfOffset(caret)
        val fp = findPattern
        textPaint.color = th.fg
        var vr = first
        var ln = if (wrap) lineOfRow(first) else first
        var n = 0
        while (vr <= last && ln < lc) {
            val top = (vr * lineH - sy).toFloat()
            val bottom = top + lineH
            val ls = st.lineStart(ln)
            val le = st.lineEnd(ln)
            val seg = if (wrap) vr - rowStarts[ln] else 0
            val segS = if (wrap) ls + seg * rowsCols else ls
            val segE = if (wrap) min(le, segS + rowsCols) else le
            val lastSeg = segE >= le
            if (n >= visLn.size) {
                visLn = visLn.copyOf(n * 2)
                visSeg = visSeg.copyOf(n * 2)
            }
            visLn[n] = ln
            visSeg[n] = seg
            n++
            if (vr == caretRow && selA == selB) {
                fill.color = th.currentLine
                canvas.drawRect(0f, top, w, bottom, fill)
            }
            val nl = if (lastSeg && ln < lc - 1) 1 else 0
            if (max(selA, segS) < min(selB, segE + nl)) {
                val xs = tl + colOf(segS, max(selA, segS)) * charW - sx
                var xe = tl + colOf(segS, min(selB, segE)) * charW - sx
                if (selB > segE && nl == 1) xe += charW
                fill.color = th.selection
                canvas.drawRect(xs, top, xe, bottom, fill)
            }
            if (fp != null) drawMatches(canvas, fp, ls, le, segS, segE, top, tl, th)
            if (curS >= 0 && curE > curS && curS < (if (lastSeg) segE + 1 else segE) && curE > segS) {
                val xs = tl + colOf(segS, max(curS, segS)) * charW - sx
                val xe = tl + colOf(segS, min(curE, segE)) * charW - sx
                fill.color = (th.accent and 0x00FFFFFF) or 0x80000000.toInt()
                canvas.drawRect(xs, top, max(xe, xs + charW / 2), bottom, fill)
            }
            val len = buildSlice(segS, segE, c0, c1)
            if (len > 0) canvas.drawText(sliceBuf, 0, len, tl - sx + c0 * charW, top + baseline, textPaint)
            vr++
            if (lastSeg) ln++
        }
        if (isFocused && caretOn) {
            val top = caretRow * lineH - sy
            val x = tl + colOf(rowStartOf(caret), caret) * charW - sx
            fill.color = th.cursor
            canvas.drawRect(x, top.toFloat(), x + dp(2f), (top + lineH).toFloat(), fill)
        }
        if (showLineNumbers) {
            val gw = tl - dp(4f)
            val caretLine = st.lineOf(caret)
            fill.color = th.gutterBg
            canvas.drawRect(0f, 0f, gw, h.toFloat(), fill)
            fill.color = (th.gutterFg and 0x00FFFFFF) or 0x40000000
            canvas.drawRect(gw - 1f, 0f, gw, h.toFloat(), fill)
            for (i in 0 until n) {
                if (visSeg[i] != 0) continue
                val row = first + i
                gutterPaint.color = if (visLn[i] == caretLine) th.fg else th.gutterFg
                canvas.drawText((visLn[i] + 1).toString(), gw - dp(8f), row * lineH - sy + baseline, gutterPaint)
            }
        }
        drawScrollbar(canvas, th)
    }

    private fun drawScrollbar(canvas: Canvas, th: EditorTheme) {
        val total = totalRows() * lineH
        if (total <= height) return
        val trackH = height.toFloat()
        val thumbH = max(dp(28f), trackH * height / total)
        val y = (trackH - thumbH) * sy / max(1, maxSy())
        fill.color = (th.gutterFg and 0x00FFFFFF) or 0x66000000
        canvas.drawRect(width - dp(4f), y, width.toFloat(), y + thumbH, fill)
    }

    private fun buildSlice(ls: Int, le: Int, c0: Int, c1: Int): Int {
        val st = store
        val buf = sliceBuf
        java.util.Arrays.fill(buf, 0, min(buf.size, c1 - c0), ' ')
        var col = 0
        var i = ls
        var used = 0
        while (i < le && col < c1) {
            val ch = st[i]
            if (ch == '\t') {
                col += tabSize - col % tabSize
            } else {
                if (col >= c0) {
                    val k = col - c0
                    buf[k] = ch
                    used = k + 1
                }
                col++
            }
            i++
        }
        return used
    }

    private fun drawMatches(canvas: Canvas, p: Pattern, ls: Int, le: Int, segS: Int, segE: Int, top: Float, tl: Float, th: EditorTheme) {
        val a = if (wordWrap) max(ls, segS - 256) else ls
        val b = if (wordWrap) min(le, segE + 256) else min(le, ls + 20000)
        if (b <= a) return
        try {
            val m = p.matcher(store.substring(a, b))
            var n = 0
            while (n < 200 && m.find()) {
                if (m.end() > m.start()) {
                    val ms = max(a + m.start(), segS)
                    val me = min(a + m.end(), segE)
                    if (me > ms) {
                        val xs = tl + colOf(segS, ms) * charW - sx
                        val xe = tl + colOf(segS, me) * charW - sx
                        if (xe >= tl && xs <= width) {
                            fill.color = th.findMatch
                            canvas.drawRect(xs, top, xe, top + lineH, fill)
                        }
                    }
                }
                n++
            }
        } catch (e: Throwable) {
            // ignore bad pattern
        }
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            sx = scroller.currX
            sy = scroller.currY
            postInvalidateOnAnimation()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (wordWrap && w != oldw) {
            val top = if (!rowsDirty && lineH > 0) offsetOfRow(sy / lineH) else -1
            rowsDirty = true
            if (top >= 0) sy = rowOfOffset(top) * lineH
            sx = 0
        }
        clampScroll()
        post {
            revealCaret()
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postDelayed(blink, 530L)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(blink)
        super.onDetachedFromWindow()
    }

    // ------------------------------------------------------------------ touch and keys

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scale.onTouchEvent(event)
        if (scale.isInProgress) return true
        if (dragSelecting) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    caret = offsetAt(event.x, event.y)
                    afterSelectionChanged(true)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragSelecting = false
                    showMenu()
                }
            }
            return true
        }
        gestures.onTouchEvent(event)
        return true
    }

    private fun moveTo(off: Int, extend: Boolean) {
        val o = off.coerceIn(0, store.length)
        if (extend) setSelection(anchor, o) else setSelection(o, o)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val ctrl = event.isCtrlPressed
        val shift = event.isShiftPressed
        if (ctrl) {
            when (keyCode) {
                KeyEvent.KEYCODE_A -> {
                    setSelection(0, store.length)
                    return true
                }
                KeyEvent.KEYCODE_C -> {
                    copy()
                    return true
                }
                KeyEvent.KEYCODE_X -> {
                    cut()
                    return true
                }
                KeyEvent.KEYCODE_V -> {
                    paste()
                    return true
                }
                KeyEvent.KEYCODE_Z -> {
                    if (shift) redo() else undo()
                    return true
                }
                KeyEvent.KEYCODE_Y -> {
                    redo()
                    return true
                }
                KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_NUMPAD_ADD -> {
                    zoomBy(1.4f)
                    return true
                }
                KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> {
                    zoomBy(-1.4f)
                    return true
                }
            }
        }
        val row = store.lineOf(caret)
        when (keyCode) {
            KeyEvent.KEYCODE_DEL -> {
                backspace()
                return true
            }
            KeyEvent.KEYCODE_FORWARD_DEL -> {
                forwardDelete()
                return true
            }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                typeText("\n")
                return true
            }
            KeyEvent.KEYCODE_TAB -> if (!ctrl && !event.isAltPressed) {
                if (shift) indentSelection(true) else insertTab()
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                moveTo(caret - 1, shift)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                moveTo(caret + 1, shift)
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                moveVertical(-1, shift)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                moveVertical(1, shift)
                return true
            }
            KeyEvent.KEYCODE_MOVE_HOME -> {
                moveTo(if (ctrl) 0 else rowStartOf(caret), shift)
                return true
            }
            KeyEvent.KEYCODE_MOVE_END -> {
                moveTo(if (ctrl) store.length else rowEndOf(caret), shift)
                return true
            }
            KeyEvent.KEYCODE_PAGE_UP -> {
                moveVertical(-max(1, height / lineH - 1), shift)
                return true
            }
            KeyEvent.KEYCODE_PAGE_DOWN -> {
                moveVertical(max(1, height / lineH - 1), shift)
                return true
            }
        }
        if (!ctrl && !event.isAltPressed) {
            val u = event.unicodeChar
            if (u >= 32 && u != 127) {
                typeText(String(Character.toChars(u)))
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    fun zoomBy(delta: Float) {
        val r = (fontSp + delta).coerceIn(1.4f, 70f)
        if (r != fontSp) {
            applyFontSize(r)
            onZoom?.invoke(r)
        }
    }

    private fun moveVertical(dRows: Int, extend: Boolean) {
        if (!wordWrap) {
            val row = store.lineOf(caret)
            val col = colOf(store.lineStart(row), caret)
            val nr = row + dRows
            val off = when {
                nr < 0 -> 0
                nr >= store.lineCount -> store.length
                else -> offsetForCol(store.lineStart(nr), store.lineEnd(nr), col)
            }
            moveTo(off, extend)
            return
        }
        val tr = totalRows()
        val vr = rowOfOffset(caret)
        val col = colOf(rowStartOf(caret), caret)
        val nr = vr + dRows
        val off = when {
            nr < 0 -> 0
            nr >= tr -> store.length
            else -> {
                val ln = lineOfRow(nr)
                val le = store.lineEnd(ln)
                val segS = store.lineStart(ln) + (nr - rowStarts[ln]) * rowsCols
                val segE = min(le, segS + rowsCols)
                val o = offsetForCol(segS, segE, col)
                if (segE < le && o >= segE) max(segS, segE - 1) else o
            }
        }
        moveTo(off, extend)
    }

    private fun showKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    // ------------------------------------------------------------------ keyboard connection

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_ACTION_NONE
        val ic = BaseInputConnection(this, true)
        val m: Editable = ic.editable ?: return null
        val ws = max(0, min(anchor, caret) - WINDOW)
        val we = min(store.length, max(anchor, caret) + WINDOW)
        syncing = true
        try {
            m.replace(0, m.length, store.substring(ws, we))
            Selection.setSelection(m, anchor - ws, caret - ws)
        } finally {
            syncing = false
        }
        wStart = ws
        m.setSpan(FastGlue.Mirror(this), 0, m.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        mirror = m
        outAttrs.initialSelStart = anchor - ws
        outAttrs.initialSelEnd = caret - ws
        return ic
    }

    /** The keyboard changed its text window: apply the same change to the real text. */
    override fun onReplaced(start: Int, before: Int, count: Int, added: String) {
        if (syncing) return
        val a = wStart + start
        val removed = store.substring(a, a + before)
        store.replace(a, a + before, added)
        rowsDirty = true
        undoManager.record(a, removed, added)
        noteEdit(a)
        if (autoIndent && before == 0 && added == "\n") post { autoIndentAfterNewline(a) }
    }

    override fun onSelection(start: Int, end: Int) {
        if (syncing || start < 0 || end < 0) return
        anchor = (wStart + start).coerceIn(0, store.length)
        caret = (wStart + end).coerceIn(0, store.length)
        afterSelectionChanged(false)
    }

    private fun imm(): InputMethodManager = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    private fun syncIme() {
        val m = mirror ?: return
        val ws = wStart
        if (min(anchor, caret) < ws || max(anchor, caret) > ws + m.length) {
            restartIme()
            return
        }
        syncing = true
        try {
            BaseInputConnection.removeComposingSpans(m)
            Selection.setSelection(m, anchor - ws, caret - ws)
        } finally {
            syncing = false
        }
        imm().updateSelection(this, anchor - ws, caret - ws, -1, -1)
    }

    private fun restartIme() {
        if (mirror == null) return
        mirror = null
        post { imm().restartInput(this) }
    }

    // ------------------------------------------------------------------ selection and scrolling helpers

    fun setSelection(a: Int) = setSelection(a, a)

    fun setSelection(a: Int, b: Int) {
        val n = store.length
        anchor = a.coerceIn(0, n)
        caret = b.coerceIn(0, n)
        afterSelectionChanged(true)
    }

    private fun afterSelectionChanged(syncKeyboard: Boolean) {
        caretOn = true
        revealCaret()
        invalidate()
        if (syncKeyboard) syncIme()
        if (anchor == caret) closeMenu()
        onCaretMoved?.invoke()
    }

    private fun revealCaret() {
        if (height <= 0) return
        val row = rowOfOffset(caret)
        val top = row * lineH
        if (top < sy) sy = top else if (top + lineH > sy + height) sy = top + lineH - height
        if (wordWrap) {
            sx = 0
            clampScroll()
            return
        }
        val tl = textLeft()
        val x = colOf(store.lineStart(store.lineOf(caret)), caret) * charW
        val avail = width - tl
        if (x < sx) sx = max(0, (x - avail / 4).toInt()) else if (x + charW * 2 > sx + avail) sx = (x + charW * 2 - avail).toInt()
        clampScroll()
    }

    fun revealOffset(off: Int) {
        if (height <= 0) return
        val o = off.coerceIn(0, store.length)
        val row = rowOfOffset(o)
        val top = row * lineH
        if (top < sy || top + lineH > sy + height) sy = top - height / 3
        val x = colOf(store.lineStart(store.lineOf(o)), o) * charW
        val avail = width - textLeft()
        if (wordWrap) sx = 0 else if (x < sx || x > sx + avail - 20) sx = max(0, (x - avail / 3).toInt())
        clampScroll()
        invalidate()
    }

    private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_'

    private fun selectWordAt(off: Int) {
        val st = store
        val ls = st.lineStartOf(off)
        val le = st.lineEndOf(off)
        var a = off.coerceIn(ls, le)
        var b = a
        while (a > ls && isWordChar(st[a - 1])) a--
        while (b < le && isWordChar(st[b])) b++
        if (a == b && b < le) b++
        setSelection(a, b)
    }

    // ------------------------------------------------------------------ editing

    private fun noteEdit(at: Int) {
        val ln = store.lineOf(at)
        val len = store.lineEnd(ln) - store.lineStart(ln)
        if (len > maxCol) maxCol = len
        curS = -1
        caretOn = true
        invalidate()
        onEdited?.invoke()
    }

    private fun mapPos(p: Int, a: Int, b: Int, n: Int): Int = when {
        p <= a -> p
        p >= b -> p + n - (b - a)
        else -> a + n
    }

    /** Edit that does not come from the keyboard; the keyboard window is rebuilt afterwards. */
    private fun doReplace(a: Int, b: Int, text: String) {
        val a2 = a.coerceIn(0, store.length)
        val b2 = b.coerceIn(a2, store.length)
        val removed = store.substring(a2, b2)
        store.replace(a2, b2, text)
        rowsDirty = true
        undoManager.record(a2, removed, text)
        anchor = mapPos(anchor, a2, b2, text.length)
        caret = mapPos(caret, a2, b2, text.length)
        noteEdit(a2)
        restartIme()
    }

    /** Typing-style edit: goes through the keyboard window when possible so the keyboard stays in sync. */
    private fun replaceSel(a: Int, b: Int, text: String) {
        val m = mirror
        val ws = wStart
        if (m != null && a >= ws && b <= ws + m.length) {
            BaseInputConnection.removeComposingSpans(m)
            m.replace(a - ws, b - ws, text)
            val c = a + text.length - ws
            Selection.setSelection(m, c)
            imm().updateSelection(this, c, c, -1, -1)
        } else {
            doReplace(a, b, text)
            setSelection(a + text.length)
        }
    }

    private fun leadingWhitespace(from: Int, to: Int): String {
        var k = from
        while (k < to && (store[k] == ' ' || store[k] == '\t')) k++
        return store.substring(from, k)
    }

    private fun typeText(s: String) {
        val a = min(anchor, caret)
        val b = max(anchor, caret)
        if (s == "\n" && autoIndent) {
            val ls = store.lineStartOf(a)
            var text = "\n" + leadingWhitespace(ls, a)
            var k = a
            while (k > ls && (store[k - 1] == ' ' || store[k - 1] == '\t')) k--
            if (k > ls && "{([".indexOf(store[k - 1]) >= 0) text += indentUnit()
            replaceSel(a, b, text)
        } else {
            replaceSel(a, b, s)
        }
    }

    /** The keyboard inserted a bare newline itself; add the indentation of the previous line. */
    private fun autoIndentAfterNewline(nlPos: Int) {
        if (nlPos < 0 || nlPos >= store.length || store[nlPos] != '\n') return
        val ls = store.lineStartOf(nlPos)
        val indent = leadingWhitespace(ls, nlPos)
        var k = nlPos
        while (k > ls && (store[k - 1] == ' ' || store[k - 1] == '\t')) k--
        val extra = if (k > ls && "{([".indexOf(store[k - 1]) >= 0) indentUnit() else ""
        val add = indent + extra
        if (add.isEmpty() || caret != nlPos + 1) return
        doReplace(nlPos + 1, nlPos + 1, add)
        setSelection(nlPos + 1 + add.length)
    }

    private fun backspace() {
        val a = min(anchor, caret)
        val b = max(anchor, caret)
        if (b > a) {
            replaceSel(a, b, "")
            return
        }
        if (a == 0) return
        var from = a - 1
        val ls = store.lineStartOf(a)
        if (smartBackspace && useSpaces && a - ls > 0) {
            var allSpaces = true
            for (i in ls until a) if (store[i] != ' ') {
                allSpaces = false
                break
            }
            if (allSpaces) {
                val col = a - ls
                from = a - ((col - 1) % tabSize + 1)
            }
        } else if (a >= 2 && Character.isLowSurrogate(store[a - 1]) && Character.isHighSurrogate(store[a - 2])) {
            from = a - 2
        }
        replaceSel(max(0, from), a, "")
    }

    private fun forwardDelete() {
        val a = min(anchor, caret)
        val b = max(anchor, caret)
        if (b > a) replaceSel(a, b, "") else if (a < store.length) replaceSel(a, a + 1, "")
    }

    fun setContent(s: String) {
        store = TextStore(s)
        rowsDirty = true
        anchor = 0
        caret = 0
        sx = 0
        sy = 0
        curS = -1
        var mc = 0
        for (i in 0 until store.lineCount) mc = max(mc, store.lineEnd(i) - store.lineStart(i))
        maxCol = mc
        closeMenu()
        restartIme()
        invalidate()
    }

    fun setLanguage(l: Lang) {
        // no syntax colours in this editor yet
    }

    fun scheduleSpans(delay: Long = 40L) {
        invalidate()
    }

    fun undo(): Boolean {
        val e = undoManager.popUndo() ?: return false
        applyEdit(e.start, e.after.length, e.before)
        return true
    }

    fun redo(): Boolean {
        val e = undoManager.popRedo() ?: return false
        applyEdit(e.start, e.before.length, e.after)
        return true
    }

    private fun applyEdit(start: Int, removeLen: Int, text: String) {
        val a = start.coerceIn(0, store.length)
        store.replace(a, min(store.length, a + removeLen), text)
        rowsDirty = true
        anchor = a + text.length
        caret = anchor
        noteEdit(a)
        restartIme()
        afterSelectionChanged(false)
    }

    // ---- clipboard ----
    private fun clip(): ClipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private fun selectedText(): String = store.substring(min(anchor, caret), max(anchor, caret))

    fun copy() {
        val t = selectedText()
        if (t.isEmpty()) return
        if (t.length > 400_000) {
            Toast.makeText(context, "Selection is too large to copy", Toast.LENGTH_SHORT).show()
            return
        }
        clip().setPrimaryClip(ClipData.newPlainText("CodePad", t))
    }

    fun cut() {
        if (anchor == caret) return
        copy()
        replaceSel(min(anchor, caret), max(anchor, caret), "")
    }

    fun paste() {
        val c = clip().primaryClip ?: return
        if (c.itemCount == 0) return
        val t = c.getItemAt(0).coerceToText(context)?.toString()?.replace("\r\n", "\n")?.replace('\r', '\n') ?: return
        if (t.isEmpty()) return
        val a = min(anchor, caret)
        val b = max(anchor, caret)
        doReplace(a, b, t)
        setSelection(a + t.length)
    }

    // ---- floating menu ----
    private fun showMenu() {
        if (actionMode == null) actionMode = startActionMode(FastGlue.SelectionMenu(this), ActionMode.TYPE_FLOATING)
        else actionMode?.invalidateContentRect()
    }

    private fun closeMenu() {
        actionMode?.finish()
        actionMode = null
    }

    override fun onAction(id: Int): Boolean {
        when (id) {
            FastGlue.SelectionMenu.COPY -> copy()
            FastGlue.SelectionMenu.CUT -> cut()
            FastGlue.SelectionMenu.PASTE -> paste()
            FastGlue.SelectionMenu.SELECT_ALL -> setSelection(0, store.length)
        }
        return true
    }

    override fun hasSelection(): Boolean = anchor != caret

    override fun onMenuClosed() {
        actionMode = null
    }

    override fun contentRect(): Rect {
        val row = rowOfOffset(min(anchor, caret))
        val x = (textLeft() + colOf(rowStartOf(min(anchor, caret)), min(anchor, caret)) * charW - sx).toInt()
        val y = row * lineH - sy
        return Rect(x, y, x + 2, y + lineH)
    }

    // ------------------------------------------------------------------ API used by the rest of the app

    val selectionStart: Int get() = anchor
    val selectionEnd: Int get() = caret

    fun indentUnit(): String = if (useSpaces) " ".repeat(tabSize) else "\t"
    fun lineStart(pos: Int): Int = store.lineStartOf(pos)
    fun lineOfOffset(off: Int): Int = store.lineOf(off)
    fun offsetOfLine(oneBased: Int): Int = store.lineStart(oneBased - 1)
    fun totalLines(): Int = store.lineCount

    fun replaceRange(s: Int, e: Int, str: String) = doReplace(s, e, str)

    fun replaceSelectionRaw(str: String) {
        val a = min(anchor, caret)
        val b = max(anchor, caret)
        doReplace(a, b, str)
        setSelection(a + str.length)
    }

    fun insertAtCaret(s: String) = replaceSelectionRaw(s)

    fun replaceAllText(s: String) {
        val keep = min(max(0, anchor), s.length)
        doReplace(0, store.length, s)
        setSelection(keep)
    }

    fun insertTab() {
        val a = min(anchor, caret)
        val b = max(anchor, caret)
        if (a == b && tabHook?.invoke() == true) return
        if (store.substring(a, b).indexOf('\n') >= 0) {
            indentSelection(false)
            return
        }
        val str = if (useSpaces) " ".repeat(tabSize - (a - store.lineStartOf(a)) % tabSize) else "\t"
        replaceSel(a, b, str)
    }

    fun moveCaret(d: Int) = setSelection((caret + d).coerceIn(0, store.length))

    fun moveCaretVertical(up: Boolean) = moveVertical(if (up) -1 else 1, false)

    private fun selLineRange(): IntArray {
        val a = min(anchor, caret)
        var b = max(anchor, caret)
        if (b > a && b > 0 && store[b - 1] == '\n') b--
        return intArrayOf(store.lineStartOf(a), store.lineEndOf(b))
    }

    fun selectLine() {
        val r = selLineRange()
        setSelection(r[0], r[1])
    }

    fun duplicateLines() {
        val r = selLineRange()
        val a = anchor
        val b = caret
        val block = store.substring(r[0], r[1])
        doReplace(r[1], r[1], "\n" + block)
        val d = block.length + 1
        setSelection(a + d, b + d)
    }

    fun deleteLines() {
        val r = selLineRange()
        var s = r[0]
        var e = r[1]
        if (e < store.length) e++ else if (s > 0) s--
        doReplace(s, e, "")
        setSelection(s)
    }

    fun moveLines(up: Boolean) {
        val r = selLineRange()
        val s = r[0]
        val e = r[1]
        val a = anchor
        val b = caret
        if (up) {
            if (s == 0) return
            val ps = store.lineStartOf(s - 1)
            val prev = store.substring(ps, s - 1)
            val block = store.substring(s, e)
            doReplace(ps, e, block + "\n" + prev)
            val d = prev.length + 1
            setSelection(a - d, b - d)
        } else {
            if (e >= store.length) return
            val ne = store.lineEndOf(e + 1)
            val next = store.substring(e + 1, ne)
            val block = store.substring(s, e)
            doReplace(s, ne, next + "\n" + block)
            val d = next.length + 1
            setSelection(a + d, b + d)
        }
    }

    fun toggleComment(prefix: String) {
        val r = selLineRange()
        val lines = store.substring(r[0], r[1]).split("\n")
        val allCommented = lines.filter { it.isNotBlank() }.all { it.trimStart().startsWith(prefix) }
        val out = StringBuilder()
        for ((i, ln) in lines.withIndex()) {
            if (i > 0) out.append('\n')
            if (ln.isBlank()) {
                out.append(ln)
                continue
            }
            val indent = ln.length - ln.trimStart().length
            if (allCommented) {
                var rest = ln.substring(indent + prefix.length)
                if (rest.startsWith(" ")) rest = rest.substring(1)
                out.append(ln, 0, indent).append(rest)
            } else {
                out.append(ln, 0, indent).append(prefix).append(' ').append(ln, indent, ln.length)
            }
        }
        doReplace(r[0], r[1], out.toString())
        setSelection(r[0], r[0] + out.length)
    }

    fun indentSelection(unindent: Boolean) {
        val r = selLineRange()
        val lines = store.substring(r[0], r[1]).split("\n")
        val unit = indentUnit()
        val out = StringBuilder()
        for ((i, ln) in lines.withIndex()) {
            if (i > 0) out.append('\n')
            if (!unindent) {
                if (ln.isEmpty()) out.append(ln) else out.append(unit).append(ln)
            } else {
                var n = 0
                if (ln.startsWith("\t")) {
                    n = 1
                } else {
                    while (n < tabSize && n < ln.length && ln[n] == ' ') n++
                }
                out.append(ln, n, ln.length)
            }
        }
        doReplace(r[0], r[1], out.toString())
        setSelection(r[0], r[0] + out.length)
    }

    fun transformText(f: (String) -> String): String? {
        val a = min(anchor, caret)
        val b = max(anchor, caret)
        val hasSel = b > a
        val s0 = if (hasSel) a else 0
        val e0 = if (hasSel) b else store.length
        val src = store.substring(s0, e0)
        val out = try {
            f(src)
        } catch (ex: Exception) {
            return ex.message ?: "Failed"
        }
        if (out == src) return null
        doReplace(s0, e0, out)
        if (hasSel) setSelection(s0, s0 + out.length) else setSelection(a)
        return null
    }

    fun jumpToMatchingBracket(): Boolean = false

    // ---- find support ----
    fun showMatch(s: Int, e: Int) {
        curS = s
        curE = e
        revealOffset(s)
        invalidate()
    }

    fun hasMatch(): Boolean = curS >= 0 && curE > curS && curE <= store.length
    fun matchStart(): Int = curS
    fun matchEnd(): Int = curE

    fun clearMatch() {
        curS = -1
        invalidate()
    }

    private companion object {
        const val WINDOW = 600
    }
}
