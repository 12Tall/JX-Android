package io.github.twelvetall.jx

import android.os.SystemClock
import androidx.compose.runtime.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

enum class Mode { RUN, C, HEADER, ARM, NO_ALLOC }
data class Exit(val code: Int, val time: Long, val timeout: Boolean)

class SessionLog {
    var output by mutableStateOf(Snapshot())
    var result by mutableStateOf<Exit?>(null)
    var arguments by mutableStateOf("")
    var tail = Tail()

    fun clear() {
        tail.clear()
        output = Snapshot()
        result = null
        arguments = ""
    }

    lateinit var cwd: File
}

class Execution(private val jx: Jx, private val cache: File, private val error: (String) -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var task: Job? = null
    private var input: Channel<ByteArray>? = null
    var active by mutableStateOf<Mode?>(null)
        private set
    var eof by mutableStateOf(false)
        private set
    val runLog = SessionLog()
    val buildLog = SessionLog()
    private var log = runLog
    val result get() = log.result
    val output get() = log.output
    var artifacts by mutableStateOf(emptyList<File>())
        private set

    var terminal by mutableStateOf<Terminal?>(null)
        private set
    var ctrl by mutableStateOf(false)
    var shift by mutableStateOf(false)
    var alt by mutableStateOf(false)

    fun key(value: String) {
        val text = encodeKey(value, ctrl, shift, alt)
        clearModifiers()
        input?.trySend(text.toByteArray())
    }

    private fun clearModifiers() {
        ctrl = false
        shift = false
        alt = false
    }

    // Pasted text is typed, so control characters such as Escape are dropped.
    fun paste(text: String) {
        clearModifiers()
        val typed = text.replace("\r\n", "\r").replace('\n', '\r')
            .filter { it == '\r' || it == '\t' || !it.isISOControl() }
        if (typed.isNotEmpty()) input?.trySend(typed.toByteArray())
    }

    // Mouse reports are not typed keys, so a pending Ctrl must survive them.
    fun mouse(report: String) { input?.trySend(report.toByteArray()) }

    fun resize(cols: Int, rows: Int) {
        terminal?.resize(cols, rows)
        input?.trySend(byteArrayOf(-1, 0, rows.toByte(), 0, cols.toByte()))
    }

    fun dismissTerminal() {
        if (active != null) stop()
        terminal = null
    }

    fun send(text: String?) {
        if (text == null) {
            eof = true
            input?.close()
        } else input?.trySend("$text\n".toByteArray())
    }

    fun stop() { task?.cancel() }
    fun close() = scope.cancel()

    fun start(file: File, mode: Mode, timeout: Int, arguments: String = "",
              options: RunOptions = RunOptions(), repl: Boolean = false) {
        if (active != null) return
        log = if (mode == Mode.RUN) runLog else buildLog
        log.cwd = file.parentFile!!
        val dest = File(cache, "products/${UUID.randomUUID()}")
        val name = file.nameWithoutExtension
        val products = when (mode) {
            Mode.RUN -> emptyList()
            Mode.C -> listOf(File(dest, "$name.c"))
            Mode.HEADER -> listOf(File(dest, "$name.c"), File(dest, "$name.h"))
            Mode.ARM, Mode.NO_ALLOC -> listOf(File(dest, name))
        }
        val args = if (repl) listOf("__pty", "repl")
        else if (mode == Mode.RUN) options.command(file.name, arguments)
        else buildList {
            add("build")
            add(file.name)
            if (mode == Mode.ARM || mode == Mode.NO_ALLOC) {
                add("--backend=jx")
                add("--target=aarch64-linux")
                if (mode == Mode.NO_ALLOC) add("--no-alloc")
            } else {
                add("--backend=c")
                if (mode == Mode.HEADER) add("--header=${products.last()}")
            }
            add("-o")
            add(products.first().path)
        }
        val lines = Channel<ByteArray>(Channel.UNLIMITED)
        val tty = if (args.first() == "__pty") Terminal() else null
        terminal = tty
        clearModifiers()
        input = lines
        active = mode
        eof = false
        log.output = Snapshot()
        log.result = null
        if (mode != Mode.RUN) artifacts = emptyList()
        log.arguments = arguments
        val tail = Tail()
        log.tail = tail
        val start = SystemClock.elapsedRealtime()
        task = scope.launch {
            val display = if (tty != null) null else launch {
                while (isActive) {
                    delay(150)
                    tail.snapshot()?.let { log.output = it }
                }
            }
            try {
                withContext(Dispatchers.IO) {
                    if (mode != Mode.RUN) check(dest.mkdirs())
                    val p = jx.start(log.cwd, *args.toTypedArray())
                    val readers = listOf(false, true).map { stderr ->
                        launch {
                            try {
                                drain(if (stderr) p.errorStream else p.inputStream) {
                                    if (tty == null) tail.append(it, stderr) else tty.feed(it)
                                }
                            } catch (e: java.io.IOException) {
                                if (p.isAlive && isActive) error(e.message.orEmpty())
                            }
                        }
                    }
                    val writer = launch {
                        runCatching {
                            val out = p.outputStream
                            if (mode == Mode.RUN) for (line in lines) {
                                out.write(line)
                                out.flush()
                            }
                            // Only an explicit EOF closes stdin before the process exits.
                            // Cancellation must deliver destroy() first, even for blocked readers.
                            ensureActive()
                            out.close()
                        }
                    }
                    var timedOut = false
                    try {
                        val limit = if (mode == Mode.RUN) timeout else 120
                        timedOut = !runInterruptible { p.awaitExit(limit * 1000L) }
                    } finally {
                        withContext(NonCancellable) {
                            if (p.isAlive) p.stopAndWait()
                            writer.cancelAndJoin()
                            runCatching { p.outputStream.close() }
                            // A descendant in its own session can keep the pipes open after the exit.
                            if (withTimeoutOrNull(2000) { readers.joinAll() } == null) {
                                runCatching { p.inputStream.close() }
                                runCatching { p.errorStream.close() }
                                readers.joinAll()
                            }
                            val exit = Exit(p.exitValue(), SystemClock.elapsedRealtime() - start, timedOut)
                            withContext(Dispatchers.Main) {
                                log.result = exit
                                if (mode != Mode.RUN && exit.code == 0) artifacts = products
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (e !is CancellationException) error(e.message.orEmpty())
            } finally {
                display?.cancel()
                tail.snapshot()?.let { log.output = it }
                input = null
                lines.close()
                active = null
            }
        }
    }
}
