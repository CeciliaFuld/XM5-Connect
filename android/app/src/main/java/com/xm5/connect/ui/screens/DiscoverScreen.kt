package com.xm5.connect.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.xm5.connect.data.*
import com.xm5.connect.ui.components.SoundConnectCard
import com.xm5.connect.ui.components.SubScreenTopBar
import com.xm5.connect.ui.theme.Xm5Colors
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private enum class Detail { BADGES, HISTORY }

@Composable
fun DiscoverScreen(
    snapshot: AnalyticsSnapshot,
    plays: List<MusicPlay>,
    listenerEnabled: Boolean,
    grantAccess: () -> Unit,
    onClearSampleData: () -> Unit,
    onExportListeningSummary: () -> String
) {
    val context = LocalContext.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var detail by rememberSaveable { mutableStateOf<Detail?>(null) }
    var days by rememberSaveable { mutableIntStateOf(7) }
    val today = java.time.LocalDate.now()
    val report = remember(plays, days, today) {
        val start = today.minusDays(days - 1L).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        musicReport(plays, start, System.currentTimeMillis())
    }
    val scroll = rememberLazyListState()
    BackHandler(detail != null) { detail = null }
    when (detail) {
        Detail.BADGES -> BadgeDetails(snapshot.badges) { detail = null }
        Detail.HISTORY -> HistoryDetails(snapshot, onClearSampleData) { detail = null }
        null -> Column(Modifier.fillMaxSize().background(Xm5Colors.Background)) {
            Row(Modifier.fillMaxWidth().statusBarsPadding().height(52.dp).padding(start = 20.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("兴趣探索", Modifier.weight(1f), fontSize = 19.sp)
                IconButton(onClick = {
                    val period = if (days == 1) "今天" else "近 $days 天"
                    val music = if (report.count == 0) "" else "\n\n听歌报告 · $period\n" + report.summary()
                    clipboard.setText(AnnotatedString(onExportListeningSummary() + music))
                    Toast.makeText(context, "已复制聆听报告", Toast.LENGTH_SHORT).show()
                }) { Icon(Icons.Rounded.ContentCopy, "复制聆听报告", Modifier.size(19.dp), tint = Xm5Colors.TextSecondary) }
            }
            LazyColumn(Modifier.fillMaxSize(), state = scroll, contentPadding = PaddingValues(16.dp, 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item("listening") { ListeningOverview(snapshot, days) { days = it } }
                item("music") { MusicCard(report, listenerEnabled, grantAccess) }
                item("dose") { ListeningDose(snapshot) }
                item("badges") { BadgeSummary(snapshot.badges) { detail = Detail.BADGES } }
                item("history") {
                    SoundConnectCard(onClick = { detail = Detail.HISTORY }) {
                        StudioTitle("近期使用") { detail = Detail.HISTORY }
                        if (snapshot.visits.isEmpty()) StudioNote("暂无使用记录")
                        snapshot.visits.take(3).forEach { VisitRow(it, snapshot.liveSession, false) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SongRow(song: Song, duration: Long, detail: String = song.artist) {
    val context = LocalContext.current
    val revision by AlbumArt.revision.collectAsState()
    val artwork by produceState<android.graphics.Bitmap?>(null, song, revision) {
        value = withContext(Dispatchers.IO) { AlbumArt.read(context, song) }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val art = artwork
        val size = Modifier.size(50.dp).clip(RoundedCornerShape(8.dp))
        if (art != null) Image(art.asImageBitmap(), null, size, contentScale = ContentScale.Crop)
        else Box(size.background(Xm5Colors.TextSecondary.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
            Text("♫", fontSize = 21.sp, color = Xm5Colors.TextSecondary)
        }
        Column(Modifier.weight(1f)) {
            Text(song.title, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank()) StudioNote(detail, 2)
        }
        val seconds = duration / 1000
        StudioNote(if (duration in 1..999) "不足 1 秒" else "%d:%02d".format(seconds / 60, seconds % 60))
    }
}

@Composable
private fun MusicCard(report: MusicReport, listenerEnabled: Boolean, grantAccess: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    SoundConnectCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            StudioTitleInline("听歌报告", Modifier.weight(1f))
            if (report.count > 0) TextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) "收起" else "更多", color = Xm5Colors.SonyBlue, fontSize = 12.sp)
            }
        }
        if (!listenerEnabled) {
            TextButton(onClick = grantAccess) { Text("允许通知使用权以识别手机曲目") }
        }
        if (report.count == 0) {
            StudioNote("通过 XM5 播放 QQ 音乐等应用的歌曲后，这里会显示已识别的曲目。")
        } else {
            Text("${report.count} 首 · ${usageTime(report.totalMs)}", fontSize = 18.sp)
            report.sources.forEach { (source, time) -> StudioNote("$source · " + usageTime(time)) }
            Spacer(Modifier.height(10.dp))
            report.songs.take(if (expanded) 5 else 3).forEach { (song, time) ->
                SongRow(song, time)
            }
            if (report.artists.isNotEmpty()) StudioNote("常听歌手  " + report.artists.joinToString("、") { it.first })
            if (expanded) {
                Spacer(Modifier.height(12.dp))
                StudioTitleInline("最近听过")
                val time = DateTimeFormatter.ofPattern("MM/dd HH:mm").withZone(ZoneId.systemDefault())
                for (play in report.recent) {
                    val source = if (play.source == "PC") "电脑" else "手机"
                    val stamp = time.format(Instant.ofEpochMilli(play.startMs))
                    SongRow(play.song, play.playedMs, listOf(play.song.artist, play.song.album,
                        stamp, source, play.song.player).filter { it.isNotBlank() }.joinToString(" · "))
                }
                StudioNote("仅统计播放器和 XM5 输出均已确认的曲目，与耳机回报的聆听时长可能不同。")
            }
        }
    }
}

@Composable
private fun ListeningOverview(snapshot: AnalyticsSnapshot, days: Int, select: (Int) -> Unit) {
    val now = usageClock(snapshot.liveSession?.id)
    val totals = when (days) {
        1 -> snapshot.today
        7 -> snapshot.week
        else -> snapshot.month
    }.at(snapshot.liveSession, now)
    var expanded by rememberSaveable { mutableStateOf(false) }
    SoundConnectCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            StudioTitleInline("聆听时长")
            RangeTabs(days, select)
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(compactTime(totals.playingMs), Modifier.weight(1f), fontSize = 24.sp,
                fontWeight = FontWeight.Light, lineHeight = 30.sp)
            if (days > 1) TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                Text(if (expanded) "收起" else "明细", fontSize = 12.sp, color = Xm5Colors.SonyBlue)
            }
        }
        if (days > 1) {
            val points = if (days == 7) snapshot.last7Days else snapshot.last30Days
            ListeningBars(points)
        }
        if (expanded || days == 1) {
            if (days > 1) {
                Spacer(Modifier.height(10.dp))
                StudioNote("日均 ${pointsAverage(snapshot, days)} 分钟")
            }
            StudioNote("连接 ${usageTime(totals.connectedMs)}")
            if (totals.unconfirmedMs > 0) StudioNote("播放未确认 ${usageTime(totals.unconfirmedMs)}，未计入聆听")
            for (device in totals.devices) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Text(device.name, Modifier.weight(1f), fontSize = 13.sp)
                    StudioNote(usageTime(device.millis))
                }
            }
        }
    }
}

private fun pointsAverage(snapshot: AnalyticsSnapshot, days: Int) =
    if (days == 7) snapshot.dailyAverageMinutes else snapshot.last30Days.sumOf { it.minutes } / 30

@Composable
private fun ListeningBars(points: List<DailyUsagePoint>) {
    if (points.isEmpty()) return
    val accent = Xm5Colors.SonyBlue
    val track = Xm5Colors.CardBorder
    val highest = points.maxOf { it.minutes }.coerceAtLeast(1)
    val summary = remember(points) { points.joinToString { "${it.dateLabel} ${it.minutes} 分钟" } }
    Canvas(Modifier.fillMaxWidth().height(56.dp).semantics { contentDescription = summary }) {
        val step = size.width / points.size
        val w = minOf(16.dp.toPx(), step * .60f)
        for ((index, point) in points.withIndex()) {
            val left = (index + .5f) * step - w / 2
            val radius = CornerRadius(w / 3)
            drawRoundRect(track.copy(.55f), Offset(left, 0f), Size(w, size.height), radius)
            if (point.minutes > 0) {
                val h = (size.height * point.minutes / highest).coerceAtLeast(2.dp.toPx())
                drawRoundRect(if (index == points.lastIndex) accent else accent.copy(.65f),
                    Offset(left, size.height - h), Size(w, h), radius)
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        val labels = if (points.size > 7) listOf(points.first(), points[points.size / 2], points.last()) else points
        labels.forEach { point ->
            val width = if (points.size > 7) Modifier else Modifier.weight(1f)
            Text(point.dateLabel, width, fontSize = 11.sp, color = Xm5Colors.TextSecondary,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

@Composable
private fun ListeningDose(snapshot: AnalyticsSnapshot) {
    val quota = snapshot.weeklyDosePercent.coerceAtLeast(0)
    val tint = when {
        quota < 60 -> Xm5Colors.HealthyGreen
        quota < 85 -> Xm5Colors.WarningAmber
        else -> Xm5Colors.DangerRed
    }
    var expanded by rememberSaveable { mutableStateOf(false) }
    SoundConnectCard(onClick = { expanded = !expanded }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            StudioTitleInline("安全聆听", Modifier.weight(1f))
            if (snapshot.hasVolumeData) {
                Text("$quota%", fontWeight = FontWeight.Medium, color = tint, fontSize = 18.sp)
            }
        }
        if (snapshot.hasVolumeData) {
            Spacer(Modifier.height(10.dp))
            ProgressTrack(quota / 100f, tint)
            StudioNote("近 7 天 · 估算声音暴露量")
        } else {
            StudioNote("近 7 天暂无音量记录")
        }
        if (expanded) {
            Spacer(Modifier.height(6.dp))
            StudioNote("只计算有音量记录的播放片段。${snapshot.estimateDisclaimer}")
        }
    }
}

@Composable
private fun HistoryDetails(snapshot: AnalyticsSnapshot, clearSamples: () -> Unit, back: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        SubScreenTopBar("近期使用", back) {
            if (snapshot.isSampleDataPresent) {
                TextButton(onClick = clearSamples) { Text("清空示例数据") }
            }
        }
        LazyColumn(contentPadding = PaddingValues(16.dp, 8.dp)) {
            if (snapshot.visits.isEmpty()) item { StudioNote("暂无使用记录") }
            items(snapshot.visits, key = { "${it.start}:${it.lastId}" }) { visit ->
                VisitRow(visit, snapshot.liveSession, true)
                HorizontalDivider(color = Xm5Colors.Divider)
            }
        }
    }
}

@Composable
private fun VisitRow(visit: UsageVisit, live: ListeningSessionEntity?, detailed: Boolean) {
    val current = live?.takeIf { it.id == visit.lastId }
    val now = if (current != null) usageClock(current.id) else visit.end
    val tail = (now - visit.end).coerceAtLeast(0)
    val playback = visit.playingMs + if (current?.playing == true) tail else 0L
    val unknown = visit.unknownMs + if (current != null && current.playing == null) tail else 0L
    val zone = ZoneId.systemDefault()
    val window = remember(visit.start, visit.end, current?.id, zone) {
        val from = Instant.ofEpochMilli(visit.start).atZone(zone)
        val to = Instant.ofEpochMilli(visit.end).atZone(zone)
        val full = DateTimeFormatter.ofPattern("M/d HH:mm")
        val short = DateTimeFormatter.ofPattern("HH:mm")
        val until = when {
            current != null -> "现在"
            from.toLocalDate() == to.toLocalDate() -> to.format(short)
            else -> to.format(full)
        }
        "${from.format(full)} – $until"
    }
    var expanded by rememberSaveable(visit.start) { mutableStateOf(false) }
    val toggle = if (detailed) Modifier.clickable(
        onClickLabel = if (expanded) "收起使用详情" else "展开使用详情"
    ) { expanded = !expanded } else Modifier
    Column(toggle.padding(vertical = if (detailed) 16.dp else 6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(window, Modifier.weight(1f), fontSize = 13.sp)
            val duration = if (playback > 0) "聆听 ${compactTime(playback)}" else "连接 ${compactTime(visit.connectedMs + tail)}"
            Text(duration, color = if (playback > 0) Xm5Colors.SonyBlue else Xm5Colors.TextSecondary,
                fontSize = 12.sp)
            if (detailed) {
                Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null, modifier = Modifier.padding(start = 8.dp).size(18.dp),
                    tint = Xm5Colors.TextSecondary)
            }
        }
        if (detailed && expanded) {
            val details = buildList {
                if (visit.legacy) add("旧版记录")
                else if (playback > 0) add("连接 ${compactTime(visit.connectedMs + tail)}")
                if (unknown > 0) add("播放未确认 ${compactTime(unknown)}")
                if (isEmpty()) add("未播放")
            }
            Spacer(Modifier.height(6.dp))
            StudioNote(details.joinToString(" · "))
            if (visit.sources.isNotEmpty()) StudioNote(visit.sources.joinToString("、"))
        }
    }
}

// Tick only while this item is visible. No per-second Room reads or writes.
@Composable
internal fun usageClock(liveId: String?): Long {
    val owner = LocalLifecycleOwner.current
    var now by remember(liveId) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(liveId, owner) {
        if (liveId != null) {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    now = System.currentTimeMillis()
                    delay(1000L)
                }
            }
        }
    }
    return now
}
