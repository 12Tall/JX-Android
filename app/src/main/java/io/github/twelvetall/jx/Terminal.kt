package io.github.twelvetall.jx

private const val ESC = 27
private const val BLANK = 32
const val GLYPH = 0x1fffff

private fun wide(c: Int) = c in 0x1100..0x115f || c in 0x2e80..0xa4cf ||
    c in 0xac00..0xd7a3 || c in 0xf900..0xfaff || c in 0xfe10..0xfe6f ||
    c in 0xff01..0xff60 || c in 0x1f300..0x1faff || c in 0x20000..0x3fffd

// A zero glyph marks the second half of a wide character.
class Screen(val cols: Int, val rows: Int) {
    val lines = Array(rows) { IntArray(cols) { BLANK } }
    var x = 0
    var y = 0
    var wrap = false

    fun copy(w: Int = cols, h: Int = rows): Screen {
        val dest = Screen(w, h)
        val offset = (y - h + 1).coerceAtLeast(0)
        for (r in 0 until minOf(h, rows - offset)) {
            val line = dest.lines[r]
            lines[r + offset].copyInto(line, endIndex = minOf(cols, w))
            if (wide(line.last() and GLYPH)) line[w - 1] = BLANK
        }
        dest.x = x.coerceAtMost(w - 1)
        dest.y = y - offset
        dest.wrap = wrap && w == cols
        return dest
    }

    fun erase(from: Int, until: Int) {
        val line = lines[y]
        val left = if (from > 0 && line[from] and GLYPH == 0) from - 1 else from
        val right = if (until < cols && line[until] and GLYPH == 0) until + 1 else until
        line.fill(BLANK, left, right)
    }

    fun down() {
        if (y < rows - 1) y++ else {
            val first = lines[0]
            lines.copyInto(lines, 0, 1)
            first.fill(BLANK)
            lines[y] = first
        }
        wrap = false
    }

    fun put(c: Int, style: Int) {
        val size = if (wide(c)) 2 else 1
        if (wrap || x + size > cols) { down(); x = 0 }
        erase(x, x + size)
        lines[y][x] = style or c
        if (size == 2) lines[y][x + 1] = style
        x += size
        if (x == cols) { x--; wrap = true }
    }

    fun text() = lines.joinToString("\n") { line ->
        buildString { for (cell in line) if (cell and GLYPH != 0) appendCodePoint(cell and GLYPH) }.trimEnd()
    }
}

class Terminal(cols: Int = 80, rows: Int = 24) {
    private var screen = Screen(cols.coerceIn(2, 240), rows.coerceIn(1, 100))
    private var saved: Screen? = null
    private var style = 0
    private var dirty = true
    private var tracking = false
    private var sgr = false
    @Volatile var cursor = true
        private set
    val mouse get() = tracking && sgr
    private var high: Char? = null
    private val parameters = StringBuilder()
    private enum class State { TEXT, ESCAPE, CSI, SKIP, STRING, END, INTERMEDIATE }
    private var state = State.TEXT

    @Synchronized fun resize(cols: Int, rows: Int) {
        val w = cols.coerceIn(2, 240)
        val h = rows.coerceIn(1, 100)
        if (screen.cols == w && screen.rows == h) return
        screen = screen.copy(w, h)
        saved = saved?.copy(w, h)
        dirty = true
    }

    @Synchronized fun snapshot(changedOnly: Boolean = false): Screen? {
        if (changedOnly && !dirty) return null
        if (changedOnly) dirty = false
        return screen.copy()
    }

    @Synchronized fun pointer(x: Int, y: Int, drag: Boolean, up: Boolean): String? {
        if (!mouse) return null
        val cx = x.coerceIn(1, screen.cols)
        val cy = y.coerceIn(1, screen.rows)
        return "\u001b[<${if (drag) 32 else 0};$cx;$cy${if (up) 'm' else 'M'}"
    }

    @Synchronized fun feed(text: String) {
        for (c in text) {
            val h = high
            high = null
            if (h != null) {
                if (c.isLowSurrogate()) { accept(Character.toCodePoint(h, c)); continue }
                accept(0xfffd)
            }
            if (c.isHighSurrogate()) high = c else accept(if (c.isLowSurrogate()) 0xfffd else c.code)
        }
        dirty = true
    }

    private fun accept(c: Int) {
        if (c == ESC) {
            state = if (state == State.STRING || state == State.END) State.END else State.ESCAPE
            return
        }
        when (state) {
            State.STRING -> if (c == 7 || c == 0x9c) state = State.TEXT
            State.END -> state = if (c == 92) State.TEXT else State.STRING
            State.ESCAPE -> state = when (c.toChar()) {
                '[' -> { parameters.clear(); State.CSI }
                ']', 'P', '^', '_', 'X' -> State.STRING
                in ' '..'/' -> State.INTERMEDIATE
                else -> State.TEXT
            }
            State.INTERMEDIATE -> if (c !in 32..47) state = State.TEXT
            State.CSI, State.SKIP -> if (c in 64..126) {
                if (state == State.CSI) command(c.toChar())
                state = State.TEXT
            } else if (parameters.length < 80 && c in 32..63) parameters.append(c.toChar())
            else state = State.SKIP
            State.TEXT -> with(screen) {
                when (c) {
                    8 -> { x = maxOf(0, x - 1); wrap = false }
                    9 -> { x = minOf(cols - 1, x / 8 * 8 + 8); wrap = false }
                    10, 11, 12 -> down()
                    13 -> { x = 0; wrap = false }
                    in 0..31, in 127..159, in 0x300..0x36f, in 0x200b..0x200f,
                    in 0xfe00..0xfe0f, 0xfeff -> Unit
                    else -> put(c, style)
                }
            }
        }
    }

    private fun command(op: Char) {
        val raw = parameters.toString()
        val modeChange = raw.startsWith('?')
        val args = raw.removePrefix("?").split(';').map {
            if (it.isEmpty()) 0 else it.toIntOrNull()?.coerceIn(0, 65535) ?: return
        }
        if (modeChange) {
            if (op != 'h' && op != 'l') return
            val set = op == 'h'
            for (n in args) when (n) {
                25 -> cursor = set
                1002 -> tracking = set
                1006 -> sgr = set
                1049 -> if (set && saved == null) {
                    saved = screen
                    screen = Screen(screen.cols, screen.rows)
                } else if (!set) { screen = saved ?: screen; saved = null }
            }
            return
        }
        with(screen) {
            val n = maxOf(1, args.first())
            when (op) {
                'H', 'f' -> { y = n - 1; x = (args.getOrNull(1) ?: 1) - 1 }
                'A' -> y -= n
                'B' -> y += n
                'C' -> x += n
                'D' -> x -= n
                'G' -> x = n - 1
                'J', 'K' -> {
                    val mode = args.first()
                    if (mode !in 0..2) return
                    erase(if (mode == 0) x else 0, if (mode == 1) x + 1 else cols)
                    if (op == 'J') {
                        if (mode != 0) for (i in 0 until y) lines[i].fill(BLANK)
                        if (mode != 1) for (i in y + 1 until rows) lines[i].fill(BLANK)
                    }
                }
                'm' -> {
                    for (a in args) style = when (a) {
                        0 -> 0
                        1 -> style or Int.MIN_VALUE
                        22 -> style and Int.MAX_VALUE
                        39 -> style and (31 shl 21).inv()
                        49 -> style and (31 shl 26).inv()
                        in 30..37, in 90..97 -> (style and (31 shl 21).inv()) or
                            ((if (a < 90) a - 29 else a - 81) shl 21)
                        in 40..47, in 100..107 -> (style and (31 shl 26).inv()) or
                            ((if (a < 100) a - 39 else a - 91) shl 26)
                        else -> style
                    }
                    return
                }
                else -> return
            }
            x = x.coerceIn(0, cols - 1)
            y = y.coerceIn(0, rows - 1)
            wrap = false
        }
    }
}
