package com.xm5.connect.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xm5.connect.data.HOUR_MS
import com.xm5.connect.data.BatteryAnalysis
import com.xm5.connect.data.usageTime
import com.xm5.connect.ui.components.SoundConnectCard
import com.xm5.connect.ui.theme.Xm5Colors
import java.time.format.DateTimeFormatter

@Composable
internal fun BatteryTrend(data: BatteryAnalysis?) {
    val modes = data?.modes.orEmpty()
    SoundConnectCard {
        if (modes.isEmpty()) {
            StudioTitle("满电续航趋势")
            StudioNote("暂无模式记录")
            return@SoundConnectCard
        }
        var selected by rememberSaveable { mutableStateOf(data?.mode) }
        val mode = modes.find { it.name == selected } ?: modes.maxBy { it.recent.recordedMs }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            StudioTitleInline("满电续航趋势", Modifier.weight(1f))
            BatteryChoice(mode.name, modes.map { it.name }) { selected = it }
        }
        val windows = mode.periods
        val maxHours = windows.mapNotNull { it.fullHours }.maxOrNull()
        // With no eligible month yet, show the observed coverage rather
        // than six empty bars. Earlier recorded periods remain selectable.
        if (maxHours == null) {
            val covered = windows.filter { it.recordedMs > 0 }.ifEmpty { listOf(mode.recent) }
            val dates = DateTimeFormatter.ofPattern("M/d")
            val periods = covered.associateBy { "${dates.format(it.start)} – ${dates.format(it.end)}" }
            var range by rememberSaveable(mode.name) { mutableStateOf<String?>(null) }
            val current = range?.takeIf { it in periods } ?: periods.keys.last()
            val period = periods.getValue(current)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("样本积累中", Modifier.weight(1f), fontSize = 13.sp, color = Xm5Colors.TextSecondary)
                BatteryChoice(current, periods.keys.toList()) { range = it }
            }
            Requirement("有效天数", "${period.days} 天", "3 天", period.days / 3f)
            Requirement("使用时长", compactTime(period.validMs), "6 小时", period.validMs / (6f * HOUR_MS))
            Requirement("耗电量", "${period.drop}%", "15%", period.drop / 15f)
            Spacer(Modifier.height(12.dp))
            StudioNote("每 30 天统计一次，三项达标后显示满电续航估算。")
            return@SoundConnectCard
        }
        StudioNote("近 180 天 · 每 30 天一期 · 单位为小时")
        val date = DateTimeFormatter.ofPattern("M/d")
        var index by rememberSaveable(mode.name) { mutableIntStateOf(windows.lastIndex) }
        val period = windows[index]
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            for ((i, window) in windows.withIndex()) {
                val chosen = index == i
                val hours = window.fullHours
                val color = if (chosen) Xm5Colors.SonyBlue else Xm5Colors.TextSecondary
                Column(Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                    .background(if (chosen) Xm5Colors.SonyBlueSoft else Color.Transparent)
                    .selectable(chosen, role = Role.RadioButton) { index = i }
                    .padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (hours == null) "—" else "%.1f".format(hours),
                        style = MaterialTheme.typography.labelSmall, color = color)
                    Box(Modifier.height(84.dp).padding(vertical = 5.dp),
                        contentAlignment = Alignment.BottomCenter) {
                        val height = if (hours == null) 2.dp
                            else (74 * hours / maxHours).dp
                        Box(Modifier.width(20.dp).height(height).clip(RoundedCornerShape(3.dp))
                            .background(if (hours == null) Xm5Colors.InactiveCircle else color))
                    }
                    Text(date.format(window.start), style = MaterialTheme.typography.labelSmall, color = color)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        val range = DateTimeFormatter.ofPattern("yyyy/M/d")
        Text("${range.format(period.start)} – ${range.format(period.end)}",
            style = MaterialTheme.typography.bodyMedium, color = Xm5Colors.TextSecondary)
        val previous = windows.getOrNull(index - 1)
        val change = previous?.let { period.changeFrom(it) }
        val headline = when {
            period.recordedMs == 0L -> "本期没有记录"
            period.fullHours == null -> "本期样本不足"
            else -> "满电约 %.1f 小时".format(period.fullHours)
        }
        Text(headline, fontSize = 18.sp,
            fontWeight = FontWeight.Medium, color = Xm5Colors.TextPrimary)
        if (change != null) {
            Text("比上期 %+.1f%%".format(change), color = Xm5Colors.SonyBlue)
        } else if (previous?.fullHours != null && period.fullHours != null) {
            Text("播放状态记录不足或播放占比差异较大，暂不比较变化幅度。",
                color = Xm5Colors.TextSecondary, style = MaterialTheme.typography.bodySmall)
        }
        if (period.recordedMs > 0L) {
            Text("有效记录 ${period.days} 天 · ${usageTime(period.validMs)}",
                style = MaterialTheme.typography.bodySmall, color = Xm5Colors.TextSecondary)
            val share = period.playbackShare?.let { "  ·  播放占比 %.0f%%".format(it * 100) }.orEmpty()
            Text("有效下降 ${period.drop} 个百分点$share", style = MaterialTheme.typography.bodySmall,
                color = Xm5Colors.TextSecondary)
        }
        Spacer(Modifier.height(12.dp))
        Text("每期需记录 3 天、6 小时且耗电至少 15%。音量和习惯也会影响续航。",
            color = Xm5Colors.TextSecondary, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Requirement(label: String, value: String, goal: String, ratio: Float) {
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 13.sp)
        Text(value, color = Xm5Colors.SonyBlue, fontSize = 13.sp)
        Text(if (ratio >= 1f) "  达标" else " / $goal", color = Xm5Colors.TextSecondary, fontSize = 12.sp)
    }
    Spacer(Modifier.height(6.dp))
    ProgressTrack(ratio)
}
