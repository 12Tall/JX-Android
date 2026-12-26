package io.github.twelvetall.jx

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class EditorTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun model() = compose.runOnIdle { ViewModelProvider(compose.activity)[EditorModel::class.java] }
    private fun waitFor(check: () -> Boolean) = compose.waitUntil(12000, check)

    @Test fun languageFeaturesAndRecreation() {
        val vm = model()
        compose.runOnIdle { vm.open("Sum/main.jx") }
        waitFor { vm.tokens.isNotEmpty() }
        compose.runOnIdle { vm.request("hover", Point(1, 7)) }
        waitFor { vm.notice != null }
        assertTrue(vm.notice, vm.notice!!.contains("add"))
        compose.runOnIdle {
            vm.notice = null
            vm.request("definition", Point(1, 7))
        }
        waitFor { vm.path == "Sum/math.jx" || vm.notice != null }
        assertEquals(vm.notice, "Sum/math.jx", vm.path)
        compose.activityRule.scenario.recreate()
        assertEquals("Sum/math.jx", model().path)
        compose.runOnIdle {
            vm.create("format-test.jx", false)
            vm.edit("let n=undefined")
        }
        waitFor { vm.problems.isNotEmpty() }
        compose.runOnIdle {
            vm.edit("let n=42")
            vm.request("formatting")
        }
        waitFor { vm.text.trim() == "let n = 42" && vm.problems.isEmpty() }
        compose.runOnIdle { vm.delete() }
    }

    @Test fun floodAndStop() {
        val vm = model()
        compose.runOnIdle {
            vm.open("Hello/hello.jx")
            vm.create("stream.jx", false)
            vm.edit("""
                import { readStdin } from "std.io"
                for i in 0..9000 { print(i) }
                const text, err = readStdin(128)
                if err == null { print(text) } else { print(err) }
            """.trimIndent())
            vm.run(Mode.RUN)
        }
        waitFor { vm.execution.output.rows.lastOrNull()?.text?.trim() == "8999" }
        assertTrue(vm.execution.output.truncated)
        assertEquals(5000, vm.execution.output.rows.size)
        compose.runOnIdle { vm.execution.stop() }
        waitFor { vm.execution.active == null }
        assertNotEquals(0, vm.execution.result!!.code)
        compose.runOnIdle { vm.delete() }
    }

    @Test fun inputAndBuild() {
        val vm = model()
        compose.runOnIdle {
            vm.open("Hello/hello.jx")
            vm.create("io-test.jx", false)
            vm.edit("""
                import { readStdin } from "std.io"
                const text, err = readStdin(128)
                if err == null { print(text) } else { print(err) }
            """.trimIndent())
            vm.run(Mode.RUN)
            vm.execution.send("中文🙂")
            vm.execution.send(null)
        }
        waitFor { vm.execution.active == null }
        assertEquals(0, vm.execution.result?.code)
        assertTrue(vm.execution.output.rows.first().text.contains("中文🙂"))
        compose.runOnIdle {
            vm.edit("export fn f(n: i32): i32 => n + 1\nprint(f(42))")
            vm.run(Mode.HEADER)
        }
        waitFor { vm.execution.active == null }
        assertEquals(vm.execution.output.toString(), 0, vm.execution.result?.code)
        assertEquals(2, vm.execution.artifacts.count { it.length() > 0 })
        compose.runOnIdle { vm.run(Mode.ARM) }
        waitFor { vm.execution.active == null }
        assertEquals(vm.execution.output.toString(), 0, vm.execution.result?.code)
        assertEquals(1, vm.execution.artifacts.count { it.length() > 0 })
        compose.runOnIdle { vm.delete() }
    }
}
