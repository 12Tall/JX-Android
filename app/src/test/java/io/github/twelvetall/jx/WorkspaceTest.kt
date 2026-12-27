package io.github.twelvetall.jx

import java.io.File
import java.nio.file.Files
import java.nio.file.FileAlreadyExistsException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun paths() {
        val ws = Workspace(temp.newFolder())
        Files.createSymbolicLink(File(ws.root, "escape").toPath(), temp.root.toPath())
        listOf("a/../b.jx", "../b.jx", "a//b.jx", "a\\b.jx", File(temp.root, "b.jx").absolutePath, "escape/x.jx",
            "a.txt", "a/./b.jx", ".jx").forEach {
            assertThrows(IllegalArgumentException::class.java) { ws.source(it) }
        }
        assertTrue(ws.list().isEmpty())
    }

    @Test fun collisionAndSave() {
        val ws = Workspace(temp.newFolder())
        ws.seed()
        val path = "Sum/main.jx"
        assertThrows(FileAlreadyExistsException::class.java) { ws.write(path, "bad", true) }
        assertThrows(FileAlreadyExistsException::class.java) { ws.rename(path, "math.jx") }
        assertEquals(examples[path], ws.source(path).readText())
        ws.write(path, "新的内容")
        assertEquals("新的内容", ws.source(ws.rename(path, "新.jx").path).readText())
        assertFalse(ws.source(path).exists())
    }
}
