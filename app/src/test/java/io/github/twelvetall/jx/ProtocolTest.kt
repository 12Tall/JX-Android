package io.github.twelvetall.jx

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class ProtocolTest {
    @Test fun packets() {
        val output = ByteArrayOutputStream()
        val source = "中🙂\\\"\r\n"
        Frames.write(output, message("initialize", json("text" to source), 41))
        Frames.write(output, message("exit"))
        val stream = object : ByteArrayInputStream(output.toByteArray()) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(len, 1))
        }
        val obj = Frames.read(stream)
        assertEquals(41, obj.getInt("id"))
        assertEquals(source, obj.getJSONObject("params").getString("text"))
        assertFalse(Frames.read(stream).has("id"))
        assertEquals(-1, stream.read())
    }

    @Test fun invalid() {
        listOf("X: 3", "Bad", "Content-Length: 16777217", "Content-Length: -2",
            "Content-Length: 2\r\ncontent-length: 2", "Content-Length: +4",
            "Content-Length: 2", "Content-Length: 8", "X".repeat(8200)
        ).forEach { header ->
            assertThrows(Exception::class.java) { Frames.read("$header\r\n\r\n{}".byteInputStream()) }
        }
    }

    @Test fun changes() {
        val doc = Document()
        doc.open()
        val request = doc.version
        doc.edit(10)
        doc.edit(150)
        assertFalse(doc.current(request))
        assertFalse(doc.takeChange(399))
        assertTrue(doc.takeChange(400))
        assertFalse(doc.takeChange(401))
        doc.edit(500)
        assertTrue(doc.takeChange(500, force = true))
        assertEquals(request + 3, doc.version)
        doc.open()
        assertFalse(doc.current(request + 3))
    }

    @Test fun backoff() {
        val policy = Restarts()
        assertEquals(listOf(500L, 1000L, 2000L, null), (0..3).map { policy.delayMs(it * 1000L) })
        assertEquals(500L, policy.delayMs(65000))
    }
}
