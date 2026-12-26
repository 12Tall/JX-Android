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
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import io.github.rosemoe.sora.widget.CodeEditor
import java.io.File
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm by viewModels<EditorModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
    override fun onStart() { super.onStart(); vm.resume() }
    override fun onStop() {
        if (!isChangingConfigurations) vm.pause()
        super.onStop()
    }
}

private enum class Dialog { FILE, FOLDER, RENAME, DELETE, SETTINGS, ABOUT, BUILD }

@Composable
private fun Studio(vm: EditorModel, dark: Boolean) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var dialog by remember { mutableStateOf<Dialog?>(null) }
    var menu by remember { mutableStateOf(false) }
    var editor by remember(vm.path) { mutableStateOf<CodeEditor?>(null) }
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
    Surface(Modifier.fillMaxSize()) {
        ModalNavigationDrawer(
            drawerState = drawer,
            drawerContent = {
                ModalDrawerSheet {
                    Text(s(R.string.files), Modifier.padding(16.dp), style = MaterialTheme.typography.titleLarge)
                    LazyColumn(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        items(vm.items, key = { it }) { path ->
                            val dir = path.endsWith('/')
                            val title = path.trimEnd('/').substringAfterLast('/')
                            NavigationDrawerItem(
                                label = { Text(if (dir) path else "    $title", maxLines = 1) },
                                selected = if (dir) path == vm.folder + "/" else path == vm.path,
                                onClick = {
                                    if (dir) vm.folder = if (vm.folder == path.dropLast(1)) "" else path.dropLast(1)
                                    else { vm.open(path); closeDrawer() }
                                },
                                modifier = Modifier.testTag("file-$path")
                            )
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
                }
            }
        ) {
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                val compact = maxHeight < 260.dp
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
                            DropdownMenu(menu, { menu = false }) {
                                fun choose(action: () -> Unit) { menu = false; action() }
                                if (hasFile) {
                                    listOf(R.string.completion to "completion", R.string.hover to "hover",
                                        R.string.definition to "definition", R.string.format to "formatting").forEach { (label, method) ->
                                        DropdownMenuItem({ Text(s(label)) }, { choose {
                                            vm.request(method, if (method == "formatting") null else editor?.position())
                                        } })
                                    }
                                    HorizontalDivider()
                                    DropdownMenuItem({ Text(s(R.string.rename)) }, { choose { dialog = Dialog.RENAME } })
                                    DropdownMenuItem({ Text(s(R.string.export_file)) }, { choose { export(null) } })
                                    DropdownMenuItem({ Text(s(R.string.share)) }, { choose { share(null) } })
                                    DropdownMenuItem({ Text(s(R.string.delete)) }, { choose { dialog = Dialog.DELETE } })
                                    HorizontalDivider()
                                }
                                DropdownMenuItem({ Text(s(R.string.restart)) }, { choose(vm::restart) })
                                DropdownMenuItem({ Text(s(R.string.settings)) }, { choose { dialog = Dialog.SETTINGS } })
                                DropdownMenuItem({ Text(s(R.string.about)) }, { choose { dialog = Dialog.ABOUT } },
                                    Modifier.testTag("about"))
                            }
                        }
                    }
                    HorizontalDivider()
                    if (vm.serverDown) TextButton(vm::restart) {
                        Text(s(R.string.server_down) + " · " + s(R.string.restart))
                    }
                    if (hasFile) {
                        key(vm.path) {
                            Editor(vm, dark, Modifier.weight(if (vm.expanded) 1.2f else 1f)) { editor = it }
                        }
                    } else Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TextButton({ scope.launch { drawer.open() } }) { Text(s(R.string.choose)) }
                    }
                    if (!compact || vm.expanded) PanelBar(vm)
                    if (vm.expanded) PanelContent(vm, Modifier.weight(1f), ::export, ::share)
                    if (hasFile && !(compact && vm.expanded)) Symbols(vm, editor)
                }
            }
        }
    }
    dialog?.let { current ->
        StudioDialog(vm, current) {
            if (current == Dialog.FILE) closeDrawer()
            dialog = null
        }
    }
    vm.notice?.let { message ->
        AlertDialog(onDismissRequest = { vm.notice = null },
            text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton({ vm.notice = null }) { Text(s(R.string.ok)) } })
    }
}

@Composable
private fun StudioDialog(vm: EditorModel, dialog: Dialog, dismiss: () -> Unit) {
    val title = when (dialog) {
        Dialog.FILE -> R.string.new_file
        Dialog.FOLDER -> R.string.new_folder
        Dialog.RENAME -> R.string.rename
        Dialog.DELETE -> R.string.delete
        Dialog.SETTINGS -> R.string.settings
        Dialog.ABOUT -> R.string.about
        Dialog.BUILD -> R.string.build
    }
    var value by remember { mutableStateOf(if (dialog == Dialog.RENAME) vm.path.substringAfterLast('/') else "") }
    var arm by remember { mutableStateOf(false) }
    var header by remember { mutableStateOf(false) }
    var license by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(s(title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when (dialog) {
                    Dialog.ABOUT -> {
                        Text("JX Android  ${BuildConfig.VERSION_NAME}\n${vm.version}\n", fontWeight = FontWeight.Bold)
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
                    Dialog.DELETE -> Text(s(R.string.delete_question, vm.path))
                    Dialog.BUILD -> {
                        listOf(R.string.c_source, R.string.linux).forEachIndexed { i, name ->
                            Row(Modifier.fillMaxWidth().clickable { arm = i == 1 }.heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(arm == (i == 1), null, Modifier.padding(12.dp))
                                Text(s(name))
                            }
                        }
                        if (!arm) Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(header, { header = it })
                            Text(s(R.string.header))
                        }
                        Text(s(R.string.build_note))
                    }
                    else -> {
                        if (dialog == Dialog.FILE) Text(vm.folder + "/")
                        OutlinedTextField(value, { value = it }, singleLine = true, label = {
                            Text(s(if (dialog == Dialog.FOLDER) R.string.folder_name else R.string.file_name))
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
                    Dialog.RENAME -> vm.rename(name)
                    Dialog.DELETE -> vm.delete()
                    Dialog.BUILD -> vm.run(if (arm) Mode.ARM else if (header) Mode.HEADER else Mode.C)
                    else -> Unit
                }
                dismiss()
            }) { Text(s(if (dialog == Dialog.BUILD || dialog == Dialog.DELETE) title else R.string.ok)) }
        },
        dismissButton = {
            if (dialog != Dialog.ABOUT && dialog != Dialog.SETTINGS)
                TextButton(dismiss) { Text(s(R.string.cancel)) }
        }
    )
}
