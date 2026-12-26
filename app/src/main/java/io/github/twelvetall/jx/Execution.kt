package io.github.twelvetall.jx

import android.os.SystemClock
import androidx.compose.runtime.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

enum class Mode { RUN, C, HEADER, ARM }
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
    private var input: Channel<String>? = null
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

    fun send(text: String?) {
        if (text == null) {
            eof = true
            input?.close()
        } else input?.trySend("$text\n")
    }

    fun stop() { task?.cancel() }
    fun close() = scope.cancel()

    fun start(file: File, mode: Mode, timeout: Int, arguments: String = "") {
        if (active != null) return
        log = if (mode == Mode.RUN) runLog else buildLog
        log.cwd = file.parentFile!!
        val dest = File(cache, "products/${UUID.randomUUID()}")
        val name = file.nameWithoutExtension
        val products = when (mode) {
            Mode.RUN -> emptyList()
            Mode.C -> listOf(File(dest, "$name.c"))
            Mode.HEADER -> listOf(File(dest, "$name.c"), File(dest, "$name.h"))
            Mode.ARM -> listOf(File(dest, name))
        }
        val args = if (mode == Mode.RUN) buildList {
            add("run")
            add(file.name)
            if (arguments.isNotBlank()) {
                add("--")
                addAll(parseArguments(arguments))
            }
        } else buildList {
            add("build")
            add(file.name)
            if (mode == Mode.ARM) {
                add("--backend=jx")
                add("--target=aarch64-linux")
            } else {
                add("--backend=c")
                if (mode == Mode.HEADER) add("--header=${products.last()}")
            }
            add("-o")
            add(products.first().path)
        }
        val lines = Channel<String>(Channel.UNLIMITED)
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
            val display = launch {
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
                                drain(if (stderr) p.errorStream else p.inputStream) { tail.append(it, stderr) }
                            } catch (e: java.io.IOException) {
                                if (p.isAlive && isActive) error(e.message.orEmpty())
                            }
                        }
                    }
                    val writer = launch {
                        runCatching {
                            val out = p.outputStream.bufferedWriter()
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
                            readers.joinAll()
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
                display.cancel()
                tail.snapshot()?.let { log.output = it }
                lines.close()
                active = null
            }
        }
    }
}
