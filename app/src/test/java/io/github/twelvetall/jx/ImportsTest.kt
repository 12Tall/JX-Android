package io.github.twelvetall.jx

import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImportsTest {
    @get:Rule val temp = TemporaryFolder()

    private fun paths(text: String) = importPaths(text).map { it.raw }

    private fun spec(old: String, file: String, target: String, newName: String): String =
        paths(renameImports("import { a } from '$old'", file, target, newName)).single()

    @Test fun findsOnlyRealImports() {
        assertEquals(listOf("./a", "./b", "./c", "./d"), paths("""
            import { from, x as import } from "./a"; import{}from'./b'
            // import { x } from "./no"
            /* import { x } from "./no" */
            const s = "import { x } from './no'"
            const t = `import { x } from "./no" ${'$'}{ { a: `${'$'}{1}}` } } import { x } from "./no"`
            const it = 'it\\'s'
            import /* { */ {
                y, // }
            } from // "./no"
                "./c"
            const broken = "
            import { z } from "./d"
            const from = "./no"
        """.trimIndent()))
        assertEquals(emptyList<String>(), paths("import { a } from `./no` import { a } from"))
        assertEquals(emptyList<String>(), paths("import { a } from \"./no\\"))
    }

    @Test fun rewritesFileNames() {
        assertEquals("./ops", spec("./math", "main.jx", "math.jx", "ops.jx"))
        assertEquals("./ops.jx", spec("./math.jx", "main.jx", "math.jx", "ops.jx"))
        assertEquals("../lib//./ops", spec("../lib//./math", "app/main.jx", "lib/math.jx", "ops.jx"))
        // JX reads "./v1.2" as a file with the extension "2".
        assertEquals("./v1.2.jx", spec("./math", "main.jx", "math.jx", "v1.2.jx"))
        assertEquals("./v2", spec("./v1.2.jx", "main.jx", "v1.2.jx", "v2.jx").removeSuffix(".jx"))
        assertEquals("./it\\'s", spec("./math", "main.jx", "math.jx", "it's.jx"))
        assertEquals("./ops", spec("./it\\'s", "main.jx", "it's.jx", "ops.jx"))
        for (other in listOf("./sub/math", "../math", "std.math", "math", "./Math", "./math.proto", "../../x/math")) {
            assertEquals(other, spec(other, "main.jx", "math.jx", "ops.jx"))
        }
    }

    @Test fun rewritesFolderNames() {
        assertEquals("./New/math", spec("./Sum/math", "main.jx", "Sum/", "New"))
        assertEquals("../New/math", spec("../Sum/math", "Sum/main.jx", "Sum/", "New"))
        assertEquals("./New/../x", spec("./Sum/../x", "main.jx", "Sum/", "New"))
        assertEquals("./a/v1.2/x.proto", spec("./a/b/x.proto", "main.jx", "a/b/", "v1.2"))
        for (other in listOf("./Sum", "./math", "./a/Sum/x", "./Sum.jx")) {
            assertEquals(other, spec(other, "main.jx", "Sum/", "New"))
        }
        assertEquals("./math", spec("./math", "Sum/main.jx", "Sum/", "New"))
    }

    @Test fun renamesAcrossTheWorkspace() {
        val ws = Workspace(temp.newFolder())
        val text = "\uFEFF// ./math\r\nimport { add } from './math'\r\nprint(\"./math\")\r\n"
        ws.write("Lib/math.jx", "import { add } from '../Lib/math'", true)
        ws.write("Lib/main.jx", text, true)
        ws.write("top.jx", "import { add } from './Lib/math.jx'", true)
        ws.write("other.jx", "import { add } from './math'", true)
        File(ws.root, "invalid.jx").writeBytes(byteArrayOf(-1))

        val file = ws.rename("Lib/math.jx", "ops.jx")
        assertEquals("Lib/ops.jx", file.path)
        assertEquals(setOf("Lib/ops.jx", "Lib/main.jx", "top.jx"), file.updated.keys)
        assertEquals(text.replace("from './math'", "from './ops'"), ws.source("Lib/main.jx").readText())
        assertEquals("import { add } from './Lib/ops.jx'", ws.source("top.jx").readText())

        val folder = ws.rename("Lib/", "New")
        assertEquals(setOf("New/ops.jx", "top.jx"), folder.updated.keys)
        assertEquals("import { add } from '../New/ops'", ws.source("New/ops.jx").readText())

        val before = ws.list().associateWith { if (it.endsWith('/')) "" else ws.source(it).readText() }
        var saved = 0
        assertThrows(IOException::class.java) {
            ws.rename("New/", "Bad") { path, value ->
                if (saved++ == 1) throw IOException()
                ws.write(path, value)
            }
        }
        assertEquals(2, saved)
        assertEquals(before, ws.list().associateWith { if (it.endsWith('/')) "" else ws.source(it).readText() })
    }
}
