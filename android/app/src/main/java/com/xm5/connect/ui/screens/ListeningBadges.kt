package com.xm5.connect.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xm5.connect.data.BadgeItem
import com.xm5.connect.ui.components.SoundConnectCard
import com.xm5.connect.ui.components.SubScreenTopBar
import com.xm5.connect.ui.theme.Xm5Colors

@Composable
internal fun BadgeSummary(badges: List<BadgeItem>, open: () -> Unit) {
    val unlocked = badges.count { it.unlocked }
    val ongoing = badges.count { !it.unlocked && it.progress > 0f }
    val next = badges.filterNot { it.unlocked }.maxByOrNull { it.progress }
    SoundConnectCard(onClick = open) {
        StudioTitle("本地徽章", open)
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth()) {
            Medal("已获得", unlocked, Color(0xFFEAC581))
            Medal("进行中", ongoing, Color(0xFFC3CAD7))
            Medal("未开始", badges.size - unlocked - ongoing, Color(0xFFC28D6C))
        }
        Spacer(Modifier.height(14.dp))
        if (next != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("下一枚 · ${next.title}", Modifier.weight(1f), fontSize = 13.sp)
                Text("${next.progressPercent}%", color = Xm5Colors.SonyBlue, fontSize = 12.sp)
            }
            Spacer(Modifier.height(7.dp))
            ProgressTrack(next.progress)
        } else if (badges.isNotEmpty()) {
            StudioNote("已获得全部 ${badges.size} 枚徽章")
        }
    }
}

@Composable
private fun RowScope.Medal(label: String, count: Int, metal: Color) {
    Column(Modifier.weight(1f).clearAndSetSemantics { contentDescription = "$label $count 枚" },
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(68.dp, 76.dp)) {
            Canvas(Modifier.fillMaxSize()) {
                val r = size.width * .445f
                val c = Offset(center.x, r + 1.dp.toPx())
                val shine = Brush.linearGradient(listOf(metal.copy(.56f), lerp(metal, Color.White, .46f),
                    metal, metal.copy(.6f), metal))
                for (side in listOf(-1f, 1f)) {
                    fun point(x: Float, y: Float) = Offset(c.x + side * x * r, c.y + y * r)
                    val ribbon = Path().apply {
                        moveTo(point(.04f, .68f).x, point(.04f, .68f).y)
                        for (p in listOf(point(.54f, .57f), point(.86f, 1.23f),
                            point(.56f, 1.16f), point(.39f, 1.38f))) lineTo(p.x, p.y)
                        close()
                    }
                    drawPath(ribbon, metal.copy(.44f))
                    drawLine(metal.copy(.55f), point(.41f, .81f), point(.60f, 1.18f), .8.dp.toPx())
                }
                drawCircle(Color(0xFF19191C), r, c)
                drawCircle(shine, r, c, style = Stroke(2.2.dp.toPx()))
                drawCircle(metal.copy(.62f), r - 4.dp.toPx(), c, style = Stroke(.9.dp.toPx()))
                for (i in -1..1) {
                    val y = if (i == 0) .56f else .50f
                    drawCircle(metal, if (i == 0) 1.6.dp.toPx() else 1.dp.toPx(), c + Offset(i * r * .24f, y * r))
                }
            }
            Text(count.toString(), Modifier.align(Alignment.TopCenter).padding(top = 12.dp),
                color = metal, fontWeight = FontWeight.Medium, fontSize = 23.sp, lineHeight = 30.sp)
        }
        Text(label, fontSize = 12.sp, color = Xm5Colors.TextSecondary)
    }
}

@Composable
internal fun BadgeDetails(badges: List<BadgeItem>, back: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        SubScreenTopBar("本地徽章", back)
        LazyColumn(contentPadding = PaddingValues(16.dp, 8.dp)) {
            item {
                SoundConnectCard(contentPadding = 0.dp) {
                    badges.forEachIndexed { index, badge ->
                        if (index > 0) SettingDivider()
                        BadgeRow(badge)
                    }
                }
            }
        }
    }
}

@Composable
private fun BadgeRow(badge: BadgeItem) {
    val tint = when {
        badge.unlocked -> Color(0xFFEAC581)
        badge.progress > 0f -> Xm5Colors.SonyBlue
        else -> Xm5Colors.TextMuted
    }
    val icon = when (badge.id) {
        "quiet_walker" -> Icons.Rounded.Headphones
        "ear_guard" -> Icons.Rounded.Shield
        "streak_7" -> Icons.Rounded.CalendarMonth
        "ldac_audiophile" -> Icons.Rounded.GraphicEq
        "multipoint_master" -> Icons.Rounded.Devices
        else -> Icons.Rounded.Explore
    }
    Row(Modifier.padding(horizontal = 16.dp, vertical = 15.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                drawCircle(tint.copy(.08f))
                drawCircle(tint, size.width / 2 - 1.dp.toPx(), style = Stroke(1.6.dp.toPx()))
                drawCircle(tint.copy(.5f), size.width / 2 - 4.dp.toPx(), style = Stroke(.7.dp.toPx()))
            }
            Icon(icon, null, Modifier.size(21.dp), tint = tint)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(badge.title, Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(if (badge.unlocked) "已获得" else "${badge.progressPercent}%", fontSize = 12.sp, color = tint)
            }
            Spacer(Modifier.height(8.dp))
            ProgressTrack(badge.progress, tint)
            StudioNote(badge.subtitle)
        }
    }
}

@Composable
internal fun ProgressTrack(progress: Float, tint: Color = Xm5Colors.SonyBlue) {
    LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth().height(5.dp), color = tint,
        trackColor = Xm5Colors.InactiveCircle, strokeCap = StrokeCap.Round,
        gapSize = 0.dp, drawStopIndicator = {})
}
