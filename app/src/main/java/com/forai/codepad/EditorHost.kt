package com.forai.codepad

import android.view.View
import java.util.regex.Pattern

/**
 * The rest of the app talks to this class. It forwards every call to the classic [EditorView] (syntax colours,
 * word wrap, everything) or, for big documents, to the [FastEditor] that stays smooth at any size.
 */
class EditorHost(val classic: EditorView, val fast: FastEditor) {
    var useFast = false
        private set

    /** Chooses which editor shows the next document. The previously visible state is carried over. */
    fun setFastMode(on: Boolean) {
        if (on == useFast) return
        val vis = visibility
        useFast = on
        visibility = vis
    }

    val view: View get() = if (useFast) fast else classic

    var visibility: Int
        get() = view.visibility
        set(v) {
            classic.visibility = if (useFast) View.GONE else v
            fast.visibility = if (useFast) v else View.GONE
        }

    fun requestFocus(): Boolean = view.requestFocus()

    // ---- text ----
    val buffer: CharSequence get() = if (useFast) fast.buffer else classic.buffer
    val selectionStart: Int get() = if (useFast) fast.selectionStart else classic.selectionStart
    val selectionEnd: Int get() = if (useFast) fast.selectionEnd else classic.selectionEnd
    val isLoadingContent: Boolean get() = !useFast && classic.isLoadingContent

    fun setSelection(a: Int) = if (useFast) fast.setSelection(a) else classic.setSelection(a)
    fun setSelection(a: Int, b: Int) = if (useFast) fast.setSelection(a, b) else classic.setSelection(a, b)
    fun setContent(s: String) = if (useFast) fast.setContent(s) else classic.setContent(s)
    fun setContentChunked(s: String, onProgress: (Int, Int) -> Unit, onDone: () -> Unit, onFail: () -> Unit) =
        classic.setContentChunked(s, onProgress, onDone, onFail)
    fun cancelChunkedLoad() = classic.cancelChunkedLoad()
    fun setLanguage(l: Lang) {
        classic.setLanguage(l)
        fast.setLanguage(l)
    }
    fun scheduleSpans(delay: Long = 40L) = if (useFast) fast.scheduleSpans(delay) else classic.scheduleSpans(delay)

    fun undo(): Boolean = if (useFast) fast.undo() else classic.undo()
    fun redo(): Boolean = if (useFast) fast.redo() else classic.redo()

    // ---- editing helpers ----
    fun indentUnit(): String = if (useFast) fast.indentUnit() else classic.indentUnit()
    fun lineStart(pos: Int): Int = if (useFast) fast.lineStart(pos) else classic.lineStart(pos)
    fun lineOfOffset(off: Int): Int = if (useFast) fast.lineOfOffset(off) else classic.lineOfOffset(off)
    fun offsetOfLine(oneBased: Int): Int = if (useFast) fast.offsetOfLine(oneBased) else classic.offsetOfLine(oneBased)
    fun totalLines(): Int = if (useFast) fast.totalLines() else classic.totalLines()
    fun revealOffset(off: Int) = if (useFast) fast.revealOffset(off) else classic.revealOffset(off)
    fun replaceRange(s: Int, e: Int, str: String) = if (useFast) fast.replaceRange(s, e, str) else classic.replaceRange(s, e, str)
    fun replaceSelectionRaw(str: String) = if (useFast) fast.replaceSelectionRaw(str) else classic.replaceSelectionRaw(str)
    fun insertAtCaret(s: String) = if (useFast) fast.insertAtCaret(s) else classic.insertAtCaret(s)
    fun replaceAllText(s: String) = if (useFast) fast.replaceAllText(s) else classic.replaceAllText(s)
    fun insertTab() = if (useFast) fast.insertTab() else classic.insertTab()
    fun moveCaret(d: Int) = if (useFast) fast.moveCaret(d) else classic.moveCaret(d)
    fun moveCaretVertical(up: Boolean) = if (useFast) fast.moveCaretVertical(up) else classic.moveCaretVertical(up)
    fun selectLine() = if (useFast) fast.selectLine() else classic.selectLine()
    fun duplicateLines() = if (useFast) fast.duplicateLines() else classic.duplicateLines()
    fun deleteLines() = if (useFast) fast.deleteLines() else classic.deleteLines()
    fun moveLines(up: Boolean) = if (useFast) fast.moveLines(up) else classic.moveLines(up)
    fun toggleComment(prefix: String) = if (useFast) fast.toggleComment(prefix) else classic.toggleComment(prefix)
    fun indentSelection(unindent: Boolean) = if (useFast) fast.indentSelection(unindent) else classic.indentSelection(unindent)
    fun transformText(f: (String) -> String): String? = if (useFast) fast.transformText(f) else classic.transformText(f)
    fun jumpToMatchingBracket(): Boolean = if (useFast) fast.jumpToMatchingBracket() else classic.jumpToMatchingBracket()
    fun applyFontSize(sp: Float) {
        classic.applyFontSize(sp)
        fast.applyFontSize(sp)
    }

    // ---- find ----
    var findPattern: Pattern?
        get() = classic.findPattern
        set(v) {
            classic.findPattern = v
            fast.findPattern = v
        }
    fun showMatch(s: Int, e: Int) = if (useFast) fast.showMatch(s, e) else classic.showMatch(s, e)
    fun hasMatch(): Boolean = if (useFast) fast.hasMatch() else classic.hasMatch()
    fun matchStart(): Int = if (useFast) fast.matchStart() else classic.matchStart()
    fun matchEnd(): Int = if (useFast) fast.matchEnd() else classic.matchEnd()
    fun clearMatch() = if (useFast) fast.clearMatch() else classic.clearMatch()

    // ---- settings and callbacks, applied to both editors ----
    var wordWrap: Boolean
        get() = classic.wordWrap
        set(v) {
            classic.wordWrap = v
            fast.wordWrap = v
        }
    var tabSize: Int
        get() = classic.tabSize
        set(v) {
            classic.tabSize = v
            fast.tabSize = v
        }
    var useSpaces: Boolean
        get() = classic.useSpaces
        set(v) {
            classic.useSpaces = v
            fast.useSpaces = v
        }
    var showLineNumbers: Boolean
        get() = classic.showLineNumbers
        set(v) {
            classic.showLineNumbers = v
            fast.showLineNumbers = v
        }
    var autoIndent: Boolean
        get() = classic.autoIndent
        set(v) {
            classic.autoIndent = v
            fast.autoIndent = v
        }
    var smoothSelection: Boolean
        get() = classic.smoothSelection
        set(v) {
            classic.smoothSelection = v
            fast.smoothSelection = v
        }
    var smoothCaret: Boolean
        get() = classic.smoothCaret
        set(v) {
            classic.smoothCaret = v
            fast.smoothCaret = v
        }
    var showWhitespace: Boolean
        get() = classic.showWhitespace
        set(v) {
            classic.showWhitespace = v
            fast.showWhitespace = v
        }
    var showGuides: Boolean
        get() = classic.showGuides
        set(v) {
            classic.showGuides = v
            fast.showGuides = v
        }
    var bracketMatch: Boolean
        get() = classic.bracketMatch
        set(v) {
            classic.bracketMatch = v
            fast.bracketMatch = v
        }
    var smartBackspace: Boolean
        get() = classic.smartBackspace
        set(v) {
            classic.smartBackspace = v
            fast.smartBackspace = v
        }
    var autoClose: Boolean
        get() = classic.autoClose
        set(v) {
            classic.autoClose = v
            fast.autoClose = v
        }
    var pairs: List<PairDef>
        get() = classic.pairs
        set(v) {
            classic.pairs = v
            fast.pairs = v
        }
    val fontSp: Float get() = if (useFast) fast.fontSp else classic.fontSp
    var edTheme: EditorTheme?
        get() = classic.edTheme
        set(v) {
            classic.edTheme = v
            fast.edTheme = v
        }
    var undoManager: UndoManager
        get() = classic.undoManager
        set(v) {
            classic.undoManager = v
            fast.undoManager = v
        }
    var tabHook: (() -> Boolean)?
        get() = classic.tabHook
        set(v) {
            classic.tabHook = v
            fast.tabHook = v
        }
    var onZoom: ((Float) -> Unit)?
        get() = classic.onZoom
        set(v) {
            classic.onZoom = v
            fast.onZoom = v
        }
    var onEdited: (() -> Unit)?
        get() = classic.onEdited
        set(v) {
            classic.onEdited = v
            fast.onEdited = v
        }
    var onCaretMoved: (() -> Unit)?
        get() = classic.onCaretMoved
        set(v) {
            classic.onCaretMoved = v
            fast.onCaretMoved = v
        }
}
