package com.severcontrol.console

/** Minimal VT100/xterm screen: text, cursor movement, erase, scroll regions, SGR colours, alt screen, scrollback. */
class TermScreen(cols: Int, rows: Int, private val reply: (String) -> Unit = {}) {
    companion object { const val DEFAULT = -1; const val BOLD = 1; const val INVERSE = 2; const val UNDERLINE = 4; const val RGB = 0x1000000 }

    class Line(val cols: Int) {
        val ch = IntArray(cols) { ' '.code }; val fg = IntArray(cols) { DEFAULT }
        val bg = IntArray(cols) { DEFAULT }; val fl = IntArray(cols)
        fun text() = buildString { for (c in ch) appendCodePoint(c) }.trimEnd()
    }

    var cols = cols; private set
    var rows = rows; private set
    var cx = 0; private set
    var cy = 0; private set
    var cursorVisible = true; private set
    var appCursorKeys = false; private set
    var alt = false; private set
    private var lines = Array(rows) { Line(cols) }
    private var mainSaved: Array<Line>? = null
    val scrollback = ArrayDeque<Line>()
    private val maxScrollback = 2000
    private var fg = DEFAULT; private var bg = DEFAULT; private var fl = 0
    private var top = 0; private var bottom = rows - 1
    private var wrapPending = false
    private var savedX = 0; private var savedY = 0

    private enum class St { GROUND, ESC, CSI, OSC, OSC_ESC, SKIP1 }
    private var st = St.GROUND
    private val csi = StringBuilder()
    private var utf = 0; private var utfLeft = 0

    fun line(i: Int) = lines[i]
    fun text(): String = lines.joinToString("\n") { it.text() }

    @Synchronized fun feed(data: ByteArray, len: Int = data.size) { for (i in 0 until len) byte(data[i].toInt() and 0xff) }

    private fun byte(b: Int) {
        when (st) {
            St.GROUND -> ground(b)
            St.ESC -> esc(b)
            St.CSI -> {
                if (b in 0x40..0x7e) { st = St.GROUND; dispatchCsi(b.toChar()) }
                else if (b == 0x1b) st = St.ESC
                else if (b >= 0x20) csi.append(b.toChar())
            }
            St.OSC -> if (b == 7) st = St.GROUND else if (b == 0x1b) st = St.OSC_ESC
            St.OSC_ESC -> st = St.GROUND
            St.SKIP1 -> st = St.GROUND
        }
    }

    private fun ground(b: Int) {
        if (utfLeft > 0) {
            if (b and 0xC0 == 0x80) { utf = (utf shl 6) or (b and 0x3F); if (--utfLeft == 0) put(utf); return }
            utfLeft = 0   // malformed: fall through and treat as a new byte
        }
        when {
            b == 0x1b -> st = St.ESC
            b == 7 || b == 0 -> {}
            b == 8 -> { if (cx > 0) cx--; wrapPending = false }
            b == 9 -> { cx = minOf(cols - 1, (cx / 8 + 1) * 8); wrapPending = false }
            b == 10 || b == 11 || b == 12 -> lineFeed()
            b == 13 -> { cx = 0; wrapPending = false }
            b < 0x20 || b == 0x7f -> {}
            b < 0x80 -> put(b)
            b and 0xE0 == 0xC0 -> { utf = b and 0x1F; utfLeft = 1 }
            b and 0xF0 == 0xE0 -> { utf = b and 0x0F; utfLeft = 2 }
            b and 0xF8 == 0xF0 -> { utf = b and 0x07; utfLeft = 3 }
        }
    }

    private fun esc(b: Int) {
        st = St.GROUND
        when (b.toChar()) {
            '[' -> { st = St.CSI; csi.setLength(0) }
            ']' -> st = St.OSC
            '(', ')', '*', '+' -> st = St.SKIP1
            '7' -> { savedX = cx; savedY = cy }
            '8' -> { cx = savedX.coerceIn(0, cols - 1); cy = savedY.coerceIn(0, rows - 1) }
            'M' -> if (cy == top) scrollDown(1) else if (cy > 0) cy--
            'D' -> lineFeed()
            'E' -> { cx = 0; lineFeed() }
            'c' -> reset()
            else -> {}
        }
    }

    private fun reset() {
        lines = Array(rows) { Line(cols) }; cx = 0; cy = 0; fg = DEFAULT; bg = DEFAULT; fl = 0
        top = 0; bottom = rows - 1; wrapPending = false; alt = false; cursorVisible = true; appCursorKeys = false
    }

    private fun put(cp: Int) {
        if (wrapPending) { cx = 0; lineFeed(); wrapPending = false }
        val l = lines[cy]; l.ch[cx] = cp; l.fg[cx] = fg; l.bg[cx] = bg; l.fl[cx] = fl
        if (cx == cols - 1) wrapPending = true else cx++
    }

    private fun lineFeed() { if (cy == bottom) scrollUp(1) else if (cy < rows - 1) cy++ }

    private fun scrollUp(n: Int) = repeat(n) {
        val gone = lines[top]
        if (!alt && top == 0) { scrollback.addLast(gone); if (scrollback.size > maxScrollback) scrollback.removeFirst() }
        for (i in top until bottom) lines[i] = lines[i + 1]
        lines[bottom] = blank()
    }

    private fun scrollDown(n: Int) = repeat(n) {
        for (i in bottom downTo top + 1) lines[i] = lines[i - 1]
        lines[top] = blank()
    }

    private fun blank() = Line(cols).also { l -> if (bg != DEFAULT) l.bg.fill(bg) }

    private fun params(default: Int = 0): List<Int> {
        val s = csi.toString().trimStart('?', '>', '!', ' ')
        if (s.isEmpty()) return listOf(default)
        return s.split(';', ':').map { it.filter(Char::isDigit).toIntOrNull() ?: default }
    }

    private fun eraseCells(l: Line, from: Int, to: Int) { for (i in from until to.coerceAtMost(cols)) { l.ch[i] = ' '.code; l.fg[i] = DEFAULT; l.bg[i] = bg; l.fl[i] = 0 } }

    private fun dispatchCsi(f: Char) {
        val priv = csi.startsWith("?")
        val p = params(0)
        val n = maxOf(1, p[0])
        if (f in "ABCDEFGHdf`ae") wrapPending = false
        when (f) {
            'A' -> cy = maxOf(if (cy >= top) top else 0, cy - n)
            'B', 'e' -> cy = minOf(if (cy <= bottom) bottom else rows - 1, cy + n)
            'C', 'a' -> cx = minOf(cols - 1, cx + n)
            'D' -> cx = maxOf(0, cx - n)
            'E' -> { cx = 0; cy = minOf(rows - 1, cy + n) }
            'F' -> { cx = 0; cy = maxOf(0, cy - n) }
            'G', '`' -> cx = (n - 1).coerceIn(0, cols - 1)
            'd' -> cy = (n - 1).coerceIn(0, rows - 1)
            'H', 'f' -> { cy = (maxOf(1, p[0]) - 1).coerceIn(0, rows - 1); cx = (maxOf(1, p.getOrElse(1) { 1 }) - 1).coerceIn(0, cols - 1) }
            'J' -> when (p[0]) {
                0 -> { eraseCells(lines[cy], cx, cols); for (i in cy + 1 until rows) lines[i] = blank() }
                1 -> { for (i in 0 until cy) lines[i] = blank(); eraseCells(lines[cy], 0, cx + 1) }
                2, 3 -> for (i in 0 until rows) lines[i] = blank()
            }
            'K' -> when (p[0]) { 0 -> eraseCells(lines[cy], cx, cols); 1 -> eraseCells(lines[cy], 0, cx + 1); 2 -> eraseCells(lines[cy], 0, cols) }
            'L' -> if (cy in top..bottom) repeat(n) { for (i in bottom downTo cy + 1) lines[i] = lines[i - 1]; lines[cy] = blank() }
            'M' -> if (cy in top..bottom) repeat(n) { for (i in cy until bottom) lines[i] = lines[i + 1]; lines[bottom] = blank() }
            '@' -> { val l = lines[cy]; val k = minOf(n, cols - cx)
                for (i in cols - 1 downTo cx + k) { l.ch[i] = l.ch[i - k]; l.fg[i] = l.fg[i - k]; l.bg[i] = l.bg[i - k]; l.fl[i] = l.fl[i - k] }
                eraseCells(l, cx, cx + k) }
            'P' -> { val l = lines[cy]; val k = minOf(n, cols - cx)
                for (i in cx until cols - k) { l.ch[i] = l.ch[i + k]; l.fg[i] = l.fg[i + k]; l.bg[i] = l.bg[i + k]; l.fl[i] = l.fl[i + k] }
                eraseCells(l, cols - k, cols) }
            'X' -> eraseCells(lines[cy], cx, cx + n)
            'S' -> scrollUp(n)
            'T' -> scrollDown(n)
            'm' -> sgr(p)
            'r' -> { val t = maxOf(1, p[0]) - 1; val b = (p.getOrElse(1) { rows }.takeIf { it > 0 } ?: rows) - 1
                if (t < b && b < rows) { top = t; bottom = b }; cx = 0; cy = 0 }
            's' -> { savedX = cx; savedY = cy }
            'u' -> { cx = savedX.coerceIn(0, cols - 1); cy = savedY.coerceIn(0, rows - 1) }
            'n' -> if (p[0] == 6) reply("\u001b[${cy + 1};${cx + 1}R") else if (p[0] == 5) reply("\u001b[0n")
            'h', 'l' -> if (priv) for (m in p) setMode(m, f == 'h')
        }
    }

    private fun setMode(m: Int, on: Boolean) {
        when (m) {
            1 -> appCursorKeys = on
            25 -> cursorVisible = on
            47, 1047, 1049 -> if (on && !alt) { mainSaved = lines; lines = Array(rows) { Line(cols) }; alt = true; cx = 0; cy = 0 }
                              else if (!on && alt) { lines = mainSaved ?: lines; mainSaved = null; alt = false }
        }
    }

    private fun sgr(p: List<Int>) {
        var i = 0
        while (i < p.size) {
            val c = p[i]
            when {
                c == 0 -> { fg = DEFAULT; bg = DEFAULT; fl = 0 }
                c == 1 -> fl = fl or BOLD
                c == 4 -> fl = fl or UNDERLINE
                c == 7 -> fl = fl or INVERSE
                c == 22 -> fl = fl and BOLD.inv()
                c == 24 -> fl = fl and UNDERLINE.inv()
                c == 27 -> fl = fl and INVERSE.inv()
                c in 30..37 -> fg = c - 30
                c == 39 -> fg = DEFAULT
                c in 40..47 -> bg = c - 40
                c == 49 -> bg = DEFAULT
                c in 90..97 -> fg = c - 90 + 8
                c in 100..107 -> bg = c - 100 + 8
                (c == 38 || c == 48) && i + 1 < p.size -> {
                    val color = when (p[i + 1]) {
                        5 -> if (i + 2 < p.size) { i += 2; p[i].coerceIn(0, 255) } else { i = p.size; DEFAULT }
                        2 -> if (i + 4 < p.size) { val v = RGB or (p[i + 2] shl 16) or (p[i + 3] shl 8) or p[i + 4]; i += 4; v } else { i = p.size; DEFAULT }
                        else -> DEFAULT
                    }
                    if (c == 38) fg = color else bg = color
                }
            }
            i++
        }
    }

    @Synchronized fun resize(newCols: Int, newRows: Int) {
        if (newCols == cols && newRows == rows) return
        val old = lines
        lines = Array(newRows) { r -> Line(newCols).also { n -> if (r < old.size) { val o = old[r]; for (c in 0 until minOf(newCols, o.cols)) { n.ch[c] = o.ch[c]; n.fg[c] = o.fg[c]; n.bg[c] = o.bg[c]; n.fl[c] = o.fl[c] } } } }
        cols = newCols; rows = newRows; top = 0; bottom = newRows - 1
        cx = cx.coerceIn(0, cols - 1); cy = cy.coerceIn(0, rows - 1); wrapPending = false
    }
}
