package com.xm5.connect.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xm5.connect.model.LogDirection
import com.xm5.connect.model.ProtocolLogEntry
import com.xm5.connect.ui.components.StatusPill
import com.xm5.connect.ui.components.SubScreenTopBar
import com.xm5.connect.ui.model.labelZh
import com.xm5.connect.ui.theme.Xm5Colors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class ProtocolFilter(val labelZh: String) {
    ALL("全部"),
    TX("TX 发送"),
    RX("RX 接收"),
    BLOCKED("拦截/异常")
}

@Composable
fun ProtocolInspectorScreen(
    logs: List<ProtocolLogEntry>,
    onExportDiagnosticsReport: () -> String,
    onClearLogs: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var selectedFilter by remember { mutableStateOf(ProtocolFilter.ALL) }
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()) }

    val filtered = remember(logs, selectedFilter) {
        logs.asReversed().filter { entry ->
            when (selectedFilter) {
                ProtocolFilter.ALL -> true
                ProtocolFilter.TX -> entry.direction == LogDirection.TX
                ProtocolFilter.RX -> entry.direction == LogDirection.RX
                ProtocolFilter.BLOCKED -> entry.direction == LogDirection.BLOCKED ||
                    entry.direction == LogDirection.ERROR ||
                    entry.blockedByWhitelist
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Xm5Colors.Background)
    ) {
        SubScreenTopBar(
            title = "只读协议调试台",
            onBack = onBack,
            actions = {
                IconButton(
                    onClick = {
                        val report = onExportDiagnosticsReport()
                        clipboard.setText(AnnotatedString(report))
                        Toast.makeText(context, "已复制 V2 协议诊断报告", Toast.LENGTH_SHORT).show()
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "复制诊断报告",
                        tint = Xm5Colors.SonyBlue
                    )
                }
                IconButton(onClick = onClearLogs) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "清空日志",
                        tint = Xm5Colors.TextSecondary
                    )
                }
            }
        )

        // Read-only safety notice + filter chips
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Xm5Colors.BarSurface)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Security,
                    contentDescription = null,
                    tint = Xm5Colors.HealthyGreen,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "只读抓包日志：所有出站指令均经过安全白名单校验，禁止盲发原始帧",
                    style = MaterialTheme.typography.labelSmall,
                    color = Xm5Colors.TextSecondary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ProtocolFilter.entries.forEach { filter ->
                    val selected = selectedFilter == filter
                    FilterChip(
                        selected = selected,
                        onClick = { selectedFilter = filter },
                        label = { Text(filter.labelZh) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Xm5Colors.SonyBlue,
                            selectedLabelColor = Xm5Colors.Background,
                            containerColor = Xm5Colors.InactiveCircle,
                            labelColor = Xm5Colors.TextSecondary
                        ),
                        border = null
                    )
                }
            }

            OutlinedButton(
                onClick = {
                    val report = onExportDiagnosticsReport()
                    clipboard.setText(AnnotatedString(report))
                    Toast.makeText(context, "已复制 V2 协议诊断报告", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, Xm5Colors.SonyBlue.copy(alpha = 0.5f))
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    tint = Xm5Colors.SonyBlue,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("复制诊断报告（含固件、编码与最近 50 帧）", color = Xm5Colors.SonyBlue)
            }
        }

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "当前筛选条件下暂无协议帧日志",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Xm5Colors.TextSecondary
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filtered, key = { it.id }) { entry ->
                    val dirColor = when (entry.direction) {
                        LogDirection.TX -> Xm5Colors.SonyBlue
                        LogDirection.RX -> Xm5Colors.HealthyGreen
                        LogDirection.INFO -> Xm5Colors.TextSecondary
                        LogDirection.BLOCKED -> Xm5Colors.WarningAmber
                        LogDirection.ERROR -> Xm5Colors.DangerRed
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Xm5Colors.CardSurface,
                        border = BorderStroke(
                            1.dp,
                            if (entry.blockedByWhitelist) Xm5Colors.WarningAmber.copy(alpha = 0.6f) else Xm5Colors.CardBorder
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    StatusPill(text = entry.direction.name, accentColor = dirColor)
                                    Text(
                                        text = entry.commandName,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = Xm5Colors.TextPrimary
                                    )
                                }
                                Text(
                                    text = timeFormat.format(Date(entry.timestampMs)),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace
                                    ),
                                    color = Xm5Colors.TextMuted
                                )
                            }

                            if (entry.summary.isNotBlank()) {
                                Text(
                                    text = "${entry.frameType} · ${entry.summary}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Xm5Colors.TextSecondary
                                )
                            }

                            if (entry.rawHex.isNotBlank()) {
                                HorizontalDivider(color = Xm5Colors.Divider)
                                Text(
                                    text = entry.rawHex,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        lineHeight = 16.sp
                                    ),
                                    color = Xm5Colors.TextPrimary.copy(alpha = 0.9f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
