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
        require(!Files.isSymbolicLink(root.toPath()))
        val current = relative.split('/').fold(root) { parent, part ->
            File(parent, name(part)).also { require(!Files.isSymbolicLink(it.toPath())) }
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

    fun delete(path: String) {
        val target = resolve(path.removeSuffix("/"))
        if (!path.endsWith('/')) {
            Files.delete(source(path).toPath())
            return
        }
        require(target.isDirectory)
        Files.walk(target.toPath()).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
        }
    }

    fun rename(path: String, newName: String): String {
        val directory = path.endsWith('/')
        val old = if (directory) resolve(path.dropLast(1)).also { require(it.isDirectory) } else source(path)
        val dest = File(old.parentFile, name(newName)).relativeTo(root).path
        val new = if (directory) resolve(dest) else source(dest)
        available(new)
        Files.move(old.toPath(), new.toPath())
        return dest + if (directory) "/" else ""
    }

    fun list() = entries().sorted().toList()

    fun entries(check: () -> Unit = {}): Sequence<String> = root.walkTopDown()
        .onEnter { check(); !Files.isSymbolicLink(it.toPath()) }
        .filter { it != root && !Files.isSymbolicLink(it.toPath()) &&
            (it.isDirectory || (it.isFile && it.name.endsWith(".jx") && it.name.length > 3)) }
        .map { it.relativeTo(root).path + if (it.isDirectory) "/" else "" }

    fun importTree(folder: String, populate: (Workspace) -> Unit): String {
        val target = resolve(name(folder))
        available(target)
        val staging = Workspace(Files.createTempDirectory(root.parentFile!!.toPath(), "import-").toFile())
        try {
            populate(staging)
            val first = requireNotNull(staging.list().firstOrNull { !it.endsWith('/') })
            available(target)
            Files.move(staging.root.toPath(), target.toPath())
            return "$folder/$first"
        } finally { staging.root.deleteRecursively() }
    }

    fun applyChanges(changes: Map<String, List<TextEdit>>,
                     save: (String, String) -> Unit = { path, text -> write(path, text) }): Map<String, String> {
        val originals = changes.keys.associateWith { source(it).readBytes().decodeToString(throwOnInvalidSequence = true) }
        val updated = changes.mapValues { (path, edits) -> applyEdits(originals.getValue(path), edits) }
            .filter { (path, text) -> text != originals[path] }
        val backups = mutableMapOf<String, File>()
        val written = mutableListOf<String>()
        try {
            // Reserve rollback copies before changing anything, even if the device runs out of space.
            for (path in updated.keys) {
                val copy = File.createTempFile(".rename-", ".tmp", source(path).parentFile)
                backups[path] = copy
                copy.writeText(originals.getValue(path))
            }
            for ((path, text) in updated) {
                save(path, text)
                written.add(path)
            }
        } catch (failure: Exception) {
            for (path in written.asReversed()) {
                val copy = backups.remove(path)!!
                try { Files.move(copy.toPath(), source(path).toPath(), ATOMIC_MOVE, REPLACE_EXISTING) }
                catch (e: Exception) { failure.addSuppressed(e) }
            }
            throw failure
        } finally { backups.values.forEach { it.delete() } }
        return updated
    }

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
