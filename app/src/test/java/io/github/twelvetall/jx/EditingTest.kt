package io.github.twelvetall.jx

import org.junit.Assert.*
import org.junit.Test

class EditingTest {
    @Test fun arguments() {
        assertEquals(emptyList<String>(), parseArguments(" \t"))
        assertEquals(listOf("a b", "c d", "", "xy z", "--flag", "a\\b"),
            parseArguments(""" "a b" 'c d' "" x'y z'  --flag a\b """))
        listOf("a '", "\"a", "'x\"").forEach {
            assertThrows(IllegalArgumentException::class.java) { parseArguments(it) }
        }
    }

    private val input = "🙂x\r\nyz\r\n"
    private fun edit(a: Int, b: Int, c: Int, d: Int) = TextEdit(Point(a, b), Point(c, d), "!")

    @Test fun offsets() {
        assertEquals("🙂!\r\ny!\r\n!", applyEdits(input,
            listOf(edit(2, 0, 2, 0), edit(1, 1, 1, 2), edit(0, 2, 0, 3))))
        assertEquals("🙂!z\r\n", applyEdits(input, listOf(edit(0, 2, 1, 1))))
        assertEquals("🙂", rangeText(input, Point(0, 0), Point(0, 2)))
        for (bad in listOf(edit(-1, 0, 0, 0), edit(0, -1, 0, 2), edit(0, 1, 0, 2),
            edit(0, 2, 0, 4), edit(1, 1, 1, 0), edit(1, 0, 3, 0), edit(2, 0, 2, Int.MAX_VALUE))) {
            assertThrows(IllegalArgumentException::class.java) { applyEdits(input, listOf(bad)) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            applyEdits(input, listOf(edit(0, 2, 1, 2), edit(1, 1, 1, 2)))
        }
    }

    @Test fun literalSearch() {
        assertArrayEquals(intArrayOf(0, 4), literalMatches("a.b A.B axb", "a.b", false))
        assertArrayEquals(intArrayOf(0), literalMatches("a.b A.B axb", "a.b", true))
        assertEquals(100, literalMatches("a".repeat(201), "aa", false).size)
        assertTrue(literalMatches("abc", "", false).isEmpty())
    }

    @Test fun comments() {
        val plain = "  a\r\n\r\n\tb\r\nc"
        fun toggle(s: String) = toggleComments(s, Point(0, 1), Point(3, 0))
        assertEquals("  // a\r\n\r\n\t// b\r\nc", toggle(plain))
        assertEquals(plain, toggle(toggle(plain)))
        assertEquals("x", toggleComments("//x", Point(0, 1), Point(0, 1)))
        assertEquals("// ", toggleComments("", Point(0, 0), Point(0, 0)))
    }
}
