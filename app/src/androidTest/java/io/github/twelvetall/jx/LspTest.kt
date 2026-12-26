package io.github.twelvetall.jx

import androidx.test.platform.app.InstrumentationRegistry
import android.net.Uri
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

class LspTest {
    @Test fun stdio() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = context.cacheDir
        val process = Jx(context).start(dir, "lsp", "--stdio")
        val watchdog = thread {
            if (!process.waitFor(20, TimeUnit.SECONDS)) process.destroyForcibly()
        }
        try {
            val input = process.inputStream.buffered()
            fun send(method: String, params: org.json.JSONObject = json(), id: Int? = null) =
                Frames.write(process.outputStream, message(method, params, id))
            send("initialize", json("capabilities" to json()), 1)
            val capabilities = Frames.read(input).getJSONObject("result").getJSONObject("capabilities")
            assertEquals("utf-16", capabilities.getString("positionEncoding"))
            send("initialized")
            val uri = Uri.fromFile(File(dir, "probe.jx")).toString()
            val source = "print('中🙂'); let n=undefined"
            send("textDocument/didOpen", json("textDocument" to json(
                "uri" to uri, "version" to 1, "languageId" to "jx", "text" to source
            )))
            val response = Frames.read(input)
            assertEquals("textDocument/publishDiagnostics", response.getString("method"))
            val error = response.getJSONObject("params").getJSONArray("diagnostics").getJSONObject(0)
            assertEquals(source.indexOf("undefined"),
                error.getJSONObject("range").getJSONObject("start").getInt("character"))
            send("textDocument/completion", json("textDocument" to json("uri" to uri),
                "position" to json("line" to 0, "character" to 0)), 2)
            val items = Frames.read(input).getJSONArray("result")
            assertTrue((0 until items.length()).any { items.getJSONObject(it).getString("label") == "fn" })
            send("shutdown", id = 3)
            assertEquals(3, Frames.read(input).getInt("id"))
            send("exit")
            assertTrue(process.waitFor(2, TimeUnit.SECONDS))
            assertEquals(0, process.exitValue())
        } finally {
            if (process.isAlive) process.stopAndWait()
            watchdog.join()
        }
    }
}
