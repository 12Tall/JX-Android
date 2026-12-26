package io.github.twelvetall.jx

import java.io.File
import java.io.InputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

class Workspace(val root: File) {
    init {
        root.mkdirs()
        require(root.isDirectory && !Files.isSymbolicLink(root.toPath()))
    }

    fun name(value: String): String {
        require(value.isNotBlank() && value != "." && value != ".." &&
            value.none { it == '/' || it == '\\' || it.isISOControl() })
        return value
    }

    fun resolve(relative: String): File {
        var current = root
        for (part in relative.split('/')) {
            current = File(current, name(part))
            require(!Files.isSymbolicLink(current.toPath()))
        }
        require(current.canonicalFile.toPath().startsWith(root.canonicalFile.toPath()))
        return current
    }

    fun source(path: String) = resolve(path).also {
        require(it.name.endsWith(".jx") && it.name.length > 3)
    }

    fun relative(file: File): String = file.relativeTo(root).path.also { source(it) }

    fun available(file: File) {
        if (Files.exists(file.toPath(), NOFOLLOW_LINKS)) throw FileAlreadyExistsException(file.name)
    }

    fun folder(path: String): File = resolve(path).apply {
        available(this)
        Files.createDirectories(toPath())
    }

    fun write(path: String, text: String, create: Boolean = false): File {
        val file = source(path)
        if (create) available(file) else require(file.isFile)
        val parent = requireNotNull(file.parentFile)
        Files.createDirectories(parent.toPath())
        val temp = File.createTempFile(".save-", ".tmp", parent)
        try {
            temp.writeText(text)
            if (create) Files.move(temp.toPath(), file.toPath())
            else Files.move(temp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
        return file
    }

    fun rename(path: String, newName: String): String {
        val old = source(path)
        val new = source(relative(File(old.parentFile, name(newName))))
        available(new)
        Files.move(old.toPath(), new.toPath())
        return relative(new)
    }

    fun list(): List<String> = root.walkTopDown()
        .onEnter { !Files.isSymbolicLink(it.toPath()) }
        .filter { it != root && !Files.isSymbolicLink(it.toPath()) &&
            (it.isDirectory || (it.isFile && it.name.endsWith(".jx"))) }
        .map { it.relativeTo(root).path + if (it.isDirectory) "/" else "" }
        .sorted().toList()

    fun seed() {
        examples.forEach { (path, text) ->
            if (!source(path).exists()) write(path, text, true)
        }
    }
}

fun InputStream.readSource(): String = use {
    val bytes = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer)
        if (n == -1) break
        require(bytes.size() + n <= 2 * 1024 * 1024)
        bytes.write(buffer, 0, n)
    }
    bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
}
