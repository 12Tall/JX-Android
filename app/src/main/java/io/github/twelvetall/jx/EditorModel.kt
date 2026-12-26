package io.github.twelvetall.jx

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.*
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

enum class Panel { OUTPUT, PROBLEMS, BUILD }

class EditorModel(private val app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("editor", 0)
    // JX returns canonical URIs. Resolve the Android user-directory alias before validating children.
    private val space = Workspace(File(app.filesDir.canonicalFile, "workspace"))
    private val jx = Jx(app)
    var theme by mutableIntStateOf(prefs.getInt("theme", 0))
    var font by mutableIntStateOf(prefs.getInt("font", 16))
    var timeout by mutableIntStateOf(prefs.getInt("timeout", 30))
    var version by mutableStateOf("…")
    var notice by mutableStateOf<String?>(null)
    var items by mutableStateOf(emptyList<String>())
    var path by mutableStateOf("")
    var folder by mutableStateOf("")
    var text by mutableStateOf("")
        private set
    var jump by mutableStateOf<Point?>(null)
    var completions by mutableStateOf(emptyList<String>())
    var tokens by mutableStateOf(emptyList<Token>())
    var problems by mutableStateOf(emptyList<Problem>())
    var serverDown by mutableStateOf(false)
    var panel by mutableStateOf<Panel?>(null)
    var expanded by mutableStateOf(false)
    var pendingExport: File? = null
    private var dirty = false
    private var save: Job? = null
    private val server = LanguageServer(jx, space.root, { problems = it }, { tokens = it },
        { serverDown = it }, { notice = it })
    val execution = Execution(jx, app.cacheDir) { notice = it }

    init {
        guard {
            if (!prefs.getBoolean("seeded", false)) {
                space.seed()
                prefs.edit().putBoolean("seeded", true).apply()
            }
            refresh()
            open(prefs.getString("open", null)?.takeIf { it in items } ?: firstFile())
        }
        viewModelScope.launch(Dispatchers.IO) {
            // Another app may still be reading a file that was shared recently.
            val old = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
            listOf("products", "share").forEach { name ->
                File(app.cacheDir, name).listFiles()?.filter { it.lastModified() < old }
                    ?.forEach { it.deleteRecursively() }
            }
            runCatching {
                val p = jx.start(space.root, "--version")
                try {
                    if (p.awaitExit(3000)) version = p.inputStream.reader().readText().trim()
                } finally { if (p.isAlive) p.stopAndWait() }
            }.onFailure { version = it.message.orEmpty() }
        }
    }

    private fun refresh() { items = space.list() }
    private fun firstFile() = items.firstOrNull { !it.endsWith('/') }.orEmpty()

    private fun report(e: Exception) {
        notice = when (e) {
            is FileAlreadyExistsException -> app.getString(R.string.collision)
            is IllegalArgumentException -> app.getString(R.string.invalid)
            else -> e.message ?: e.javaClass.simpleName
        }
    }

    fun guard(block: () -> Unit) {
        try { block() } catch (e: Exception) { report(e) }
    }

    fun settings() {
        prefs.edit().putInt("theme", theme).putInt("font", font).putInt("timeout", timeout).apply()
    }

    fun resume() { if (!serverDown) server.start() }
    fun restart() = server.start(manual = true)
    fun pause() {
        guard { flush() }
        execution.stop()
        server.stop()
    }

    override fun onCleared() {
        server.close()
        execution.close()
    }

    fun edit(value: String) {
        if (text == value) return
        completions = emptyList()
        text = value
        dirty = true
        server.edit(value)
        save?.cancel()
        save = viewModelScope.launch {
            delay(400)
            guard { flush() }
        }
    }

    private fun flush() {
        if (dirty) {
            space.write(path, text)
            dirty = false
        }
    }

    fun open(newPath: String, point: Point? = null) = guard {
        flush()
        val file = if (newPath.isEmpty()) null else space.source(newPath)
        text = file?.readText().orEmpty()
        path = newPath
        folder = path.substringBeforeLast('/', "")
        completions = emptyList()
        jump = point ?: Point(0, 0)
        prefs.edit().putString("open", path).apply()
        server.open(file, text)
    }

    fun create(value: String, directory: Boolean) = guard {
        flush()
        val where = if (directory) space.name(value) else child(value)
        if (directory) {
            space.folder(where)
            folder = where
        } else {
            space.write(where, "", true)
            open(where)
        }
        refresh()
    }

    private fun child(value: String) = (if (folder.isEmpty()) "" else "$folder/") + space.name(value)

    fun rename(value: String) = guard {
        flush()
        val renamed = space.rename(path, value)
        refresh()
        open(renamed)
    }

    fun delete() = guard {
        Files.delete(space.source(path).toPath())
        dirty = false
        refresh()
        open(firstFile())
    }

    fun run(mode: Mode) = guard {
        flush()
        execution.start(space.source(path), mode, timeout)
        panel = if (mode == Mode.RUN) Panel.OUTPUT else Panel.BUILD
        expanded = true
    }

    fun navigate(location: Location, cwd: File) = guard {
        val raw = File(location.path)
        val file = if (raw.isAbsolute) raw else File(cwd, location.path)
        val target = space.relative(file.toPath().normalize().toFile())
        val line = space.source(target).useLines { it.drop(location.point.line).firstOrNull() }.orEmpty()
        val column = line.offsetByCodePoints(0, minOf(line.codePointCount(0, line.length), location.point.column))
        open(target, Point(location.point.line, column))
    }

    fun request(method: String, cursor: Point? = null, automatic: Boolean = false) {
        server.request(method, cursor) { answer ->
            val obj = answer as? JSONObject
            val array = answer as? JSONArray
            val none = app.getString(R.string.no_results)
            when (method) {
                "hover" -> notice = obj?.optJSONObject("contents")?.optString("value") ?: none
                "definition" -> if (obj != null) guard {
                    val file = File(requireNotNull(Uri.parse(obj.getString("uri")).path))
                    open(space.relative(file), obj.getJSONObject("range").getJSONObject("start").point())
                } else notice = none
                "completion" -> {
                    completions = List(array?.length() ?: 0) { array!!.getJSONObject(it).getString("label") }
                    if (completions.isEmpty() && !automatic) notice = none
                }
                // JX v0.8.0 returns either no edit or a single full-document edit.
                "formatting" -> array?.optJSONObject(0)?.let { edit(it.getString("newText")) }
            }
        }
    }

    private fun transfer(block: () -> String?) {
        viewModelScope.launch {
            try {
                val newPath = withContext(Dispatchers.IO) { block() }
                if (newPath != null) {
                    refresh()
                    open(newPath)
                }
            } catch (e: Exception) { report(e) }
        }
    }

    private fun read(uri: Uri) = requireNotNull(app.contentResolver.openInputStream(uri)).readSource()

    fun importFile(uri: Uri) {
        val parent = folder
        transfer {
            val name = space.name(requireNotNull(DocumentFile.fromSingleUri(app, uri)?.name))
            val to = if (parent.isEmpty()) name else "$parent/$name"
            space.write(to, read(uri), true)
            to
        }
    }

    fun importFolder(uri: Uri) = transfer {
        val dir = requireNotNull(DocumentFile.fromTreeUri(app, uri))
        val name = space.name(requireNotNull(dir.name))
        val target = space.resolve(name)
        space.available(target)
        val staging = Workspace(File(app.filesDir, "import-${UUID.randomUUID()}"))
        try {
            fun copy(node: DocumentFile, path: String, depth: Int) {
                require(depth < 32)
                node.listFiles().forEach { doc ->
                    val relative = path + staging.name(requireNotNull(doc.name))
                    if (doc.isDirectory) copy(doc, "$relative/", depth + 1)
                    else if (relative.endsWith(".jx")) staging.write(relative, read(doc.uri), true)
                }
            }
            copy(dir, "", 0)
            val first = staging.list().firstOrNull { !it.endsWith('/') }
                ?: throw java.io.IOException(app.getString(R.string.folder_empty))
            Files.move(staging.root.toPath(), target.toPath())
            "$name/$first"
        } finally { staging.root.deleteRecursively() }
    }

    fun prepare(file: File?, action: (File) -> Unit) = guard {
        flush()
        val source = file ?: space.source(path)
        require(source.isFile && !Files.isSymbolicLink(source.toPath()))
        val copy = File(app.cacheDir, "share/${UUID.randomUUID()}/${source.name}")
        source.copyTo(copy)
        action(copy)
    }

    fun export(uri: Uri) {
        // Android can restart the app while the file picker is open.
        val file = pendingExport
        if (file == null) {
            notice = app.getString(R.string.export_lost)
            return
        }
        transfer {
            requireNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { out ->
                file.inputStream().use { it.copyTo(out) }
            }
            null
        }
    }
}
