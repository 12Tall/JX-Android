package io.github.twelvetall.jx

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

class Jx(context: Context) {
    private val binary = File(context.applicationInfo.nativeLibraryDir, "libjx.so")

    fun start(directory: File, vararg arguments: String): Process =
        ProcessBuilder(listOf(binary.path) +
            (if (arguments.firstOrNull() == "run") listOf("__pipe") else emptyList()) + arguments).apply {
            directory(directory)
            environment().clear()
        }.start()
}

// Always call on a worker thread. The readers continue draining both pipes while waiting.
fun Process.stopAndWait() {
    destroy()
    if (!waitFor(500, TimeUnit.MILLISECONDS)) {
        destroyForcibly()
        waitFor()
    }
}

fun Process.awaitExit(timeoutMs: Long): Boolean {
    if (timeoutMs == 0L) waitFor()
    else if (!waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
        stopAndWait()
        return false
    }
    return true
}

val examples = mapOf(
    "Hello/hello.jx" to "print(\"Hello, JX!\")\n",
    "Sum/main.jx" to "import { add } from \"./math\"\nprint(add(20, 22))\n",
    "Sum/math.jx" to "export fn add(a: i32, b: i32): i32 { return a + b }\n"
)
