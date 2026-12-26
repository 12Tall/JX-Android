package io.github.twelvetall.jx

import java.io.File
import java.net.URI
import org.json.JSONObject

data class RenameTarget(val point: Point, val oldName: String)

fun Workspace.uriPath(value: String): String {
    val uri = URI(value)
    require(uri.scheme == "file" && uri.authority == null && uri.query == null && uri.fragment == null)
    val file = File(requireNotNull(uri.path))
    require(file.toPath() == file.toPath().normalize())
    require(file.isAbsolute && file.toPath().startsWith(root.toPath()))
    return relative(file)
}

fun Workspace.locationOf(item: JSONObject) = Location(uriPath(item.getString("uri")),
    item.getJSONObject("range").getJSONObject("start").point())

fun Workspace.renameEdits(changes: JSONObject): Map<String, List<TextEdit>> = buildMap {
    for (uri in changes.keys()) {
        val path = uriPath(uri)
        require(path !in this)
        val edits = changes.getJSONArray(uri)
        put(path, List(edits.length()) { i ->
            val item = edits.getJSONObject(i)
            val range = item.getJSONObject("range")
            TextEdit(range.getJSONObject("start").point(), range.getJSONObject("end").point(),
                item.get("newText") as String)
        })
    }
}
