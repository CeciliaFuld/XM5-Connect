package com.xm5.connect.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.xm5.connect.data.BatteryAnalysis
import com.xm5.connect.data.usageTime
import com.xm5.connect.data.ListeningSessionEntity
import com.xm5.connect.ui.components.SoundConnectCard
import com.xm5.connect.ui.theme.Xm5Colors
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

internal fun hoursText(hours: Double?): String {
    if (hours == null) return "数据积累中"
    if (hours == 0.0) return "0 分钟"
    val minutes = (hours * 60).roundToInt()
    return when {
        minutes < 1 -> "不足 1 分钟"
        minutes < 60 -> "约 $minutes 分钟"
        else -> "约 ${minutes / 60} 小时 ${minutes % 60} 分"
    }
}

@Composable
private fun EstimateLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Xm5Colors.TextSecondary)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
            color = Xm5Colors.TextPrimary)
    }
}

@Composable
internal fun BatteryForecast(
    data: BatteryAnalysis?,
    live: ListeningSessionEntity?,
    threshold: Int,
    onThreshold: (Int) -> Unit
) {
    var percent by remember(threshold) { mutableIntStateOf(threshold) }
    SoundConnectCard {
        EstimateLine("近 30 天平均耗电", data?.hourlyRate?.let { "%.1f%% / 小时".format(it) } ?: "数据积累中")
        if (data?.hourlyRate == null) {
            val tail = if (live != null && live.charging == false && live.batteryLevel != null) {
                (usageClock(live.id) - live.endTimeMs).coerceAtLeast(0L)
            } else 0L
            Text("已记录 ${usageTime((data?.observedMs ?: 0L) + tail)}，耗电 ${data?.drop ?: 0}%。满 30 分钟且耗电 ≥ 3% 后开始估算。",
                style = MaterialTheme.typography.bodySmall, color = Xm5Colors.TextSecondary)
        }
        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = Xm5Colors.Divider)
        Spacer(Modifier.height(8.dp))
        val unavailable = when {
            data?.liveLevel == null -> "等待耳机电量"
            data.charging -> "充电中"
            else -> null
        }
        EstimateLine(data?.mode ?: "当前模式", unavailable ?: hoursText(data?.modeHours))
        EstimateLine("日常习惯", unavailable ?: hoursText(data?.remainingHours))
        val date = data?.chargeDate(threshold)
        val estimate = when {
            unavailable != null -> unavailable
            date == null -> "数据积累中"
            date == data.today -> "已达到阈值"
            else -> "约 " + date.format(DateTimeFormatter.ofPattern("M 月 d 日"))
        }
        EstimateLine("预计充电日期", estimate)
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("充电阈值", Modifier.weight(1f), color = Xm5Colors.TextPrimary)
            Text("$percent%", color = Xm5Colors.SonyBlue, fontWeight = FontWeight.Bold)
        }
        StudioSlider(percent, 0..100, "充电阈值", preview = { percent = it }, onCommit = onThreshold)
        if (unavailable == null && date == null && data?.dailyHours == null) {
            Text("预计日期需 3 天、累计 3 小时的历史记录。",
                style = MaterialTheme.typography.bodySmall, color = Xm5Colors.TextSecondary)
            Spacer(Modifier.height(6.dp))
        }
        StudioNote("阈值只影响预计充电日期")
    }
}
