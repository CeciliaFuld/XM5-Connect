package com.xm5.connect.ui.model

import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.AudioCodec
import com.xm5.connect.model.AutoPowerOffMode
import com.xm5.connect.model.ConnectionQualityMode
import com.xm5.connect.model.ConnectionState
import com.xm5.connect.model.EqPreset
import com.xm5.connect.model.HeadphoneColorway
import com.xm5.connect.model.NcAmbButtonFunction
import com.xm5.connect.model.OperationMode
import com.xm5.connect.model.QuickAccessAction
import com.xm5.connect.model.QuickAccessSlot
import com.xm5.connect.model.ShortcutCardId
import com.xm5.connect.model.SpeakToChatDuration
import com.xm5.connect.model.SpeakToChatSensitivity
import com.xm5.connect.model.VoiceAssistantMode

fun OperationMode.labelZh(): String = when (this) {
    OperationMode.DEMO -> "模拟 Demo"
    OperationMode.REAL_BLUETOOTH -> "真机蓝牙"
}

fun ConnectionState.labelZh(): String = when (this) {
    ConnectionState.DISCONNECTED -> "未连接"
    ConnectionState.SCANNING -> "正在搜索设备..."
    ConnectionState.CONNECTING -> "正在连接..."
    ConnectionState.CONNECTED -> "已连接"
    is ConnectionState.ERROR -> "连接异常"
}

fun HeadphoneColorway.labelZh(): String = when (this) {
    HeadphoneColorway.BLACK -> "黑色"
    HeadphoneColorway.PLATINUM_SILVER -> "铂金银"
    HeadphoneColorway.MIDNIGHT_BLUE -> "午夜蓝"
    HeadphoneColorway.SMOKY_PINK -> "烟粉"
}

fun AmbientSoundMode.labelZh(): String = when (this) {
    AmbientSoundMode.NOISE_CANCELING -> "降噪"
    AmbientSoundMode.AMBIENT_SOUND -> "环境声音"
    AmbientSoundMode.OFF -> "关闭"
}

fun AudioCodec.labelText(): String = when (this) {
    AudioCodec.LDAC -> "LDAC"
    AudioCodec.AAC -> "AAC"
    AudioCodec.SBC -> "SBC"
    AudioCodec.UNKNOWN -> "未知"
}

fun ConnectionQualityMode.labelZh(): String = when (this) {
    ConnectionQualityMode.SOUND_QUALITY -> "声音质量优先"
    ConnectionQualityMode.STABLE_CONNECTION -> "稳定连接优先"
}

fun EqPreset.labelZh(): String = when (this) {
    EqPreset.OFF -> "关闭"
    EqPreset.BRIGHT -> "欢快"
    EqPreset.EXCITED -> "激昂"
    EqPreset.MELLOW -> "醇美"
    EqPreset.RELAXED -> "放松"
    EqPreset.VOCAL -> "原声"
    EqPreset.TREBLE_BOOST -> "高音增强"
    EqPreset.BASS_BOOST -> "低音增强"
    EqPreset.SPEECH -> "演说"
    EqPreset.MANUAL -> "手动"
    EqPreset.CUSTOM_1 -> "自定义 1"
    EqPreset.CUSTOM_2 -> "自定义 2"
}

fun SpeakToChatSensitivity.labelZh(): String = when (this) {
    SpeakToChatSensitivity.AUTO -> "自动"
    SpeakToChatSensitivity.HIGH -> "高灵敏度"
    SpeakToChatSensitivity.LOW -> "低灵敏度"
}

fun SpeakToChatDuration.labelZh(): String = when (this) {
    SpeakToChatDuration.SHORT_5S -> "短（约 5 秒）"
    SpeakToChatDuration.STANDARD_15S -> "标准（约 15 秒）"
    SpeakToChatDuration.LONG_30S -> "长（约 30 秒）"
    SpeakToChatDuration.MANUAL -> "不自动关闭（手动）"
}

fun AutoPowerOffMode.labelZh(): String = when (this) {
    AutoPowerOffMode.OFF_WHEN_REMOVED -> "摘下约 15 分钟后关机"
    AutoPowerOffMode.DO_NOT_TURN_OFF -> "不自动关机"
    AutoPowerOffMode.UNKNOWN -> "关机设置未读取"
}

fun NcAmbButtonFunction.labelZh(): String = when (this) {
    NcAmbButtonFunction.NC_AMB_OFF -> "降噪 / 环境声音 / 关闭"
    NcAmbButtonFunction.NC_AMB -> "降噪 / 环境声音"
    NcAmbButtonFunction.AMB_OFF -> "环境声音 / 关闭"
    NcAmbButtonFunction.NC_OFF -> "降噪 / 关闭"
}

fun VoiceAssistantMode.labelZh(): String = when (this) {
    VoiceAssistantMode.SYSTEM_DEFAULT -> "移动设备语音辅助功能"
    VoiceAssistantMode.GOOGLE_ASSISTANT -> "Google Assistant"
    VoiceAssistantMode.ALEXA -> "Amazon Alexa"
    VoiceAssistantMode.OFF -> "关闭"
    VoiceAssistantMode.XIAOWEI -> "腾讯小微"
    VoiceAssistantMode.UNKNOWN -> "未识别"
}

fun QuickAccessSlot.labelZh(): String = when (this) {
    QuickAccessSlot.NONE -> "未分配"
    QuickAccessSlot.SPOTIFY_TAP -> "Spotify Tap"
    QuickAccessSlot.ENDEL -> "Endel"
    QuickAccessSlot.QQ_MUSIC -> "QQ 音乐"
    QuickAccessSlot.UNKNOWN -> "未识别"
}

fun QuickAccessAction.labelZh(): String = when (this) {
    QuickAccessAction.NONE -> "无本地动作"
    QuickAccessAction.TOGGLE_VOICE_ANNOUNCEMENT -> "切换语音播报开关"
    QuickAccessAction.CYCLE_EQ_PRESET -> "循环切换 EQ 预设"
    QuickAccessAction.TOGGLE_MULTIPOINT_LOCK -> "锁定/解锁当前音频源"
    QuickAccessAction.ANNOUNCE_BATTERY_AND_TIME -> "播报当前电量与模式"
}

fun ShortcutCardId.labelZh(): String = when (this) {
    ShortcutCardId.AMBIENT_SOUND -> "环境声音控制"
    ShortcutCardId.EQUALIZER -> "均衡器"
    ShortcutCardId.ADAPTIVE_SOUND -> "自适应声音控制"
    ShortcutCardId.MULTIPOINT -> "同时连接到2台设备"
    ShortcutCardId.SPEAK_TO_CHAT -> "智能免摘"
    ShortcutCardId.CONNECTION_QUALITY -> "Bluetooth连接质量"
    ShortcutCardId.MEDIA_PLAYER -> "媒体播放与音压"
    ShortcutCardId.VOICE_ANNOUNCEMENT -> "语音播报开关"
    ShortcutCardId.DYNAMIC_CAPSULE -> "原生实况胶囊开关"
}
