package io.github.twelvetall.jx

data class Hit(val location: Location, val label: String)
data class Results(val hits: List<Hit>, val truncated: Boolean = false)

fun Workspace.search(query: String, check: () -> Unit = {}): Results {
    require(query.isNotEmpty())
    val hits = mutableListOf<Hit>()
    for (path in entries { check() }) {
        check()
        if (path.endsWith('/')) continue
        source(path).useLines { lines ->
            lines.forEachIndexed { row, line ->
                check()
                val column = line.indexOf(query, ignoreCase = true)
                if (column >= 0) {
                    if (hits.size == 500) return Results(hits, true)
                    hits.add(Hit(Location(path, Point(row, column)), line))
                }
            }
        }
    }
    return Results(hits)
}
