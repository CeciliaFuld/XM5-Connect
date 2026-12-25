package com.xm5.connect.ui.screens

import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.xm5.connect.capsule.CapsuleArt
import com.xm5.connect.capsule.DynamicCapsuleController
import com.xm5.connect.model.AmbientSoundMode
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.xm5.connect.capsule.CapsuleConfig
import com.xm5.connect.capsule.CapsuleMode
import com.xm5.connect.capsule.CapsuleUiMode
import com.xm5.connect.capsule.NativeLiveCapsuleManager
import com.xm5.connect.ui.components.SoundConnectCard
import com.xm5.connect.ui.components.SubScreenTopBar
import com.xm5.connect.ui.theme.Xm5Colors
import kotlin.math.roundToInt

@Composable
private fun CapsulePreview(native: Boolean) {
    val state by DynamicCapsuleController.headphoneState.collectAsState()
    val art = CapsuleArt.get(LocalContext.current, state.colorway)
    val ring = native && CapsuleArt.useRealmePanel && state.batteryLevel in 0..100
    val icon = if (ring) art.batteryIcon(state.batteryLevel) else art.model
    val label = when {
        state.connectionState == com.xm5.connect.model.ConnectionState.CONNECTING -> "连接中"
        !state.received(0x6617) -> "未连接"
        ring -> NativeLiveCapsuleManager.formatShortCriticalText(
            state, CapsuleUiMode.COMPACT_STATUS, hasBatteryRing = true
        )
        state.ambientSoundMode == AmbientSoundMode.NOISE_CANCELING -> "降噪"
        state.ambientSoundMode == AmbientSoundMode.AMBIENT_SOUND -> "环境声 " + state.ambientSoundLevel
        else -> "关闭"
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), horizontalArrangement = Arrangement.Center) {
        Row(Modifier.background(Color.Black, CircleShape).padding(start = 6.dp, end = 17.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Image(icon.asImageBitmap(), if (ring) "电量 ${state.batteryLevel}%" else null, Modifier.size(34.dp))
            Text(label, Modifier.padding(start = if (ring) 56.dp else 9.dp), color = Color(0xFFECE8DF),
                fontSize = 14.sp, fontWeight = FontWeight.Medium)
            if (!ring) {
                Text(if (state.batteryLevel < 0) "—" else "${state.batteryLevel}%",
                    modifier = Modifier.padding(start = 38.dp),
                    color = when (state.batteryLevel) {
                        in 0..20 -> Color(0xFFFFA090)
                        in 21..100 -> Color(0xFF7DE3A5)
                        else -> Color(0xFF909098)
                    },
                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
fun DynamicCapsuleScreen(
    config: CapsuleConfig,
    activeMode: CapsuleUiMode,
    isOverlayRunning: Boolean,
    isPromotedOngoingSupported: Boolean,
    hasPostNotificationsPermission: Boolean,
    canPostPromotedNotifications: Boolean,
    nativeCapsuleDiagnostics: String,
    canDrawOverlays: Boolean,
    isAccessibilityEnabled: Boolean,
    isIgnoringBatteryOptimizations: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectCapsuleMode: (CapsuleMode) -> Unit,
    onRequestPostNotifications: () -> Unit,
    onOpenPromotedNotificationSettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onToggleAccessibilityElevation: (Boolean) -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenBatteryOptimizationSettings: () -> Unit,
    onOpenRealmeAutoStartSettings: () -> Unit,
    onUpdateConfig: ((CapsuleConfig) -> CapsuleConfig) -> Unit,
    onPreviewConnectionPopup: () -> Unit,
    onPreviewVoiceWaveform: () -> Unit,
    onBack: () -> Unit
) {
    val isNativePrimary = config.capsuleMode == CapsuleMode.NATIVE_LIVE_UPDATE
    val status = when {
        !isNativePrimary -> if (isOverlayRunning) "悬浮窗运行中" else "兼容悬浮窗"
        !hasPostNotificationsPermission -> "需要通知权限"
        !isPromotedOngoingSupported -> "常驻通知"
        !canPostPromotedNotifications -> "待开启实况通知"
        else -> "实况通知已授权"
    }

    Column(Modifier.fillMaxSize().background(Xm5Colors.Background)) {
        SubScreenTopBar(title = "实况胶囊与流体云", onBack = onBack)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                SoundConnectCard {
                    ToggleLine("显示耳机状态", config.enabled, onToggleEnabled)
                    StudioNote(if (config.enabled) status else "已关闭")
                    if (config.enabled) {
                        CapsulePreview(isNativePrimary)
                        val requestPermission = isNativePrimary && !hasPostNotificationsPermission
                        val requestLive = isNativePrimary && isPromotedOngoingSupported && !canPostPromotedNotifications
                        val requestOverlay = !isNativePrimary && !canDrawOverlays
                        val action = when {
                            requestPermission -> onRequestPostNotifications
                            requestLive -> onOpenPromotedNotificationSettings
                            requestOverlay -> onOpenOverlaySettings
                            else -> onPreviewConnectionPopup
                        }
                        Button(onClick = action, colors = ButtonDefaults.buttonColors(containerColor = Xm5Colors.SonyBlue)) {
                            Text(when {
                                requestPermission -> "允许通知"
                                requestLive -> "开启实况通知"
                                requestOverlay -> "允许悬浮窗"
                                else -> "预览连接提醒"
                            }, color = Xm5Colors.Background)
                        }
                    }
                }
            }
            item {
                SoundConnectCard(contentPadding = 0.dp) {
                    SettingRow("通知设置", if (hasPostNotificationsPermission) "已授权" else "未授权",
                        if (hasPostNotificationsPermission) onOpenPromotedNotificationSettings else onRequestPostNotifications)
                    SettingDivider()
                    SettingFold("后台运行", if (isIgnoringBatteryOptimizations) "不受限制" else "省电限制") {
                        TextButton(onClick = onOpenBatteryOptimizationSettings) { Text("电池优化") }
                        TextButton(onClick = onOpenRealmeAutoStartSettings) { Text("自启动管理") }
                    }
                    SettingDivider()
                    SettingFold("状态预览", "连接提醒与语音播报") {
                        TextButton(onClick = onPreviewConnectionPopup) { Text("连接提醒") }
                        TextButton(onClick = onPreviewVoiceWaveform) { Text("语音播报") }
                    }
                }
            }
            item {
                SoundConnectCard(contentPadding = 0.dp) {
                    SettingFold("显示方式", if (isNativePrimary) "系统实况通知" else "兼容悬浮窗") {
                        StudioSegments(listOf(CapsuleMode.NATIVE_LIVE_UPDATE, CapsuleMode.LEGACY_OVERLAY),
                            config.capsuleMode, { if (it == CapsuleMode.NATIVE_LIVE_UPDATE) "系统通知" else "悬浮窗" },
                            onSelectCapsuleMode)
                        if (!isNativePrimary) {
                            if (!canDrawOverlays) {
                                TextButton(onClick = onOpenOverlaySettings) { Text("允许悬浮窗") }
                            }
                            GeometrySliderRow(
                                title = "水平偏移 (X)",
                                valueText = "${config.offsetXdp} dp",
                                value = config.offsetXdp.toFloat(),
                                range = -40f..40f,
                                onValueChange = { v ->
                                    onUpdateConfig { it.copy(offsetXdp = v.roundToInt().coerceIn(-40, 40)) }
                                }
                            )
                            GeometrySliderRow(
                                title = "顶部垂直偏移 (Y)",
                                valueText = "${config.offsetYdp} dp",
                                value = config.offsetYdp.toFloat(),
                                range = 0f..40f,
                                onValueChange = { v ->
                                    onUpdateConfig { it.copy(offsetYdp = v.roundToInt().coerceIn(0, 40)) }
                                }
                            )
                            GeometrySliderRow(
                                title = "收起态胶囊宽度",
                                valueText = "${config.pillWidthDp} dp",
                                value = config.pillWidthDp.toFloat(),
                                range = 120f..220f,
                                onValueChange = { v ->
                                    onUpdateConfig { it.copy(pillWidthDp = v.roundToInt().coerceIn(120, 220)) }
                                }
                            )
                            ToggleLine("无障碍置顶", config.useAccessibilityOverlay, onToggleAccessibilityElevation)
                            StudioNote("仅在悬浮窗被状态栏遮挡时启用。此服务不读取屏幕内容。")
                            if (config.useAccessibilityOverlay && !isAccessibilityEnabled) {
                                TextButton(onClick = onOpenAccessibilitySettings) { Text("无障碍设置") }
                            }
                        }
                    }
                    SettingDivider()
                    SettingFold("运行诊断", "Android ${Build.VERSION.RELEASE}") {
                        StudioNote(status)
                        if (!isNativePrimary && isOverlayRunning) StudioNote("当前形态 · ${activeMode.name}")
                        if (nativeCapsuleDiagnostics.isNotBlank()) StudioNote(nativeCapsuleDiagnostics)
                    }
                }
            }
        }
    }
}

@Composable
private fun GeometrySliderRow(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = Xm5Colors.TextPrimary)
            Text(valueText, style = MaterialTheme.typography.labelLarge, color = Xm5Colors.SonyBlue)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = Xm5Colors.SonyBlue,
                activeTrackColor = Xm5Colors.SonyBlue,
                inactiveTrackColor = Xm5Colors.InactiveCircle
            )
        )
    }
}
