package io.github.twelvetall.jx

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.rosemoe.sora.widget.component.EditorTextActionWindow
import kotlinx.coroutines.*

@Composable
private fun RowScope.Field(value: String, label: String, change: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    BasicTextField(value, change, Modifier.weight(1f).height(48.dp).semantics { contentDescription = label }
        .background(colors.surfaceContainer).padding(horizontal = 8.dp),
        singleLine = true, textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary), decorationBox = { inner ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(label, color = colors.onSurfaceVariant, maxLines = 1)
                inner()
            }
        })
}

@Composable
private fun MatchCase(exact: Boolean, change: (Boolean) -> Unit) {
    val label = s(R.string.match_case)
    IconToggleButton(exact, change, Modifier.semantics { contentDescription = label }) {
        Text("Aa", color = if (exact) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
    }
}

@Composable
fun FindBar(vm: EditorModel, editor: StudioEditor, close: () -> Unit) {
    BackHandler(onBack = close)
    DisposableEffect(editor) {
        // The copy and paste popup would cover the matches.
        val popup = editor.getComponent(EditorTextActionWindow::class.java)
        popup.isEnabled = false
        onDispose { popup.isEnabled = true }
    }
    var query by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    var exact by remember { mutableStateOf(false) }
    val text = vm.text
    val matches = remember(text, query, exact) { literalMatches(text, query, exact) }
    var index by remember(query, exact) { mutableIntStateOf(0) }
    val current = index.coerceAtMost(matches.lastIndex)
    val found = matches.isNotEmpty()
    LaunchedEffect(matches, current) {
        val at = matches.getOrNull(current) ?: return@LaunchedEffect
        if (vm.text != text) return@LaunchedEffect
        editor.sync(text)
        editor.highlight(at, at + query.length)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Field(query, s(R.string.find)) { query = it }
        Text(if (found) "${current + 1}/${matches.size}" else "0", Modifier.padding(horizontal = 4.dp),
            style = MaterialTheme.typography.labelSmall)
        MatchCase(exact) { exact = it }
        IconButton({ index = (current + matches.lastIndex) % matches.size }, enabled = found) {
            Icon(Icons.Default.KeyboardArrowUp, s(R.string.previous))
        }
        IconButton({ index = (current + 1) % matches.size }, enabled = found) {
            Icon(Icons.Default.KeyboardArrowDown, s(R.string.next))
        }
        IconButton(close) { Icon(Icons.Default.Close, s(R.string.close)) }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Field(replacement, s(R.string.replacement)) { replacement = it }
        TextButton({
            val at = matches[current]
            vm.edit(text.replaceRange(at, at + query.length, replacement))
        }, enabled = found) { Text(s(R.string.replace)) }
        TextButton({ vm.edit(text.replace(query, replacement, ignoreCase = !exact)) }, enabled = found) {
            Text(s(R.string.replace_all))
        }
    }
}

@Composable
fun SearchDialog(vm: EditorModel, close: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var exact by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(onDismissRequest = close, title = { Text(s(R.string.workspace_search)) },
        text = {
            OutlinedTextField(query, { query = it }, singleLine = true, enabled = !searching,
                label = { Text(s(R.string.find)) }, trailingIcon = { MatchCase(exact) { exact = it } })
        },
        confirmButton = {
            TextButton({
                searching = true
                scope.launch {
                    val search = Query(query, exact)
                    val results = vm.search(search)
                    if (results != null) vm.listing = Listing(R.string.workspace_search, results, search)
                    close()
                }
            }, enabled = !searching && query.isNotEmpty()) { Text(s(if (searching) R.string.searching else R.string.find)) }
        },
        dismissButton = { TextButton(close) { Text(s(R.string.cancel)) } })
}

@Composable
fun ResultsDialog(vm: EditorModel, listing: Listing) {
    val results = listing.results
    val query = listing.query?.takeIf { results.hits.isNotEmpty() }
    var value by remember(listing) { mutableStateOf("") }
    var scanning by remember(listing) { mutableStateOf(false) }
    var change by remember(listing) { mutableStateOf<Replacement?>(null) }
    val scope = rememberCoroutineScope()
    fun close() { vm.listing = null }
    change?.let { ready ->
        AlertDialog(onDismissRequest = { change = null }, title = { Text(s(R.string.replace_all)) },
            text = {
                Text(s(R.string.replace_question, ready.updated.size, ready.count, query?.text.orEmpty(), value),
                    Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = { TextButton({ close(); vm.replace(ready) }) { Text(s(R.string.replace_all)) } },
            dismissButton = { TextButton({ change = null }) { Text(s(R.string.cancel)) } })
        return
    }
    AlertDialog(onDismissRequest = ::close,
        title = { Text(s(listing.title) + " · ${results.hits.size}") },
        text = {
            Column {
                if (results.truncated) Text(s(R.string.limited), color = MaterialTheme.colorScheme.error)
                if (results.hits.isEmpty()) Text(s(R.string.no_results))
                if (query != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Field(value, s(R.string.replacement)) { value = it }
                    TextButton({
                        scanning = true
                        scope.launch {
                            val ready = vm.replacement(query, value)
                            scanning = false
                            if (ready == null || ready.updated.isEmpty()) close() else change = ready
                        }
                    }, enabled = !scanning && value != query.text) { Text(s(R.string.replace_all)) }
                }
                LazyColumn {
                    items(results.hits) { (where, label) ->
                        Column(Modifier.fillMaxWidth().clickable { close(); vm.goTo(where) }
                            .heightIn(min = 48.dp).padding(vertical = 8.dp)) {
                            Text("${where.path}:${where.point.line + 1}:${where.point.column + 1}",
                                color = MaterialTheme.colorScheme.primary)
                            if (label.isNotEmpty()) Text(label)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(::close) { Text(s(R.string.close)) } })
}
