package com.xm5.connect.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.xm5.connect.data.AnalyticsSnapshot
import com.xm5.connect.model.*
import com.xm5.connect.ui.components.*
import androidx.compose.ui.platform.LocalContext
import com.xm5.connect.ui.model.EqLibrary
import com.xm5.connect.ui.model.Preset
import com.xm5.connect.ui.model.labelZh
import com.xm5.connect.ui.theme.Xm5Colors
import kotlin.math.roundToInt

internal fun signed(value: Int) = if (value > 0) "+$value" else value.toString()

internal fun HeadphoneColorway.swatch() = when (this) {
    HeadphoneColorway.BLACK -> Color(0xFF1D1D1F)
    HeadphoneColorway.PLATINUM_SILVER -> Color(0xFFD8D4CC)
    HeadphoneColorway.MIDNIGHT_BLUE -> Color(0xFF283247)
    HeadphoneColorway.SMOKY_PINK -> Color(0xFFCFB2AB)
}

@Composable
internal fun StudioTitleInline(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier, fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium)
}

@Composable
internal fun StudioTitle(title: String, action: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if (action == null) Modifier else Modifier.clickable(onClick = action)),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        StudioTitleInline(title)
        if (action != null) Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = Xm5Colors.TextMuted)
    }
}

@Composable
internal fun StudioNote(note: String, maxLines: Int = Int.MAX_VALUE) {
    Text(note, Modifier.padding(top = 3.dp), fontSize = 12.sp, lineHeight = 17.sp,
        letterSpacing = .2.sp, maxLines = maxLines, overflow = TextOverflow.Ellipsis, color = Xm5Colors.TextSecondary)
}

@Composable
internal fun ToggleLine(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        StudioTitleInline(label, Modifier.weight(1f))
        SoundConnectSwitch(checked, change)
    }
}

@Composable
internal fun <T> StudioSegments(options: List<T>, value: T, label: (T) -> String, select: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 14.dp)
        .background(Xm5Colors.CardSurfaceElevated, RoundedCornerShape(14.dp)).padding(4.dp).selectableGroup()) {
        options.forEach { option ->
            val active = option == value
            Box(Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                .background(if (active) Xm5Colors.SonyBlue else Color.Transparent)
                .selectable(active, role = Role.RadioButton) { select(option) }
                .heightIn(min = 39.dp).padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                Text(label(option), fontSize = 13.sp, lineHeight = 19.sp,
                    fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                    color = if (active) Xm5Colors.Background else Xm5Colors.TextSecondary)
            }
        }
    }
}

@Composable
internal fun AmbientPanel(
    state: HeadphoneState,
    select: (AmbientSoundMode) -> Unit,
    onDetail: (() -> Unit)? = null,
    onUpdate: ((AmbientSoundMode, Int, Boolean) -> Unit)? = null
) {
    val mode = state.ambientSoundMode
    var level by remember(state.ambientSoundLevel, mode) { mutableIntStateOf(state.ambientSoundLevel) }
    SoundConnectCard(onClick = onDetail) {
        StudioTitle(if (onDetail != null) "环境声音控制" else "模式", onDetail)
        StudioNote(when (mode) {
            AmbientSoundMode.NOISE_CANCELING -> "已开启主动降噪"
            AmbientSoundMode.OFF -> "环境声音控制已关闭"
            AmbientSoundMode.AMBIENT_SOUND -> "环境声音等级 $level" +
                if (state.focusOnVoice) " · 人声聚焦" else ""
        })
        StudioSegments(AmbientSoundMode.entries, mode, { it.labelZh() }, select)
        if (onUpdate != null && mode == AmbientSoundMode.AMBIENT_SOUND) {
            Spacer(Modifier.height(10.dp))
            StudioSlider(state.ambientSoundLevel, 1..20, "环境声音等级", preview = { level = it }) {
                onUpdate(mode, it, state.focusOnVoice)
            }
            ToggleLine("人声聚焦", state.focusOnVoice) { onUpdate(mode, state.ambientSoundLevel, it) }
        }
    }
}

@Composable
internal fun BatteryPanel(state: HeadphoneState, snapshot: AnalyticsSnapshot, modifier: Modifier = Modifier,
                          onClick: (() -> Unit)? = null) {
    val detail = onClick == null
    val battery = snapshot.battery
    val estimate = when {
        state.batteryLevel !in 0..100 -> "等待耳机电量"
        state.isCharging -> "充电中"
        state.operationMode == OperationMode.DEMO -> "模拟电量"
        else -> hoursText(battery?.modeHours ?: battery?.remainingHours)
    }
    SoundConnectCard(modifier, onClick = onClick, contentPadding = 16.dp) {
        if (!detail) StudioTitle("电池", onClick)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (detail) {
                CircularProgressIndicator(progress = { state.batteryLevel.coerceIn(0,100) / 100f },
                    modifier = Modifier.size(76.dp), strokeWidth = 4.dp,
                    color = if (state.batteryLevel <= 20) Xm5Colors.DangerRed else Xm5Colors.SonyBlue,
                    trackColor = Xm5Colors.CardSurfaceElevated)
                Spacer(Modifier.width(20.dp))
            }
            Column(Modifier.weight(1f)) {
                if (!detail) Spacer(Modifier.height(10.dp))
                val size = if (detail) 46.sp else 44.sp
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(if (state.batteryLevel in 0..100) state.batteryLevel.toString() else "—", fontSize = size, lineHeight = size,
                        fontWeight = FontWeight.ExtraLight, letterSpacing = (-1).sp)
                    Text("%", Modifier.padding(bottom = 5.dp), fontSize = 20.sp, color = Xm5Colors.TextSecondary)
                }
                StudioNote(if (detail && estimate.startsWith("约")) "预计可播放$estimate" else estimate)
            }
        }
    }
}

@Composable
internal fun StudioCurve(bands: List<Int>, modifier: Modifier) {
    val accent = Xm5Colors.SonyBlue
    Canvas(modifier) {
        val inset = size.width * .04f
        val step = (size.width - 2 * inset) / 4
        fun y(i: Int) = size.height * (.5f - (bands.getOrNull(i) ?: 0).coerceIn(-10, 10) * .041f)
        val line = Path().apply {
            moveTo(0f, y(0))
            lineTo(inset, y(0))
            for (i in 1..4) {
                val mid = inset + (i - .5f) * step
                cubicTo(mid, y(i - 1), mid, y(i), inset + i * step, y(i))
            }
            lineTo(size.width, y(4))
        }
        drawLine(Xm5Colors.CardBorder, Offset(0f, center.y), Offset(size.width, center.y), 1.dp.toPx())
        drawPath(line, accent, style = Stroke(1.8.dp.toPx()))
        line.lineTo(size.width, size.height)
        line.lineTo(0f, size.height)
        line.close()
        drawPath(line, Brush.verticalGradient(listOf(accent.copy(.22f), Color.Transparent),
            startY = (0..4).minOf { y(it) }))
    }
}

// Keep Material's keyboard, accessibility and gesture handling. Only rotate the five EQ bands.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StudioSlider(value: Int, range: IntRange, label: String, enabled: Boolean = true,
                          preview: (Int) -> Unit = {}, onCommit: (Int) -> Unit) {
    var drag by remember { mutableStateOf<Int?>(null) }
    Slider(value = (drag ?: value).toFloat(), valueRange = range.first.toFloat()..range.last.toFloat(),
        modifier = Modifier.fillMaxWidth().semantics {
            contentDescription = label
            stateDescription = signed(drag ?: value)
        }, enabled = enabled,
        onValueChange = {
            val level = it.roundToInt().coerceIn(range)
            drag = level
            preview(level)
        },
        onValueChangeFinished = {
            drag?.let(onCommit)
            drag = null
        },
        thumb = {
            Box(Modifier.size(21.dp).background(Xm5Colors.Background, CircleShape)
                .border(1.dp, Xm5Colors.SonyBlue, CircleShape)
                .padding(4.dp).background(Xm5Colors.SonyBlue, CircleShape))
        },
        track = { Box(Modifier.fillMaxWidth().height(4.dp).background(Xm5Colors.CardBorder, CircleShape)) })
}

/** A vertical hit area in screen coordinates. No rotated horizontal touch target. */
@Composable
private fun BandSlider(value: Int, label: String, preview: (Int) -> Unit, commit: (Int) -> Unit) {
    val current by rememberUpdatedState(value)
    val onPreview by rememberUpdatedState(preview)
    val onCommit by rememberUpdatedState(commit)
    val fill = Xm5Colors.SonyBlue
    val track = Xm5Colors.CardBorder
    val surface = Xm5Colors.Background
    fun change(level: Int): Boolean {
        val next = level.coerceIn(-10, 10)
        if (next == current) return false
        onCommit(next)
        return true
    }
    Canvas(Modifier.width(46.dp).height(108.dp)
        .semantics {
            contentDescription = label
            stateDescription = signed(value)
            progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), -10f..10f, 19)
            setProgress { change(it.roundToInt()) }
        }
        .onKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) false
            else when (event.key) {
                Key.DirectionUp -> change(current + 1)
                Key.DirectionDown -> change(current - 1)
                else -> false
            }
        }
        .focusable()
        .pointerInput(label) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val start = current
                val center = size.height / 2f
                val step = (center - 11.dp.toPx()) / 10f
                val offset = down.position.y - (center - start * step)
                val grab = if (kotlin.math.abs(offset) <= 11.dp.toPx()) offset else 0f
                fun level(y: Float) = ((center - y + grab) / step).roundToInt().coerceIn(-10, 10)
                var next = level(down.position.y)
                onPreview(next)
                while (true) {
                    val touch = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                    if (touch == null || touch.isConsumed) {
                        onPreview(start)
                        break
                    }
                    touch.consume()
                    val moved = level(touch.position.y)
                    if (moved != next) {
                        next = moved
                        onPreview(next)
                    }
                    if (!touch.pressed) {
                        if (next != start) onCommit(next)
                        break
                    }
                }
            }
        }) {
        val inset = 11.dp.toPx()
        val thumb = Offset(center.x, center.y - value * (center.y - inset) / 10f)
        val stroke = 3.dp.toPx()
        drawLine(track, Offset(center.x, inset), Offset(center.x, size.height - inset), stroke, StrokeCap.Round)
        drawLine(fill.copy(alpha = .52f), center, thumb, stroke, StrokeCap.Round)
        drawCircle(surface, 10.dp.toPx(), thumb)
        drawCircle(fill, 10.dp.toPx(), thumb, style = Stroke(1.dp.toPx()))
        drawCircle(fill, 6.5.dp.toPx(), thumb)
    }
}

@Composable
internal fun EqualizerPanel(state: HeadphoneState, select: (EqPreset) -> Unit, update: (List<Int>, Int, Boolean) -> Unit) {
    if (!state.received(0x5600)) {
        SoundConnectCard { StudioNote("等待读取均衡器") }
        return
    }
    val library = EqLibrary.get(LocalContext.current)
    var editingId by remember { mutableStateOf<String?>(null) }
    val confirmed = library.selected(state)
    val editing = library.entries.find { it.id == editingId && it.id == library.activeId }
    val selected = editing ?: confirmed
    val local = selected.takeIf { it.builtin == null }
    val source = local?.curve ?: (state.eqBands.takeIf { it.size == 5 } ?: List(5) { 0 }) + state.clearBass
    var bands by remember(selected.id, source) { mutableStateOf(source.take(5)) }
    var bass by remember(selected.id, source) { mutableIntStateOf(source.last()) }

    // Keep the named curve visible between a drag and its (possibly delayed) hardware report.
    LaunchedEffect(editingId, confirmed.id, source, state.eqBands, state.clearBass) {
        if (editingId == confirmed.id || editingId != library.activeId) editingId = null
    }
    fun applyLocal(item: Preset) {
        library.mark(item.id)
        editingId = item.id
        update(item.curve.take(5), item.curve.last(), true)
    }
    fun commit() {
        if (local != null) {
            val revised = local.copy(curve = bands + bass)
            library.put(revised)
            applyLocal(revised)
        } else {
            update(bands, bass, false)
        }
    }
    SoundConnectCard(contentPadding = 14.dp) {
        PresetPicker(library, selected, bands + bass, select, ::applyLocal)
        if (local != null && !local.matches(state)) {
            TextButton(onClick = { applyLocal(local) }) { Text("已保存 · 耳机未确认，重新应用") }
        }
        StudioCurve(bands, Modifier.fillMaxWidth().height(48.dp))
        Row(Modifier.fillMaxWidth()) {
            listOf("400", "1k", "2.5k", "6.3k", "16k").forEachIndexed { i, frequency ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(signed(bands[i]), color = Xm5Colors.SonyBlue, fontWeight = FontWeight.Medium,
                        fontSize = 14.sp, lineHeight = 20.sp, style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"))
                    BandSlider(bands[i], frequency,
                        preview = { level -> bands = bands.toMutableList().apply { this[i] = level } }) {
                        bands = bands.toMutableList().apply { this[i] = it }
                        commit()
                    }
                    StudioNote(frequency)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Clear Bass", fontSize = 12.sp, color = Xm5Colors.TextSecondary)
            Box(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                StudioSlider(bass, -10..10, "Clear Bass", preview = { bass = it }) {
                    bass = it
                    commit()
                }
            }
            Text(signed(bass), modifier = Modifier.widthIn(min = 26.dp), fontSize = 14.sp,
                fontWeight = FontWeight.Medium, color = Xm5Colors.SonyBlue,
                textAlign = androidx.compose.ui.text.style.TextAlign.End)
        }
    }
}

@Composable
internal fun StudioHeader(title: String, status: String? = null) {
    Row(Modifier.fillMaxWidth().statusBarsPadding().height(52.dp).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = 19.sp, fontWeight = FontWeight.Normal)
        if (status != null) StudioNote(status)
    }
}

@Composable
internal fun SettingRow(title: String, value: String = "", action: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = action)
        .heightIn(min = 50.dp).padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 14.sp, color = Xm5Colors.TextPrimary)
        Spacer(Modifier.width(12.dp))
        Text(value, Modifier.weight(1f), fontSize = 12.sp, color = Xm5Colors.TextSecondary,
            textAlign = androidx.compose.ui.text.style.TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(Icons.Rounded.ChevronRight, null, Modifier.padding(start = 6.dp).size(18.dp),
            tint = Xm5Colors.TextMuted)
    }
}

@Composable
internal fun SettingFold(title: String, value: String, content: @Composable ColumnScope.() -> Unit) {
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    Column {
        SettingRow(title, if (open) "收起" else value) { open = !open }
        if (open) {
            Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
        }
    }
}

@Composable
internal fun SettingDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = Xm5Colors.Divider)
}

internal fun compactTime(ms: Long): String {
    val minutes = ms / 60_000L
    return when {
        minutes >= 60 && minutes % 60 == 0L -> "${minutes / 60} 小时"
        minutes >= 60 -> "${minutes / 60} 小时 ${minutes % 60} 分"
        minutes > 0 -> "$minutes 分钟"
        ms > 0 -> "不足 1 分钟"
        else -> "0 分钟"
    }
}
