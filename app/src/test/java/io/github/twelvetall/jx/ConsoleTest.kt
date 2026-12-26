package io.github.twelvetall.jx

import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test

class ConsoleTest {
    @Test fun chunks() {
        val text = "中🙂a".repeat(2400)
        val input = object : ByteArrayInputStream(text.toByteArray()) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, 1)
        }
        val tail = Tail()
        drain(input) { tail.append(it, false) }
        assertEquals(text, tail.snapshot()!!.rows.joinToString("") { it.text })
    }

    @Test fun limits() {
        val tail = Tail(9, 2)
        tail.append("a\nb\n", false)
        tail.append("你好", true)
        val result = tail.snapshot()!!
        assertTrue(result.truncated)
        assertEquals(listOf("b\n", "你好"), result.rows.map { it.text })
        assertTrue(result.rows.last().stderr)
        tail.append("🙂1234", true)
        assertEquals("🙂1234", tail.snapshot()!!.rows.single().text)
        val large = Tail()
        large.append("x\n".repeat(5500), false)
        assertEquals(5000, large.snapshot()!!.rows.size)
        large.append("x".repeat(1024 * 1024 + 10), false)
        assertEquals(1024 * 1024, large.snapshot()!!.rows.sumOf { it.bytes })
    }

    @Test fun errors() {
        assertEquals(Location("中文 file.jx", Point(2, 4)), location("中文 file.jx:3:5: error"))
        assertNull(location("other:9:4"))
        assertNull(location("a.jx:0:3"))
    }
}
