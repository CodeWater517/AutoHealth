package dev.autohealth.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt

// Keep fractional drag distance until the next tick. An untouched scale has no reading.
internal fun rulerTick(origin: Int, offset: Float, maximum: Int): Int =
    (origin + offset.roundToInt()).coerceIn(1, maximum)

@Composable
internal fun MeasurementInput(
    label: String, unit: String, text: String, start: Int, max: Double, enabled: Boolean,
    update: (String) -> Unit
) {
    val focus = LocalFocusManager.current
    val number = setupMeasurement(text, max)
    val invalid = text.isNotEmpty() && number == null
    val color = if (invalid) MaterialTheme.colorScheme.error else Ink
    BasicTextField(text, onValueChange = update, enabled = enabled, singleLine = true,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "$label，$unit" }
            .onPreviewKeyEvent { event ->
                // Don't let the key-up reach Skip when clearing the final field.
                if (unit != "kg" || (event.key != Key.Enter && event.key != Key.NumPadEnter)) false
                else {
                    if (event.type == KeyEventType.KeyUp) focus.clearFocus()
                    true
                }
            },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal,
            imeAction = if (unit == "kg") ImeAction.Done else ImeAction.Next),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        textStyle = TextStyle(fontSize = 30.sp, fontWeight = FontWeight.Medium, color = color, textAlign = TextAlign.End),
        cursorBrush = SolidColor(Accent),
        decorationBox = { field ->
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, color = Ink, fontSize = 17.sp)
                Box(Modifier.weight(1f).padding(horizontal = 8.dp), contentAlignment = Alignment.CenterEnd) {
                    if (text.isEmpty()) Text("—", color = Muted, fontSize = 26.sp)
                    field()
                }
                Text(unit, color = Muted, fontSize = 16.sp)
            }
        })
    if (invalid) Text("请输入大于 0 且不超过 ${fmt(max)} 的数，最多一位小数",
        style = MaterialTheme.typography.bodyMedium, color = color)
    Spacer(Modifier.height(8.dp))
    val reading = number?.let { (it * 10).roundToInt() }
    val center = reading ?: start * 10
    val maximum = (max * 10).roundToInt()
    val spacing = with(LocalDensity.current) { 2.4.dp.toPx() }
    var dragPosition by remember { mutableFloatStateOf(0f) }
    val latestCenter by rememberUpdatedState(center)
    fun selectTick(tick: Int) { update(fmt(tick / 10.0)) }
    val drag = rememberDraggableState { delta ->
        dragPosition = (dragPosition - delta / spacing).coerceIn(1f, maximum.toFloat())
        selectTick(rulerTick(0, dragPosition, maximum))
    }
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = Muted, fontSize = 13.sp)
    val labelHeight = with(LocalDensity.current) { 19.sp.toDp() }
    Canvas(Modifier.fillMaxWidth().height(42.dp + labelHeight).clipToBounds()
        .semantics {
            contentDescription = "${label}刻度尺"
            stateDescription = if (number == null) "未填写" else "${fmt(number)} $unit"
            progressBarRangeInfo = ProgressBarRangeInfo(center / 10f, .1f..max.toFloat())
            if (enabled) setProgress {
                selectTick(rulerTick(0, it * 10, maximum))
                true
            }
        }
        .draggable(drag, Orientation.Horizontal, enabled = enabled,
            onDragStarted = { focus.clearFocus(); dragPosition = latestCenter.toFloat() })
        .pointerInput(enabled, spacing) {
            if (enabled) detectTapGestures { tap ->
                focus.clearFocus()
                selectTick(rulerTick(latestCenter, (tap.x - size.width / 2f) / spacing, maximum))
            }
        }) {
        val middle = size.width / 2
        val radius = (middle / spacing).toInt() + 1
        val first = maxOf(0, center - radius) / 2 * 2
        for (tick in first..minOf(maximum, center + radius) step 2) {
            val x = middle + (tick - center) * spacing
            val opacity = ((middle - abs(x - middle)) / (middle * .22f)).coerceIn(0f, 1f)
            val major = tick % 50 == 0
            val whole = tick % 10 == 0
            val length = when {
                major -> 26.dp
                whole -> 19.dp
                else -> 10.dp
            }
            drawLine(Muted.copy(alpha = opacity * if (whole) .70f else .32f),
                Offset(x, 5.dp.toPx()), Offset(x, (5.dp + length).toPx()), 1.dp.toPx())
            if (major) {
                val layout = measurer.measure((tick / 10).toString(), labelStyle)
                drawText(layout, topLeft = Offset(x - layout.size.width / 2f, 37.dp.toPx()), alpha = opacity)
            }
        }
        drawLine(if (reading != null) Accent else Muted, Offset(middle, 2.dp.toPx()),
            Offset(middle, 32.dp.toPx()), 3.dp.toPx(), StrokeCap.Round)
    }
}
