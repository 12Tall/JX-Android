package io.github.twelvetall.jx

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.io.File

@Composable
fun PanelBar(vm: EditorModel) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                for (tab in Panel.entries) {
                    val title = when (tab) {
                        Panel.OUTPUT -> s(R.string.output)
                        Panel.PROBLEMS -> s(R.string.problems) + "  ${vm.problems.size}"
                        Panel.BUILD -> s(R.string.build)
                    }
                    val selected = vm.panel == tab && vm.expanded
                    TextButton({
                        vm.expanded = !selected
                        vm.panel = tab
                    }, Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 12.dp)) {
                        Text(title, color = if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (vm.expanded && vm.panel == Panel.OUTPUT) {
                val context = LocalContext.current
                val log = vm.execution.runLog
                TextButton({
                    vm.guard {
                        val text = log.output.rows.joinToString("") { it.text }
                        context.getSystemService(ClipboardManager::class.java)!!.setPrimaryClip(
                            ClipData.newPlainText(context.getString(R.string.output), text))
                    }
                }, enabled = log.output.rows.isNotEmpty()) { Text(s(R.string.copy_all)) }
                TextButton(log::clear) { Text(s(R.string.clear)) }
            }
            IconButton({
                if (vm.panel == null) vm.panel = Panel.OUTPUT
                vm.expanded = !vm.expanded
            }) {
                if (vm.expanded) Icon(Icons.Default.KeyboardArrowDown, s(R.string.collapse))
                else Icon(Icons.Default.KeyboardArrowUp, s(R.string.expand))
            }
        }
    }
}

@Composable
fun PanelContent(vm: EditorModel, modifier: Modifier, export: (File) -> Unit, share: (File) -> Unit) {
    val job = vm.execution
    val build = vm.panel == Panel.BUILD
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        if (vm.panel == Panel.PROBLEMS) {
            LazyColumn {
                if (vm.problems.isEmpty()) item { Text(s(R.string.no_problems), Modifier.padding(12.dp)) }
                items(vm.problems) { item ->
                    Text("${item.start.line + 1}:${item.start.column + 1}  ${item.message}",
                        Modifier.fillMaxWidth().clickable { vm.jump = item.start }
                            .heightIn(min = 48.dp).padding(vertical = 8.dp),
                        color = MaterialTheme.colorScheme.error)
                }
            }
            return@Column
        }
        val log = if (build) job.buildLog else job.runLog
        val running = job.active?.let { (it != Mode.RUN) == build } == true
        val snapshot = log.output
        val list = rememberLazyListState()
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list,
            contentPadding = PaddingValues(vertical = 8.dp)) {
            if (log.arguments.isNotEmpty()) item {
                Text(s(R.string.arguments) + "  " + log.arguments, color = MaterialTheme.colorScheme.primary)
            }
            if (build) item { Text(s(R.string.build_note), style = MaterialTheme.typography.bodySmall) }
            if (snapshot.truncated) item { Text(s(R.string.trimmed), color = MaterialTheme.colorScheme.error) }
            if (!running && log.result == null && !build) item { Text(s(R.string.no_output)) }
            items(snapshot.rows) { row ->
                val target = remember(row) { location(row.text) }
                val link = if (target == null) Modifier else Modifier.fillMaxWidth()
                    .clickable { vm.navigate(target, log.cwd) }.heightIn(min = 48.dp)
                Text(row.text.removeSuffix("\n"), link, fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (row.stderr) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            }
            if (build) items(job.artifacts) { file ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(file.name, Modifier.weight(1f))
                    TextButton({ export(file) }) { Text(s(R.string.export_file)) }
                    TextButton({ share(file) }) { Text(s(R.string.share)) }
                }
            }
        }
        LaunchedEffect(snapshot, build) {
            if (snapshot.rows.isNotEmpty()) list.scrollToItem(snapshot.rows.lastIndex +
                (if (snapshot.truncated) 1 else 0) + (if (build || log.arguments.isNotEmpty()) 1 else 0))
        }
        val exit = log.result
        if (exit != null) {
            Text((if (exit.timeout) s(R.string.timed_out) + " · " else "") +
                s(R.string.finished, exit.code, exit.time),
                Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.labelMedium,
                color = if (exit.code != 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        } else if (running) {
            if (job.active == Mode.RUN && !job.eof) {
                var input by remember { mutableStateOf("") }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(input, { input = it }, Modifier.weight(1f), singleLine = true,
                        placeholder = { Text(s(R.string.stdin)) })
                    IconButton({ job.send(input); input = "" }) { Icon(Icons.AutoMirrored.Filled.Send, s(R.string.send)) }
                    TextButton({ job.send(null) }) { Text(s(R.string.eof)) }
                }
            } else Text(s(if (job.active == Mode.RUN) R.string.running else R.string.building))
        }
    }
}
