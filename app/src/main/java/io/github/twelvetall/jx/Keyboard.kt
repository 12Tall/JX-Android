package io.github.twelvetall.jx

import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val REPEAT_MS = 90L
private val arrows = listOf(
    KeyEvent.KEYCODE_DPAD_UP to R.string.pad_up, KeyEvent.KEYCODE_DPAD_RIGHT to R.string.pad_right,
    KeyEvent.KEYCODE_DPAD_DOWN to R.string.pad_down, KeyEvent.KEYCODE_DPAD_LEFT to R.string.pad_left)

/** The character that Shift produces on a US keyboard. */
fun shifted(value: String): String {
    val i = "1234567890-=[]\\;',./`".indexOf(value.singleOrNull() ?: return value)
    return if (i < 0) value.uppercase() else "!@#$%^&*()_+{}|:\"<>?~"[i].toString()
}

private val letterKey = Regex("\u001b\\[([A-DFH])")
private val numberKey = Regex("\u001b\\[([0-9]+)~")

/** Terminal bytes for a key with one-shot modifiers. Longer text is sent unchanged. */
fun encodeKey(value: String, ctrl: Boolean = false, shift: Boolean = false, alt: Boolean = false): String {
    if (!ctrl && !shift && !alt) return value
    val modifiers = 1 + (if (shift) 1 else 0) + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)
    letterKey.matchEntire(value)?.let { return "\u001b[1;$modifiers${it.groupValues[1]}" }
    numberKey.matchEntire(value)?.let { return "\u001b[${it.groupValues[1]};$modifiers~" }
    if (value == "\t" && shift) return "\u001b[Z"
    var text = if (shift) shifted(value) else value
    val c = text.singleOrNull()?.uppercaseChar()?.code
    if (ctrl && c != null && c in 64..95) text = (c - 64).toChar().toString()
    return if (alt && c != null) "\u001b$text" else text
}

class Cap(val label: String, val description: String? = null, val accent: Boolean = true,
          val selected: Boolean = false, val enabled: Boolean = true, val press: () -> Unit)

/**
 * Two rows of equal cells. The ends stay in place, the middle strips scroll and an
 * odd number of cells keeps the direction pad centered.
 */
@Composable
fun KeyDeck(start: List<Cap>, strip: List<Cap>, end: List<Cap>, modifiers: List<Cap>, more: List<Cap>,
            enabled: Boolean, compact: Boolean, move: (Int) -> Unit, trailing: @Composable () -> Unit = {}) {
    BoxWithConstraints(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)) {
        val cell = maxWidth / maxOf(7, (maxWidth / 38.dp).toInt() or 1)
        @Composable fun caps(list: List<Cap>) { for (cap in list) KeyCap(cap, cell, enabled) }
        if (compact) Row(verticalAlignment = Alignment.CenterVertically) {
            DirectionPad(cell, enabled, move)
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                caps(modifiers); caps(start); caps(end); caps(more); caps(strip)
            }
            trailing()
        } else Column {
            Row {
                caps(start)
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) { caps(strip) }
                caps(end)
            }
            Row {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) { caps(modifiers) }
                DirectionPad(cell, enabled, move)
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) { caps(more) }
            }
        }
    }
}

@Composable
private fun KeyCap(cap: Cap, cell: Dp, enabled: Boolean) {
    val active = enabled && cap.enabled
    val colors = MaterialTheme.colorScheme
    // The cell is fixed, so the label follows the layout rather than the font scale.
    val size = with(LocalDensity.current) { (if (cap.label.length > 1) 13.dp else if (cap.accent) 24.dp else 18.dp).toSp() }
    Box(Modifier.size(cell, 48.dp).padding(horizontal = 1.dp, vertical = 4.dp)
        .background(if (cap.selected) colors.primary else colors.surfaceContainer, RoundedCornerShape(8.dp))
        .clickable(active, role = Role.Button, onClick = cap.press)
        .semantics {
            if (cap.selected) selected = true
            cap.description?.let { contentDescription = it }
        }, contentAlignment = Alignment.Center) {
        val ink = if (cap.selected) colors.onPrimary else if (cap.accent) colors.primary else colors.onSurface
        Text(cap.label, fontSize = size, letterSpacing = 0.sp, maxLines = 1, softWrap = false,
            color = if (active) ink else colors.onSurface.copy(alpha = 0.38f))
    }
}

private fun toward(d: Offset) = if (abs(d.x) > abs(d.y)) (if (d.x < 0) 3 else 1) else (if (d.y < 0) 0 else 2)

/** Drag to move, hold a side to repeat, tap for four large arrows. */
@Composable
private fun DirectionPad(cell: Dp, enabled: Boolean, move: (Int) -> Unit) {
    val send by rememberUpdatedState { index: Int -> move(arrows[index].first) }
    var target by remember { mutableIntStateOf(-1) }
    var open by remember { mutableStateOf(false) }
    val hint = s(R.string.pad_hint)
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(cell, 48.dp).testTag("pad").semantics {
        contentDescription = hint
        role = Role.Button
        if (enabled) onClick { open = true; true } else disabled()
    }.pointerInput(enabled) {
        if (!enabled) return@pointerInput
        val step = 32.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            var origin = down.position
            var used = false
            var next = 0L
            val hold = viewConfiguration.longPressTimeoutMillis
            val side = origin - Offset(size.width / 2f, size.height / 2f)
            target = if (maxOf(abs(side.x), abs(side.y)) > viewConfiguration.touchSlop) toward(side) else -1
            var deadline = SystemClock.uptimeMillis() + hold
            try {
                while (true) {
                    // Small movements of a resting finger must not postpone the repeat.
                    val event = if (target < 0) awaitPointerEvent()
                        else withTimeoutOrNull((deadline - SystemClock.uptimeMillis()).coerceAtLeast(1)) { awaitPointerEvent() }
                    if (event == null) {
                        if (SystemClock.uptimeMillis() >= deadline) {
                            send(target)
                            used = true
                            deadline = SystemClock.uptimeMillis() + REPEAT_MS
                        }
                        continue
                    }
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    val canceled = change.isConsumed
                    change.consume()
                    if (!change.pressed) {
                        if (!used && !canceled) open = true
                        break
                    }
                    val d = change.position - origin
                    val distance = maxOf(abs(d.x), abs(d.y))
                    if (distance > viewConfiguration.touchSlop) {
                        used = true
                        val aim = toward(d)
                        if (aim != target) { target = aim; deadline = SystemClock.uptimeMillis() + hold }
                    }
                    if (distance >= step) {
                        // A fast swipe does not queue moves that arrive after the finger stops.
                        origin = change.position
                        if (change.uptimeMillis >= next) {
                            next = change.uptimeMillis + REPEAT_MS
                            send(target)
                        }
                    }
                }
            } finally { target = -1 }
        }
    }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(minOf(cell, 40.dp))) {
            val unit = size.minDimension / 40
            drawRoundRect(colors.secondaryContainer, cornerRadius = androidx.compose.ui.geometry.CornerRadius(13 * unit))
            drawCircle(colors.primary, 3.2f * unit)
            for (i in 0..3) rotate(i * 90f) {
                val x = center.x
                val y = center.y
                val path = Path().apply {
                    moveTo(x - 3.5f * unit, y - 10 * unit)
                    lineTo(x, y - 13.5f * unit)
                    lineTo(x + 3.5f * unit, y - 10 * unit)
                }
                drawPath(path, if (target == i) colors.primary else colors.onSecondaryContainer
                    .copy(alpha = if (enabled) 1f else 0.38f), style = Stroke(2.1f * unit, cap = StrokeCap.Round))
            }
        }
        // Not focusable, so the soft keyboard stays open.
        if (open && enabled) Popup(Alignment.BottomCenter, IntOffset(0, with(LocalDensity.current) { -56.dp.roundToPx() }),
            { open = false }) {
            Surface(shape = MaterialTheme.shapes.large, tonalElevation = 6.dp, shadowElevation = 6.dp) {
                Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    @Composable fun arrow(index: Int) = BigArrow(index, { send(index) }) { open = false }
                    arrow(0)
                    Row {
                        arrow(3)
                        TextButton({ open = false }, Modifier.size(64.dp)) { Text("×") }
                        arrow(1)
                    }
                    arrow(2)
                }
            }
        }
    }
}

@Composable
private fun BigArrow(index: Int, send: () -> Unit, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val hold = LocalViewConfiguration.current.longPressTimeoutMillis
    val label = s(arrows[index].second)
    Box(Modifier.size(64.dp).semantics {
        contentDescription = label
        role = Role.Button
        onClick { send(); close(); true }
    }.pointerInput(Unit) {
        detectTapGestures(onPress = {
            var repeated = false
            val job = scope.launch {
                delay(hold)
                repeated = true
                while (true) { send(); delay(REPEAT_MS) }
            }
            val released = tryAwaitRelease()
            job.cancel()
            if (released && !repeated) send()
            close()
        })
    }, contentAlignment = Alignment.Center) {
        Text("↑→↓←"[index].toString(), style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.primary)
    }
}
