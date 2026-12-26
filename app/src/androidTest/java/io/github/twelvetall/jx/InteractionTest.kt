package io.github.twelvetall.jx

import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.view.children
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class InteractionTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun find(view: View): TerminalView? = view as? TerminalView
        ?: (view as? ViewGroup)?.children?.firstNotNullOfOrNull(::find)

    @Test fun terminalAndRepl() = with(compose) {
        val model = runOnIdle { ViewModelProvider(activity)[EditorModel::class.java] }
        val job = model.execution
        fun expect(text: String) = waitUntil(15000) { job.terminal?.snapshot()?.text()?.contains(text) == true }
        fun type(text: String) = runOnIdle {
            val view = find(activity.window.decorView)!!
            view.requestFocus()
            view.onCreateInputConnection(EditorInfo()).commitText(text, 1)
        }
        runOnIdle {
            model.create("Terminal", true)
            model.create("dashboard.jx", false)
            model.edit(activity.assets.open("examples/dashboard.jx").bufferedReader().use { it.readText() })
            val config = RunOptions(true)
            assertTrue(model.arguments("", config))
            model.rename("screen.jx")
            model.rename("Panel", "Terminal/")
            assertEquals(config, model.options)
            model.run(Mode.RUN)
        }
        expect("MOTOR 17")
        waitForIdle()
        type("b")
        expect("3300 / bar")
        val original = job.terminal
        activityRule.scenario.recreate()
        waitForIdle()
        assertSame(original, job.terminal)
        onNodeWithText("Tab").performClick()
        onNodeWithTag("pad").performClick()
        onNodeWithContentDescription(activity.getString(R.string.pad_right)).performClick()
        onNodeWithContentDescription(activity.getString(R.string.pad_right)).assertDoesNotExist()
        type("q")
        waitUntil(10000) { job.active == null }
        assertEquals(0, job.result?.code)
        runOnIdle { job.dismissTerminal(); model.delete("Panel/") }
        onNodeWithTag("more").performClick()
        onNodeWithText(activity.getString(R.string.repl)).performScrollTo().performClick()
        expect(">")
        waitForIdle()
        type("pri")
        onNodeWithText("Tab").performClick()
        type("(123)\n")
        expect("\n123")
        // One-shot Shift, a drag on the pad and the fixed keys edit the same line.
        type("7")
        onNodeWithText("Shift").performClick()
        onNodeWithText("8").assertDoesNotExist()
        onAllNodesWithText("*").onFirst().performScrollTo().performClick()
        waitUntil(5000) { onAllNodesWithText("8").fetchSemanticsNodes().size == 1 }
        type("6+1")
        onNodeWithTag("pad").performTouchInput {
            down(center)
            moveBy(androidx.compose.ui.geometry.Offset(-40.dp.toPx(), 0f))
            up()
        }
        type("2")
        onNodeWithText("Home").performClick()
        type("1+")
        onNodeWithText("End").performClick()
        onNodeWithContentDescription(activity.getString(R.string.enter_key)).performClick()
        expect("1+7*6+21\n64")
        type(".exit\n")
        waitUntil(10000) { job.active == null }
        assertEquals(0, job.result?.code)
    }

    @Test fun terminalKeepsEditorAndCtrl() = with(compose) {
        val model = runOnIdle { ViewModelProvider(activity)[EditorModel::class.java] }
        val job = model.execution
        fun editor(view: View): StudioEditor? = view as? StudioEditor
            ?: (view as? ViewGroup)?.children?.firstNotNullOfOrNull(::editor)
        runOnIdle {
            model.create("undo.jx", false)
            model.edit("import {readStdin} from \"std.io\"\nprint(\"ready\")\nconst t, e = readStdin(9)\n")
        }
        waitForIdle()
        val view = runOnIdle { editor(activity.window.decorView)!! }
        runOnIdle {
            view.setSelection(2, 0)
            view.insertText("// edit\n", 8)
            assertTrue(model.arguments("", RunOptions(true)))
            model.run(Mode.RUN)
        }
        waitUntil(15000) { job.terminal?.snapshot()?.text()?.contains("ready") == true }
        waitForIdle()
        runOnIdle {
            assertTrue(find(activity.window.decorView)!!.isFocused)
            job.ctrl = true
            job.mouse("\u001b[<0;1;1M")
            assertTrue(job.ctrl)
            job.key("c")
            assertFalse(job.ctrl)
        }
        waitUntil(10000) { job.active == null }
        assertNotEquals(0, job.result?.code)
        runOnIdle { job.dismissTerminal() }
        waitForIdle()
        runOnIdle {
            assertSame(view, editor(activity.window.decorView))
            assertEquals(3, view.position().line)
            assertTrue(view.canUndo())
            view.undo()
            assertFalse(model.text.contains("// edit"))
            model.delete()
        }
    }

    @Test fun detachedDescendantDoesNotBlockTheRun() = with(compose) {
        val model = runOnIdle { ViewModelProvider(activity)[EditorModel::class.java] }
        val job = model.execution
        runOnIdle {
            model.create("detached.jx", false)
            model.edit("""
                import {runProcess} from "std.os"
                const _, _ = runProcess("/system/bin/sh", ["-c", "setsid sleep 40 & sleep 1"])
                print("done")
            """.trimIndent())
            model.run(Mode.RUN)
        }
        waitUntil(20000) { job.active == null }
        assertEquals(0, job.result?.code)
        assertTrue(job.output.toString(), job.output.toString().contains("done"))
        runOnIdle { model.delete() }
    }

    @Test fun offlineUpdates() = with(compose) {
        val app = activity.application
        val prefs = app.getSharedPreferences("updates", 0)
        val original = Releases.fetch
        val calls = AtomicInteger()
        try {
            prefs.edit().clear().apply()
            Releases.fetch = {
                calls.incrementAndGet()
                """[{"draft":false,"tag_name":"v0.10.0","prerelease":true}]""".toByteArray()
            }
            val updates = runOnIdle { Updates(app, activity.lifecycleScope).also { it.check() } }
            waitUntil(5000) { !updates.checking }
            assertTrue(updates.automatic)
            assertEquals("v0.10.0", updates.available)
            // A restart shows the notice again without another request.
            val restarted = runOnIdle { Updates(app, activity.lifecycleScope).also { it.check() } }
            assertEquals("v0.10.0", restarted.available)
            assertEquals(1, calls.get())
            runOnIdle { updates.ignore(); updates.check() }
            assertNull(runOnIdle { Updates(app, activity.lifecycleScope) }.available)
            assertNull(updates.available)
            assertEquals(1, calls.get())
            prefs.edit().putLong("last", System.currentTimeMillis() - 86400001).apply()
            runOnIdle { updates.check() }
            waitUntil(5000) { !updates.checking }
            assertNull(updates.available)
            assertEquals(2, calls.get())
            runOnIdle { updates.enable(false) }
            prefs.edit().remove("last").apply()
            val next = runOnIdle { Updates(app, activity.lifecycleScope).also { it.check() } }
            assertFalse(next.automatic)
            assertEquals(2, calls.get())
            Releases.fetch = { throw UnknownHostException() }
            runOnIdle { next.enable(true); next.check() }
            waitUntil(5000) { !next.checking }
            assertNull(next.message)
            assertFalse(prefs.contains("last"))
            runOnIdle { next.check(true) }
            waitUntil(5000) { !next.checking }
            assertEquals(app.getString(R.string.update_network), next.message)
        } finally {
            Releases.fetch = original
            prefs.edit().clear().apply()
        }
    }
}
