package io.github.twelvetall.jx

import java.io.ByteArrayOutputStream
import java.nio.file.FileAlreadyExistsException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArchiveTest {
    @get:Rule val temp = TemporaryFolder()
    private val ws by lazy { Workspace(temp.newFolder()) }

    private fun archive(block: ZipOutputStream.() -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use {
            it.putNextEntry(ZipEntry("x.jx"))
            it.write("keep".toByteArray())
            it.block()
        }
        return out.toByteArray()
    }

    private fun reject(data: ByteArray) {
        assertThrows(Exception::class.java) { ws.importZip("Bad", data.inputStream()) }
        assertTrue(ws.list().isEmpty())
        assertEquals(1, temp.root.list()!!.size)
    }

    @Test fun roundTrip() {
        ws.seed()
        val bytes = ByteArrayOutputStream()
        ws.exportZip("", bytes)
        val input = bytes.toByteArray()
        assertEquals("Copy/Hello/hello.jx", ws.importZip("Copy", input.inputStream()))
        examples.forEach { (path, text) -> assertEquals(text, ws.source("Copy/$path").readText()) }
        assertThrows(FileAlreadyExistsException::class.java) { ws.importZip("Copy", input.inputStream()) }
        bytes.reset()
        ws.exportZip("Sum/", bytes)
        assertEquals("Sub/main.jx", ws.importZip("Sub", bytes.toByteArray().inputStream()))
        assertEquals(examples["Sum/math.jx"], ws.source("Sub/math.jx").readText())
        val mixed = archive {
            putNextEntry(ZipEntry("skip.txt"))
            putNextEntry(ZipEntry("中/"))
            putNextEntry(ZipEntry("中/新.jx"))
        }
        ws.importZip("Mixed", mixed.inputStream())
        assertTrue(ws.source("Mixed/中/新.jx").exists())
        assertFalse(ws.resolve("Mixed/skip.txt").exists())
    }

    @Test fun pathsAndEncoding() {
        for (name in listOf("../a.jx", "b/../a.jx", "../escape.txt", "/abs.jx", "C:/abs.jx",
            "a\\b.jx", "dir//a.jx", "./x.jx", "a/".repeat(33) + "b.jx")) {
            reject(archive { putNextEntry(ZipEntry(name)) })
        }
        reject(archive { putNextEntry(ZipEntry("bad.jx")); write(255) })
        val truncated = archive {}
        reject(truncated.copyOf(truncated.size - 22))
        val duplicate = archive { putNextEntry(ZipEntry("y.jx")) }
        for (i in 0..duplicate.size - 4) {
            if (duplicate.decodeToString(i, i + 4) == "y.jx") duplicate[i] = 'x'.code.toByte()
        }
        reject(duplicate)
    }

    @Test fun limits() {
        val block = ByteArray(2 * 1024 * 1024)
        reject(archive { putNextEntry(ZipEntry("large.jx")); write(block); write(0) })
        reject(archive { repeat(2000) { putNextEntry(ZipEntry("$it.jx")) } })
        reject(archive { repeat(32) { putNextEntry(ZipEntry("$it.txt")); write(block) } })
        ws.importZip("OK", archive {
            putNextEntry(ZipEntry("x/".repeat(32) + "ok.jx"))
            write(block)
        }.inputStream())
    }
}
