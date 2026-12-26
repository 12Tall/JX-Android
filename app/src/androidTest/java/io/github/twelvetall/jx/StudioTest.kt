package io.github.twelvetall.jx

import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import io.github.rosemoe.sora.widget.CodeEditor
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class StudioTest {
    // Emulators report a hardware keyboard, which can keep the soft one hidden.
    private fun shell(command: String): String {
        val fd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { it.readText().trim() }
    }
    private val setting = "secure show_ime_with_hard_keyboard"
    private val before = shell("settings get $setting")

    @Before fun showSoftKeyboard() { shell("settings put $setting 1") }
    @After fun restoreKeyboard() {
        shell(if (before == "null") "settings delete $setting" else "settings put $setting $before")
    }

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun openSumAndRun() = with(compose) {
        onNodeWithTag("files").performClick()
        onNodeWithTag("file-Sum/main.jx").performScrollTo().performClick()
        onNodeWithText("main.jx").assertIsDisplayed()
        onNodeWithTag("run").performClick()
        waitUntil(15000) { onAllNodesWithText("42").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("42").assertIsDisplayed()
        Unit
    }

    @Test fun openingFilesHidesTheKeyboard() = with(compose) {
        fun keyboard() = runOnIdle {
            ViewCompat.getRootWindowInsets(activity.window.decorView)!!.isVisible(WindowInsetsCompat.Type.ime())
        }
        onNodeWithTag("files").performClick()
        onNodeWithTag("file-Hello/hello.jx").performScrollTo().performClick()
        waitForIdle()
        fun find(view: View): CodeEditor? = view as? CodeEditor
            ?: (view as? ViewGroup)?.children?.firstNotNullOfOrNull(::find)
        // The input method may still be starting, so ask again until it shows.
        waitUntil(20000) {
            keyboard() || runOnIdle {
                find(activity.window.decorView)?.apply { requestFocus(); showSoftInput() }
                false
            }
        }
        onNodeWithTag("files").performClick()
        waitUntil(10000) { !keyboard() }
        onNodeWithTag("new-file").assertIsDisplayed()
        Unit
    }

    @Test fun licenseTextIsAvailable() = with(compose) {
        onNodeWithTag("more").performClick()
        onNodeWithTag("about").performClick()
        onNodeWithTag("license-LGPL-2.1").performScrollTo().performClick()
        onNodeWithText("GNU LESSER GENERAL PUBLIC LICENSE", substring = true).assertExists()
        Unit
    }

    @Test fun terminalKeyboardRotationAndBackgroundStop() = with(compose) {
        val model = runOnIdle { androidx.lifecycle.ViewModelProvider(activity)[EditorModel::class.java] }
        val job = model.execution
        fun terminal(view: View): TerminalView? = view as? TerminalView
            ?: (view as? ViewGroup)?.children?.firstNotNullOfOrNull(::terminal)
        runOnIdle {
            model.open("Hello/hello.jx")
            model.create("terminal-output.jx", false)
            model.edit("""
                import {readStdin} from "std.io"
                for i in 0..20000 {print("stream", i)}
                print("ready")
                const text, err=readStdin(128)
                if err==null {print(text)}
            """.trimIndent())
            model.arguments("", RunOptions(terminal = true))
            model.run(Mode.RUN)
        }
        val tty = job.terminal!!
        waitUntil(20000) { tty.snapshot()!!.text().contains("ready") }
        waitForIdle()
        val portrait = tty.snapshot()!!
        waitUntil(15000) {
            tty.snapshot()!!.rows < portrait.rows || runOnIdle {
                terminal(activity.window.decorView)?.performClick()
                false
            }
        }
        runOnIdle { activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        waitUntil(15000) { tty.snapshot()!!.cols > portrait.cols }
        waitForIdle()
        org.junit.Assert.assertSame(tty, job.terminal)
        activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        waitUntil(8000) { job.active == null }
        org.junit.Assert.assertNotEquals(0, job.result!!.code)
        activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        runOnIdle {
            activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            job.dismissTerminal()
            model.delete()
        }
    }
}
