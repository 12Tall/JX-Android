package io.github.twelvetall.jx

data class Hit(val location: Location, val label: String)
data class Results(val hits: List<Hit>, val truncated: Boolean = false)
data class Query(val text: String, val exact: Boolean)
data class Replacement(val originals: Map<String, String>, val updated: Map<String, String>, val count: Int)

fun Workspace.search(query: Query, check: () -> Unit = {}): Results {
    require(query.text.isNotEmpty())
    val hits = mutableListOf<Hit>()
    for (path in entries { check() }) {
        check()
        if (path.endsWith('/')) continue
        source(path).useLines { lines ->
            lines.forEachIndexed { row, line ->
                check()
                val column = line.indexOf(query.text, ignoreCase = !query.exact)
                if (column >= 0) {
                    if (hits.size == 500) return Results(hits, true)
                    hits.add(Hit(Location(path, Point(row, column)), line))
                }
            }
        }
    }
    return Results(hits)
}

// Prepares the change without writing. Files that are not valid UTF-8 are left alone.
fun Workspace.replacement(query: Query, value: String, check: () -> Unit = {}): Replacement {
    require(query.text.isNotEmpty())
    val originals = mutableMapOf<String, String>()
    val updated = mutableMapOf<String, String>()
    var count = 0
    for (path in entries { check() }) {
        check()
        if (path.endsWith('/')) continue
        val text = read(path) ?: continue
        val matches = literalMatches(text, query.text, query.exact)
        val changed = text.replace(query.text, value, ignoreCase = !query.exact)
        if (changed == text) continue
        originals[path] = text
        updated[path] = changed
        count += matches.size
    }
    return Replacement(originals, updated, count)
}
