package io.github.twelvetall.jx

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class TerminalTest {
    @Test fun oneShotModifiers() {
        assertEquals("\u0003", encodeKey("c", ctrl = true))
        assertEquals("\u001bx", encodeKey("x", alt = true))
        assertEquals("!", encodeKey("1", shift = true))
        assertEquals("\u001b[Z", encodeKey("\t", shift = true))
        assertEquals("\u001b[1;5C", encodeKey("\u001b[C", ctrl = true))
        assertEquals("\u001b[1;2H", encodeKey("\u001b[H", shift = true))
        assertEquals("\u001b[5;3~", encodeKey("\u001b[5~", alt = true))
        assertEquals("\u001b[A", encodeKey("\u001b[A"))
        // A word committed by the input method is not a key.
        assertEquals("你好", encodeKey("你好", ctrl = true, shift = true, alt = true))
        assertEquals("", encodeKey("", shift = true))
    }

    @Test fun chunksAndWidth() {
        val tty = Terminal(5, 2)
        val data = "a中😀\u001b[1;32mX\u001b[0m"
        for (c in data) tty.feed(c.toString())
        val frame = tty.snapshot()!!
        assertEquals("a中😀\nX", frame.text())
        assertEquals(0, frame.lines[0][4])
        assertTrue(frame.lines[1][0] < 0)
        assertEquals(3, frame.lines[1][0] ushr 21 and 31)
        tty.feed("\u001b[1;3HZ")
        assertEquals("a Z😀\nX", tty.snapshot()!!.text())
        tty.feed("\u001b[2J\u001b[H中文😀")
        assertEquals("中文\n😀", tty.snapshot()!!.text())
    }

    @Test fun scrollAlternateAndMouse() {
        val tty = Terminal(4, 2)
        tty.feed("abcdefghijk")
        assertEquals("efgh\nijk", tty.snapshot()!!.text())
        tty.feed("\u001b[?1049h\u001b[?25l\u001b[?1006h\u001b[?1002h")
        assertFalse(tty.cursor)
        assertEquals("\u001b[<32;4;1M", tty.pointer(99, 1, true, false))
        tty.feed("hi\u001b[1D\u001b[K")
        assertEquals("h\n", tty.snapshot()!!.text())
        tty.feed("\u001b[?1002l\u001b[?1049l\u001b[?25h")
        assertTrue(tty.cursor)
        assertFalse(tty.mouse)
        assertEquals("efgh\nijk", tty.snapshot()!!.text())
    }

    @Test fun unknownAndFuzz() {
        val tty = Terminal(12, 3)
        tty.feed("a\u001b[9999999999999999999999999C\u001b[1~\u001b]52;bad\u001b")
        tty.feed("\\b\u001b[" + "1".repeat(4000) + "mc")
        assertEquals("abc", tty.snapshot()!!.text().trim())
        val r = Random(19)
        repeat(10000) {
            if (it % 53 == 0) tty.resize(r.nextInt(-1, 54), r.nextInt(-1, 20))
            tty.feed(listOf("中", "😁", "\u001b[", "\u001b[2J", "\r", "\n", "\u001b[?1049h",
                "\u001b[?1049l", "\u001b[1K", "\u001b[99;55H", r.nextInt(65536).toChar().toString()).random(r))
            val f = tty.snapshot()!!
            assertTrue(f.y in f.lines.indices && f.x in f.lines[f.y].indices)
        }
    }
}
