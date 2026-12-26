package io.github.twelvetall.jx

import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import org.json.JSONObject

fun json(vararg items: Pair<String, Any>) = JSONObject().apply {
    items.forEach { (key, value) -> put(key, value) }
}

fun message(method: String, params: JSONObject = json(), id: Int? = null) =
    json("jsonrpc" to "2.0", "method" to method, "params" to params).apply {
        if (id != null) put("id", id)
    }

object Frames {
    const val LIMIT = 16 * 1024 * 1024

    fun write(out: OutputStream, message: JSONObject) {
        val body = message.toString().toByteArray()
        require(body.size <= LIMIT)
        out.write("Content-Length: ${body.size}\r\n\r\n".toByteArray())
        out.write(body)
        out.flush()
    }

    fun read(input: InputStream): JSONObject {
        var left = 8192
        fun next(): Int {
            require(--left >= 0)
            return input.read().also { if (it == -1) throw EOFException() }
        }
        var length: Int? = null
        while (true) {
            val line = buildString {
                while (true) {
                    val b = next()
                    if (b == 13) break
                    require(b in 32..126 || b == 9)
                    append(b.toChar())
                }
            }
            require(next() == 10)
            if (line.isEmpty()) break
            require(line.indexOf(':') > 0)
            val key = line.substringBefore(':')
            require(key.all { it.isLetterOrDigit() || it == '-' })
            if (key.equals("Content-Length", ignoreCase = true)) {
                val value = line.substringAfter(':').trim()
                require(length == null && value.all { it in '0'..'9' })
                length = value.toInt()
                require(length in 1..LIMIT)
            }
        }
        val body = ByteArray(requireNotNull(length))
        DataInputStream(input).readFully(body)
        return JSONObject(body.decodeToString(throwOnInvalidSequence = true)).also {
            require(it.getString("jsonrpc") == "2.0")
        }
    }
}

class Document {
    var version = 0
        private set
    private var due: Long? = null
    fun open() { version++; synced() }
    fun synced() { due = null }
    fun edit(now: Long) { version++; due = now + 250 }
    fun takeChange(now: Long, force: Boolean = false): Boolean {
        val deadline = due ?: return false
        if (!force && now < deadline) return false
        due = null
        return true
    }
    fun current(response: Int) = response == version
}

class Restarts {
    private val times = ArrayDeque<Long>()
    fun delayMs(now: Long): Long? {
        while (times.isNotEmpty() && now - times.first() >= 60_000) times.removeFirst()
        if (times.size >= 3) return null
        times.add(now)
        return 500L shl (times.size - 1)
    }
}
