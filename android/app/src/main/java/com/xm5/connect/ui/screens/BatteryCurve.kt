package com.xm5.connect.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xm5.connect.data.BatteryAnalysis
import com.xm5.connect.ui.components.SoundConnectCard
import com.xm5.connect.ui.theme.Xm5Colors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun RangeTabs(days: Int, select: (Int) -> Unit) {
    Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (n in listOf(1, 7, 30)) {
            val active = n == days
            Box(Modifier.clip(CircleShape)
                .background(if (active) Xm5Colors.SonyBlueSoft else Color.Transparent)
                .selectable(active, role = Role.Tab) { select(n) }
                .widthIn(min = 44.dp).heightIn(min = 34.dp).padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center) {
                Text(if (n == 1) "今天" else "$n 天", fontSize = 12.sp,
                    color = if (active) Xm5Colors.SonyBlue else Xm5Colors.TextSecondary)
            }
        }
    }
}

@Composable
internal fun BatteryCurve(data: BatteryAnalysis?) {
    var days by rememberSaveable { mutableIntStateOf(7) }
    val zone = ZoneId.systemDefault()
    val cutoff = data?.today?.minusDays(days - 1L)?.atStartOfDay(zone)?.toInstant()?.toEpochMilli()
    val segments = remember(data?.spans, cutoff) {
        if (data == null || cutoff == null) emptyList() else batteryLine(data.spans, cutoff)
    }
    SoundConnectCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            StudioTitleInline("电量变化")
            RangeTabs(days) { days = it }
        }
        Spacer(Modifier.height(12.dp))
        if (segments.isEmpty()) {
            val sample = data?.spans?.lastOrNull { it.end >= (cutoff ?: Long.MAX_VALUE) }
            StudioNote(if (sample == null) "这段时间还没有电量记录" else "已记录 ${sample.endLevel}%，等待下一次采样")
            return@SoundConnectCard
        }
        val first = segments.first().from
        val last = segments.last().to
        val low = minOf(first.level, segments.minOf { it.to.level }) / 10 * 10
        val high = ((maxOf(first.level, segments.maxOf { it.to.level }) + 9) / 10 * 10)
            .coerceAtLeast((low + 20).coerceAtMost(100))
        val bottom = low.coerceAtMost(high - 20)
        val hasGaps = segments.any { it.gap }
        val accent = Xm5Colors.SonyBlue
        val guide = Xm5Colors.CardBorder
        Row(Modifier.fillMaxWidth().height(114.dp)) {
            Column(Modifier.fillMaxHeight().padding(end = 10.dp), verticalArrangement = Arrangement.SpaceBetween) {
                for (level in listOf(high, (high + bottom) / 2, bottom)) {
                    Text("$level%", fontSize = 11.sp, lineHeight = 16.sp, color = Xm5Colors.TextSecondary)
                }
            }
            val summary = "起始 ${first.level}%，结束 ${last.level}%" + if (hasGaps) "，包含断连区间" else ""
            Canvas(Modifier.weight(1f).fillMaxHeight().padding(vertical = 8.dp, horizontal = 4.dp)
                .semantics { contentDescription = summary }) {
                fun x(time: Long) = (time - first.time).toFloat() / (last.time - first.time) * size.width
                fun y(level: Float) = (high - level) / (high - bottom) * size.height
                for (i in 0..2) {
                    val h = i * size.height / 2f
                    drawLine(guide, Offset(0f, h), Offset(size.width, h), .7.dp.toPx())
                }
                val line = Path()
                val measured = Path()
                line.moveTo(0f, y(first.level.toFloat()))
                measured.moveTo(0f, y(first.level.toFloat()))
                for (segment in segments) {
                    val left = x(segment.from.time)
                    val right = x(segment.to.time)
                    val dx = (right - left) / 3f
                    val end = y(segment.to.level.toFloat())
                    fun Path.connect() = cubicTo(left + dx, y(segment.control1),
                        right - dx, y(segment.control2), right, end)
                    line.connect()
                    if (segment.gap) measured.moveTo(right, end) else measured.connect()
                }
                val stroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
                drawPath(line, accent.copy(alpha = .45f), style = stroke)
                drawPath(measured, accent, style = stroke)
                line.lineTo(size.width, size.height)
                line.lineTo(0f, size.height)
                line.close()
                drawPath(line, Brush.verticalGradient(listOf(accent.copy(.15f), Color.Transparent)))
                drawCircle(accent, 3.dp.toPx(), Offset(size.width, y(last.level.toFloat())))
            }
        }
        val formatter = DateTimeFormatter.ofPattern(if (days == 1) "HH:mm" else "M/d HH:mm").withZone(zone)
        Row(Modifier.fillMaxWidth().padding(top = 3.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            for (stamp in listOf(first.time, last.time)) {
                Text(formatter.format(Instant.ofEpochMilli(stamp)), fontSize = 11.sp, color = Xm5Colors.TextSecondary)
            }
        }
        if (hasGaps) StudioNote("浅线连接断连前后的读数")
    }
}
