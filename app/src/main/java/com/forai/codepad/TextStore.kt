package com.forai.codepad

/**
 * Text storage for the fast editor: a gap buffer (cheap edits at the caret) plus an incrementally
 * maintained table of line starts. Nothing here is proportional to the file size except shifting the
 * line table after an edit, so typing stays fast on very large documents.
 */
class TextStore(initial: CharSequence = "") {
    private var buf: CharArray
    private var gapStart: Int
    private var gapEnd: Int

    // lineStarts[k] = offset where line k begins; lineStarts[0] == 0
    private var lineStarts = IntArray(16)
    var lineCount = 1
        private set

    init {
        val n = initial.length
        buf = CharArray(n + GAP + n / 8)
        if (initial is String) initial.toCharArray(buf, 0, 0, n)
        else for (i in 0 until n) buf[i] = initial[i]
        gapStart = n
        gapEnd = buf.size
        rebuildLines()
    }

    val length: Int get() = buf.size - (gapEnd - gapStart)

    operator fun get(i: Int): Char = if (i < gapStart) buf[i] else buf[i + (gapEnd - gapStart)]

    fun getChars(start: Int, end: Int, dst: CharArray, dstOff: Int) {
        var d = dstOff
        if (start < gapStart) {
            val e = minOf(end, gapStart)
            System.arraycopy(buf, start, dst, d, e - start)
            d += e - start
        }
        if (end > gapStart) {
            val s = maxOf(start, gapStart)
            val gl = gapEnd - gapStart
            System.arraycopy(buf, s + gl, dst, d, end - s)
        }
    }

    fun substring(start: Int, end: Int): String {
        if (end <= start) return ""
        val a = CharArray(end - start)
        getChars(start, end, a, 0)
        return String(a)
    }

    override fun toString(): String = substring(0, length)

    fun lineStart(line: Int): Int = lineStarts[line.coerceIn(0, lineCount - 1)]

    /** End of the line, before its newline. */
    fun lineEnd(line: Int): Int {
        val k = line.coerceIn(0, lineCount - 1)
        return if (k + 1 < lineCount) lineStarts[k + 1] - 1 else length
    }

    /** Index of the line containing [offset]. */
    fun lineOf(offset: Int): Int {
        val o = offset.coerceIn(0, length)
        var lo = 0
        var hi = lineCount - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (lineStarts[mid] <= o) lo = mid else hi = mid - 1
        }
        return lo
    }

    fun lineStartOf(offset: Int): Int = lineStarts[lineOf(offset)]
    fun lineEndOf(offset: Int): Int = lineEnd(lineOf(offset))

    /** Replaces [start,end) with [s]. */
    fun replace(start: Int, end: Int, s: CharSequence) {
        val a = start.coerceIn(0, length)
        val b = end.coerceIn(a, length)
        val n = s.length
        val delta = n - (b - a)
        val firstLine = lineOf(a)
        val lastLine = lineOf(b)           // lines firstLine+1..lastLine start inside (a,b] and disappear
        var added = 0
        for (i in 0 until n) if (s[i] == '\n') added++

        // text
        moveGap(a)
        gapEnd += (b - a)                  // swallow the removed text
        ensureGap(n)
        for (i in 0 until n) buf[gapStart + i] = s[i]
        gapStart += n

        // line table
        val removed = lastLine - firstLine
        val newCount = lineCount - removed + added
        if (newCount > lineStarts.size) lineStarts = lineStarts.copyOf(maxOf(newCount + 16, lineStarts.size * 2))
        if (added != removed) {
            System.arraycopy(lineStarts, lastLine + 1, lineStarts, firstLine + 1 + added, lineCount - (lastLine + 1))
        }
        var k = firstLine + 1
        for (i in 0 until n) if (s[i] == '\n') lineStarts[k++] = a + i + 1
        lineCount = newCount
        if (delta != 0) for (i in firstLine + 1 + added until lineCount) lineStarts[i] += delta
    }

    private fun rebuildLines() {
        val n = length
        var cnt = 1
        for (i in 0 until n) if (this[i] == '\n') cnt++
        lineStarts = IntArray(maxOf(16, cnt + cnt / 8))
        var k = 1
        lineStarts[0] = 0
        for (i in 0 until n) if (this[i] == '\n') lineStarts[k++] = i + 1
        lineCount = cnt
    }

    private fun moveGap(pos: Int) {
        if (pos == gapStart) return
        val gl = gapEnd - gapStart
        if (pos < gapStart) {
            System.arraycopy(buf, pos, buf, pos + gl, gapStart - pos)
        } else {
            System.arraycopy(buf, gapEnd, buf, gapStart, pos - gapStart)
        }
        gapStart = pos
        gapEnd = pos + gl
    }

    private fun ensureGap(need: Int) {
        if (gapEnd - gapStart >= need) return
        val tail = buf.size - gapEnd
        val newSize = buf.size + maxOf(need, buf.size / 2) + GAP
        val nb = CharArray(newSize)
        System.arraycopy(buf, 0, nb, 0, gapStart)
        System.arraycopy(buf, gapEnd, nb, newSize - tail, tail)
        gapEnd = newSize - tail
        buf = nb
    }

    private companion object {
        const val GAP = 4096
    }
}
