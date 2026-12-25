package com.xm5.connect.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.AutoPowerOffMode
import com.xm5.connect.model.ConnectionQualityMode
import com.xm5.connect.model.HeadphoneState
import com.xm5.connect.model.NcAmbButtonFunction
import com.xm5.connect.model.OperationMode
import com.xm5.connect.model.QuickAccessAction
import com.xm5.connect.model.QuickAccessSlot
import com.xm5.connect.model.SpeakToChatDuration
import com.xm5.connect.model.SpeakToChatSensitivity
import com.xm5.connect.model.VoiceAssistantMode
import com.xm5.connect.ui.components.BatteryBadge
import com.xm5.connect.ui.components.CodecBadge
import com.xm5.connect.ui.components.SoundConnectCard
import com.xm5.connect.ui.components.SoundConnectSwitch
import com.xm5.connect.ui.components.StatusPill
import com.xm5.connect.ui.components.SubScreenTopBar
import com.xm5.connect.ui.media.SystemMediaState
import com.xm5.connect.ui.model.labelText
import com.xm5.connect.ui.model.labelZh
import com.xm5.connect.ui.theme.Xm5Colors
import kotlin.math.roundToInt

enum class SettingsGroupId(val titleZh: String) {
    AMBIENT_SOUND("降噪/环境声音"),
    SOUND_QUALITY("音质/音量"),
    CONNECTION("连接"),
    CONTROLS("控制"),
    VOICE_ASSISTANT("语音助手"),
    QUICK_ACCESS("Quick Access"),
    BATTERY("电量/电池"),
    SYSTEM("系统")
}

@Composable
fun AllDeviceSettingsScreen(
    state: HeadphoneState,
    mediaState: SystemMediaState,
    initialExpandedGroup: SettingsGroupId? = null,
    onBack: () -> Unit,
    onSetAmbientSound: (AmbientSoundMode, Int, Boolean) -> Unit,
    onSetSpeakToChat: (Boolean, SpeakToChatSensitivity, SpeakToChatDuration) -> Unit,
    onOpenEqDetail: () -> Unit,
    onSetDseeExtreme: (Boolean) -> Unit,
    onSetSystemVolumePercent: (Int) -> Unit,
    onSetMultipointEnabled: (Boolean) -> Unit,
    onSwitchAudioDevice: (String) -> Unit,
    onTogglePlaybackLock: (String) -> Unit,
    onSetConnectionQuality: (ConnectionQualityMode) -> Unit,
    onOpenLdac: () -> Unit,
    onSetTouchSensor: (Boolean) -> Unit,
    onSetNcAmbButtonFunction: (NcAmbButtonFunction) -> Unit,
    onSetPauseWhenTakenOff: (Boolean) -> Unit,
    onSetVoiceAssistant: (VoiceAssistantMode) -> Unit,
    onSetQuickAccess: (QuickAccessSlot, QuickAccessSlot) -> Unit,
    onSetQuickAccessActions: (QuickAccessAction, QuickAccessAction) -> Unit,
    onSimulateQuickAccessTrigger: (Boolean) -> Unit,
    onSetAutoPowerOff: (AutoPowerOffMode) -> Unit,
    onSetVoiceGuidance: (Boolean, Int) -> Unit,
    onPowerOffClick: () -> Unit
) {
    val expandedMap = remember(initialExpandedGroup) {
        mutableStateMapOf<SettingsGroupId, Boolean>().apply {
            SettingsGroupId.entries.forEach { group ->
                this[group] = (group == initialExpandedGroup)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Xm5Colors.Background)
    ) {
        SubScreenTopBar(
            title = "所有设备设置",
            onBack = onBack
        )

        LazyColumn(
            state = androidx.compose.foundation.lazy.rememberLazyListState(initialExpandedGroup?.ordinal ?: 0),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. 降噪/环境声音
            item(key = SettingsGroupId.AMBIENT_SOUND.name) {
                CollapsibleSettingsGroupCard(
                    title = SettingsGroupId.AMBIENT_SOUND.titleZh,
                    subtitle = if (!(state.received(0x6617) && state.received(0xF60C))) "尚未读取" else "${state.ambientSoundMode.labelZh()} · 智能免摘${if (state.speakToChatEnabled) "已开" else "已关"}",
                    icon = Icons.Rounded.GraphicEq,
                    expanded = expandedMap[SettingsGroupId.AMBIENT_SOUND] == true,
                    onToggle = {
                        expandedMap[SettingsGroupId.AMBIENT_SOUND] =
                            !(expandedMap[SettingsGroupId.AMBIENT_SOUND] ?: false)
                    }
                ) {
                    StudioSegments(AmbientSoundMode.entries, state.ambientSoundMode, { it.labelZh() }) {
                        onSetAmbientSound(it, state.ambientSoundLevel, state.focusOnVoice)
                    }
                    StudioNote("环境声音等级 · ${state.ambientSoundLevel}")
                    StudioSlider(state.ambientSoundLevel, 1..20, "环境声音等级") {
                        onSetAmbientSound(AmbientSoundMode.AMBIENT_SOUND, it, state.focusOnVoice)
                    }

                    SettingsSwitchRow(
                        title = "人声聚焦",
                        subtitle = "环境声音模式下突出对话与人声",
                        checked = state.focusOnVoice,
                        onCheckedChange = {
                            onSetAmbientSound(
                                AmbientSoundMode.AMBIENT_SOUND,
                                state.ambientSoundLevel.coerceAtLeast(1),
                                it
                            )
                        }
                    )

                    HorizontalDivider(color = Xm5Colors.Divider)

                    SettingsSwitchRow(
                        title = "智能免摘",
                        subtitle = "开口讲话时自动暂停音乐并收入人声",
                        checked = state.speakToChatEnabled,
                        available = state.received(0xF60C),
                        onCheckedChange = { enabled ->
                            onSetSpeakToChat(enabled, state.speakToChatSensitivity, state.speakToChatDuration)
                        }
                    )

                    if (state.received(0xFA0C)) OptionRowPicker(
                        title = "灵敏度",
                        options = SpeakToChatSensitivity.entries,
                        selected = state.speakToChatSensitivity,
                        labelOf = { it.labelZh() },
                        onSelect = { sens ->
                            onSetSpeakToChat(state.speakToChatEnabled, sens, state.speakToChatDuration)
                        }
                    )

                    if (state.received(0xFA0C)) OptionRowPicker(
                        title = "自动结束时间",
                        options = SpeakToChatDuration.entries,
                        selected = state.speakToChatDuration,
                        labelOf = {
                            when (it) {
                                SpeakToChatDuration.SHORT_5S -> "5秒"
                                SpeakToChatDuration.STANDARD_15S -> "15秒"
                                SpeakToChatDuration.LONG_30S -> "30秒"
                                SpeakToChatDuration.MANUAL -> "手动"
                            }
                        },
                        onSelect = { dur ->
                            onSetSpeakToChat(state.speakToChatEnabled, state.speakToChatSensitivity, dur)
                        }
                    )
                }
            }

            // 2. 音质/音量
            item(key = SettingsGroupId.SOUND_QUALITY.name) {
                CollapsibleSettingsGroupCard(
                    title = SettingsGroupId.SOUND_QUALITY.titleZh,
                    subtitle = if (!(state.received(0x5600) && state.received(0xE601))) "尚未读取" else "均衡器：${eqName(state)} · DSEE Extreme ${if (state.dseeExtreme) "开" else "关"}",
                    icon = Icons.Rounded.Equalizer,
                    expanded = expandedMap[SettingsGroupId.SOUND_QUALITY] == true,
                    onToggle = {
                        expandedMap[SettingsGroupId.SOUND_QUALITY] =
                            !(expandedMap[SettingsGroupId.SOUND_QUALITY] ?: false)
                    }
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(onClick = onOpenEqDetail),
                        shape = RoundedCornerShape(14.dp),
                        color = Xm5Colors.CardSurfaceElevated,
                        border = BorderStroke(1.dp, Xm5Colors.CardBorder)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text("均衡器预设与 5 段自定义 EQ", style = MaterialTheme.typography.titleSmall, color = Xm5Colors.TextPrimary)
                                Text(
                                    text = if (!state.received(0x5600)) "等待读取均衡器" else "当前：${eqName(state)} · Clear Bass ${if (state.clearBass > 0) "+${state.clearBass}" else state.clearBass}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Xm5Colors.SonyBlue
                                )
                            }
                            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Xm5Colors.TextSecondary)
                        }
                    }

                    SettingsSwitchRow(
                        title = "DSEE Extreme",
                        subtitle = "AI 实时提升压缩音源的高频解析力",
                        checked = state.dseeExtreme,
                        available = state.received(0xE601),
                        onCheckedChange = onSetDseeExtreme
                    )

                    HorizontalDivider(color = Xm5Colors.Divider)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("系统媒体音量", style = MaterialTheme.typography.titleSmall, color = Xm5Colors.TextPrimary)
                        Text(when (mediaState.source) { "PC" -> "电脑音量"; "PHONE" -> "手机音量"; else -> "音源未知" }, style = MaterialTheme.typography.labelLarge, color = Xm5Colors.SonyBlue)
                    }
                    val dragged = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Pair<String, Float>?>(null) }
            Slider(
                        value = dragged.value?.takeIf { it.first == mediaState.source }?.second ?: mediaState.volumePercent.toFloat(),
                enabled = mediaState.source != "UNKNOWN",
                onValueChangeFinished = {
                    dragged.value?.takeIf { it.first == mediaState.source }?.let { onSetSystemVolumePercent(it.second.roundToInt()) }
                    dragged.value = null
                },
                        onValueChange = { dragged.value = (dragged.value?.first ?: mediaState.source) to it },
                        valueRange = 0f..100f,
                        colors = SliderDefaults.colors(
                            thumbColor = Xm5Colors.SonyBlue,
                            activeTrackColor = Xm5Colors.SonyBlue,
                            inactiveTrackColor = Xm5Colors.InactiveCircle
                        )
                    )
                }
            }

            // 3. 连接
            item(key = SettingsGroupId.CONNECTION.name) {
                CollapsibleSettingsGroupCard(
                    title = SettingsGroupId.CONNECTION.titleZh,
                    subtitle = if (!(state.received(0xE600))) "尚未读取" else "${state.connectionState.labelZh()} · ${state.connectionQualityMode.labelZh()}",
                    icon = Icons.Rounded.Bluetooth,
                    expanded = expandedMap[SettingsGroupId.CONNECTION] == true,
                    onToggle = {
                        expandedMap[SettingsGroupId.CONNECTION] =
                            !(expandedMap[SettingsGroupId.CONNECTION] ?: false)
                    }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("耳机当前音源", style = MaterialTheme.typography.titleSmall, color = Xm5Colors.TextPrimary)
                            Text(state.connectedDevices.firstOrNull { it.isPlayingAudio }?.name ?: state.connectionState.labelZh(), style = MaterialTheme.typography.bodySmall, color = Xm5Colors.TextSecondary)
                        }
                        CodecBadge(codecText = state.codec.labelText())
                    }

                    HorizontalDivider(color = Xm5Colors.Divider)

                    SettingsSwitchRow(
                        title = "同时连接到 2 台设备（多点连接）",
                        subtitle = "可在手机与电脑间无缝切换音频源",
                        checked = state.multipointEnabled,
                        available = state.received(0xD6D2),
                        onCheckedChange = onSetMultipointEnabled
                    )

                    if (state.connectedDevices.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            state.connectedDevices.forEach { dev ->
                                val locked = dev.isLocked || state.playbackLockedMac == dev.macAddress
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { onSwitchAudioDevice(dev.macAddress) },
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (dev.isPlayingAudio) Xm5Colors.SonyBlueSoft else Xm5Colors.CardSurfaceElevated,
                                    border = BorderStroke(
                                        1.dp,
                                        if (dev.isPlayingAudio) Xm5Colors.SonyBlue else Xm5Colors.CardBorder
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(dev.name, style = MaterialTheme.typography.titleSmall, color = Xm5Colors.TextPrimary)
                                            Text(
                                                text = if (dev.isPlayingAudio) "当前音源" else "已连接",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (dev.isPlayingAudio) Xm5Colors.SonyBlue else Xm5Colors.TextSecondary
                                            )
                                        }
                                        if (state.received(0x3601) && (locked || dev.isPlayingAudio)) IconButton(
                                            onClick = { onTogglePlaybackLock(dev.macAddress) }) {
                                            Icon(
                                                imageVector = if (locked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                                                contentDescription = "锁定音频源",
                                                tint = if (locked) Xm5Colors.WarningAmber else Xm5Colors.TextSecondary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = Xm5Colors.Divider)

                    if (state.received(0xE600)) OptionRowPicker(
                        title = "蓝牙连接质量",
                        options = ConnectionQualityMode.entries,
                        selected = state.connectionQualityMode,
                        labelOf = { it.labelZh() },
                        onSelect = onSetConnectionQuality
                    )
                    LdacRow(state, onOpenLdac)
                }
            }

            // 4. 控制
            item(key = SettingsGroupId.CONTROLS.name) {
                CollapsibleSettingsGroupCard(
                    title = SettingsGroupId.CONTROLS.titleZh,
                    subtitle = if (!(state.received(0xD6D1) && state.received(0x6630))) "尚未读取" else "触控${if (state.touchSensorEnabled) "已开" else "已关"} · ${state.ncAmbButtonFunction.labelZh()}",
                    icon = Icons.Rounded.TouchApp,
                    expanded = expandedMap[SettingsGroupId.CONTROLS] == true,
                    onToggle = {
                        expandedMap[SettingsGroupId.CONTROLS] =
                            !(expandedMap[SettingsGroupId.CONTROLS] ?: false)
                    }
                ) {
                    SettingsSwitchRow(
                        title = "触控传感器控制面板",
                        subtitle = "右耳罩手势播放/暂停、切歌与滑动调音量",
                        checked = state.touchSensorEnabled,
                        available = state.received(0xD6D1),
                        onCheckedChange = onSetTouchSensor
                    )

                    HorizontalDivider(color = Xm5Colors.Divider)

                    if (state.received(0x6630)) OptionListPicker(
                        title = "NC/AMB 物理按键循环功能",
                        options = NcAmbButtonFunction.entries,
                        selected = state.ncAmbButtonFunction,
                        labelOf = { it.labelZh() },
                        onSelect = onSetNcAmbButtonFunction
                    )
                }
            }

            // 5. 语音助手
            item(key = SettingsGroupId.VOICE_ASSISTANT.name) {
                CollapsibleSettingsGroupCard(
                    title = SettingsGroupId.VOICE_ASSISTANT.titleZh,
                    subtitle = if (!(state.received(0xF604))) "尚未读取" else state.voiceAssistantMode.labelZh(),
                    icon = Icons.Rounded.Mic,
                    expanded = expandedMap[SettingsGroupId.VOICE_ASSISTANT] == true,
                    onToggle = {
                        expandedMap[SettingsGroupId.VOICE_ASSISTANT] =
                            !(expandedMap[SettingsGroupId.VOICE_ASSISTANT] ?: false)
                    }
                ) {
                    if (!state.received(0xF604) || state.voiceAssistantMode == VoiceAssistantMode.UNKNOWN) {
                        StudioNote("耳机未报告可识别的语音助手")
                        return@CollapsibleSettingsGroupCard
                    }
                    if (state.voiceAssistantMode == VoiceAssistantMode.XIAOWEI) {
                        StudioNote("腾讯小微需要在 Sound Connect 中管理")
                        return@CollapsibleSettingsGroupCard
                    }
                    OptionListPicker(
                        title = "语音助手",
                        options = listOf(VoiceAssistantMode.SYSTEM_DEFAULT,
                            VoiceAssistantMode.GOOGLE_ASSISTANT, VoiceAssistantMode.ALEXA, VoiceAssistantMode.OFF),
                        selected = state.voiceAssistantMode,
                        labelOf = { it.labelZh() },
                        onSelect = onSetVoiceAssistant
                    )
                }
            }

            // 6. Quick Access
            item(key = SettingsGroupId.QUICK_ACCESS.name) {
                CollapsibleSettingsGroupCard(
                    title = SettingsGroupId.QUICK_ACCESS.titleZh,
                    subtitle = if (!state.received(0xF60D)) "尚未读取" else "双击：${state.quickAccessDoublePress.labelZh()} · 三击：${state.quickAccessTriplePress.labelZh()}",
                    icon = Icons.Rounded.Bolt,
                    expanded = expandedMap[SettingsGroupId.QUICK_ACCESS] == true,
                    onToggle = {
                        expandedMap[SettingsGroupId.QUICK_ACCESS] =
                            !(expandedMap[SettingsGroupId.QUICK_ACCESS] ?: false)
                    }
                ) {
                    val slots = listOf(QuickAccessSlot.NONE, QuickAccessSlot.SPOTIFY_TAP, QuickAccessSlot.ENDEL)
                    if (!state.received(0xF60D)) {
                        StudioNote("尚未读到快捷键分配")
                    } else if (state.quickAccessDoublePress !in slots || state.quickAccessTriplePress !in slots) {
                        StudioNote("服务分配由 Sound Connect 管理，已保留耳机设置")
                    } else {
                        OptionListPicker(
                            title = "双击 NC/AMB 键槽位",
                            options = slots,
                            selected = state.quickAccessDoublePress,
                            labelOf = { it.labelZh() },
                            onSelect = { slot ->
                                onSetQuickAccess(slot, state.quickAccessTriplePress)
                            }
                        )

                        HorizontalDivider(color = Xm5Colors.Divider)

                        OptionListPicker(
                            title = "三击 NC/AMB 键槽位",
                            options = slots,
                            selected = state.quickAccessTriplePress,
                            labelOf = { it.labelZh() },
                            onSelect = { slot ->
                                onSetQuickAccess(state.quickAccessDoublePress, slot)
                            }
                        )

                    }
                    if (state.operationMode != OperationMode.DEMO && state.lastQuickAccessTriggerEvent.isNullOrBlank()) {
                        return@CollapsibleSettingsGroupCard
                    }
                    HorizontalDivider(color = Xm5Colors.Divider)

                    OptionListPicker(
                        title = "双击本地自定义动作映射",
                        options = QuickAccessAction.entries,
                        selected = state.quickAccessDoubleAction,
                        labelOf = { it.labelZh() },
                        onSelect = { action ->
                            onSetQuickAccessActions(action, state.quickAccessTripleAction)
                        }
                    )

                    OptionListPicker(
                        title = "三击本地自定义动作映射",
                        options = QuickAccessAction.entries,
                        selected = state.quickAccessTripleAction,
                        labelOf = { it.labelZh() },
                        onSelect = { action ->
                            onSetQuickAccessActions(state.quickAccessDoubleAction, action)
                        }
                    )

                    if (!state.lastQuickAccessTriggerEvent.isNullOrBlank()) {
                        Text(
                            text = "最近触发：${state.lastQuickAccessTriggerEvent}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Xm5Colors.SonyBlue
                        )
                    }

                    if (state.operationMode == OperationMode.DEMO) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { onSimulateQuickAccessTrigger(false) },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(containerColor = Xm5Colors.SonyBlue)
                            ) {
                                Text("测试触发双击", color = Xm5Colors.Background)
                            }
                            Button(
                                onClick = { onSimulateQuickAccessTrigger(true) },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Xm5Colors.SonyBlueSoft,
                                    contentColor = Xm5Colors.SonyBlue
                                ),
                                border = BorderStroke(1.dp, Xm5Colors.SonyBlue.copy(alpha = 0.5f))
                            ) {
                                Text("测试触发三击")
                            }
                        }
                    }
                }
            }

            // 7. 电量/电池
            item(key = SettingsGroupId.BATTERY.name) {
                CollapsibleSettingsGroupCard(
                    title = SettingsGroupId.BATTERY.titleZh,
                    subtitle = "电量 ${if (state.batteryLevel < 0) "—" else "${state.batteryLevel}%"} · ${state.autoPowerOffMode.labelZh()}",
                    icon = Icons.Rounded.BatteryChargingFull,
                    expanded = expandedMap[SettingsGroupId.BATTERY] == true,
                    onToggle = {
                        expandedMap[SettingsGroupId.BATTERY] =
                            !(expandedMap[SettingsGroupId.BATTERY] ?: false)
                    }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("当前电池状态", style = MaterialTheme.typography.titleSmall, color = Xm5Colors.TextPrimary)
                            Text(
                                text = if (state.isCharging) "正在充电" else "未接通电源",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (state.isCharging) Xm5Colors.HealthyGreen else Xm5Colors.TextSecondary
                            )
                        }
                        BatteryBadge(level = state.batteryLevel, isCharging = state.isCharging)
                    }

                    HorizontalDivider(color = Xm5Colors.Divider)

                    SettingsSwitchRow(
                        title = "摘下时暂停播放",
                        subtitle = "重新戴上时继续播放",
                        checked = state.pauseWhenTakenOff,
                        available = state.received(0xF601),
                        onCheckedChange = onSetPauseWhenTakenOff
                    )

                    HorizontalDivider(color = Xm5Colors.Divider)
                    if (state.received(0x2605)) OptionListPicker(
                        title = "自动关闭电源",
                        options = listOf(AutoPowerOffMode.OFF_WHEN_REMOVED, AutoPowerOffMode.DO_NOT_TURN_OFF),
                        selected = state.autoPowerOffMode,
                        labelOf = { it.labelZh() },
                        onSelect = onSetAutoPowerOff
                    )
                }
            }

            // 8. 系统
            item(key = SettingsGroupId.SYSTEM.name) {
                CollapsibleSettingsGroupCard(
                    title = SettingsGroupId.SYSTEM.titleZh,
                    subtitle = if (!(state.received(0x4601))) "尚未读取" else "固件 ${state.firmwareVersion} · 提示音${if (state.notificationAndVoiceGuidanceEnabled) "开" else "关"}",
                    icon = Icons.Rounded.Settings,
                    expanded = expandedMap[SettingsGroupId.SYSTEM] == true,
                    onToggle = {
                        expandedMap[SettingsGroupId.SYSTEM] =
                            !(expandedMap[SettingsGroupId.SYSTEM] ?: false)
                    }
                ) {
                    SettingsSwitchRow(
                        title = "通知与语音指导",
                        subtitle = "开关机与模式切换提示",
                        checked = state.notificationAndVoiceGuidanceEnabled,
                        available = state.received(0x4601),
                        onCheckedChange = { enabled ->
                            onSetVoiceGuidance(enabled, state.guidanceVolume)
                        }
                    )

                    if (state.received(0x4620)) {
                        StudioSlider(state.guidanceVolume, -2..2, "提示音量",
                            enabled = state.notificationAndVoiceGuidanceEnabled) {
                            onSetVoiceGuidance(state.notificationAndVoiceGuidanceEnabled, it)
                        }
                    }
                    HorizontalDivider(color = Xm5Colors.Divider)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("耳机固件版本", style = MaterialTheme.typography.titleSmall, color = Xm5Colors.TextPrimary)
                            Text("由耳机报告", style = MaterialTheme.typography.bodySmall, color = Xm5Colors.TextSecondary)
                        }
                        StatusPill(text = "v${state.firmwareVersion}", accentColor = Xm5Colors.SonyBlue)
                    }

                    // Explicitly disabled OTA Firmware Update row per safety whitelist
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0xFF1B1B1E),
                        border = BorderStroke(1.dp, Xm5Colors.Divider)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Security,
                                contentDescription = null,
                                tint = Xm5Colors.TextMuted,
                                modifier = Modifier.size(22.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "OTA 固件升级（已禁用）",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = Xm5Colors.TextMuted
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "安全白名单已屏蔽高危固件刷写与恢复出厂指令，请在官方应用中执行固件更新。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Xm5Colors.TextMuted
                                )
                            }
                        }
                    }

                    Button(
                        onClick = onPowerOffClick,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Xm5Colors.DangerRedSoft,
                            contentColor = Xm5Colors.DangerRed
                        ),
                        border = BorderStroke(1.dp, Xm5Colors.DangerRed.copy(alpha = 0.5f))
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PowerSettingsNew,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("远程关闭 WH-1000XM5 电源")
                    }
                }
            }
        }
    }
}

@Composable
private fun CollapsibleSettingsGroupCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    SoundConnectCard(contentPadding = 0.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(if (expanded) Xm5Colors.SonyBlueSoft else Xm5Colors.InactiveCircle),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (expanded) Xm5Colors.SonyBlue else Xm5Colors.TextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                StudioTitleInline(title)
                StudioNote(subtitle, 1)
            }
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) "收起" else "展开",
                tint = Xm5Colors.TextSecondary
            )
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                HorizontalDivider(color = Xm5Colors.Divider)
                content()
            }
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    available: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Xm5Colors.TextPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Xm5Colors.TextSecondary)
        }
        if (available) SoundConnectSwitch(checked = checked, onCheckedChange = onCheckedChange)
        else StudioNote("未读取")
    }
}

@Composable
private fun <T> OptionRowPicker(
    title: String,
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = Xm5Colors.TextSecondary)
        StudioSegments(options, selected, labelOf, onSelect)
    }
}

@Composable
private fun <T> OptionListPicker(
    title: String,
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = Xm5Colors.TextSecondary)
        options.forEach { opt ->
            val isSelected = opt == selected
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onSelect(opt) },
                shape = RoundedCornerShape(12.dp),
                color = if (isSelected) Xm5Colors.SonyBlueSoft else Xm5Colors.CardSurfaceElevated,
                border = BorderStroke(
                    1.dp,
                    if (isSelected) Xm5Colors.SonyBlue else Xm5Colors.CardBorder
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = labelOf(opt),
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (isSelected) Xm5Colors.TextPrimary else Xm5Colors.TextSecondary
                    )
                    if (isSelected) {
                        StatusPill(text = "当前", accentColor = Xm5Colors.SonyBlue)
                    }
                }
            }
        }
    }
}
