package io.github.twelvetall.jx

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.content.IntentCompat
import android.net.Uri
import java.io.File
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm by viewModels<EditorModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) receive(intent)
        enableEdgeToEdge()
        setContent {
            val dark = when (vm.theme) {
                1 -> false
                2 -> true
                else -> isSystemInDarkTheme()
            }
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            val scheme = if (dark) darkColorScheme(
                primary = Color(0xFF74DCC5), onPrimary = Color(0xFF00382E),
                surface = Color(0xFF17221F), surfaceContainer = Color(0xFF20312C),
                secondaryContainer = Color(0xFF244D45), onSecondaryContainer = Color(0xFFAFF6E4)
            ) else lightColorScheme(
                primary = Color(0xFF006B59), onPrimary = Color.White,
                surface = Color(0xFFF8FCFA), surfaceContainer = Color(0xFFEDF5F2),
                secondaryContainer = Color(0xFFCEF4E8), onSecondaryContainer = Color(0xFF00382E)
            )
            MaterialTheme(colorScheme = scheme) { Studio(vm, dark) }
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    private fun receive(value: Intent) {
        if (value.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val uri = when (value.action) {
            Intent.ACTION_VIEW -> value.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(value, Intent.EXTRA_STREAM, Uri::class.java)
                ?: value.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            else -> return
        }
        if (uri != null && vm.accepts(uri)) vm.incoming = uri
        else vm.notice = getString(R.string.invalid)
    }

    override fun onStart() { super.onStart(); vm.resume() }
    override fun onStop() {
        if (!isChangingConfigurations) vm.pause()
        super.onStop()
    }
}

private enum class Dialog { FILE, FOLDER, RENAME, DELETE, SETTINGS, ABOUT, BUILD, LINE, ARGS }

@Composable
private fun Studio(vm: EditorModel, dark: Boolean) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var dialog by remember { mutableStateOf<Dialog?>(null) }
    var menu by remember { mutableStateOf(false) }
    var editor by remember(vm.path) { mutableStateOf<StudioEditor?>(null) }
    var find by remember(vm.path) { mutableStateOf(false) }
    var search by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf("") }
    var archive by rememberSaveable { mutableStateOf("") }
    val openZip = rememberLauncherForActivityResult(OpenDocument()) { it?.let(vm::importZip) }
    val saveZip = rememberLauncherForActivityResult(CreateDocument("application/zip")) { uri ->
        if (uri != null) vm.exportZip(archive, uri)
    }
    fun backup(folder: String) {
        archive = folder
        saveZip.launch(folder.trimEnd('/').substringAfterLast('/').ifEmpty { "Workspace" } + ".zip")
    }
    val openFile = rememberLauncherForActivityResult(OpenDocument()) { it?.let(vm::importFile) }
    val openDir = rememberLauncherForActivityResult(OpenDocumentTree()) { it?.let(vm::importFolder) }
    val save = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) {
        it?.let(vm::export)
    }
    // The keyboard would cover the file actions at the bottom of the drawer.
    LaunchedEffect(drawer.targetValue) {
        if (drawer.targetValue == DrawerValue.Open) editor?.hideSoftInput()
    }
    fun closeDrawer() { scope.launch { drawer.close() } }
    fun export(file: File?) = vm.prepare(file) {
        vm.pendingExport = it
        save.launch(it.name)
    }
    fun share(file: File?) = vm.prepare(file) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", it)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = if (it.extension in setOf("jx", "c", "h")) "text/plain" else "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, null))
    }
    val tty = vm.execution.terminal
    Surface(Modifier.fillMaxSize()) {
        // The terminal covers the editor instead of replacing it, which would drop the undo history.
        ModalNavigationDrawer(
            modifier = if (tty != null) Modifier.clearAndSetSemantics {} else Modifier,
            drawerState = drawer,
            drawerContent = {
                ModalDrawerSheet {
                    Text(s(R.string.files), Modifier.padding(16.dp), style = MaterialTheme.typography.titleLarge)
                    LazyColumn(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        items(vm.items, key = { it }) { path ->
                            val dir = path.endsWith('/')
                            val title = path.trimEnd('/').substringAfterLast('/')
                            var actions by remember { mutableStateOf(false) }
                            val selected = if (dir) path == vm.folder + "/" else path == vm.path
                            Box {
                                Text(if (dir) path else "    $title", maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("file-$path").semantics { this.selected = selected }.fillMaxWidth()
                                        .background(if (selected) MaterialTheme.colorScheme.secondaryContainer
                                            else Color.Transparent, MaterialTheme.shapes.large)
                                        .combinedClickable(onLongClick = { actions = true }) {
                                            if (dir) vm.folder = if (selected) "" else path.dropLast(1)
                                            else { vm.open(path); closeDrawer() }
                                        }.heightIn(min = 48.dp).padding(14.dp))
                                DropdownMenu(actions, { actions = false }) {
                                    fun choose(action: Dialog) { actions = false; target = path; dialog = action }
                                    DropdownMenuItem({ Text(s(R.string.rename)) }, { choose(Dialog.RENAME) })
                                    DropdownMenuItem({ Text(s(R.string.delete)) }, { choose(Dialog.DELETE) })
                                    if (dir) DropdownMenuItem({ Text(s(R.string.export_zip)) }, {
                                        actions = false
                                        backup(path)
                                    })
                                }
                            }
                        }
                    }
                    HorizontalDivider()
                    Row {
                        TextButton({ dialog = Dialog.FILE }, Modifier.testTag("new-file")) { Text(s(R.string.new_file)) }
                        TextButton({ dialog = Dialog.FOLDER }) { Text(s(R.string.new_folder)) }
                    }
                    Row {
                        TextButton({ closeDrawer(); openFile.launch(arrayOf("*/*")) }) { Text(s(R.string.import_file)) }
                        TextButton({ closeDrawer(); openDir.launch(null) }) { Text(s(R.string.import_dir)) }
                    }
                    Row {
                        TextButton({ closeDrawer(); openZip.launch(arrayOf("application/zip", "application/x-zip-compressed",
                            "application/octet-stream")) }) {
                            Text(s(R.string.import_zip))
                        }
                        TextButton({ backup("") }) { Text(s(R.string.export_zip)) }
                    }
                }
            }
        ) {
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                val compact = maxHeight < (if (find) 360.dp else 260.dp)
                Column(Modifier.fillMaxSize()) {
                    val hasFile = vm.path.isNotEmpty()
                    val busy = vm.execution.active != null
                    if (!compact) Row(Modifier.fillMaxWidth().height(60.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ scope.launch { drawer.open() } }, Modifier.testTag("files")) {
                            Icon(Icons.Default.Menu, s(R.string.files))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(vm.path.substringBeforeLast('/', "JX"), color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            Text(vm.path.substringAfterLast('/').ifEmpty { s(R.string.files) },
                                maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                        }
                        if (busy) {
                            TextButton(vm.execution::stop) { Text(s(R.string.stop), color = MaterialTheme.colorScheme.error) }
                        } else {
                            FilledIconButton({ vm.run(Mode.RUN) }, Modifier.testTag("run"), enabled = hasFile) {
                                Icon(Icons.Default.PlayArrow, s(R.string.run))
                            }
                        }
                        IconButton({ dialog = Dialog.BUILD }, enabled = hasFile && !busy) {
                            Icon(Icons.Default.Build, s(R.string.build))
                        }
                        Box {
                            IconButton({ menu = true }, Modifier.testTag("more")) { Icon(Icons.Default.MoreVert, s(R.string.more)) }
                            var group by remember(menu) { mutableIntStateOf(0) }
                            DropdownMenu(menu, { menu = false }) {
                                @Composable fun action(label: Int, block: () -> Unit) {
                                    DropdownMenuItem({ Text(s(label)) }, { menu = false; block() })
                                }
                                if (group == R.string.language) {
                                    listOf(R.string.completion to "completion", R.string.hover to "hover",
                                        R.string.definition to "definition", R.string.format to "formatting",
                                        R.string.rename_symbol to "prepareRename", R.string.references to "references",
                                        R.string.outline to "documentSymbol").forEach { (label, method) ->
                                        action(label) {
                                            vm.request(method, if (method in listOf("formatting", "documentSymbol")) null
                                                else editor?.position())
                                        }
                                    }
                                    action(R.string.restart, vm::restart)
                                } else if (group == R.string.file_actions) {
                                    action(R.string.rename) { target = vm.path; dialog = Dialog.RENAME }
                                    action(R.string.export_file) { export(null) }
                                    action(R.string.share) { share(null) }
                                    action(R.string.delete) { target = vm.path; dialog = Dialog.DELETE }
                                } else {
                                    if (hasFile) action(R.string.find_replace) { vm.expanded = false; find = !find }
                                    action(R.string.workspace_search) { search = true }
                                    if (hasFile) {
                                        action(R.string.line) { dialog = Dialog.LINE }
                                        action(R.string.comment) { editor?.comment() }
                                        action(R.string.arguments) { dialog = Dialog.ARGS }
                                        for (label in listOf(R.string.language, R.string.file_actions)) {
                                            DropdownMenuItem({ Text(s(label)) }, { group = label },
                                                trailingIcon = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) })
                                        }
                                    }
                                    HorizontalDivider()
                                    DropdownMenuItem({ Text(s(R.string.repl)) }, {
                                        menu = false
                                        vm.repl()
                                    }, enabled = !busy)
                                    action(R.string.add_examples, vm::addExamples)
                                    action(R.string.settings) { dialog = Dialog.SETTINGS }
                                    DropdownMenuItem({ Text(s(R.string.about)) }, { menu = false; dialog = Dialog.ABOUT },
                                        Modifier.testTag("about"))
                                }
                            }
                        }
                    }
                    HorizontalDivider()
                    if (!compact && dialog != Dialog.ABOUT) UpdateBar(vm)
                    if (vm.serverDown) TextButton(vm::restart) {
                        Text(s(R.string.server_down) + " · " + s(R.string.restart))
                    }
                    if (hasFile) {
                        key(vm.path) {
                            if (find) editor?.let { FindBar(vm, it) { find = false } }
                            Editor(vm, dark, Modifier.weight(if (vm.expanded) 1.2f else 1f)) { editor = it }
                        }
                    } else Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TextButton({ scope.launch { drawer.open() } }) { Text(s(R.string.choose)) }
                    }
                    if (!compact || vm.expanded) PanelBar(vm)
                    if (vm.expanded) PanelContent(vm, Modifier.weight(1f), ::export, ::share)
                    if (hasFile && !(compact && vm.expanded) && !(find && this@BoxWithConstraints.maxHeight < 250.dp)) Symbols(vm, editor, compact)
                }
            }
        }
        if (tty != null) Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                key(tty) { TerminalPanel(vm.execution, tty) }
            }
        }
    }
    dialog?.let { current ->
        StudioDialog(vm, current, target) {
            if (current == Dialog.FILE) closeDrawer()
            dialog = null
        }
    }
    if (search) SearchDialog(vm) { search = false }
    vm.listing?.let { ResultsDialog(vm, it) }
    vm.renameTarget?.let { rename ->
        var value by remember(rename) { mutableStateOf(rename.oldName) }
        AlertDialog(onDismissRequest = { vm.renameTarget = null }, title = { Text(s(R.string.rename_symbol)) },
            text = { OutlinedTextField(value, { value = it }, singleLine = true) },
            confirmButton = {
                TextButton({
                    vm.renameTarget = null
                    vm.request("rename", rename.point, newName = value)
                }, enabled = value.isNotBlank() && value != rename.oldName) { Text(s(R.string.rename)) }
            },
            dismissButton = { TextButton({ vm.renameTarget = null }) { Text(s(R.string.cancel)) } })
    }
    vm.incoming?.let { uri ->
        AlertDialog(onDismissRequest = { vm.incoming = null },
            text = { Text(s(R.string.incoming) + "\n" + uri.lastPathSegment.orEmpty().take(120)) },
            confirmButton = {
                TextButton({ vm.incoming = null; vm.importIncoming(uri) }, Modifier.testTag("accept-import")) {
                    Text(s(R.string.import_file))
                }
            },
            dismissButton = { TextButton({ vm.incoming = null }) { Text(s(R.string.cancel)) } })
    }
    vm.notice?.let { message ->
        AlertDialog(onDismissRequest = { vm.notice = null },
            text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton({ vm.notice = null }) { Text(s(R.string.ok)) } })
    }
}

@Composable
private fun UpdateBar(vm: EditorModel) {
    val updates = vm.updates
    val tag = updates.available ?: return
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(s(R.string.new_version, tag), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        TextButton({
            vm.guard { context.startActivity(Intent(Intent.ACTION_VIEW, releasePage(tag).toUri())) }
        }) { Text(s(R.string.view_release)) }
        TextButton(updates::ignore) { Text(s(R.string.ignore)) }
    }
}

@Composable
private fun StudioDialog(vm: EditorModel, dialog: Dialog, target: String, dismiss: () -> Unit) {
    val title = when (dialog) {
        Dialog.LINE -> R.string.line
        Dialog.ARGS -> R.string.arguments
        Dialog.FILE -> R.string.new_file
        Dialog.FOLDER -> R.string.new_folder
        Dialog.RENAME -> R.string.rename
        Dialog.DELETE -> R.string.delete
        Dialog.SETTINGS -> R.string.settings
        Dialog.ABOUT -> R.string.about
        Dialog.BUILD -> R.string.build
    }
    val dir = target.endsWith('/')
    var value by remember { mutableStateOf(when (dialog) {
        Dialog.RENAME -> target.trimEnd('/').substringAfterLast('/')
        Dialog.ARGS -> vm.arguments
        else -> ""
    }) }
    val lineCount = remember(dialog, vm.text) { if (dialog == Dialog.LINE) vm.text.lineSequence().count() else 0 }
    val validLine = value.toIntOrNull()?.let { it in 1..lineCount } == true
    var run by remember { mutableStateOf(vm.options) }
    val validRun = !run.tasks || runCatching { run.command(vm.path, "") }.isSuccess
    var arm by remember { mutableStateOf(false) }
    var header by remember { mutableStateOf(false) }
    var noAlloc by remember { mutableStateOf(false) }
    var license by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(s(title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when (dialog) {
                    Dialog.ABOUT -> {
                        Text("JX Android  ${BuildConfig.VERSION_NAME}\n${vm.version}\n", fontWeight = FontWeight.Bold)
                        Text(s(R.string.network_notice))
                        TextButton({ vm.updates.check(true) }, enabled = !vm.updates.checking) {
                            Text(s(if (vm.updates.checking) R.string.searching else R.string.check_now))
                        }
                        vm.updates.message?.let { Text(it) }
                        UpdateBar(vm)
                        Text(s(R.string.licenses))
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            listOf("MIT", "LGPL-2.1", "Apache-2.0").forEach { name ->
                                FilterChip(license == name, { license = if (license == name) null else name },
                                    { Text(name) }, Modifier.testTag("license-$name"))
                            }
                        }
                        license?.let { name ->
                            val context = LocalContext.current
                            val text = remember(name) {
                                context.assets.open("licenses/$name.txt").bufferedReader().use { it.readText() }
                            }
                            Text(text, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Dialog.SETTINGS -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(vm.updates.automatic, vm.updates::enable)
                            Text(s(R.string.auto_update))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(vm.wrap, { vm.wrap = it; vm.settings() })
                            Text(s(R.string.wrap))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(vm.assist, {
                                vm.assist = it
                                vm.dismissAssist()
                                vm.settings()
                            }, Modifier.testTag("assist"))
                            Text(s(R.string.assist))
                        }
                        Text(s(R.string.theme))
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            listOf(R.string.system, R.string.light, R.string.dark).forEachIndexed { i, name ->
                                FilterChip(vm.theme == i, { vm.theme = i; vm.settings() }, { Text(s(name)) })
                            }
                        }
                        Text(s(R.string.size) + "  ${vm.font} sp")
                        Slider(vm.font.toFloat(), { vm.font = it.toInt() }, valueRange = 11f..28f,
                            steps = 16, onValueChangeFinished = vm::settings)
                        Text(s(R.string.timeout))
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            listOf(10, 30, 120, 0).forEach { n ->
                                FilterChip(vm.timeout == n, { vm.timeout = n; vm.settings() },
                                    { Text(if (n == 0) s(R.string.unlimited) else s(R.string.seconds, n)) })
                            }
                        }
                    }
                    Dialog.DELETE -> Text(if (dir) s(R.string.delete_folder, target,
                        vm.items.count { it.startsWith(target) && it.endsWith(".jx") }) else s(R.string.delete_question, target))
                    Dialog.LINE -> {
                        OutlinedTextField(value, { value = it }, singleLine = true)
                        Text(s(R.string.invalid_line, lineCount))
                    }
                    Dialog.ARGS -> {
                        Row {
                            for (tty in listOf(false, true)) FilterChip(run.terminal == tty,
                                { run = run.copy(terminal = tty) },
                                { Text(s(if (tty) R.string.terminal else R.string.normal)) })
                        }
                        val labels = listOf(R.string.standard, R.string.safety, R.string.coroutines, R.string.isolated)
                        for (modes in RunMode.entries.chunked(2)) Row {
                            for (mode in modes) FilterChip(run.mode == mode, { run = run.copy(mode = mode) },
                                { Text(s(labels[mode.ordinal])) })
                        }
                        if (run.tasks) {
                            OutlinedTextField(run.entries, { run = run.copy(entries = it) }, singleLine = true,
                                label = { Text(s(R.string.entry_points)) })
                            if (run.mode == RunMode.ISOLATED) {
                                OutlinedTextField(run.workers, { run = run.copy(workers = it) }, singleLine = true,
                                    label = { Text(s(R.string.workers)) })
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(run.stats, { run = run.copy(stats = it) })
                                    Text(s(R.string.stats))
                                }
                            }
                        } else {
                            OutlinedTextField(value, { value = it }, singleLine = true)
                            Text(s(R.string.quote_hint))
                        }
                    }
                    Dialog.BUILD -> {
                        listOf(R.string.c_source, R.string.linux).forEachIndexed { i, name ->
                            Row(Modifier.fillMaxWidth().clickable { arm = i == 1 }.heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(arm == (i == 1), null, Modifier.padding(12.dp))
                                Text(s(name))
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (arm) Checkbox(noAlloc, { noAlloc = it }) else Checkbox(header, { header = it })
                            Text(s(if (arm) R.string.no_alloc else R.string.header))
                        }
                        if (arm) Text(s(R.string.no_alloc_note), style = MaterialTheme.typography.bodySmall)
                        Text(s(R.string.build_note))
                    }
                    else -> {
                        if (dialog == Dialog.FILE) Text(vm.folder + "/")
                        OutlinedTextField(value, { value = it }, singleLine = true, label = {
                            Text(s(if (dialog == Dialog.FOLDER || dialog == Dialog.RENAME && dir) R.string.folder_name else R.string.file_name))
                        })
                    }
                }
            }
        },
        confirmButton = {
            TextButton({
                val name = if (value.endsWith(".jx")) value else "$value.jx"
                when (dialog) {
                    Dialog.FILE -> vm.create(name, false)
                    Dialog.FOLDER -> vm.create(value, true)
                    Dialog.RENAME -> vm.rename(if (dir) value else name, target)
                    Dialog.DELETE -> vm.delete(target)
                    Dialog.LINE -> vm.jump = Point(value.toInt() - 1, 0)
                    Dialog.ARGS -> if (!vm.arguments(if (run.tasks) vm.arguments else value, run)) return@TextButton
                    Dialog.BUILD -> vm.run(when {
                        arm -> if (noAlloc) Mode.NO_ALLOC else Mode.ARM
                        header -> Mode.HEADER
                        else -> Mode.C
                    })
                    else -> Unit
                }
                dismiss()
            }, enabled = (dialog != Dialog.LINE || validLine) && (dialog != Dialog.ARGS || validRun)) { Text(s(if (dialog == Dialog.BUILD || dialog == Dialog.DELETE) title else R.string.ok)) }
        },
        dismissButton = {
            if (dialog != Dialog.ABOUT && dialog != Dialog.SETTINGS)
                TextButton(dismiss) { Text(s(R.string.cancel)) }
        }
    )
}
