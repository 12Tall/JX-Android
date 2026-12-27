package io.github.twelvetall.jx

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class NativeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val jx = Jx(context)
    private val dir = File(context.cacheDir, "test-${System.nanoTime()}").apply { mkdir() }

    @After fun cleanup() { dir.deleteRecursively() }

    private fun execute(vararg args: String, success: Boolean = true, cwd: File = dir): String {
        val p = jx.start(cwd, *args)
        p.outputStream.close()
        assertTrue(p.awaitExit(15000))
        val result = p.inputStream.reader().readText() + p.errorStream.reader().readText()
        assertEquals(result, success, p.exitValue() == 0)
        return result.trim()
    }

    @Test fun versionAndExamples() {
        assertTrue(execute("--version").contains("0.11.0"))
        examples.forEach { (name, text) ->
            File(dir, name).apply { parentFile!!.mkdirs(); writeText(text) }
        }
        assertEquals("Hello, JX!", execute("run", "hello.jx", cwd = File(dir, "Hello")))
        assertEquals("42", execute("run", "main.jx", cwd = File(dir, "Sum")))
    }

    @Test fun systemServices() {
        File(dir, "services.jx").writeText("""
            import { unixMillis, formatUtc, monotonicNanos } from "std.time"
            import { secureI32 } from "std.random"
            import { runProcess } from "std.os"
            print(formatUtc(unixMillis()))
            print(monotonicNanos())
            print(secureI32())
            const code, err = runProcess("/system/bin/sh", ["-c", "exit 37"])
            if err == null { print(code) } else { print(err) }
        """.trimIndent())
        val lines = execute("run", "services.jx").lines()
        assertTrue(lines[0].startsWith("20"))
        assertTrue(lines[1].toLong() > 0)
        lines[2].toInt()
        assertEquals("37", lines[3])
    }

    @Test fun buildsNeverOverwrite() {
        File(dir, "sample.jx").writeText("export fn add(a: i32, b: i32): i32 => a + b\nprint(add(1, 2))\n")
        for ((target, flag, out) in listOf(
            Triple("--backend=c", "--header=sample.h", "sample.c"),
            Triple("--backend=jx", "--target=aarch64-linux", "sample")
        )) {
            val args = arrayOf("build", "sample.jx", target, flag, "-o", out)
            execute(*args)
            val file = File(dir, out)
            assertTrue(file.length() > 64)
            if (out.endsWith(".c")) {
                val header = File(dir, "sample.h")
                assertTrue(header.readText().contains("jx_add"))
                assertTrue(header.delete())
            } else assertEquals(183, file.readBytes()[18].toInt() and 255)
            file.writeText("keep")
            execute(*args, success = false)
            assertEquals("keep", file.readText())
        }
    }

    @Test fun exportsStringsAndArraysToC() {
        File(dir, "shared.jx").writeText("""
            export fn greet(name: string): string => "Hello " + name
            export fn scale(xs: f64[], by: f64): f64[] {
                for i in 0..xs.length { xs[i] = xs[i] * by }
                return xs
            }
        """.trimIndent())
        execute("build", "shared.jx", "--backend=c", "--header=shared.h", "-o", "shared.c")
        val header = File(dir, "shared.h").readText()
        val source = File(dir, "shared.c").readText()
        for (declaration in listOf(
            "char *jx_greet(const char *a0, size_t a0_len, size_t *result_len)",
            "double *jx_scale(const double *a0, size_t a0_len, double a1, size_t *result_len)",
            "void jxrt_free(void *result)"
        )) {
            assertTrue(header, header.contains("$declaration;"))
            assertTrue(source.contains("$declaration {"))
        }
    }

    @Test fun stopAndTimeout() {
        File(dir, "wait.jx").writeText("""
            import { readStdin } from "std.io"
            const text, err = readStdin(128)
            if err == null { print(text) } else { print(err) }
        """.trimIndent())
        repeat(2) {
            val p = jx.start(dir, "run", "wait.jx")
            assertFalse(p.waitFor(200, TimeUnit.MILLISECONDS))
            if (it == 0) p.stopAndWait() else assertFalse(p.awaitExit(250))
            assertFalse(p.isAlive)
            assertNotEquals(0, p.exitValue())
        }
    }
}
