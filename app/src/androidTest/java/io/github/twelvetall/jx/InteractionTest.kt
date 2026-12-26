package io.github.twelvetall.jx

import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
        onNodeWithText("→").performClick()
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
        type(".exit\n")
        waitUntil(10000) { job.active == null }
        assertEquals(0, job.result?.code)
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
            runOnIdle { updates.ignore(); updates.check() }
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
            runOnIdle { next.check(true) }
            waitUntil(5000) { !next.checking }
            assertEquals(app.getString(R.string.update_network), next.message)
        } finally {
            Releases.fetch = original
            prefs.edit().clear().apply()
        }
    }
}
