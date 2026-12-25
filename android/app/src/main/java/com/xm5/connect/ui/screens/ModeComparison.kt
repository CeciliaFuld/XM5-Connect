package com.xm5.connect.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xm5.connect.data.BatteryAnalysis
import com.xm5.connect.data.ModeHistory
import com.xm5.connect.data.usageTime
import com.xm5.connect.ui.components.SoundConnectCard
import com.xm5.connect.ui.theme.Xm5Colors

@Composable
internal fun BatteryTabs(selected: Int, select: (Int) -> Unit) {
    val labels = listOf("续航预测", "模式对比", "长期趋势")
    StudioSegments(labels.indices.toList(), selected, { labels[it] }, select)
}

@Composable
internal fun BatteryChoice(label: String, choices: List<String>, select: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.clickable(enabled = choices.size > 1, role = Role.Button) { open = true }
            .heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = Xm5Colors.SonyBlue, fontSize = 13.sp)
            if (choices.size > 1) {
                Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp), tint = Xm5Colors.SonyBlue)
            }
        }
        StudioMenu(open, { open = false }) {
            for (choice in choices) {
                DropdownMenuItem(
                    text = { Text(choice, fontSize = 14.sp) },
                    trailingIcon = {
                        if (choice == label) Icon(Icons.Rounded.Check, "已选", Modifier.size(18.dp),
                            tint = Xm5Colors.SonyBlue)
                    },
                    onClick = { open = false; select(choice) }
                )
            }
        }
    }
}

@Composable
internal fun ModeComparison(data: BatteryAnalysis?) {
    val modes = data?.modes.orEmpty().filter { it.recent.recordedMs > 0 }
        .sortedWith(compareByDescending<ModeHistory> { it.name == data?.mode }
            .thenByDescending { it.recent.validMs })
    SoundConnectCard {
        val codecs = modes.map { it.name.substringAfterLast(" · ") }.distinct()
        var filter by rememberSaveable { mutableStateOf("全部") }
        val selected = filter.takeIf { codecs.size > 1 && it in codecs } ?: "全部"
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            StudioTitleInline("近 30 天模式耗电", Modifier.weight(1f))
            if (codecs.size > 1) BatteryChoice(selected, listOf("全部") + codecs) { filter = it }
        }
        if (modes.isEmpty()) {
            StudioNote("暂无模式记录")
            return@SoundConnectCard
        }
        val visible = modes.filter { selected == "全部" || it.name.endsWith(" · $selected") }
        val reference = modes.find { it.name == data?.mode }
        val highest = visible.mapNotNull { it.recent.hourlyRate }.maxOrNull()
        val level = data?.liveLevel?.takeUnless { data.charging }
        var expanded by rememberSaveable { mutableStateOf<String?>(null) }
        for (mode in visible) {
            val period = mode.recent
            val rate = period.hourlyRate
            val current = mode.name == data?.mode
            val open = expanded == mode.name
            val color = if (current) Xm5Colors.SonyBlue else Xm5Colors.TextSecondary
            Column(Modifier.fillMaxWidth().clickable(
                onClickLabel = if (open) "收起耗电详情" else "查看耗电详情"
            ) { expanded = if (open) null else mode.name }.padding(vertical = 13.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(mode.name, Modifier.weight(1f), fontSize = 14.sp)
                    if (current) Text("当前", Modifier.padding(end = 10.dp),
                        color = Xm5Colors.SonyBlue, fontSize = 11.sp)
                    Text(if (rate == null) "样本不足" else "%.1f%% / 小时".format(rate),
                        color = if (rate == null) Xm5Colors.TextSecondary else Xm5Colors.TextPrimary,
                        fontSize = 13.sp)
                    Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        null, Modifier.padding(start = 6.dp).size(17.dp), tint = Xm5Colors.TextMuted)
                }
                if (rate != null && highest != null) {
                    Spacer(Modifier.height(8.dp))
                    ProgressTrack((rate / highest).toFloat(), color)
                    val delta = if (current || reference == null) null else period.rateChangeFrom(reference.recent)
                    val details = buildList {
                        if (level != null) add("剩余 $level% 可用${hoursText(level / rate)}")
                        if (delta != null) add("比当前耗电 %+.1f%%".format(delta))
                    }
                    if (details.isNotEmpty()) StudioNote(details.joinToString(" · "))
                }
                if (open) {
                    StudioNote("记录 ${usageTime(period.recordedMs)} · 有效 ${usageTime(period.validMs)}")
                    StudioNote("有效下降 ${period.drop} 个百分点")
                }
            }
            HorizontalDivider(color = Xm5Colors.Divider)
        }
        Spacer(Modifier.height(8.dp))
        StudioNote("每种模式需有效使用 30 分钟，耗电至少 3%。切换模式或编码的时段除外。")
    }
}
