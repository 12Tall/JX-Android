package io.github.twelvetall.jx

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

fun Workspace.exportZip(folder: String, output: OutputStream) {
    ZipOutputStream(output.buffered()).use { zip ->
        val prefix = if (folder.isEmpty()) "" else folder.removeSuffix("/") + "/"
        if (prefix.isNotEmpty()) require(resolve(prefix.dropLast(1)).isDirectory)
        for (path in list()) {
            if (!path.startsWith(prefix) || path.endsWith('/')) continue
            zip.putNextEntry(ZipEntry(path.removePrefix(prefix)))
            source(path).inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }
}

fun Workspace.importZip(folder: String, input: InputStream): String = input.use {
    importTree(folder) { staging ->
        val archive = File.createTempFile("import-", ".zip", root.parentFile)
        try {
            archive.outputStream().use { out ->
                val buffer = ByteArray(8192)
                var size = 0
                while (true) {
                    val n = input.read(buffer)
                    if (n == -1) break
                    size += n
                    require(size <= 96 * 1024 * 1024)
                    out.write(buffer, 0, n)
                }
            }
            staging.unpack(archive)
        } finally { archive.delete() }
    }
}

private val drive = Regex("^[a-zA-Z]:")

private fun Workspace.unpack(archive: File) {
    val seen = mutableSetOf<String>()
    val buffer = ByteArray(8192)
    var total = 0
    var files = 0
    var names = 0
    ZipInputStream(archive.inputStream().buffered()).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            val path = entry.name.removeSuffix("/")
            names += path.length
            require(names <= 8 * 1024 * 1024 && seen.add(path) && seen.size <= 2000 * 33)
            require(!drive.containsMatchIn(path))
            require(path.count { it == '/' } + (if (entry.isDirectory) 1 else 0) <= 32)
            path.split('/').forEach { name(it) }
            if (!entry.isDirectory) require(++files <= 2000)
            val bytes = if (!entry.isDirectory && path.endsWith(".jx")) ByteArrayOutputStream() else null
            var size = 0
            while (true) {
                val count = zip.read(buffer)
                if (count == -1) break
                size += count
                total += count
                require(size <= 2 * 1024 * 1024 && total <= 64 * 1024 * 1024)
                bytes?.write(buffer, 0, count)
            }
            if (bytes != null) write(path, bytes.toByteArray().decodeToString(throwOnInvalidSequence = true), true)
        }
    }
    // ZipInputStream alone accepts an archive cut off between two entries.
    ZipFile(archive).use { zip ->
        require(zip.size() == seen.size)
        for (entry in zip.entries()) require(seen.remove(entry.name.removeSuffix("/")))
        require(seen.isEmpty())
    }
}
