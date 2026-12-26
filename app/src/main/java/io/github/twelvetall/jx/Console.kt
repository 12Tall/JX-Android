package io.github.twelvetall.jx

import java.io.InputStream

data class Location(val path: String, val point: Point)
private val locationPattern = Regex("""(?:^|\s)([^:\n]+?\.jx):(\d+):(\d+)""")
fun location(text: String): Location? {
    val match = locationPattern.find(text) ?: return null
    val (file, line, column) = match.destructured
    val row = line.toIntOrNull() ?: return null
    val col = column.toIntOrNull() ?: return null
    if (row < 1 || col < 1) return null
    return Location(file.trim(), Point(row - 1, col - 1))
}

// A reader keeps partial UTF-8 sequences between reads. Also keep surrogate pairs together.
fun drain(input: InputStream, consume: (String) -> Unit) {
    input.reader(Charsets.UTF_8).use { reader ->
        val buffer = CharArray(4097)
        while (true) {
            var n = reader.read(buffer, 0, buffer.size - 1)
            if (n == -1) break
            if (buffer[n - 1].isHighSurrogate()) {
                val low = reader.read()
                if (low >= 0) buffer[n++] = low.toChar()
            }
            consume(String(buffer, 0, n))
        }
    }
}

data class Row(val text: String, val stderr: Boolean, val bytes: Int)
data class Snapshot(val rows: List<Row> = emptyList(), val truncated: Boolean = false)

class Tail(private val byteLimit: Int = 1024 * 1024, private val lineLimit: Int = 5000) {
    private val rows = ArrayDeque<Row>()
    private var bytes = 0
    private var breaks = 0
    private var truncated = false
    private var dirty = false

    @Synchronized fun clear() {
        rows.clear()
        bytes = 0
        breaks = 0
        dirty = false
        truncated = false
    }

    @Synchronized fun append(chunk: String, stderr: Boolean) {
        dirty = true
        var start = 0
        while (start < chunk.length) {
            val last = rows.lastOrNull()
            val merge = last != null && last.stderr == stderr &&
                !last.text.endsWith('\n') && last.text.length < 1024
            val prefix = if (merge) rows.removeLast().text else ""
            var end = start
            while (end < chunk.length && end - start + prefix.length < 1024) {
                if (chunk[end++] == '\n') break
            }
            if (chunk[end - 1].isHighSurrogate() && end < chunk.length) end++
            val part = chunk.substring(start, end)
            val size = part.toByteArray().size
            rows.add(Row(prefix + part, stderr, size + if (merge) last!!.bytes else 0))
            bytes += size
            if (part.endsWith('\n')) breaks++
            start = end
        }
        while (breaks + (if (rows.lastOrNull()?.text?.endsWith('\n') == false) 1 else 0) > lineLimit) {
            do {
                val row = rows.removeFirst()
                bytes -= row.bytes
            } while (!row.text.endsWith('\n'))
            breaks--
            truncated = true
        }
        while (bytes > byteLimit) {
            truncated = true
            val row = rows.removeFirst()
            bytes -= row.bytes
            if (bytes >= byteLimit) {
                if (row.text.endsWith('\n')) breaks--
            } else {
                val data = row.text.toByteArray()
                var offset = data.size - (byteLimit - bytes)
                while (offset < data.size && data[offset].toInt() and 192 == 128) offset++
                val rest = data.decodeToString(offset)
                if (rest.isNotEmpty()) rows.addFirst(Row(rest, row.stderr, data.size - offset))
                bytes += data.size - offset
            }
        }
    }

    @Synchronized fun snapshot(): Snapshot? {
        if (!dirty) return null
        dirty = false
        return Snapshot(rows.toList(), truncated)
    }
}
