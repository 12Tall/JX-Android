package io.github.twelvetall.jx

fun parseArguments(input: String): List<String> = buildList {
    val word = StringBuilder()
    var quote: Char? = null
    var started = false
    fun finish() {
        if (started) add(word.toString())
        word.clear()
        started = false
    }
    for (c in input) {
        if (quote == null && c.isWhitespace()) {
            finish()
            continue
        }
        started = true
        when {
            quote == c -> quote = null
            quote == null && (c == '"' || c == '\'') -> quote = c
            else -> word.append(c)
        }
    }
    require(quote == null)
    finish()
}

data class TextEdit(val start: Point, val end: Point, val replacement: String)

private class Lines(private val text: String) {
    private val starts = buildList {
        add(0)
        text.forEachIndexed { i, c ->
            if (c == '\n' || (c == '\r' && text.getOrNull(i + 1) != '\n')) add(i + 1)
        }
    }

    fun offset(p: Point): Int {
        val start = requireNotNull(starts.getOrNull(p.line))
        var end = starts.getOrNull(p.line + 1)?.minus(1) ?: text.length
        if (end > start && text[end - 1] == '\r') end--
        require(p.column in 0..end - start)
        val index = start + p.column
        require(index == 0 || index == text.length ||
            !text[index - 1].isHighSurrogate() || !text[index].isLowSurrogate())
        return index
    }
}

fun rangeText(text: String, start: Point, end: Point): String = with(Lines(text)) {
    text.substring(offset(start), offset(end))
}

fun applyEdits(text: String, edits: List<TextEdit>): String = buildString {
    val lines = Lines(text)
    var previous = -1
    var from = 0
    for (edit in edits.sortedWith(compareBy({ it.start.line }, { it.start.column }))) {
        val start = lines.offset(edit.start)
        val end = lines.offset(edit.end)
        require(start >= from && end >= start && previous != start)
        append(text, from, start)
        append(edit.replacement)
        previous = start
        from = end
    }
    append(text, from, text.length)
}

fun toggleComments(text: String, start: Point, end: Point): String {
    val last = if (end.column == 0 && end.line > start.line) end.line - 1 else end.line
    val lines = text.lines()
    val selected = (start.line..last).filter { start.line == last || lines[it].isNotBlank() }
    val remove = selected.all { lines[it].trimStart().startsWith("//") }
    return applyEdits(text, selected.map { row ->
        val line = lines[row]
        val body = line.trimStart()
        val point = Point(row, line.length - body.length)
        val length = if (!remove) 0 else if (body.startsWith("// ")) 3 else 2
        TextEdit(point, point.copy(column = point.column + length), if (remove) "" else "// ")
    })
}

fun literalMatches(text: String, query: String, exact: Boolean): IntArray {
    if (query.isEmpty()) return IntArray(0)
    var indices = IntArray(16)
    var size = 0
    var offset = 0
    while (true) {
        val at = text.indexOf(query, offset, ignoreCase = !exact)
        if (at < 0) return indices.copyOf(size)
        if (size == indices.size) indices = indices.copyOf(size * 2)
        indices[size++] = at
        offset = at + query.length
    }
}
