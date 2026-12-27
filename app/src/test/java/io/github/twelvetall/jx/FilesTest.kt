package io.github.twelvetall.jx

import java.io.IOException
import java.nio.file.Files
import java.nio.file.FileAlreadyExistsException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FilesTest {
    @get:Rule val temp = TemporaryFolder()
    private val ws by lazy { Workspace(temp.newFolder()) }

    @Test fun folder() {
        ws.seed()
        ws.write("Sum/a/b.jx", "ok", true)
        assertThrows(FileAlreadyExistsException::class.java) { ws.rename("Sum/", "Hello") }
        assertThrows(IllegalArgumentException::class.java) { ws.rename("Sum/", "../x") }
        val moved = ws.rename("Sum/", "New").path
        assertEquals("New/", moved)
        assertEquals("ok", ws.source("New/a/b.jx").readText())
        val outside = temp.newFolder()
        Files.createSymbolicLink(ws.resolve("New/link").toPath(), outside.toPath())
        ws.delete(moved)
        assertTrue(outside.exists())
        assertEquals(listOf("Hello/", "Hello/hello.jx"), ws.list())
    }

    @Test fun search() {
        ws.write("a/b.jx", "🙂a.*\r\nA.*\r\nabc", true)
        ws.resolve("a/b.txt").writeText("a.*")
        val hits = ws.search(Query("a.*", false))
        assertEquals(listOf(Point(0, 2), Point(1, 0)), hits.hits.map { it.location.point })
        assertEquals("🙂a.*", hits.hits.first().label)
        assertEquals("a/b.jx", hits.hits.first().location.path)
        ws.write("c.jx", "hit\n".repeat(500), true)
        assertFalse(ws.search(Query("hit", false)).truncated)
        ws.write("c.jx", "hit\n".repeat(501))
        val limit = ws.search(Query("hit", false))
        assertTrue(limit.truncated)
        assertEquals(500, limit.hits.size)
        assertThrows(InterruptedException::class.java) { ws.search(Query("hit", false)) { throw InterruptedException() } }
    }

    @Test fun matchCaseAndReplace() {
        ws.write("a.jx", "\uFEFFAdd add\r\nadd.*", true)
        ws.write("b/c.jx", "ADD", true)
        ws.resolve("bad.jx").writeBytes(byteArrayOf(-1) + "add".toByteArray())
        val exact = Query("add", true)
        assertEquals(listOf(Point(0, 5), Point(1, 0)),
            ws.search(exact).hits.filter { it.location.path == "a.jx" }.map { it.location.point })
        assertFalse(ws.search(exact).hits.any { it.location.path == "b/c.jx" })
        assertEquals(0, ws.replacement(exact, "add").updated.size)
        assertThrows(IllegalArgumentException::class.java) { ws.replacement(Query("", true), "x") }

        val some = ws.replacement(exact, "\$1")
        assertEquals(2, some.count)
        assertEquals(mapOf("a.jx" to "\uFEFFAdd \$1\r\n\$1.*"), some.updated)
        val all = ws.replacement(Query("add", false), "")
        assertEquals(4, all.count)
        assertEquals(setOf("a.jx", "b/c.jx"), all.updated.keys)
        assertEquals("ADD", ws.source("b/c.jx").readText())

        var saved = 0
        assertThrows(IOException::class.java) {
            ws.replace(all.originals, all.updated) { path, text ->
                if (saved++ == 1) throw IOException()
                ws.write(path, text)
            }
        }
        all.originals.forEach { (path, text) -> assertEquals(text, ws.read(path)) }
        ws.replace(all.originals, all.updated)
        assertEquals("", ws.read("b/c.jx"))
        assertNull(ws.read("bad.jx"))
    }

    @Test fun allOrNothing() {
        val a = ws.write("a.jx", "aa", true)
        val b = ws.write("b.jx", "bb", true)
        val edits = listOf(TextEdit(Point(0, 0), Point(0, 2), "z"))
        val changes = mapOf("a.jx" to edits, "b.jx" to edits)
        for (bad in listOf(changes + ("../x.jx" to edits),
            changes + ("b.jx" to listOf(edits.first().copy(end = Point(0, 3)))))) {
            assertThrows(IllegalArgumentException::class.java) {
                ws.applyChanges(bad) { _, _ -> fail("write before validation") }
            }
        }
        assertThrows(IOException::class.java) {
            ws.applyChanges(changes) { path, text ->
                if (path == "b.jx") throw IOException()
                ws.write(path, text)
            }
        }
        assertEquals("aa", a.readText())
        assertEquals("bb", b.readText())
        assertEquals(2, ws.applyChanges(changes).size)
        assertEquals("z", b.readText())
        assertEquals("a.jx", ws.uriPath(a.toURI().toString()))
        for (uri in listOf(temp.newFile("other.jx").toURI().toString(), "content://files/a.jx", a.toURI().toString() + "/../x.jx")) {
            assertThrows(IllegalArgumentException::class.java) { ws.uriPath(uri) }
        }
    }
}
