package io.github.twelvetall.jx

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.InputType
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*

private val keys = mapOf("Esc" to "\u001b", "Tab" to "\t", "Ctrl" to "",
    "←" to "\u001b[D", "↑" to "\u001b[A", "↓" to "\u001b[B", "→" to "\u001b[C")

@Composable
fun TerminalPanel(job: Execution, tty: Terminal) {
    BackHandler { job.dismissTerminal() }
    Column(Modifier.fillMaxSize()) {
        val result = job.runLog.result
        if (result != null) Text((if (result.timeout) s(R.string.timed_out) + " · " else "") +
            s(R.string.finished, result.code, result.time), Modifier.padding(6.dp))
        AndroidView({ TerminalView(it).apply { bind(tty, job) } },
            Modifier.weight(1f).fillMaxWidth())
        Row(Modifier.fillMaxWidth()) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                for ((label, code) in keys) TextButton({
                    if (label == "Ctrl") job.ctrl = !job.ctrl else job.key(code)
                }, Modifier.width(44.dp), enabled = job.active != null,
                    contentPadding = PaddingValues(0.dp)) {
                    Text(if (job.ctrl && label == "Ctrl") "✓Ctrl" else label)
                }
            }
            TextButton(job::dismissTerminal) {
                Text(s(if (job.active != null) R.string.stop else R.string.close))
            }
        }
    }
}

class TerminalView(context: Context) : View(context) {
    private lateinit var tty: Terminal
    private lateinit var job: Execution
    private var display: Job? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textSize = 13 * resources.displayMetrics.density
    }
    private val cw = paint.measureText("M")
    private val ch = paint.fontSpacing
    private val palette = intArrayOf(0x151a21,0xd95555,0x64bd80,0xe9b453,0x689cec,0xbc83e2,0x4ab9c2,0xced5dd,
        0x86909c,0xff8080,0x98ef99,0xffdb74,0x99baff,0xdfadff,0x8ee9ed,0xffffff)
    private val chars = CharArray(2)
    private lateinit var frame: Screen

    init {
        isFocusableInTouchMode = true
        setBackgroundColor(0xff10151c.toInt())
    }

    fun bind(terminal: Terminal, execution: Execution) {
        tty = terminal
        job = execution
        frame = tty.snapshot()!!
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // The editor stays composed underneath and must not receive the keys.
        post { requestFocus() }
        display = CoroutineScope(Dispatchers.Main.immediate).launch {
            while (isActive) {
                val next = withContext(Dispatchers.Default) { tty.snapshot(true) }
                if (next != null) { frame = next; invalidate() }
                delay(33)
            }
        }
    }

    override fun onDetachedFromWindow() {
        display?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w > 0 && h > 0) job.resize((w / cw).toInt().coerceIn(2, 240), (h / ch).toInt().coerceIn(1, 100))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for ((row, line) in frame.lines.withIndex()) {
            val top = row * ch
            for ((col, cell) in line.withIndex()) {
                val x = col * cw
                val code = cell and GLYPH
                val bg = (cell ushr 26 and 31) - 1
                if (code == 0) continue
                val width = if (col + 1 < line.size && line[col + 1] and GLYPH == 0) cw * 2 else cw
                if (bg >= 0) {
                    paint.color = palette[bg] or 0xff000000.toInt()
                    canvas.drawRect(x, top, x + width, top + ch, paint)
                }
                if (code == 32) continue
                val fg = (cell ushr 21 and 31) - 1
                paint.isFakeBoldText = cell < 0
                val ink = if (fg < 0) 7 else if (cell < 0 && fg < 8) fg + 8 else fg
                paint.color = palette[ink] or 0xff000000.toInt()
                canvas.drawText(chars, 0, Character.toChars(code, chars, 0), x, top - paint.ascent(), paint)
            }
        }
        if (tty.cursor && job.active != null) {
            paint.color = 0xff81e9d4.toInt()
            val y = (frame.y + 1) * ch
            canvas.drawRect(frame.x * cw, y - 3, (frame.x + 1) * cw, y, paint)
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        requestFocus()
        context.getSystemService(InputMethodManager::class.java)?.showSoftInput(this, 0)
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val up = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
        if (action == MotionEvent.ACTION_DOWN) {
            parent.requestDisallowInterceptTouchEvent(true)
            performClick()
        }
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE || up)
            tty.pointer((event.x / cw).toInt() + 1, (event.y / ch).toInt() + 1,
                action == MotionEvent.ACTION_MOVE, up)?.let(job::mouse)
        return true
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(info: EditorInfo): InputConnection {
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        info.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_NONE
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                editable?.clear()
                if (!text.isNullOrEmpty()) job.key(text.toString().replace('\n', '\r'))
                return true
            }
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                job.key("\u007f".repeat(beforeLength.coerceIn(0, 128)))
                return true
            }
            override fun performEditorAction(actionCode: Int): Boolean {
                job.key("\r")
                return true
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val key = when (keyCode) {
            KeyEvent.KEYCODE_ENTER -> "\r"
            KeyEvent.KEYCODE_DEL -> "\u007f"
            KeyEvent.KEYCODE_TAB -> "\t"
            KeyEvent.KEYCODE_ESCAPE -> "\u001b"
            KeyEvent.KEYCODE_DPAD_LEFT -> "\u001b[D"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "\u001b[C"
            KeyEvent.KEYCODE_DPAD_UP -> "\u001b[A"
            KeyEvent.KEYCODE_DPAD_DOWN -> "\u001b[B"
            else -> {
                val c = event.getUnicodeChar(if (event.isCtrlPressed) 0 else event.metaState)
                if (c <= 0) return super.onKeyDown(keyCode, event)
                if (event.isCtrlPressed) job.ctrl = true
                String(Character.toChars(c))
            }
        }
        job.key(key)
        return true
    }
}
