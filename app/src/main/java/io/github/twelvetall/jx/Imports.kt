package io.github.twelvetall.jx

// The range includes the quotes.
data class ImportPath(val range: IntRange, val raw: String)

private fun Char.isWord() = isLetterOrDigit() || this == '_' || this == '$'

// Finds `import { ... } from "path"` with the token rules of JX, so comments, strings and templates are skipped.
fun importPaths(text: String): List<ImportPath> = buildList {
    // Tokens still expected: 0 import, 1 {, 2 }, 3 from, 4 path.
    var state = 0
    // Open braces inside each enclosing template interpolation.
    val templates = ArrayDeque<Int>()
    var i = 0

    fun template() {
        while (i < text.length) when (text[i++]) {
            '\\' -> i++
            '`' -> return
            '$' -> if (text.getOrNull(i) == '{') {
                i++
                templates.addLast(0)
                return
            }
        }
    }

    while (i < text.length) {
        val start = i
        val c = text[i++]
        when {
            c.isWhitespace() -> {}
            text.startsWith("//", start) ->
                while (i < text.length && text[i] !in "\n\r\u2028\u2029") i++
            text.startsWith("/*", start) ->
                i = text.indexOf("*/", start + 2).let { if (it < 0) text.length else it + 2 }
            c == '"' || c == '\'' -> {
                while (i < text.length && text[i] != c && text[i] != '\n' && text[i] != '\r') {
                    i += if (text[i] == '\\') 2 else 1
                }
                if (text.getOrNull(i) == c) {
                    if (state == 4) add(ImportPath(start..i, text.substring(start + 1, i)))
                    i++
                }
                state = 0
            }
            c == '`' -> {
                state = 0
                template()
            }
            c.isWord() -> {
                while (i < text.length && text[i].isWord()) i++
                val word = text.substring(start, i)
                state = when {
                    state == 2 -> 2
                    state == 3 && word == "from" -> 4
                    word == "import" -> 1
                    else -> 0
                }
            }
            else -> {
                state = when {
                    state == 1 && c == '{' -> 2
                    state == 2 && c == '}' -> 3
                    state == 2 && c == ',' -> 2
                    else -> 0
                }
                if (templates.isNotEmpty()) when (c) {
                    '{' -> templates.addLast(templates.removeLast() + 1)
                    '}' -> {
                        val open = templates.removeLast()
                        if (open == 0) template() else templates.addLast(open - 1)
                    }
                }
            }
        }
    }
}

// Rewrites the imports of one file for a rename. All paths are relative to the workspace and predate the rename.
// A rename keeps the parent folder, so only path segments that name the target change.
fun renameImports(text: String, file: String, target: String, newName: String): String {
    val directory = target.endsWith('/')
    val old = target.removeSuffix("/").split('/')

    fun rewrite(spec: String): String? {
        if (!spec.startsWith("./") && !spec.startsWith("../")) return null
        val at = file.split('/').dropLast(1).toMutableList()
        val parts = spec.split('/').toMutableList()
        var changed = false
        for ((i, part) in parts.withIndex()) {
            if (part.isEmpty() || part == ".") continue
            if (part == "..") {
                // Paths outside the workspace are not ours to change.
                if (at.removeLastOrNull() == null) return null
                continue
            }
            val last = i == parts.lastIndex
            val bare = last && part.lastIndexOf('.') <= 0
            at.add(if (bare) "$part.jx" else part)
            if (last == directory || at != old) continue
            val stem = newName.removeSuffix(".jx")
            // JX appends .jx only to names without an extension.
            parts[i] = if (bare && '.' !in stem) stem else newName
            changed = true
        }
        return if (changed) parts.joinToString("/") else null
    }

    return buildString {
        var from = 0
        for ((range, raw) in importPaths(text)) {
            val spec = raw.replace("\\'", "'").replace("\\\"", "\"")
            // Workspace names cannot contain a backslash or a control character.
            if ('\\' in spec) continue
            val quote = text[range.first]
            val path = rewrite(spec) ?: continue
            append(text, from, range.first + 1)
            append(path.replace("$quote", "\\$quote"))
            from = range.last
        }
        append(text, from, text.length)
    }
}
