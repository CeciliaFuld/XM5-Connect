package com.xm5.connect.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xm5.connect.data.AnalyticsSnapshot
import com.xm5.connect.model.*
import com.xm5.connect.ui.components.*
import com.xm5.connect.ui.media.SoundPressureRisk
import com.xm5.connect.ui.media.SystemMediaState
import com.xm5.connect.ui.model.labelText
import com.xm5.connect.ui.model.labelZh
import com.xm5.connect.ui.theme.Xm5Colors

@Composable
fun MyDeviceScreen(
    snapshot: AnalyticsSnapshot,
    threshold: Int,
    onThreshold: (Int) -> Unit,
    onUpdateAmbient: (AmbientSoundMode, Int, Boolean) -> Unit,
    onSelectPreset: (EqPreset) -> Unit,
    onUpdateCustomEq: (List<Int>, Int, Boolean) -> Unit,
    onOpenLdac: () -> Unit,
    state: HeadphoneState,
    mediaState: SystemMediaState,
    shortcutOrder: List<ShortcutCardId>,
    hiddenShortcuts: Set<ShortcutCardId>,
    hasBluetoothPermission: Boolean,
    onOpenMenu: () -> Unit,
    onPowerOffClick: () -> Unit,
    onOpenGuide: () -> Unit,
    onToggleOperationMode: () -> Unit,
    onOpenDevicePicker: () -> Unit,
    onOpenColorwayPicker: () -> Unit,
    onRequestBluetoothPermission: () -> Unit,
    onQuickConnectReal: () -> Unit,
    onOpenAllSettings: () -> Unit,
    onAmbientModeChange: (AmbientSoundMode) -> Unit,
    onToggleAdaptivePreview: (Boolean) -> Unit,
    onSwitchAudioDevice: (String) -> Unit,
    onTogglePlaybackLock: (String) -> Unit,
    onToggleSpeakToChat: (Boolean) -> Unit,
    onOpenSpeakToChatDetail: () -> Unit,
    onConnectionQualityChange: (ConnectionQualityMode) -> Unit,
    onPreviousMedia: () -> Unit,
    onPlayPauseMedia: () -> Unit,
    onNextMedia: () -> Unit,
    onVolumePercentChange: (Int) -> Unit,
    voiceAnnouncementEnabled: Boolean,
    onToggleVoiceAnnouncement: (Boolean) -> Unit,
    onOpenVoiceSettings: () -> Unit,
    dynamicCapsuleEnabled: Boolean,
    onToggleDynamicCapsule: (Boolean) -> Unit,
    onOpenDynamicCapsuleSettings: () -> Unit,
    onOpenEditShortcuts: () -> Unit
) {
    val online = state.operationMode == OperationMode.DEMO || state.connectionState == ConnectionState.CONNECTED
    val connecting = state.connectionState == ConnectionState.CONNECTING ||
        state.connectionState == ConnectionState.SCANNING
    var page by rememberSaveable(online) { mutableStateOf(Shot.HERO) }
    var menuOpen by remember { mutableStateOf(false) }
    val home = page == Shot.HERO
    BackHandler(!home) { page = Shot.HERO }
    val cards = shortcutOrder.filter { it !in hiddenShortcuts && (online ||
        it == ShortcutCardId.VOICE_ANNOUNCEMENT || it == ShortcutCardId.DYNAMIC_CAPSULE ||
        it == ShortcutCardId.MEDIA_PLAYER) }
    val scroll = rememberLazyListState()

    BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding()) {
        // Keep one SurfaceView at the same size while changing shots. Resizing its
        // swap chain on every animation frame is expensive on high-density displays.
        val stageHeight = minOf(234.dp, maxWidth * .69f, (maxHeight - 403.dp).coerceAtLeast(0.dp))
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 58.dp)
                .padding(start = if (home) 20.dp else 4.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (home) {
                    val source = when {
                        state.operationMode == OperationMode.DEMO -> "模拟模式"
                        mediaState.activeSource == "PC" -> "电脑播放"
                        mediaState.activeSource == "PHONE" -> "手机播放"
                        else -> null
                    }
                    val status = if (online && source != null) "已连接 · $source" else state.connectionState.labelZh()
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = if (online || connecting) onOpenMenu else onQuickConnectReal)
                        .padding(vertical = 5.dp)) {
                        Text(state.deviceName, fontSize = 18.sp, lineHeight = 23.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(6.dp).background(if (online) Xm5Colors.HealthyGreen
                                else Xm5Colors.TextMuted, CircleShape))
                            Spacer(Modifier.width(6.dp))
                            Text(status, fontSize = 11.sp, lineHeight = 17.sp, color = Xm5Colors.TextSecondary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (online) {
                        Text(state.linkLabel, Modifier.clip(CircleShape)
                            .clickable(onClickLabel = "LDAC 设置", onClick = onOpenLdac)
                            .padding(horizontal = 10.dp, vertical = 12.dp),
                            fontSize = 12.sp, fontWeight = FontWeight.Medium,
                            color = if (state.linkCodec == AudioCodec.LDAC) Xm5Colors.SonyBlue else Xm5Colors.TextSecondary)
                    }
                } else {
                    IconButton(onClick = { page = Shot.HERO }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = Xm5Colors.TextSecondary)
                    }
                    val title = when (page) {
                        Shot.HERO -> state.deviceName
                        Shot.EQ -> "均衡器"
                        Shot.NC -> "环境声音控制"
                        Shot.BATTERY -> "电池"
                    }
                    Text(title, Modifier.weight(1f), fontSize = 19.sp, fontWeight = FontWeight.Normal,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (home && online && state.batteryLevel in 0..100) {
                    Surface(onClick = { page = Shot.BATTERY }, shape = CircleShape,
                        color = Xm5Colors.CardSurface, border = BorderStroke(1.dp, Xm5Colors.CardBorder)) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            val tint = if (state.batteryLevel <= 20) Xm5Colors.DangerRed else Xm5Colors.TextSecondary
                            Icon(if (state.isCharging) Icons.Rounded.BatteryChargingFull else Icons.Rounded.BatteryFull,
                                "电池", Modifier.size(14.dp), tint = tint)
                            Text(" ${state.batteryLevel}%", color = tint, fontSize = 12.sp, lineHeight = 16.sp)
                        }
                    }
                }
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Rounded.MoreVert, "更多选项", tint = Xm5Colors.TextSecondary)
                    }
                    StudioMenu(menuOpen, { menuOpen = false }) {
                        fun runAction(action: () -> Unit) {
                            menuOpen = false
                            action()
                        }
                        if (online) {
                            StudioAction(Icons.Rounded.Tune, "所有设备设置") { runAction(onOpenAllSettings) }
                            StudioAction(Icons.Rounded.GraphicEq, "LDAC 高清音频") { runAction(onOpenLdac) }
                        }
                        StudioAction(Icons.Rounded.Headphones, "选择已配对耳机") { runAction(onOpenDevicePicker) }
                        SettingDivider()
                        StudioAction(Icons.Rounded.Palette, "耳机配色") { runAction(onOpenColorwayPicker) }
                        StudioAction(Icons.Rounded.Edit, "编辑快捷方式") { runAction(onOpenEditShortcuts) }
                        StudioAction(Icons.Rounded.MenuBook, "耳机指南") { runAction(onOpenGuide) }
                        SettingDivider()
                        val demo = state.operationMode == OperationMode.DEMO
                        StudioAction(if (demo) Icons.Rounded.Bluetooth else Icons.Rounded.Science,
                            if (demo) "切换到真机蓝牙" else "切换到模拟模式") { runAction(onToggleOperationMode) }
                        if (online) {
                            StudioAction(Icons.Rounded.PowerSettingsNew, "关闭耳机电源", danger = true) {
                                runAction(onPowerOffClick)
                            }
                        }
                    }
                }
            }
            if (stageHeight >= 112.dp) {
                HeadsetStage(state, page, Modifier.fillMaxWidth().height(stageHeight).clipToBounds())
            }

            if (page == Shot.BATTERY) {
                var tab by rememberSaveable { mutableIntStateOf(0) }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f).clipToBounds(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item("battery-level") { BatteryPanel(state, snapshot) }
                    item("curve") { BatteryCurve(snapshot.battery) }
                    item("period") { BatteryTabs(tab) { tab = it } }
                    item("analysis") {
                        when (tab) {
                            0 -> BatteryForecast(snapshot.battery, snapshot.liveSession, threshold, onThreshold)
                            1 -> ModeComparison(snapshot.battery)
                            2 -> BatteryTrend(snapshot.battery)
                        }
                    }
                }
            } else if (!home) {
                key(page) {
                    Column(Modifier.fillMaxWidth().weight(1f).clipToBounds().verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (page == Shot.EQ) {
                            EqualizerPanel(state, onSelectPreset, onUpdateCustomEq)
                        } else {
                            AmbientPanel(state, onAmbientModeChange, onUpdate = onUpdateAmbient)
                            SoundConnectCard(onClick = onOpenSpeakToChatDetail) {
                                if (state.received(0xF60C)) ToggleLine("智能免摘", state.speakToChatEnabled, onToggleSpeakToChat)
                                else StudioNote("智能免摘 · 未读取")
                                StudioNote("说话时自动开启环境声")
                            }
                        }
                    }
                }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth().clipToBounds(), state = scroll,
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (!online) {
                        item("connect") {
                            SoundConnectCard {
                                StudioTitle("连接耳机", onOpenDevicePicker)
                                if (hasBluetoothPermission) {
                                    StudioNote(if (state.phoneConnected) "手机蓝牙音频已连接，耳机控制尚未连接。"
                                        else "手机蓝牙音频未连接")
                                }
                                val error = (state.connectionState as? ConnectionState.ERROR)?.message
                                if (error != null) StudioNote(error)
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (!hasBluetoothPermission) {
                                        Button(onClick = onRequestBluetoothPermission) { Text("允许蓝牙访问") }
                                    } else {
                                        Button(enabled = !connecting, onClick = onQuickConnectReal) { Text(if (connecting) "连接中" else "快速连接") }
                                        OutlinedButton(onClick = onOpenDevicePicker) { Text("选择设备") }
                                    }
                                }
                                if (hasBluetoothPermission && !state.phoneConnected) BluetoothSettingsButton()
                            }
                        }
                    } else if (ShortcutCardId.EQUALIZER !in cards) {
                        item("battery") { BatteryPanel(state, snapshot, onClick = { page = Shot.BATTERY }) }
                    }
                    items(cards, key = { it.name }) { card ->
                        when (card) {
                            ShortcutCardId.AMBIENT_SOUND -> AmbientPanel(state, onAmbientModeChange,
                                onDetail = { page = Shot.NC })
                            ShortcutCardId.EQUALIZER -> Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                BatteryPanel(state, snapshot, Modifier.weight(1f).fillMaxHeight()) { page = Shot.BATTERY }
                                SoundConnectCard(Modifier.weight(1f).fillMaxHeight(), onClick = { page = Shot.EQ },
                                    contentPadding = 16.dp) {
                                    StudioTitle("均衡器") { page = Shot.EQ }
                                    if (state.received(0x5600)) {
                                        Text("${eqName(state)} · Clear Bass ${signed(state.clearBass)}",
                                            Modifier.padding(top = 4.dp), fontSize = 11.sp, lineHeight = 16.sp,
                                            letterSpacing = 0.sp, color = Xm5Colors.TextSecondary)
                                        Spacer(Modifier.height(8.dp))
                                        StudioCurve(state.eqBands, Modifier.fillMaxWidth().height(52.dp))
                                    } else {
                                        StudioNote("等待读取均衡器")
                                    }
                                }
                            }
                            ShortcutCardId.MEDIA_PLAYER -> MediaCard(mediaState, state.mediaTrackInfo,
                                onPreviousMedia, onPlayPauseMedia, onNextMedia, onVolumePercentChange)
                            ShortcutCardId.ADAPTIVE_SOUND -> {
                                val enabled = state.adaptiveSoundPreviewEnabled
                                val toggle = { onToggleAdaptivePreview(!enabled) }
                                SoundConnectCard(onClick = toggle) {
                                    StudioTitle("自适应声音控制", toggle)
                                    StudioNote(if (enabled) "运行中 · ${state.adaptiveSoundStatusText}" else "已暂停")
                                }
                            }
                            ShortcutCardId.SPEAK_TO_CHAT -> SoundConnectCard(onClick = onOpenSpeakToChatDetail) {
                                if (state.received(0xF60C)) ToggleLine("智能免摘", state.speakToChatEnabled, onToggleSpeakToChat)
                                else StudioNote("智能免摘 · 未读取")
                                if (state.received(0xFA0C)) StudioNote("${state.speakToChatSensitivity.labelZh()} · ${state.speakToChatDuration.labelZh()}")
                            }
                            ShortcutCardId.MULTIPOINT -> SoundConnectCard {
                                StudioTitle("多点连接")
                                if (!state.received(0x3602)) {
                                    StudioNote("等待读取设备")
                                } else if (state.connectedDevices.none { it.isConnected }) {
                                    StudioNote(if (state.multipointEnabled) "暂无已连接设备" else "已关闭")
                                }
                                state.connectedDevices.filter { it.isConnected }.forEach { device ->
                                    val locked = device.isLocked || state.playbackLockedMac == device.macAddress
                                    Row(Modifier.fillMaxWidth().clickable { onSwitchAudioDevice(device.macAddress) },
                                        verticalAlignment = Alignment.CenterVertically) {
                                        Text(device.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        StudioNote(if (device.isPlayingAudio) "当前音源" else "已连接")
                                        if (state.received(0x3601) && (locked || device.isPlayingAudio)) IconButton(onClick = { onTogglePlaybackLock(device.macAddress) }) {
                                            Icon(if (locked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                                                if (locked) "解除播放锁定" else "锁定播放", Modifier.size(18.dp),
                                                tint = if (locked) Xm5Colors.SonyBlue else Xm5Colors.TextSecondary)
                                        }
                                    }
                                }
                            }
                            ShortcutCardId.CONNECTION_QUALITY -> SoundConnectCard {
                                StudioTitle("蓝牙连接质量")
                                if (state.received(0xE600)) StudioSegments(ConnectionQualityMode.entries, state.connectionQualityMode,
                                    { it.labelZh() }, onConnectionQualityChange)
                                LdacRow(state, onOpenLdac)
                            }
                            ShortcutCardId.VOICE_ANNOUNCEMENT -> SoundConnectCard(onClick = onOpenVoiceSettings) {
                                ToggleLine("语音播报", voiceAnnouncementEnabled, onToggleVoiceAnnouncement)
                            }
                            ShortcutCardId.DYNAMIC_CAPSULE -> SoundConnectCard(onClick = onOpenDynamicCapsuleSettings) {
                                ToggleLine("实况胶囊与流体云", dynamicCapsuleEnabled, onToggleDynamicCapsule)
                            }
                        }
                    }
                    if (online) item("settings") {
                        SoundConnectCard(onClick = onOpenAllSettings) {
                            StudioTitle("所有设备设置", onOpenAllSettings)
                        }
                    }
                    item("edit") {
                        TextButton(onClick = onOpenEditShortcuts, modifier = Modifier.fillMaxWidth()) {
                            Text("编辑快捷方式", color = Xm5Colors.TextSecondary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaCard(
    mediaState: SystemMediaState,
    track: MediaTrackInfo?,
    previous: () -> Unit,
    playPause: () -> Unit,
    next: () -> Unit,
    volume: (Int) -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val remote = mediaState.source == "PC"
    val title = if (remote) mediaState.remoteTitle else track?.trackAndArtist
    val playing = if (mediaState.coordinated) mediaState.isMusicActive else track?.isPlaying ?: mediaState.isMusicActive
    SoundConnectCard(onClick = { expanded = !expanded }, contentPadding = 14.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).background(Brush.linearGradient(listOf(Xm5Colors.SonyBlueSoft,
                Xm5Colors.CardSurfaceElevated)), RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.MusicNote, "播放详情与音量", tint = Xm5Colors.SonyBlue)
            }
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(title?.takeIf { it.isNotBlank() } ?: "媒体播放", maxLines = 1,
                    overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                StudioNote(when (mediaState.source) {
                    "PC" -> "电脑"
                    "PHONE" -> track?.album?.takeIf { it.isNotBlank() } ?: "智能手机"
                    else -> "音源未知"
                }, maxLines = 1)
            }
            IconButton(previous, Modifier.size(34.dp)) { Icon(Icons.Rounded.SkipPrevious, "上一首", tint = Xm5Colors.TextSecondary) }
            IconButton(playPause, Modifier.size(36.dp)) {
                Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "暂停" else "播放")
            }
            IconButton(next, Modifier.size(34.dp)) { Icon(Icons.Rounded.SkipNext, "下一首", tint = Xm5Colors.TextSecondary) }
        }
        if (expanded) {
            if (!remote) track?.lyric?.takeIf { it.isNotBlank() }?.let { StudioNote(it) }
            StudioNote(mediaState.lastActionHint)
            StudioNote("媒体音量 · ${mediaState.volumePercent}%")
            key(mediaState.source) {
                StudioSlider(mediaState.volumePercent, 0..100, "媒体音量", enabled = mediaState.source != "UNKNOWN",
                    onCommit = volume)
            }
            val risk = when (mediaState.riskLevel) {
                SoundPressureRisk.HIGH -> Xm5Colors.DangerRed
                SoundPressureRisk.MODERATE -> Xm5Colors.WarningAmber
                SoundPressureRisk.SAFE -> Xm5Colors.TextSecondary
            }
            Text("估算音压 ${mediaState.estimatedDb} dB", color = risk, fontSize = 13.sp)
            StudioNote(mediaState.listeningHint)
        }
    }
}
