package com.xm5.connect.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import com.xm5.connect.voice.CodeReading
import com.xm5.connect.voice.VoiceAnnouncerManager
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.xm5.connect.ui.components.SoundConnectCard
import com.xm5.connect.ui.components.SoundConnectSwitch
import com.xm5.connect.ui.components.StatusPill
import com.xm5.connect.ui.components.SubScreenTopBar
import com.xm5.connect.ui.theme.Xm5Colors
import com.xm5.connect.voice.SoundCueStyle
import com.xm5.connect.voice.TtsEngineOption
import com.xm5.connect.voice.TtsVoiceOption
import com.xm5.connect.voice.VoiceConfig
import com.xm5.connect.voice.VoicePreset
import com.xm5.connect.voice.GOOGLE_TTS
import androidx.compose.material3.TextButton
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceSettingsScreen(
    config: VoiceConfig,
    isSpeaking: Boolean,
    currentUtterance: String?,
    recentLogs: List<String>,
    ttsStatus: String,
    availableEngines: List<TtsEngineOption>,
    availableVoices: List<TtsVoiceOption>,
    hasNotificationListenerPermission: Boolean,
    onOpenNotificationSettings: () -> Unit,
    onUpdateConfig: ((VoiceConfig) -> VoiceConfig) -> Unit,
    onToggleAllowedPackage: (String, Boolean) -> Unit,
    onSelectCueStyle: (SoundCueStyle) -> Unit,
    onPreviewChime: () -> Unit,
    onRefreshTts: () -> Unit,
    onSelectTtsEngine: (String) -> Unit,
    onSelectTtsVoice: (String) -> Unit,
    onAnnounceTest: () -> Unit,
    onSkipCurrent: () -> Unit,
    onClearLogs: () -> Unit,
    onBack: () -> Unit
) {
    val listenerConnected by com.xm5.connect.voice.Xm5NotificationListenerService.connected.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val presets by VoiceAnnouncerManager.presets.collectAsState()
    val googleInstalled = availableEngines.any { it.packageName == GOOGLE_TTS }
    val manageGoogle = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { onRefreshTts() }
    val selectTone = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                onUpdateConfig { it.copy(chimeUri = uri.toString(), customChimeBeforeSpeech = true) }
            } catch (e: SecurityException) {
                android.widget.Toast.makeText(context, "无法保留读取权限，请选择本地文件", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Xm5Colors.Background)
    ) {
        SubScreenTopBar(
            title = "语音播报",
            onBack = onBack
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                SoundConnectCard {
                    ToggleLine("通知播报", config.enabled) { enabled ->
                        onUpdateConfig { it.copy(enabled = enabled) }
                    }
                    StudioNote(when {
                        !hasNotificationListenerPermission -> "需要通知使用权才能读取消息"
                        !listenerConnected -> "已授权，正在等待通知服务连接"
                        isSpeaking -> currentUtterance?.takeIf { it.isNotBlank() } ?: "正在播报"
                        !config.enabled -> "已暂停播报"
                        else -> "正在监听通知"
                    }, 2)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = if (isSpeaking) onSkipCurrent else onAnnounceTest,
                            colors = ButtonDefaults.buttonColors(containerColor = Xm5Colors.SonyBlue)) {
                            Text(if (isSpeaking) "跳过当前" else "试听人声", color = Xm5Colors.Background)
                        }
                        if (!listenerConnected) {
                            TextButton(onClick = onOpenNotificationSettings) { Text("通知使用权") }
                        }
                    }
                }
            }

            item {
                SoundConnectCard(contentPadding = 0.dp) {
                    SettingFold("播报来源", "${config.allowedPackages.size} 个应用 · ${config.allowedGroups.size} 个群聊") {
                        StudioNote("仅播报已选应用的通知")
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            VoiceConfig.APP_PRESETS.forEach { preset ->
                                val allowed = preset.packageName in config.allowedPackages
                                FilterChip(
                                    selected = allowed,
                                    onClick = { onToggleAllowedPackage(preset.packageName, !allowed) },
                                    label = { Text(preset.label) },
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
                        StudioTitle("微信和 QQ 群聊")
                        val recent by VoiceAnnouncerManager.recentGroups.collectAsState()
                        val saved = config.allowedGroups.associate { it.substringBefore('\n') to it.substringAfter('\n') }
                        val groups = saved + recent
                        Text(if (groups.isEmpty()) "收到群通知后可在这里选群。未选中的群保持静音。" else
                            "无会话标识时按完整群名匹配，同一应用内的同名群可能一起播报。",
                            color = Xm5Colors.TextSecondary, style = MaterialTheme.typography.bodySmall)
                        groups.forEach { (id, name) ->
                            VoiceSwitchRow(title = name, subtitle = if ("/id/" in id) "按会话匹配" else "按完整群名匹配",
                                checked = id in saved, onCheckedChange = { checked ->
                                    onUpdateConfig { cfg ->
                                        val others = cfg.allowedGroups.filterNot { it.substringBefore('\n') == id }.toSet()
                                        cfg.copy(allowedGroups = if (checked) others + "$id\n$name" else others)
                                    }
                                })
                        }
                    }
                    SettingDivider()
                    SettingFold("验证码与重复通知", config.codeReading.label) {
                        Text("验证码播报", color = Xm5Colors.TextPrimary)
                        CodeReading.entries.forEach { mode ->
                            Row(verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().clickable { onUpdateConfig { it.copy(codeReading = mode) } }) {
                                androidx.compose.material3.RadioButton(selected = config.codeReading == mode,
                                    onClick = { onUpdateConfig { it.copy(codeReading = mode) } })
                                Text(mode.label, color = Xm5Colors.TextPrimary)
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("重复通知间隔", style = MaterialTheme.typography.titleSmall, color = Xm5Colors.TextPrimary)
                            Text("${config.coalesceWindowSeconds} 秒", style = MaterialTheme.typography.labelLarge, color = Xm5Colors.SonyBlue)
                        }
                        Slider(
                            value = config.coalesceWindowSeconds.toFloat(),
                            onValueChange = { raw ->
                                onUpdateConfig { it.copy(coalesceWindowSeconds = raw.roundToInt().coerceIn(0, 30)) }
                            },
                            valueRange = 0f..30f,
                            steps = 5,
                            colors = SliderDefaults.colors(
                                thumbColor = Xm5Colors.SonyBlue,
                                activeTrackColor = Xm5Colors.SonyBlue,
                                inactiveTrackColor = Xm5Colors.InactiveCircle
                            )
                        )
                    }
                }
            }

            item {
                SoundConnectCard(contentPadding = 0.dp) {
                    val voice = availableVoices.firstOrNull { it.name == config.preferredVoiceName }
                    SettingFold("音色", voice?.label ?: "引擎默认") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val useEngineDefault = config.preferredVoiceName.isBlank()
                            EngineOptionRow(
                                title = "引擎默认音色",
                                subtitle = "使用当前 TTS 引擎的默认中文语音",
                                selected = useEngineDefault,
                                badgeText = null,
                                onClick = { onSelectTtsVoice("") }
                            )

                            availableVoices.forEach { voice ->
                                val selected = config.preferredVoiceName == voice.name
                                EngineOptionRow(
                                    title = voice.label,
                                    subtitle = voice.name,
                                    selected = selected,
                                    badgeText = null,
                                    onClick = { onSelectTtsVoice(voice.name) }
                                )
                            }
                        }
                    }
                    SettingDivider()
                    SettingFold("人声调节", String.format(Locale.CHINA, "语速 %.2f 倍", config.speechRate)) {
                        Text(String.format(Locale.CHINA, "语速 %.2f 倍", config.speechRate), color = Xm5Colors.TextPrimary)
                        Slider(value = config.speechRate, valueRange = 0.6f..1.8f, steps = 23,
                            onValueChange = { rate -> onUpdateConfig { it.copy(speechRate = rate) } })
                        Text(String.format(Locale.CHINA, "音调 %.2f 倍", config.pitch), color = Xm5Colors.TextPrimary)
                        Slider(value = config.pitch, valueRange = 0.6f..1.5f, steps = 17,
                            onValueChange = { pitch -> onUpdateConfig { it.copy(pitch = pitch) } })
                        Text("人声增强 +${config.speechBoostDb} dB", color = Xm5Colors.TextPrimary)
                        Slider(value = config.speechBoostDb.toFloat(), valueRange = 0f..12f, steps = 11,
                            onValueChange = { level -> onUpdateConfig { it.copy(speechBoostDb = level.roundToInt()) } })
                        TextButton(onClick = onAnnounceTest) { Text("试听人声") }
                        StudioTitle("人声对比")
                        Text("小林说，有空吗？我在你家楼下。", color = Xm5Colors.TextSecondary)
                        listOf("A", "B").forEach { slot ->
                            val preset = presets[slot]
                            val engine = preset?.let { saved ->
                                when (saved.engine) {
                                    GOOGLE_TTS -> "Google 语音服务"
                                    "" -> "系统默认"
                                    else -> availableEngines.firstOrNull { it.packageName == saved.engine }?.label
                                        ?: saved.engine
                                }
                            }
                            val installed = preset != null && (preset.engine.isEmpty() ||
                                availableEngines.any { it.packageName == preset.engine })
                            Spacer(Modifier.height(12.dp))
                            Text("预设 $slot · ${engine ?: "未保存"}", color = Xm5Colors.TextPrimary,
                                style = MaterialTheme.typography.titleSmall)
                            if (preset != null) {
                                val voice = preset.voice.ifBlank { "默认音色" }.removeSuffix("-local")
                                val music = if (preset.pauseMusic) "暂停" else "压低"
                                Text(if (!installed) "引擎未安装" else String.format(Locale.CHINA,
                                    "%s · 语速 %.2f · 音调 %.2f · +%d dB · %s", voice, preset.rate,
                                    preset.pitch, preset.boostDb, music), color = Xm5Colors.TextSecondary,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { VoiceAnnouncerManager.savePreset(slot) },
                                    enabled = preset != VoicePreset(config)) {
                                    Text(if (preset == null) "保存当前" else "用当前覆盖")
                                }
                                if (preset != null) {
                                    TextButton(onClick = { VoiceAnnouncerManager.previewPreset(preset) },
                                        enabled = installed) { Text("试听 $slot") }
                                    TextButton(onClick = { onUpdateConfig { preset.applyTo(it) } },
                                        enabled = installed && preset != VoicePreset(config)) {
                                        Text(if (preset == VoicePreset(config)) "使用中" else "应用")
                                    }
                                }
                            }
                        }
                    }
                    SettingDivider()
                    SettingFold("播报时的音乐", if (config.pauseMusic) "暂停" else "压低音量") {
                        StudioSegments(listOf(false, true), config.pauseMusic,
                            { if (it) "暂停" else "压低音量" }) { pause ->
                            onUpdateConfig { it.copy(pauseMusic = pause) }
                        }
                        if (!config.pauseMusic) HoloAudioGuidance()
                    }
                    SettingDivider()
                    SettingFold("提示音", if (config.customChimeBeforeSpeech) "${config.chimeVolume}%" else "关闭") {
                        VoiceSwitchRow(
                            title = "播报前播放自定义提示音",
                            subtitle = "只调节消息提示音，不改变人声和音乐音量",
                            checked = config.customChimeBeforeSpeech,
                            onCheckedChange = { v -> onUpdateConfig { it.copy(customChimeBeforeSpeech = v) } }
                        )

                        Text("提示音音量 ${config.chimeVolume}%", color = Xm5Colors.TextPrimary)
                        Slider(value = config.chimeVolume.toFloat(), valueRange = 0f..100f,
                            onValueChange = { level -> onUpdateConfig { it.copy(chimeVolume = level.roundToInt()) } })
                        TextButton(onClick = onPreviewChime) { Text("试听提示音") }
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SoundCueStyle.entries.forEach { style ->
                                val selected = config.chimeUri.isEmpty() && config.cueStyle == style
                                FilterChip(
                                    selected = selected,
                                    onClick = { onSelectCueStyle(style) },
                                    label = { Text(style.displayName) },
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

                        androidx.compose.material3.TextButton(onClick = { selectTone.launch(arrayOf("audio/*")) }) {
                            Text(if (config.chimeUri.isBlank()) "选择本地提示音（取前 10 秒）" else "更换全局提示音（取前 10 秒）")
                        }
                        VoiceSwitchRow(
                            title = "用自定义提示音替代耳机切换声",
                            subtitle = "切换降噪/环境声音时在手机端播放柔和提示音（建议同时关闭耳机内置提示音）",
                            checked = config.replaceModeSwitchTone,
                            onCheckedChange = { v -> onUpdateConfig { it.copy(replaceModeSwitchTone = v) } }
                        )
                    }
                }
            }

            item {
                SoundConnectCard(contentPadding = 0.dp) {
                    val engine = availableEngines.firstOrNull { it.packageName == config.preferredEnginePackage }
                    SettingFold("语音引擎", engine?.label ?: "系统默认") {
                        StudioNote(ttsStatus.ifBlank { "正在检测语音引擎" })
                        TextButton(onClick = onRefreshTts) { Text("重新检测") }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val isFollowingDefault = config.preferredEnginePackage.isBlank()
                            EngineOptionRow(
                                title = "跟随系统默认引擎（推荐）",
                                subtitle = availableEngines.firstOrNull { it.isSystemDefault }?.let { "当前默认：${it.label}" }
                                    ?: "使用系统当前首选语音合成引擎",
                                selected = isFollowingDefault,
                                badgeText = "推荐",
                                onClick = { onSelectTtsEngine("") }
                            )

                            availableEngines.forEach { engine ->
                                val selected = config.preferredEnginePackage == engine.packageName
                                EngineOptionRow(
                                    title = if (engine.packageName == GOOGLE_TTS) "Google 语音服务" else engine.label,
                                    subtitle = engine.packageName,
                                    selected = selected,
                                    badgeText = if (engine.isSystemDefault) "系统内置" else null,
                                    onClick = { onSelectTtsEngine(engine.packageName) }
                                )
                            }
                            TextButton(onClick = {
                                val intent = if (googleInstalled) {
                                    android.content.Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)
                                        .setPackage(GOOGLE_TTS)
                                } else {
                                    android.content.Intent(android.content.Intent.ACTION_VIEW,
                                        android.net.Uri.parse("https://play.google.com/store/apps/details?id=$GOOGLE_TTS"))
                                }
                                try {
                                    manageGoogle.launch(intent)
                                } catch (error: android.content.ActivityNotFoundException) {
                                    android.widget.Toast.makeText(context, "无法打开语音服务，请在系统设置中管理",
                                        android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }) {
                                Text(if (googleInstalled) "管理 Google 离线语音包" else "在 Google Play 安装语音服务")
                            }
                        }
                    }
                    SettingDivider()
                    SettingFold("播报记录", "${recentLogs.size} 条") {
                        if (recentLogs.isNotEmpty()) {
                            TextButton(onClick = onClearLogs) { Text("清空记录") }
                        }
                        if (recentLogs.isEmpty()) {
                            Text(
                                text = "暂无播报日志",
                                style = MaterialTheme.typography.bodySmall,
                                color = Xm5Colors.TextSecondary
                            )
                        } else {
                            Spacer(modifier = Modifier.height(6.dp))
                            recentLogs.take(8).forEach { line ->
                                Text(
                                    text = "• $line",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Xm5Colors.TextSecondary,
                                    modifier = Modifier.padding(vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EngineOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    badgeText: String?,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) Xm5Colors.SonyBlueSoft else Xm5Colors.CardSurfaceElevated,
        border = BorderStroke(1.dp, if (selected) Xm5Colors.SonyBlue else Xm5Colors.CardBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (selected) Xm5Colors.TextPrimary else Xm5Colors.TextSecondary
                    )
                    if (badgeText != null) {
                        StatusPill(text = badgeText, accentColor = Xm5Colors.SonyBlue)
                    }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = Xm5Colors.TextMuted
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "已选中",
                    tint = Xm5Colors.SonyBlue,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun VoiceSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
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
        SoundConnectSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}


@Composable
private fun HoloAudioGuidance() {
    if (Build.BRAND.lowercase(Locale.ROOT) !in setOf("realme", "oppo", "oneplus")) return
    val context = androidx.compose.ui.platform.LocalContext.current
    var enabled by remember { mutableStateOf<Boolean?>(null) }
    LifecycleResumeEffect(context) {
        enabled = try {
            when (Settings.Secure.getString(context.contentResolver, "holo_audio_switch")) {
                "1" -> true
                "0" -> false
                else -> null
            }
        } catch (error: SecurityException) {
            Log.i("XM5", "Holo Audio setting is not readable", error)
            null
        }
        onPauseOrDispose { }
    }
    if (enabled == false) return

    val direct = Intent().setClassName("com.android.settings",
        "com.oplus.settings.OplusSettingsActivity\$HoloAudioMainActivity")
    val sound = Intent(Settings.ACTION_SOUND_SETTINGS)
    val warning = enabled == true
    Surface(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        shape = RoundedCornerShape(12.dp),
        color = if (warning) Xm5Colors.WarningAmberSoft else Xm5Colors.SonyBlueSoft
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(if (warning) "全息音频已开启" else "音乐没有变小？",
                color = if (warning) Xm5Colors.WarningAmber else Xm5Colors.TextPrimary,
                style = MaterialTheme.typography.titleSmall)
            Text(if (warning) "全息音频可能阻止 QQ 音乐降低音量。可在「声音与振动」中关闭全息音频，或改用上方的暂停选项。"
                else "可在「设置 → 声音与振动」中检查全息音频。开启时，QQ 音乐可能无法自动降低音量。",
                color = Xm5Colors.TextPrimary, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = {
                for (intent in listOf(direct, sound, Intent(Settings.ACTION_SETTINGS))) {
                    try {
                        context.startActivity(intent)
                        return@TextButton
                    } catch (error: ActivityNotFoundException) {
                        Log.i("XM5", "Settings page unavailable: $intent", error)
                    } catch (error: SecurityException) {
                        Log.i("XM5", "Settings page restricted: $intent", error)
                    }
                }
                android.widget.Toast.makeText(context, "请手动打开系统设置 → 声音与振动",
                    android.widget.Toast.LENGTH_SHORT).show()
            }) { Text("前往全息音频设置") }
        }
    }
}
