package io.github.twelvetall.jx

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewGroup
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.viewinterop.AndroidView
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.SelectionChangeEvent
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticsContainer
import io.github.rosemoe.sora.lang.styling.MappedSpans
import io.github.rosemoe.sora.lang.styling.Styles
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme.*
import io.github.rosemoe.sora.widget.schemes.SchemeDarcula
import io.github.rosemoe.sora.widget.schemes.SchemeGitHub
import io.github.rosemoe.sora.widget.style.DiagnosticIndicatorStyle

private val colors = intArrayOf(KEYWORD, ANNOTATION, FUNCTION_NAME, IDENTIFIER_NAME,
    IDENTIFIER_VAR, LITERAL, ATTRIBUTE_VALUE, COMMENT, OPERATOR)

private fun CodeEditor.bound(point: Point): Point {
    val line = point.line.coerceIn(0, lineCount - 1)
    return Point(line, point.column.coerceIn(0, text.getColumnCount(line)))
}

private fun CodeEditor.index(point: Point) = bound(point).let { text.getCharIndex(it.line, it.column) }

private fun CodeEditor.decorate(tokens: List<Token>) {
    val builder = MappedSpans.Builder()
    for (t in tokens) {
        if (t.line >= lineCount || t.column + t.length > text.getColumnCount(t.line)) continue
        builder.addIfNeeded(t.line, t.column, colors[t.type].toLong())
        builder.addIfNeeded(t.line, t.column + t.length, TEXT_NORMAL.toLong())
    }
    builder.determine(lineCount - 1)
    styles = Styles(builder.build())
}

fun CodeEditor.position() = Point(cursor.leftLine, cursor.leftColumn)

class StudioEditor(context: Context) : CodeEditor(context) {
    private lateinit var vm: EditorModel
    var undoAvailable by mutableStateOf(false)
    var redoAvailable by mutableStateOf(false)
    private var changing = false
    private var path = ""

    fun bind(model: EditorModel) {
        vm = model
        path = vm.path
        setText(vm.text)
        subscribeEvent(ContentChangeEvent::class.java) { event, _ ->
            if (!changing && path == vm.path && event.action != ContentChangeEvent.ACTION_SET_NEW_TEXT) {
                val names = vm.completions
                publish()
                // Pasted lines are not typing.
                val insert = event.action == ContentChangeEvent.ACTION_INSERT
                val end = if (insert) event.changeEnd else event.changeStart
                if ('\n' !in event.changedText) vm.suggest(Point(end.line, end.column), names)
            }
        }
        subscribeEvent(SelectionChangeEvent::class.java) { _, _ ->
            if (path == vm.path && (cursor.isSelected || position() != vm.assistPoint)) vm.dismissAssist()
        }
    }

    private val ghost = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun predicted() = vm.prediction?.takeIf { !cursor.isSelected && it.point == position() }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val p = predicted() ?: return
        ghost.typeface = typefaceText
        ghost.textSize = textSizePx
        ghost.color = colorScheme.getColor(LINE_NUMBER)
        val bottom = getCharOffsetY(p.point.line, p.point.column)
        canvas.drawText(p.text, getCharOffsetX(p.point.line, p.point.column),
            bottom - rowHeight + getRowBaseline(0), ghost)
    }

    fun acceptPrediction(): Boolean {
        val text = predicted()?.text ?: return false
        insertText(text, text.length)
        return true
    }

    // Replacing a selection is one step for undo.
    fun type(value: String) {
        text.beginBatchEdit()
        try { insertText(value, value.length) } finally { text.endBatchEdit() }
    }

    // The on-screen keys follow the same path as a hardware keyboard.
    fun press(code: Int, meta: Int) {
        val now = SystemClock.uptimeMillis()
        fun send(action: Int, key: Int) = dispatchKeyEvent(KeyEvent(now, now, action, key, 0, meta))
        // Sora tracks Shift by its own key events instead of the meta state.
        val shift = meta and KeyEvent.META_SHIFT_ON != 0
        if (shift) send(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT)
        send(KeyEvent.ACTION_DOWN, code)
        send(KeyEvent.ACTION_UP, code)
        if (shift) dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0, 0))
    }

    override fun indentOrCommitTab() { if (!acceptPrediction()) super.indentOrCommitTab() }

    private fun publish() {
        undoAvailable = canUndo()
        redoAvailable = canRedo()
        if (path == vm.path) vm.edit(text.toString())
    }

    private fun change(block: () -> Unit) {
        changing = true
        try { block() } finally { changing = false }
        publish()
    }

    override fun undo() = change { super.undo() }
    override fun redo() = change { super.redo() }

    fun sync(value: String) {
        if (path != vm.path || vm.text != value || text.toString() == value) return
        val start = position()
        val end = Point(cursor.rightLine, cursor.rightColumn)
        change {
            text.beginBatchEdit()
            try {
                if (value.isEmpty()) text.delete(0, text.length)
                else text.replace(0, text.length, value)
            } finally { text.endBatchEdit() }
            val a = bound(start)
            val b = bound(end)
            setSelectionRegion(a.line, a.column, b.line, b.column)
        }
    }

    // Sora focuses the editor on every selection. While a search field has the
    // focus, that would send the next keystrokes into the code.
    private var highlighting = false
    override fun requestFocus(direction: Int, previous: Rect?) = !highlighting && super.requestFocus(direction, previous)

    fun highlight(start: Int, end: Int) {
        val a = text.indexer.getCharPosition(start)
        val b = text.indexer.getCharPosition(end)
        highlighting = true
        try { setSelectionRegion(a.line, a.column, b.line, b.column) } finally { highlighting = false }
    }

    fun comment() = vm.edit(toggleComments(vm.text, position(), Point(cursor.rightLine, cursor.rightColumn)))
}

@Composable
fun Editor(vm: EditorModel, dark: Boolean, modifier: Modifier, capture: (StudioEditor?) -> Unit) {
    var editor by remember { mutableStateOf<StudioEditor?>(null) }
    AndroidView(
        modifier = modifier.fillMaxWidth(),
        factory = { context ->
            StudioEditor(context).apply {
                bind(vm)
                layoutParams = ViewGroup.LayoutParams(-1, -1)
                // Android already has a setting for showing both keyboards.
                isDisableSoftKbdIfHardKbdAvailable = false
                diagnosticIndicatorStyle = DiagnosticIndicatorStyle.WAVY_LINE
                val dp = resources.displayMetrics.density
                setLineNumberMarginLeft(10 * dp)
                setDividerMargin(9 * dp, 10 * dp)
                setLineSpacing(4 * dp, 1f)
                typefaceText = android.graphics.Typeface.MONOSPACE
                editor = this
                capture(this)
            }
        },
        onRelease = { it.release(); capture(null) }
    )
    val view = editor ?: return
    LaunchedEffect(view, dark) {
        view.colorScheme = (if (dark) SchemeDarcula() else SchemeGitHub()).apply {
            fun tone(id: Int, light: Long, night: Long) = setColor(id, (if (dark) night else light).toInt())
            tone(WHOLE_BACKGROUND, 0xffffffff, 0xff111918)
            tone(LINE_NUMBER_BACKGROUND, 0xffffffff, 0xff111918)
            tone(LINE_NUMBER, 0xff748682, 0xff91a39e)
            tone(LINE_NUMBER_CURRENT, 0xff007262, 0xff65dfc6)
            tone(CURRENT_LINE, 0xffeef8f5, 0xff20312f)
            tone(LINE_DIVIDER, 0xffe1ebe7, 0xff263936)
            tone(FUNCTION_NAME, 0xff1557aa, 0xff93c4ff)
            tone(LITERAL, 0xff007262, 0xff72ddb7)
            tone(KEYWORD, 0xff8e349c, 0xffecabff)
            tone(ATTRIBUTE_VALUE, 0xffa25013, 0xffffbc81)
            tone(SELECTION_INSERT, 0xff007262, 0xff65dfc6)
            tone(SELECTION_HANDLE, 0xff007262, 0xff65dfc6)
        }
    }
    LaunchedEffect(view, vm.font) { view.setTextSize(vm.font.toFloat()) }
    LaunchedEffect(view, vm.wrap) { view.isWordwrap = vm.wrap }
    LaunchedEffect(view, vm.text) { view.sync(vm.text) }
    LaunchedEffect(view, vm.jump) {
        vm.jump?.let {
            val p = view.bound(it)
            view.setSelection(p.line, p.column)
            vm.jump = null
        }
    }
    LaunchedEffect(view, vm.prediction) { view.invalidate() }
    LaunchedEffect(view, vm.tokens) { view.decorate(vm.tokens) }
    LaunchedEffect(view, vm.problems) {
        val container = DiagnosticsContainer()
        for (problem in vm.problems) {
            val start = view.index(problem.start).coerceAtMost((view.text.length - 1).coerceAtLeast(0))
            val end = maxOf(start + 1, view.index(problem.end))
            if (view.text.isNotEmpty()) container.addDiagnostic(
                DiagnosticRegion(start, end, DiagnosticRegion.SEVERITY_ERROR))
        }
        view.diagnostics = container
    }
}

@Composable
fun Symbols(vm: EditorModel, view: StudioEditor?, compact: Boolean) {
    val prediction = vm.prediction
    if (vm.completions.isNotEmpty() || prediction != null) {
        LazyRow {
            if (prediction != null) item {
                TextButton({ view?.acceptPrediction() }, Modifier.testTag("prediction")) {
                    Text("⇥ " + prediction.text.trim(), fontFamily = FontFamily.Monospace, maxLines = 1)
                }
            }
            items(vm.completions) { label ->
                TextButton(onClick = {
                    if (view != null) {
                        val end = view.cursor.left
                        val prefix = vm.text.take(end).takeLastWhile { it.isLetterOrDigit() || it == '_' || it == '$' }
                        val suffix = label.removePrefix(prefix)
                        view.insertText(suffix, suffix.length)
                    }
                    vm.dismissAssist()
                }) { Text(label, fontFamily = FontFamily.Monospace) }
            }
        }
    }
    EditorKeys(vm, view, compact)
}

@Composable
private fun EditorKeys(vm: EditorModel, view: StudioEditor?, compact: Boolean) {
    var ctrl by remember(vm.path) { mutableStateOf(false) }
    var shift by remember(vm.path) { mutableStateOf(false) }
    fun press(code: Int) {
        view?.press(code, (if (ctrl) KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON else 0) or
            (if (shift) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0))
        ctrl = false
        shift = false
    }
    fun key(label: String, code: Int) = Cap(label) { press(code) }
    fun symbols(text: String) = text.map { c -> Cap(c.toString(), accent = false) { view?.type(c.toString()) } }
    KeyDeck(
        start = listOf(
            Cap("↶", s(R.string.undo), enabled = view?.undoAvailable == true) { view?.undo() },
            Cap("↷", s(R.string.redo), enabled = view?.redoAvailable == true) { view?.redo() },
            key("Home", KeyEvent.KEYCODE_MOVE_HOME)),
        strip = symbols("{}()[]=;:.,\"<>"),
        end = listOf(key("End", KeyEvent.KEYCODE_MOVE_END),
            Cap("⏎", s(R.string.enter_key)) { press(KeyEvent.KEYCODE_ENTER) }),
        modifiers = listOf(
            Cap("Tab") {
                if (shift) press(KeyEvent.KEYCODE_TAB)
                else if (view?.acceptPrediction() != true) view?.type("\t")
            },
            Cap("Ctrl", selected = ctrl) { ctrl = !ctrl },
            Cap("Shift", selected = shift) { shift = !shift }),
        more = symbols("+-*/_!&|?'`$1234567890") + listOf(
            key("PgUp", KeyEvent.KEYCODE_PAGE_UP), key("PgDn", KeyEvent.KEYCODE_PAGE_DOWN)),
        enabled = view != null, compact = compact, move = ::press)
}
