package io.github.twelvetall.jx

import android.net.Uri
import android.os.SystemClock
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONArray
import org.json.JSONObject

data class Point(val line: Int, val column: Int) {
    fun encode() = json("line" to line, "character" to column)
}
fun JSONObject.point() = Point(get("line") as Int, get("character") as Int)
data class Problem(val start: Point, val end: Point, val message: String)
data class Token(val line: Int, val column: Int, val length: Int, val type: Int)

private fun decodeTokens(data: JSONArray): List<Token> = buildList {
    var line = 0
    var column = 0
    for (i in 0 until data.length() step 5) {
        val delta = data.getInt(i)
        line += delta
        column = (if (delta == 0) column else 0) + data.getInt(i + 1)
        add(Token(line, column, data.getInt(i + 2), data.getInt(i + 3)))
    }
}

// Document and request state belongs to the main dispatcher. A session owns all three pipes.
class LanguageServer(
    private val jx: Jx,
    private val directory: File,
    private val diagnostics: (List<Problem>) -> Unit,
    private val highlight: (List<Token>) -> Unit,
    private val failed: (Boolean) -> Unit,
    private val error: (String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var worker: Job? = null
    private var debounce: Job? = null
    private var policy = Restarts()
    private val doc = Document()
    private var uri = ""
    private var source = ""
    private var next = 1
    private var ready = false
    private var outgoing: Channel<JSONObject>? = null
    private data class Request(val version: Int, val method: String, val accept: (Any?) -> Unit)
    private val pending = mutableMapOf<Int, Request>()
    private fun now() = SystemClock.elapsedRealtime()

    fun start(manual: Boolean = false) {
        if (!manual && worker?.isActive == true) return
        if (manual) policy = Restarts()
        val previous = worker
        previous?.cancel()
        failed(false)
        worker = scope.launch {
            previous?.join()
            while (isActive) {
                try {
                    session()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val delay = policy.delayMs(now())
                    if (delay == null) {
                        failed(true)
                        error(e.message ?: e.javaClass.simpleName)
                        return@launch
                    }
                    delay(delay)
                }
            }
        }
    }

    fun stop() { worker?.cancel(); debounce?.cancel() }
    fun close() = scope.cancel()

    private suspend fun session(): Nothing = coroutineScope {
        val queue = Channel<JSONObject>(Channel.UNLIMITED)
        // Never lose a newly launched child to dispatcher cancellation on return.
        val process = withContext(NonCancellable) {
            withContext(Dispatchers.IO) { jx.start(directory, "lsp", "--stdio") }
        }
        outgoing = queue
        val shutdown = CompletableDeferred<Unit>()
        // Keep the pipes alive during graceful shutdown, even if the UI scope has gone away.
        val pipes = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val failure = CompletableDeferred<Throwable>()
        fun pump(block: suspend () -> Unit) = pipes.launch {
            try { block() } catch (e: Exception) { failure.complete(e) }
        }
        pump {
            val discard = ByteArray(8192)
            process.errorStream.use { while (it.read(discard) >= 0) Unit }
        }
        pump { for (item in queue) Frames.write(process.outputStream, item) }
        pump {
            val input = process.inputStream.buffered()
            while (true) {
                val item = Frames.read(input)
                if (item.optInt("id") == -1) shutdown.complete(Unit)
                else withContext(Dispatchers.Main) {
                    if (outgoing === queue) receive(item)
                }
            }
        }
        try {
            queue.trySend(message("initialize", json("capabilities" to json()), 0))
            throw failure.await()
        } finally {
            outgoing = null
            pending.clear()
            ready = false
            withContext(NonCancellable + Dispatchers.IO) {
                queue.trySend(message("shutdown", id = -1))
                withTimeoutOrNull(450) { shutdown.await() }
                queue.trySend(message("exit"))
                queue.close()
                process.awaitExit(350)
                pipes.cancel()
            }
        }
    }

    fun open(file: File?, text: String) {
        if (ready && uri.isNotEmpty()) send("didClose", json("textDocument" to identifier()))
        debounce?.cancel()
        uri = file?.let { Uri.fromFile(it).toString() }.orEmpty()
        source = text
        doc.open()
        diagnostics(emptyList())
        highlight(emptyList())
        if (ready) didOpen()
    }

    private fun didOpen() {
        if (uri.isEmpty()) return
        doc.synced()
        send("didOpen", json("textDocument" to identifier().put("version", doc.version)
            .put("languageId", "jx").put("text", source)))
        tokens()
    }

    fun edit(text: String) {
        source = text
        doc.edit(now())
        diagnostics(emptyList())
        debounce?.cancel()
        debounce = scope.launch { delay(250); flush() }
    }

    private fun flush() {
        if (ready && doc.takeChange(now(), force = true)) {
            send("didChange", json("textDocument" to identifier().put("version", doc.version),
                "contentChanges" to JSONArray().put(json("text" to source))))
            tokens()
        }
    }

    private fun identifier() = json("uri" to uri)
    private fun send(name: String, params: JSONObject, id: Int? = null) {
        outgoing?.trySend(message("textDocument/$name", params, id))
    }

    private fun tokens() {
        request("semanticTokens/full", null) { value ->
            val data = (value as? JSONObject)?.optJSONArray("data") ?: return@request
            val version = doc.version
            scope.launch {
                val tokens = withContext(Dispatchers.Default) { decodeTokens(data) }
                if (doc.current(version)) highlight(tokens)
            }
        }
    }

    fun request(name: String, position: Point?, newName: String? = null, accept: (Any?) -> Unit) {
        if (!ready || uri.isEmpty()) return
        flush()
        val params = json("textDocument" to identifier())
        if (position != null) params.put("position", position.encode())
        if (name == "formatting") params.put("options", json("tabSize" to 4, "insertSpaces" to true))
        if (name == "references") params.put("context", json("includeDeclaration" to true))
        if (newName != null) params.put("newName", newName)
        val id = next++
        pending.entries.removeAll { it.value.method == name }
        pending[id] = Request(doc.version, name, accept)
        send(name, params, id)
    }

    private fun receive(msg: JSONObject) {
        if (msg.optString("method") == "textDocument/publishDiagnostics") {
            val p = msg.getJSONObject("params")
            if (uri != p.getString("uri") || !doc.current(p.optInt("version", -1))) return
            val list = p.getJSONArray("diagnostics")
            diagnostics(List(list.length()) {
                val item = list.getJSONObject(it)
                val range = item.getJSONObject("range")
                Problem(range.getJSONObject("start").point(), range.getJSONObject("end").point(),
                    item.getString("message"))
            })
        } else if (msg.has("id")) {
            val id = msg.getInt("id")
            if (id == 0) {
                require(msg.has("result"))
                ready = true
                outgoing?.trySend(message("initialized"))
                didOpen()
                return
            }
            val req = pending.remove(id) ?: return
            if (!doc.current(req.version)) return
            msg.optJSONObject("error")?.let { error(it.getString("message")); return }
            req.accept(msg.opt("result"))
        }
    }
}
