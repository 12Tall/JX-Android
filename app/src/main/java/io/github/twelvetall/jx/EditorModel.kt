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

data class Prediction(val point: Point, val text: String)
data class Listing(val title: Int, val results: Results, val query: Query? = null)

enum class Panel { OUTPUT, PROBLEMS, BUILD }

class EditorModel(private val app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("editor", 0)
    // JX returns canonical URIs. Resolve the Android user-directory alias before validating children.
    private val space = Workspace(File(app.filesDir.canonicalFile, "workspace"))
    private val jx = Jx(app)
    var wrap by mutableStateOf(prefs.getBoolean("wrap", false))
    var renameTarget by mutableStateOf<RenameTarget?>(null)
    var listing by mutableStateOf<Listing?>(null)
    var incoming by mutableStateOf<Uri?>(null)
    var assist by mutableStateOf(prefs.getBoolean("assist", true))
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
    var prediction by mutableStateOf<Prediction?>(null)
        private set
    // Suggestions belong to this cursor position.
    var assistPoint: Point? = null
        private set
    private var assistant: Job? = null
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
    val updates = Updates(app, viewModelScope)
    val execution = Execution(jx, app.cacheDir) { notice = it }

    init {
        updates.check()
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
        prefs.edit().putBoolean("wrap", wrap).putBoolean("assist", assist).putInt("theme", theme).putInt("font", font).putInt("timeout", timeout).apply()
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
        if (text == value || path.isEmpty()) return
        renameTarget = null
        dismissAssist()
        text = value
        dirty = true
        server.edit(value)
        save?.cancel()
        save = viewModelScope.launch {
            delay(400)
            guard { flush() }
        }
    }

    fun dismissAssist() {
        assistant?.cancel()
        assistPoint = null
        completions = emptyList()
        prediction = null
    }

    private fun prefix(point: Point) = rangeText(text, Point(point.line, 0), point)
        .takeLastWhile { it.isLetterOrDigit() || it == '_' || it == '$' }

    // Called after typing. The previous names stay visible while they still match.
    fun suggest(point: Point, previous: List<String>) {
        val prefix = prefix(point)
        val member = rangeText(text, Point(point.line, 0), point).endsWith('.')
        assistPoint = point
        if (assist && prefix.isNotEmpty()) completions = previous.filter { it != prefix && it.startsWith(prefix) }
        assistant = viewModelScope.launch {
            if (!member) {
                if (!assist) return@launch
                delay(150)
            }
            if (assist) request("inlineCompletion", point, automatic = true)
            if (member || prefix.isNotEmpty()) request("completion", point, automatic = true)
        }
    }

    private fun flush() {
        save?.cancel()
        save = null
        if (dirty) {
            space.write(path, text)
            dirty = false
        }
    }

    fun open(newPath: String, point: Point? = null) = guard {
        flush()
        val file = if (newPath.isEmpty()) null else space.source(newPath)
        text = file?.readText().orEmpty()
        renameTarget = null
        path = newPath
        folder = path.substringBeforeLast('/', "")
        dismissAssist()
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

    val arguments get() = prefs.getString("args/$path", "").orEmpty()

    val options get() = RunOptions.decode(prefs.getString("run/$path", null))

    fun arguments(value: String, run: RunOptions = options): Boolean {
        try { parseArguments(value) } catch (_: IllegalArgumentException) {
            notice = app.getString(R.string.bad_quotes)
            return false
        }
        prefs.edit().putString("args/$path", value).putString("run/$path", run.encode()).apply()
        return true
    }

    private fun moveArguments(target: String, dest: String?) {
        val update = prefs.edit()
        for ((key, value) in prefs.all) {
            val kind = key.substringBefore('/')
            if (kind != "args" && kind != "run") continue
            val prefix = "$kind/$target"
            if (key == prefix || (target.endsWith('/') && key.startsWith(prefix))) {
                update.remove(key)
                if (dest != null) update.putString("$kind/$dest" + key.removePrefix(prefix), value as String)
            }
        }
        update.apply()
    }

    fun rename(value: String, target: String = path) = guard {
        flush()
        val (renamed, updated) = space.rename(target, value)
        moveArguments(target, renamed)
        refresh()
        if (path == target || (target.endsWith('/') && path.startsWith(target))) {
            open(renamed + path.removePrefix(target))
        } else if (target.endsWith('/') && "$folder/".startsWith(target)) {
            folder = (renamed + "$folder/".removePrefix(target)).dropLast(1)
        }
        // A moved file was reopened above. Otherwise keep its undo history.
        updated[path]?.let { edit(it); dirty = false }
        if (updated.isNotEmpty()) notice = app.getString(R.string.imports_updated, updated.size)
    }

    fun delete(target: String = path) = guard {
        flush()
        val current = path == target || (target.endsWith('/') && path.startsWith(target))
        space.delete(target)
        moveArguments(target, null)
        refresh()
        if (current) open(firstFile())
        else if (target.endsWith('/') && "$folder/".startsWith(target)) folder = ""
    }

    fun repl() = guard {
        flush()
        execution.start(File(space.root, "repl"), Mode.RUN, 0, repl = true)
    }

    fun run(mode: Mode) = guard {
        flush()
        val config = if (mode == Mode.RUN) options else RunOptions()
        // An interactive program ends when its user leaves it.
        execution.start(space.source(path), mode, if (config.terminal) 0 else timeout,
            if (mode == Mode.RUN && !config.tasks) arguments else "", config)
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

    fun goTo(location: Location) {
        if (location.path == path) jump = location.point else open(location.path, location.point)
    }

    fun request(method: String, cursor: Point? = null, automatic: Boolean = false, newName: String? = null) = guard {
        if (!automatic) flush()
        if (method == "completion") assistPoint = cursor
        server.request(method, cursor, newName) { answer -> guard { receive(method, cursor, automatic, answer) } }
    }

    private fun receive(method: String, cursor: Point?, automatic: Boolean, answer: Any?) {
        val obj = answer as? JSONObject
        val array = answer as? JSONArray
        val none = app.getString(R.string.no_results)
        when (method) {
            "hover" -> notice = obj?.optJSONObject("contents")?.optString("value") ?: none
            "definition" -> if (obj != null) goTo(space.locationOf(obj)) else notice = none
            "references", "documentSymbol" -> {
                val outline = method == "documentSymbol"
                val hits = List(array?.length() ?: 0) { i ->
                    val item = array!!.getJSONObject(i)
                    if (outline) Hit(space.locationOf(item.getJSONObject("location")), item.getString("name"))
                    else Hit(space.locationOf(item), "")
                }
                listing = Listing(if (outline) R.string.outline else R.string.references, Results(hits))
            }
            "prepareRename" -> if (obj == null) notice = app.getString(R.string.cannot_rename) else {
                val old = rangeText(text, obj.getJSONObject("start").point(), obj.getJSONObject("end").point())
                renameTarget = RenameTarget(requireNotNull(cursor), old)
            }
            "rename" -> {
                val edits = space.renameEdits(requireNotNull(obj).getJSONObject("changes"))
                val updated = space.applyChanges(edits)
                updated[path]?.let { edit(it); dirty = false }
                notice = app.getString(R.string.renamed, updated.size)
            }
            "completion" -> {
                if (cursor == null || cursor != assistPoint) return
                val prefix = prefix(cursor)
                completions = List(array?.length() ?: 0) { array!!.getJSONObject(it).getString("label") }
                    .filter { it != prefix && it.startsWith(prefix) }
                if (completions.isEmpty() && !automatic) notice = none
            }
            "inlineCompletion" -> if (assist && cursor != null && cursor == assistPoint) {
                val value = obj?.optJSONArray("items")?.optJSONObject(0)?.getString("insertText")
                prediction = value?.let { Prediction(cursor, it) }
            }
            // JX v0.11.0 returns either no edit or a single full-document edit.
            "formatting" -> array?.optJSONObject(0)?.let { edit(it.getString("newText")) }
        }
    }

    suspend fun search(query: Query): Results? = scan { space.search(query, it) }

    suspend fun replacement(query: Query, value: String): Replacement? = scan { space.replacement(query, value, it) }

    fun replace(change: Replacement) = guard {
        flush()
        // A program started here may have written to the workspace since the scan.
        if (change.originals.any { (path, text) -> !space.source(path).isFile || space.read(path) != text })
            throw java.io.IOException(app.getString(R.string.files_changed))
        space.replace(change.originals, change.updated)
        val current = change.updated[path]
        // Check the open file again, because its imports may have changed.
        if (current == null) server.edit(text) else { edit(current); dirty = false }
        notice = app.getString(R.string.renamed, change.updated.size)
    }

    private suspend fun <T> scan(block: (check: () -> Unit) -> T): T? = try {
        flush()
        withContext(Dispatchers.IO) { block { ensureActive() } }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        report(e)
        null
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

    fun importIncoming(uri: Uri) = transfer {
        require(accepts(uri))
        val value = DocumentFile.fromSingleUri(app, uri)?.name ?: "import"
        val base = space.name(value.removeSuffix(".jx"))
        val content = read(uri)
        var dest = "$base.jx"
        var i = 1
        while (space.source(dest).exists()) dest = "$base (${i++}).jx"
        space.write(dest, content, true)
        dest
    }

    fun accepts(uri: Uri): Boolean = uri.scheme == "content" && !uri.authority.isNullOrBlank() &&
        !uri.authority!!.substringAfterLast('@').equals("${app.packageName}.files", ignoreCase = true)

    fun addExamples() = guard {
        flush()
        val names = app.assets.list("examples").orEmpty().sorted()
        for (name in names) {
            val dest = "Examples/$name"
            if (!space.source(dest).exists()) space.write(dest, app.assets.open("examples/$name").readSource(), true)
        }
        refresh()
        open("Examples/${names.first()}")
    }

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
        space.importTree(name) { staging ->
            fun copy(node: DocumentFile, path: String, depth: Int) {
                require(depth < 32)
                node.listFiles().forEach { doc ->
                    val relative = path + staging.name(requireNotNull(doc.name))
                    if (doc.isDirectory) copy(doc, "$relative/", depth + 1)
                    else if (relative.endsWith(".jx")) staging.write(relative, read(doc.uri), true)
                }
            }
            copy(dir, "", 0)
            if (staging.list().isEmpty()) throw java.io.IOException(app.getString(R.string.folder_empty))
        }
    }

    fun importZip(uri: Uri) = transfer {
        val name = requireNotNull(DocumentFile.fromSingleUri(app, uri)?.name).substringBeforeLast('.')
        space.importZip(name, requireNotNull(app.contentResolver.openInputStream(uri)))
    }

    fun exportZip(folder: String, uri: Uri) = guard {
        flush()
        transfer {
            space.exportZip(folder, requireNotNull(app.contentResolver.openOutputStream(uri, "wt")))
            null
        }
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
