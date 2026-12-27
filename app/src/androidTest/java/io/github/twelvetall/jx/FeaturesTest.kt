package io.github.twelvetall.jx

import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.children
import androidx.lifecycle.ViewModelProvider
import java.io.File
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FeaturesTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val vm by lazy { compose.runOnIdle { ViewModelProvider(compose.activity)[EditorModel::class.java] } }
    private val root get() = File(compose.activity.filesDir, "workspace")
    private fun waitFor(check: () -> Boolean) = compose.waitUntil(15000, check)
    private fun label(id: Int) = compose.activity.getString(id)
    private fun button(id: Int) = compose.onNodeWithContentDescription(label(id))
    private fun editor(view: View = compose.activity.window.decorView): StudioEditor? =
        view as? StudioEditor ?: (view as? ViewGroup)?.children?.firstNotNullOfOrNull(::editor)

    @Test fun noAllocBuild() {
        val model = vm
        fun build() {
            button(R.string.build).performClick()
            compose.onNodeWithText(label(R.string.no_alloc)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.linux)).performClick()
            compose.onNodeWithText(label(R.string.no_alloc)).assertIsDisplayed()
            compose.onNode(isToggleable()).assertIsOff().performClick().assertIsOn()
            compose.onNode(hasText(label(R.string.build)) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
            waitFor { model.execution.buildLog.result != null && model.execution.active == null }
        }
        compose.runOnIdle {
            model.create("alloc.jx", false)
            model.edit("fn twice(n: i32): i32 => n * 2\nprint(twice(21))\n")
        }
        waitFor { model.path.endsWith("alloc.jx") }
        build()
        assertEquals(model.execution.output.toString(), 0, model.execution.result?.code)
        assertEquals(1, model.execution.artifacts.count { it.length() > 0 })
        compose.runOnIdle {
            model.execution.buildLog.clear()
            model.edit("const items = [1, 2]\nprint(items.length)\n")
        }
        build()
        assertNotEquals(0, model.execution.result?.code)
        assertTrue(model.execution.artifacts.isEmpty())
        val row = model.execution.output.rows.first { "--no-alloc" in it.text }
        assertEquals(0, location(row.text)?.point?.line)
        // The same code builds without the switch.
        compose.runOnIdle { model.run(Mode.ARM) }
        waitFor { model.execution.active == null }
        assertEquals(model.execution.output.toString(), 0, model.execution.result?.code)
        compose.runOnIdle { model.delete() }
    }

    @Test fun language() {
        val model = vm
        val cursor = Point(1, 7)
        compose.runOnIdle {
            model.create("Ref", true)
            model.create("math.jx", false)
            model.edit(examples.getValue("Sum/math.jx"))
            model.create("main.jx", false)
            model.edit(examples.getValue("Sum/main.jx"))
        }
        waitFor { model.tokens.isNotEmpty() }
        compose.runOnIdle { model.request("references", cursor) }
        waitFor { model.listing != null }
        assertEquals(setOf("Ref/main.jx", "Ref/math.jx"),
            model.listing!!.results.hits.map { it.location.path }.toSet())
        compose.runOnIdle {
            model.listing = null
            model.request("prepareRename", cursor)
        }
        waitFor { model.renameTarget != null }
        assertEquals("add", model.renameTarget!!.oldName)
        compose.runOnIdle {
            model.renameTarget = null
            model.request("rename", cursor, newName = "plusTwo")
        }
        waitFor { model.notice != null }
        assertTrue(model.notice, model.notice!!.contains("2"))
        assertTrue(model.text.contains("plusTwo(20"))
        assertEquals(model.text, File(root, "Ref/main.jx").readText())
        assertTrue(File(root, "Ref/math.jx").readText().contains("fn plusTwo"))
        compose.runOnIdle { model.notice = null }
        button(R.string.undo).assertIsEnabled().performClick()
        assertEquals(examples.getValue("Sum/main.jx"), model.text)
        button(R.string.redo).performClick()
        assertTrue(model.text.contains("plusTwo"))
        compose.runOnIdle {
            model.open("Ref/math.jx")
            model.request("documentSymbol")
        }
        waitFor { model.listing != null }
        assertEquals("plusTwo", model.listing!!.results.hits.single().label)
        compose.runOnIdle { model.listing = null; model.delete("Ref/") }
    }

    @Test fun replacesAcrossTheWorkspace() {
        val model = vm
        val other = File(root, "Swap/other.jx")
        // The confirmation also has this text as its title.
        fun replaceAll() = compose.onNode(hasText(label(R.string.replace_all)) and hasClickAction()).performClick()
        fun search() {
            compose.onNodeWithTag("more").performClick()
            compose.onNodeWithText(label(R.string.workspace_search)).performClick()
            compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("zebra")
            button(R.string.match_case).performClick().assertIsOn()
            compose.onNode(hasText(label(R.string.find)) and hasClickAction() and !hasSetTextAction() and
                hasAnyAncestor(isDialog())).performClick()
            waitFor { model.listing != null }
            assertEquals(2, model.listing!!.results.hits.size)
            button(R.string.replacement).performTextInput("lion")
            replaceAll()
            val question = compose.activity.getString(R.string.replace_question, 2, 3, "zebra", "lion")
            waitFor { compose.onAllNodesWithText(question).fetchSemanticsNodes().isNotEmpty() }
        }
        val text = "const zebra = 1\nconst Zebra = 2\n"
        compose.runOnIdle {
            model.create("Swap", true)
            model.create("other.jx", false)
            model.edit("// zebra zebra\n")
            model.create("main.jx", false)
            model.edit(text)
        }
        compose.waitForIdle()
        search()
        // A file that changes behind the dialog stops the whole replacement.
        other.writeText("// zebra zebra!\n")
        replaceAll()
        compose.runOnIdle {
            assertEquals(label(R.string.files_changed), model.notice)
            assertEquals(text, model.text)
            model.notice = null
        }
        search()
        replaceAll()
        compose.runOnIdle {
            assertEquals(compose.activity.getString(R.string.renamed, 2), model.notice)
            model.notice = null
            assertNull(model.listing)
            assertEquals("const lion = 1\nconst Zebra = 2\n", model.text)
            assertEquals(model.text, File(root, "Swap/main.jx").readText())
            assertEquals("// lion lion!\n", other.readText())
        }
        button(R.string.undo).assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(text, model.text); model.delete("Swap/") }
    }

    @Test fun renamingUpdatesImports() {
        val model = vm
        compose.runOnIdle {
            model.create("Move", true)
            model.create("math.jx", false)
            model.edit(examples.getValue("Sum/math.jx"))
            model.create("main.jx", false)
            model.edit(examples.getValue("Sum/main.jx"))
        }
        // Let the editor load the file, so that the rename is a change it can undo.
        compose.waitForIdle()
        compose.runOnIdle {
            model.rename("v1.2.jx", "Move/math.jx")
            assertEquals("Move/main.jx", model.path)
            assertTrue(model.text, model.text.contains("./v1.2.jx"))
            assertEquals(model.text, File(root, "Move/main.jx").readText())
            assertEquals(compose.activity.getString(R.string.imports_updated, 1), model.notice)
            model.notice = null
        }
        button(R.string.undo).assertIsEnabled()
        compose.runOnIdle {
            model.edit(model.text.replace("./v1", "../Move/v1"))
            model.rename("Moved", "Move/")
            assertEquals("Moved/main.jx", model.path)
            assertTrue(model.text, model.text.contains("../Moved/v1.2.jx"))
            model.notice = null
            model.run(Mode.RUN)
        }
        waitFor { model.execution.active == null }
        assertEquals(model.execution.output.toString(), 0, model.execution.result?.code)
        assertEquals("42", model.execution.output.rows.joinToString("") { it.text }.trim())
        compose.runOnIdle { model.delete("Moved/") }
    }

    @Test fun suggestsAndPredictsWhileTyping() {
        val model = vm
        compose.runOnIdle {
            model.create("assist.jx", false)
            model.edit("const total = 1\nconst totem = 2\n")
        }
        waitFor { model.tokens.isNotEmpty() }
        val view = compose.runOnIdle { editor()!!.apply { setSelection(2, 0) } }
        fun type(text: String) = compose.runOnIdle { for (c in text) view.commitText(c.toString()) }
        type("print(to")
        waitFor { model.completions.size == 2 && model.prediction != null }
        assertEquals(setOf("total", "totem"), model.completions.toSet())
        assertEquals(Prediction(Point(2, 8), "tem"), model.prediction)
        // Names narrow at once, without waiting for the server.
        type("ta")
        assertEquals(listOf("total"), compose.runOnIdle { model.completions })
        waitFor { model.prediction?.text == "l" }
        compose.onNodeWithTag("prediction").performClick()
        waitFor { model.prediction?.text == ")" }
        compose.runOnIdle { view.indentOrCommitTab() }
        assertTrue(model.text.endsWith("\nprint(total)"))
        // Moving the cursor drops a prediction instead of inserting it elsewhere.
        type("\npri")
        waitFor { model.prediction?.text == "nt(total)" }
        compose.runOnIdle {
            view.setSelection(0, 0)
            assertNull(model.prediction)
            assertFalse(view.acceptPrediction())
            model.assist = false
            view.setSelection(3, 3)
        }
        type("n")
        Thread.sleep(600)
        assertNull(compose.runOnIdle { model.prediction })
        assertTrue(model.completions.isEmpty())
        compose.runOnIdle { model.assist = true; model.delete() }
    }

    @Test fun editorKeys() {
        val model = vm
        compose.runOnIdle {
            model.create("keys.jx", false)
            model.edit("ab\ncd")
        }
        compose.waitForIdle()
        val view = compose.runOnIdle { editor()!!.apply { setSelection(1, 2) } }
        fun at() = compose.runOnIdle { view.position() }
        fun tap(text: String) = compose.onNodeWithText(text).performClick()
        fun arrow(id: Int) {
            compose.onNodeWithTag("pad").performClick()
            compose.onNodeWithContentDescription(label(id)).performClick()
        }
        tap("Home")
        assertEquals(Point(1, 0), at())
        arrow(R.string.pad_up)
        assertEquals(Point(0, 0), at())
        tap("End")
        assertEquals(Point(0, 2), at())
        tap("Shift")
        arrow(R.string.pad_left)
        assertTrue(compose.runOnIdle { view.cursor.isSelected })
        tap("[")
        assertEquals("a[\ncd", model.text)
        // Shift applied once. The pad moves again without selecting.
        arrow(R.string.pad_left)
        assertFalse(compose.runOnIdle { view.cursor.isSelected })
        button(R.string.undo).performClick()
        assertEquals("ab\ncd", model.text)
        tap("Ctrl")
        tap("End")
        assertEquals(Point(1, 2), at())
        button(R.string.enter_key).performClick()
        assertEquals("ab\ncd\n", model.text)
        compose.runOnIdle { model.delete() }
    }

    @Test fun findAndUndo() {
        val model = vm
        compose.runOnIdle {
            model.open("Hello/hello.jx")
            model.create("edit.jx", false)
            model.edit("let n=42")
        }
        waitFor { model.tokens.isNotEmpty() }
        compose.runOnIdle { model.request("formatting") }
        waitFor { model.text.trim() == "let n = 42" }
        button(R.string.undo).performClick()
        assertEquals("let n=42", model.text)
        val text = "a.b A.B axb a.b"
        compose.runOnIdle { model.edit(text) }
        compose.onNodeWithTag("more").performClick()
        compose.onNodeWithText(label(R.string.find_replace)).performClick()
        button(R.string.find).performTextInput("a.b")
        compose.onNodeWithText("1/3").assertExists()
        button(R.string.find).assertIsFocused()
        assertFalse(editor()!!.isFocused)
        button(R.string.match_case).performClick()
        button(R.string.next).performClick()
        compose.onNodeWithText("2/2").assertExists()
        button(R.string.previous).performClick()
        button(R.string.replacement).performTextInput("X")
        compose.onNodeWithText(label(R.string.replace)).performClick()
        assertEquals("X A.B axb a.b", model.text)
        button(R.string.undo).performClick()
        assertEquals(text, model.text)
        compose.onNodeWithText(label(R.string.replace_all)).performClick()
        assertEquals("X A.B axb X", model.text)
        button(R.string.close).performClick()
        button(R.string.undo).performClick()
        assertEquals(text, model.text)
        compose.runOnIdle { editor()!!.comment() }
        compose.waitForIdle()
        assertEquals("// $text", model.text)
        button(R.string.undo).performClick()
        assertEquals(text, model.text)
        compose.runOnIdle { model.delete() }
    }

    @Test fun argumentsAndFolder() {
        val model = vm
        val args = """'one two' "三" """
        compose.runOnIdle {
            model.create("Args", true)
            model.create("args.jx", false)
            model.edit("""
                import { argCount, arg } from "std.process"
                print(argCount())
                for i in 0..argCount() {
                    const value, err = arg(i)
                    if err == null { print(value) }
                }
            """.trimIndent())
            assertTrue(model.arguments(args))
            model.rename("test.jx")
            model.rename("Moved", "Args/")
            assertEquals("Moved/test.jx", model.path)
            assertEquals(args, model.arguments)
            model.run(Mode.RUN)
        }
        waitFor { model.execution.active == null }
        assertEquals("2\none two\n三", model.execution.output.rows.joinToString("") { it.text }.trim())
        assertEquals(0, model.execution.result?.code)
        assertEquals(args, model.execution.runLog.arguments)
        compose.onNodeWithText(label(R.string.copy_all)).performClick()
        compose.runOnIdle {
            val clipboard = compose.activity.getSystemService(ClipboardManager::class.java)!!
            assertEquals("2\none two\n三", clipboard.primaryClip!!.getItemAt(0).text.toString().trim())
        }
        compose.onNodeWithText(label(R.string.clear)).performClick()
        compose.runOnIdle {
            assertTrue(model.execution.runLog.output.rows.isEmpty())
            model.edit("changed")
            model.delete("Moved/")
            assertFalse(model.path.startsWith("Moved/"))
        }
        Thread.sleep(600)
        assertFalse(File(root, "Moved").exists())
    }

    @Test fun runEveryExample() {
        val model = vm
        compose.runOnIdle { model.addExamples() }
        val files = model.items.filter { it.startsWith("Examples/") && it.endsWith(".jx") }
        assertEquals(11, files.size)
        for (file in files) {
            compose.runOnIdle { model.open(file); model.run(Mode.RUN) }
            waitFor { model.execution.active == null }
            assertEquals("$file ${model.execution.output}", 0, model.execution.result?.code)
        }
        compose.runOnIdle {
            model.edit("keep")
            model.addExamples()
            assertEquals("keep", File(root, files.last()).readText())
            model.delete("Examples/")
        }
    }

    @Test fun backup() {
        val model = vm
        val ws = Workspace(root)
        val bytes = ByteArrayOutputStream()
        ws.exportZip("Sum/", bytes)
        val path = ws.importZip("Backup", bytes.toByteArray().inputStream())
        assertEquals(examples.getValue("Sum/main.jx"), ws.source(path).readText())
        compose.runOnIdle { model.delete("Backup/") }
    }

    @Test fun external() {
        val model = vm
        val uri = Uri.parse("content://io.github.twelvetall.jx.test.samples/1")
        assertFalse(model.accepts(Uri.fromFile(File(root, "x.jx"))))
        assertFalse(model.accepts(Uri.parse("content://0@${compose.activity.packageName}.files/x.jx")))
        for ((i, action) in listOf(Intent.ACTION_VIEW, Intent.ACTION_SEND).withIndex()) {
            compose.runOnIdle {
                val activity = compose.activity
                activity.startActivity(Intent(activity, MainActivity::class.java).apply {
                    this.action = action
                    if (i == 0) setDataAndType(uri, "text/plain")
                    else { type = "text/plain"; putExtra(Intent.EXTRA_STREAM, uri) }
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                })
            }
            waitFor { model.incoming == uri }
            assertEquals(i, model.items.count { it.startsWith("shared.txt") })
            compose.onNodeWithTag("accept-import").performClick()
            waitFor { model.items.count { it.startsWith("shared.txt") } == i + 1 || model.notice != null }
            compose.waitForIdle()
            assertNull(model.notice, model.notice)
            assertEquals("print(123)", model.text)
            compose.activityRule.scenario.recreate()
            compose.waitForIdle()
            assertNull(model.incoming)
            assertEquals(i + 1, model.items.count { it.startsWith("shared.txt") })
        }
        compose.runOnIdle {
            val activity = compose.activity
            activity.startActivity(Intent(activity, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                setDataAndType(uri, "text/plain")
                addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
            })
        }
        compose.waitForIdle()
        assertNull(model.incoming)
        compose.runOnIdle { model.delete(); model.delete("shared.txt.jx") }
    }
}
