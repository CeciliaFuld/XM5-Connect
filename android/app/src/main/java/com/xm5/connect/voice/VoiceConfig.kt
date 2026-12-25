package com.xm5.connect.voice

/**
 * Selectable synthesized audio cue style played before voice notifications.
 */
enum class SoundCueStyle(val displayName: String) {
    SOFT_CHIME("柔和提示音"),
    DOUBLE_PING("清脆双响"),
    SONY_BEEP("索尼风格滴声"),
    NONE("无提示音")
}

/**
 * Curated IM / messaging application entry shown in the per-app whitelist UI.
 */
data class VoiceAppPreset(
    val packageName: String,
    val label: String
)

/**
 * Installed Android Text-to-Speech engine selectable by the user.
 */
data class TtsEngineOption(
    val packageName: String,
    val label: String,
    val isSystemDefault: Boolean
)

/**
 * Available voice (音色) provided by the active Text-to-Speech engine.
 */
data class TtsVoiceOption(
    val name: String,
    val label: String,
    val localeTag: String,
    val isNetwork: Boolean,
    val quality: Int
)

/**
 * Persistent configuration for Notification Voice Announcements and Custom Audio Cues.
 */
data class VoiceConfig(
    val enabled: Boolean = false,
    val blockGroupChats: Boolean = true,
    val coalesceWindowSeconds: Int = 5,
    val maxChars: Int = 80,
    val speechRate: Float = 1.05f,
    val pitch: Float = 1.0f,
    val customChimeBeforeSpeech: Boolean = true,
    val cueStyle: SoundCueStyle = SoundCueStyle.SOFT_CHIME,
    val replaceModeSwitchTone: Boolean = false,
    val allowedPackages: Set<String> = DEFAULT_ALLOWED_PACKAGES,
    val blockedSenders: Set<String> = emptySet(),
    val forwardToPcWhenPcActive: Boolean = false,
    val allowedGroups: Set<String> = emptySet(),
    val codeReading: CodeReading = CodeReading.NOTICE,
    val chimeUri: String = "",
    val chimeVolume: Int = 12,
    val speechBoostDb: Int = 9,
    val pauseMusic: Boolean = false,
    val preferredEnginePackage: String = "",
    val preferredVoiceName: String = ""
) {
    companion object {
        const val PKG_WECHAT = "com.tencent.mm"
        const val PKG_QQ = "com.tencent.mobileqq"
        const val PKG_DINGTALK = "com.alibaba.android.rimet"
        const val PKG_FEISHU = "com.ss.android.lark"
        const val PKG_WEWORK = "com.tencent.wework"
        const val PKG_SMS = "com.android.mms"
        const val PKG_GOOGLE_MESSAGES = "com.google.android.apps.messaging"
        const val PKG_XIAOHONGSHU = "com.xingin.xhs"
        const val PKG_BILIBILI = "tv.danmaku.bili"
        const val PKG_XM5_TEST = "com.xm5.connect"

        val DEFAULT_ALLOWED_PACKAGES: Set<String> = setOf(
            PKG_WECHAT,
            PKG_QQ,
            PKG_DINGTALK,
            PKG_FEISHU,
            PKG_SMS,
            PKG_GOOGLE_MESSAGES,
            PKG_XM5_TEST
        )

        val APP_PRESETS: List<VoiceAppPreset> = listOf(
            VoiceAppPreset(PKG_WECHAT, "微信"),
            VoiceAppPreset(PKG_QQ, "QQ"),
            VoiceAppPreset(PKG_DINGTALK, "钉钉"),
            VoiceAppPreset(PKG_FEISHU, "飞书"),
            VoiceAppPreset(PKG_WEWORK, "企业微信"),
            VoiceAppPreset(PKG_SMS, "短信"),
            VoiceAppPreset(PKG_XIAOHONGSHU, "小红书"),
            VoiceAppPreset(PKG_BILIBILI, "哔哩哔哩")
        )

        val APP_DISPLAY_NAMES: Map<String, String> = mapOf(
            PKG_WECHAT to "微信",
            PKG_QQ to "QQ",
            PKG_DINGTALK to "钉钉",
            PKG_FEISHU to "飞书",
            PKG_WEWORK to "企业微信",
            PKG_SMS to "短信",
            PKG_GOOGLE_MESSAGES to "信息",
            PKG_XIAOHONGSHU to "小红书",
            PKG_BILIBILI to "哔哩哔哩",
            PKG_XM5_TEST to "XM5 测试"
        )

        fun appDisplayName(packageName: String): String {
            return APP_DISPLAY_NAMES[packageName]
                ?: packageName.substringAfterLast('.').ifBlank { "通知" }
        }

        /**
         * Formats raw Android TTS voice identifiers into concise human-readable Chinese labels.
         */
        fun formatVoiceLabel(
            name: String,
            localeTag: String,
            isNetwork: Boolean,
            quality: Int
        ): String {
            val langLabel = when {
                localeTag.startsWith("zh-CN", ignoreCase = true) ||
                    localeTag.startsWith("cmn-CN", ignoreCase = true) ||
                    localeTag.equals("zh", ignoreCase = true) -> "普通话"
                localeTag.startsWith("zh-HK", ignoreCase = true) ||
                    localeTag.startsWith("yue", ignoreCase = true) -> "粤语"
                localeTag.startsWith("zh-TW", ignoreCase = true) -> "中文（台湾）"
                localeTag.startsWith("en", ignoreCase = true) -> "英文"
                else -> localeTag.ifBlank { "系统音色" }
            }
            val qualityTag = when {
                quality >= 500 -> "极高音质"
                quality >= 400 -> "高音质"
                quality >= 300 -> "标准"
                else -> "基础"
            }
            val modeTag = if (isNetwork) "在线" else "离线"
            val shortToken = name
                .removeSuffix("-local")
                .removeSuffix("-network")
                .substringAfterLast('-')
                .substringAfterLast('_')
                .take(12)
                .ifBlank { name.take(12) }
            val displayToken = if (shortToken == "language") "语言默认" else shortToken
            return "$langLabel · $displayToken ($qualityTag/$modeTag)"
        }

        /**
         * Selects Chinese (`zh` / `cmn` / `yue`) voices first sorted by local-first and quality descending,
         * falling back to all voices if the active engine exposes no Chinese locale tags.
         */
        fun sortAndFilterVoices(voices: List<TtsVoiceOption>): List<TtsVoiceOption> {
            if (voices.isEmpty()) return emptyList()
            val chinese = voices.filter { option ->
                val tag = option.localeTag.lowercase()
                tag.startsWith("zh") || tag.startsWith("cmn") || tag.startsWith("yue")
            }
            val target = chinese.ifEmpty { voices }
            return target.sortedWith(
                compareByDescending<TtsVoiceOption> { !it.isNetwork }
                    .thenByDescending { it.quality }
                    .thenBy { it.label }
            )
        }
    }
}

const val GOOGLE_TTS = "com.google.android.tts"

/** A listening preset must never change notification sources or privacy rules. */
data class VoicePreset(
    val engine: String,
    val voice: String,
    val rate: Float,
    val pitch: Float,
    val boostDb: Int,
    val pauseMusic: Boolean
) {
    constructor(config: VoiceConfig) : this(
        config.preferredEnginePackage, config.preferredVoiceName, config.speechRate,
        config.pitch, config.speechBoostDb, config.pauseMusic
    )

    fun applyTo(config: VoiceConfig) = config.copy(
        preferredEnginePackage = engine, preferredVoiceName = voice,
        speechRate = rate, pitch = pitch, speechBoostDb = boostDb, pauseMusic = pauseMusic
    )
}
