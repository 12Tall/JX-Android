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
}
