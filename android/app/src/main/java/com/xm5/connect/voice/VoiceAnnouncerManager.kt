package com.xm5.connect.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Universal notification voice announcement manager supporting:
 * - System default TTS engine & custom TTS engine / voice (音色) selection
 * - `USAGE_MEDIA` + `STREAM_MUSIC` routing so speech always plays audibly over Bluetooth A2DP
 *   headphones even when the phone is in Silent or Vibrate mode
 * - Smooth Audio Ducking via `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`
 * - Synthesized pre-speech & mode-switch chimes, plus optional Phase 4 PC forwarding
 */
object VoiceAnnouncerManager {

    private const val PREFS_NAME = "xm5_voice_announcer_prefs"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_BLOCK_GROUP = "block_group_chats"
    private const val KEY_COALESCE_SEC = "coalesce_window_seconds"
    private const val KEY_MAX_CHARS = "max_chars"
    private const val KEY_SPEECH_RATE = "speech_rate"
    private const val KEY_PITCH = "pitch"
    private const val KEY_CUSTOM_CHIME = "custom_chime_before_speech"
    private const val KEY_CUE_STYLE = "sound_cue_style"
    private const val KEY_REPLACE_MODE_TONE = "replace_mode_switch_tone"
    private const val KEY_ALLOWED_PACKAGES = "allowed_packages"
    private const val KEY_BLOCKED_SENDERS = "blocked_senders"
    private const val KEY_FORWARD_TO_PC = "forward_to_pc_when_pc_active"
    private const val KEY_PREFERRED_ENGINE = "preferred_tts_engine"
    private const val KEY_PREFERRED_VOICE = "preferred_tts_voice"
    private const val MAX_LOG_ENTRIES = 30

    private data class PendingUtterance(
        val text: String,
        val key: String,
        val playChime: Boolean,
        val body: String = text,
        val app: String = ""
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val filter = VoiceAnnouncementFilter()
    private val initialized = AtomicBoolean(false)

    private var appContext: Context? = null
    private var prefs: SharedPreferences? = null
    private var audioManager: AudioManager? = null
    private var activeFocusRequest: AudioFocusRequest? = null
    private var engineGeneration = 0
    private var voiceReady = false
    private const val SAMPLE = "小林说，有空吗？我在你家楼下。"
    private val _presets = MutableStateFlow<Map<String, VoicePreset>>(emptyMap())
    val presets = _presets.asStateFlow()

    fun savePreset(slot: String) {
        val preset = VoicePreset(config.value)
        requireNotNull(prefs).edit()
            .putString("$slot.engine", preset.engine)
            .putString("$slot.voice", preset.voice)
            .putFloat("$slot.rate", preset.rate)
            .putFloat("$slot.pitch", preset.pitch)
            .putInt("$slot.boost", preset.boostDb)
            .putBoolean("$slot.pause", preset.pauseMusic)
            .apply()
        _presets.value += slot to preset
    }

    @Volatile
    private var textToSpeech: TextToSpeech? = null

    @Volatile
    private var ttsReady: Boolean = false

    @Volatile
    private var ttsInitializing: Boolean = false

    @Volatile
    private var activeEnginePackage: String = ""

    private var address: String? = null
    private var connectedAt = Long.MAX_VALUE
    private val queue = mutableListOf<PendingUtterance>()
    private var currentSpeechJob: Job? = null
    private var lastSpokenKey = ""
    private var lastSpokenAt = 0L
    private val player by lazy { HeadphoneSpeech(requireNotNull(appContext)) }

    var canSpeakNotice: (() -> Boolean)? = null
    var routeNotice: ((String, String, String) -> Boolean)? = null

    internal var canForwardAt: ((Long) -> Boolean)? = null
    fun accepts(time: Long) = config.value.enabled &&
        ((address != null && time >= connectedAt) || canForwardAt?.invoke(time) == true)

    fun releaseSession() {
        address = null
        connectedAt = Long.MAX_VALUE
        skipCurrent()
        recentGroups.value = emptyMap()
        engineGeneration++
        textToSpeech?.shutdown()
        textToSpeech = null
        ttsInitializing = false
        ttsReady = false
        customTone = null
    }

    fun setControl(target: String?) {
        if (target == address) return
        address = target
        connectedAt = if (target == null) Long.MAX_VALUE else System.currentTimeMillis()
        skipCurrent()
    }
    private val _config = MutableStateFlow(VoiceConfig())
    val config: StateFlow<VoiceConfig> = _config.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _currentUtterancePreview = MutableStateFlow<String?>(null)
    val currentUtterancePreview: StateFlow<String?> = _currentUtterancePreview.asStateFlow()

    private val _recentLogs = MutableStateFlow<List<String>>(emptyList())
    val recentLogs: StateFlow<List<String>> = _recentLogs.asStateFlow()

    private val _availableEngines = MutableStateFlow<List<TtsEngineOption>>(emptyList())
    val availableEngines: StateFlow<List<TtsEngineOption>> = _availableEngines.asStateFlow()

    private val _availableVoices = MutableStateFlow<List<TtsVoiceOption>>(emptyList())
    val availableVoices: StateFlow<List<TtsVoiceOption>> = _availableVoices.asStateFlow()

    private val _ttsStatus = MutableStateFlow("正在初始化系统语音引擎…")
    val ttsStatus: StateFlow<String> = _ttsStatus.asStateFlow()

    private val speechAudioAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    /**
     * Initializes SharedPreferences persistence, AudioManager, and Android TextToSpeech.
     * Safe to invoke multiple times from Activity, ViewModel, or NotificationListenerService.
     */
    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (!initialized.compareAndSet(false, true)) {
            if (textToSpeech == null && !ttsInitializing) {
                initTts(ctx, _config.value.preferredEnginePackage)
            }
            return
        }

        prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val sp = requireNotNull(prefs)
        _presets.value = listOf("A", "B").filter { sp.contains("$it.engine") }.associateWith { slot ->
            VoicePreset(
                sp.getString("$slot.engine", "")!!, sp.getString("$slot.voice", "")!!,
                sp.getFloat("$slot.rate", 1f), sp.getFloat("$slot.pitch", 1f),
                sp.getInt("$slot.boost", 0), sp.getBoolean("$slot.pause", false)
            )
        }
        val loaded = loadConfig(sp)
        _config.value = loaded
        initTts(ctx, loaded.preferredEnginePackage)
    }

    fun updateConfig(transform: (VoiceConfig) -> VoiceConfig) {
        setConfig(transform(_config.value))
    }

    fun setConfig(newConfig: VoiceConfig) {
        val sanitized = newConfig.copy(
            coalesceWindowSeconds = newConfig.coalesceWindowSeconds.coerceIn(0, 60),
            maxChars = newConfig.maxChars.coerceIn(20, 200),
            speechRate = newConfig.speechRate.coerceIn(0.6f, 2.0f),
            pitch = newConfig.pitch.coerceIn(0.6f, 1.5f)
        )
        val previous = _config.value
        if (sanitized == previous) return
        if (previous.enabled || _isSpeaking.value) skipCurrent()
        _config.value = sanitized
        prefs?.let { saveConfig(it, sanitized) }
        if (previous.preferredEnginePackage != sanitized.preferredEnginePackage) {
            initTts(requireNotNull(appContext), sanitized.preferredEnginePackage)
        } else if (ttsReady) {
            applyTtsParameters(sanitized)
            if (previous.preferredVoiceName != sanitized.preferredVoiceName) refreshTtsEnginesAndVoices()
        }
    }

    fun setEnabled(enabled: Boolean) {
        updateConfig { it.copy(enabled = enabled) }
        if (!enabled) {
            skipCurrent()
        }
    }

    /**
     * Toggles whether notifications from [pkg] are allowed to be read aloud.
     */
    fun toggleAllowedPackage(pkg: String, allowed: Boolean) {
        val normalized = pkg.trim()
        if (normalized.isEmpty()) return
        updateConfig { current ->
            val updated = if (allowed) {
                current.allowedPackages + normalized
            } else {
                current.allowedPackages - normalized
            }
            current.copy(allowedPackages = updated)
        }
    }

    /**
     * Immediately previews the selected or specified [SoundCueStyle] chime over `USAGE_MEDIA`
     * with transient ducking audio focus — even when TTS is not currently speaking.
     */
    private var customTone: Pair<String, Chime>? = null
    private var previewJob: Job? = null

    private suspend fun playChime(target: String, style: SoundCueStyle): Boolean {
        val gain = config.value.chimeVolume / 100f
        if (gain == 0f) return true
        val uri = config.value.chimeUri
        if (uri.isNotEmpty()) {
            val tone = try {
                customTone?.takeIf { it.first == uri }?.second ?: withTimeoutOrNull(10000) {
                    readChime(requireNotNull(appContext), android.net.Uri.parse(uri))
                }?.also { customTone = uri to it }
            } catch (e: java.io.IOException) {
                _ttsStatus.value = "提示音无法读取，请重新选择"
                null
            } catch (e: SecurityException) {
                _ttsStatus.value = "缺少提示音读取权限，请重新选择"
                null
            } catch (e: android.media.MediaCodec.CodecException) {
                _ttsStatus.value = "无法解码该提示音"
                null
            } catch (e: IllegalArgumentException) {
                _ttsStatus.value = "不支持的提示音格式"
                null
            }
            if (tone != null) return player.play(tone.bytes, tone.format, target, gain)
            return true // A missing chime must not discard the message.
        }
        val samples = VoiceChimeSynthesizer.generateNotificationChimePcm(style)
        val bytes = java.nio.ByteBuffer.allocate(samples.size * 2).order(java.nio.ByteOrder.nativeOrder())
        bytes.asShortBuffer().put(samples)
        val format = android.media.AudioFormat.Builder()
            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(VoiceChimeSynthesizer.SAMPLE_RATE).build()
        return player.play(bytes.array(), format, target, gain)
    }

    fun previewChime(style: SoundCueStyle? = null) {
        val target = address ?: return
        previewJob?.cancel()
        previewJob = scope.launch {
            if (!playChime(target, style ?: config.value.cueStyle)) _ttsStatus.value = "未确认耳机输出"
        }
    }

    /**
     * Updates the pre-speech [SoundCueStyle] and automatically previews the chime (when `style != NONE`).
     */
    fun setCueStyle(style: SoundCueStyle, preview: Boolean = true) {
        updateConfig { current ->
            current.copy(
                cueStyle = style, chimeUri = "",
                customChimeBeforeSpeech = style != SoundCueStyle.NONE
            )
        }
        if (preview && style != SoundCueStyle.NONE) {
            previewChime(style)
        }
    }

    /**
     * Refreshes the list of installed TTS engines and available voices from the active engine.
     */
    fun refreshTtsEnginesAndVoices() {
        val tts = textToSpeech
        if (tts == null) {
            appContext?.let { initTts(it, _config.value.preferredEnginePackage) }
            return
        }

        val defaultPkg = tts.defaultEngine
        val engines = tts.engines.map { info ->
            TtsEngineOption(
                packageName = info.name,
                label = info.label?.takeIf { it.isNotBlank() } ?: info.name,
                isSystemDefault = info.name == defaultPkg
            )
        }.sortedByDescending { it.isSystemDefault }
        _availableEngines.value = engines

        if (!ttsReady) return
        if (activeEnginePackage.isNotEmpty() && engines.none { it.packageName == activeEnginePackage }) {
            voiceReady = false
            _availableVoices.value = emptyList()
            _ttsStatus.value = "所选语音引擎未安装，请重新选择"
            return
        }
        voiceReady = selectOfflineVoice(tts, config.value.preferredVoiceName)

        val rawVoices = tts.voices.orEmpty().filter { it.isInstalledOffline() }.mapNotNull { voice ->
            val voiceName = voice.name ?: return@mapNotNull null
            val localeTag = voice.locale?.toLanguageTag().orEmpty()
            TtsVoiceOption(
                name = voiceName,
                label = VoiceConfig.formatVoiceLabel(
                    name = voiceName,
                    localeTag = localeTag,
                    isNetwork = voice.isNetworkConnectionRequired,
                    quality = voice.quality
                ),
                localeTag = localeTag,
                isNetwork = voice.isNetworkConnectionRequired,
                quality = voice.quality
            )
        }

        val chineseVoices = VoiceConfig.sortAndFilterVoices(rawVoices)
        // Google exposes a language alias for the same default voice listed above the choices.
        _availableVoices.value = chineseVoices.filterNot {
            (activeEnginePackage.ifBlank { defaultPkg.orEmpty() } == GOOGLE_TTS) &&
                it.name.endsWith("-language") && it.name != config.value.preferredVoiceName
        }
        updateTtsStatusText()
    }

    /**
     * Switches the active Android Text-to-Speech engine (pass empty string for System Default).
     * Cleanly shuts down and re-initializes the TTS binding, then refreshes available voices.
     */
    fun setPreferredEngine(packageName: String) {
        val normalized = packageName.trim()
        updateConfig {
            it.copy(
                preferredEnginePackage = normalized,
                preferredVoiceName = ""
            )
        }
    }

    fun setPreferredVoice(voiceName: String, preview: Boolean = true) {
        updateConfig { it.copy(preferredVoiceName = voiceName) }
        if (preview && voiceReady) previewPreset(VoicePreset(config.value))
    }

    /**
     * Speaks the current WH-1000XM5 battery level, active mode, and local time.
     * Designed for Quick Access double/triple-press custom triggers.
     */
    fun announceBatteryAndStatus(battery: Int, modeLabel: String, context: Context? = null) {
        context?.let { init(it) }
        val clampedBattery = battery.coerceIn(0, 100)
        val cleanMode = modeLabel.ifBlank { "当前模式" }
        val timeText = SimpleDateFormat("HH点mm分", Locale.getDefault()).format(Date())
        val sentence = "当前耳机电量百分之${clampedBattery}，模式为${cleanMode}，现在时间${timeText}。"
        speakAnnouncement(sentence)
    }

    val recentGroups = MutableStateFlow<Map<String, String>>(emptyMap())

    fun onNotificationReceived(
        packageName: String,
        title: String?,
        text: String?,
        conversationTitle: String? = null,
        isGroupConversation: Boolean = false,
        timestampMs: Long = System.currentTimeMillis(),
        shortcut: String? = null,
        notificationTitle: String = title.orEmpty()
    ) {
        if (!accepts(timestampMs)) return
        val currentConfig = _config.value
        val incoming = IncomingNotification(
            packageName = packageName,
            title = title.orEmpty(),
            text = text.orEmpty(),
            conversationTitle = conversationTitle,
            isGroupConversation = isGroupConversation,
            timestampMs = timestampMs
        )

        val app = VoiceConfig.appDisplayName(packageName)
        val chat = packageName == VoiceConfig.PKG_WECHAT || packageName == VoiceConfig.PKG_QQ
        val group = chat && filter.isGroupChat(incoming)
        val groupName = conversationTitle?.takeIf { it.isNotBlank() } ?: notificationTitle
        val id = groupKey(packageName, shortcut, groupName)
        if (group) {
            val label = "$app · $groupName"
            if (groupName.isNotBlank()) recentGroups.value =
                (recentGroups.value + (id to label)).entries.toList().takeLast(24).associate { it.toPair() }
            if (groupName.isBlank() || currentConfig.allowedGroups.none { it.substringBefore('\n') == id }) {
                appendLog("$app · 群聊未获准")
                return
            }
        }
        val prefsConfig = if (chat) currentConfig.copy(coalesceWindowSeconds = 0, blockGroupChats = false) else currentConfig
        when (val result = filter.evaluate(incoming, prefsConfig)) {
            is FilterResult.Rejected -> if (packageName in currentConfig.allowedPackages)
                appendLog("$app · 已过滤")
            is FilterResult.Accepted -> {
                val body = spokenBody(incoming.title, incoming.text, result.body, currentConfig.codeReading)
                if (body == null) {
                    appendLog("$app · 已跳过")
                    return
                }
                val notice = body == "收到一条验证码消息"
                val sender = if (group && result.sender == groupName)
                    body.substringBefore('：', "").substringBefore(':').takeIf { it.length in 1..32 }
                        ?: body.substringBefore(": ", "").takeIf { it.length in 1..32 }
                    else result.sender
                val phrase = if (group && result.sender == groupName && sender != null)
                    body.drop(sender.length + 1).trim() else body
                val first = when {
                    notice -> body
                    chat && !sender.isNullOrBlank() -> "${sender}说，$phrase"
                    else -> result.announcementText
                }
                val key = if (chat && !notice && !sender.isNullOrBlank()) "$id|$sender" else ""
                if (routeNotice?.invoke(first, key, phrase) == true || address == null) return
                queue.add(PendingUtterance(first, key, true, phrase, app))
                drain()
            }
        }
    }

    /** Use the same chime-free sentence for the active voice and both presets. */
    fun announceTestMessage(context: Context? = null) {
        context?.let { init(it) }
        previewPreset(VoicePreset(config.value))
    }

    /**
     * Immediately halts any active speech or chime and releases transient ducking audio focus.
     */
    fun skipCurrent() {
        previewJob?.cancel()
        queue.clear()
        lastSpokenKey = ""
        filter.reset()
        currentSpeechJob?.cancel()
        currentSpeechJob = null
        textToSpeech?.stop()
        activeFocusRequest?.let { abandonAudioFocus(it) }
        if (_isSpeaking.value) updateTtsStatusText()
        _isSpeaking.value = false
        _currentUtterancePreview.value = null
    }

    fun playModeSwitchCue(modeLabel: String, context: Context? = null) {
        context?.let { init(it) }
        if (!_config.value.replaceModeSwitchTone || address == null) return

        if (isSpeaking.value) return
        previewJob?.cancel()
        previewJob = scope.launch {
            val focus = requestSpeechFocus(false) ?: return@launch
            try {
                VoiceChimeSynthesizer.playModeSwitchChime(modeLabel)
            } finally {
                abandonAudioFocus(focus)
            }
        }
    }

    fun clearLogs() {
        _recentLogs.value = emptyList()
    }

    /**
     * Returns true if [Xm5NotificationListenerService] is enabled in Android Notification Access settings.
     */
    fun isNotificationListenerEnabled(context: Context): Boolean {
        val enabledListeners = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        val expectedComponent = ComponentName(context, Xm5NotificationListenerService::class.java)
        val flat = expectedComponent.flattenToString()
        val shortFlat = expectedComponent.flattenToShortString()
        return enabledListeners.split(':').any { entry ->
            entry.equals(flat, ignoreCase = true) ||
                entry.equals(shortFlat, ignoreCase = true) ||
                entry.endsWith(Xm5NotificationListenerService::class.java.simpleName)
        }
    }

    /**
     * Opens system Notification Listener Access settings so the user can grant access.
     */
    fun openNotificationListenerSettings(context: Context) {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    private fun speakAnnouncement(text: String) {
        if (address == null) {
            _ttsStatus.value = "请先连接 XM5 并将媒体输出切换到耳机"
            return
        }
        queue.add(PendingUtterance(text, "", playChime = true))
        drain()
    }

    private fun drain() {
        val target = address ?: return
        if (currentSpeechJob?.isActive == true || queue.isEmpty()) return
        if (!ttsReady) {
            if (!ttsInitializing) initTts(requireNotNull(appContext), config.value.preferredEnginePackage)
            return
        }
        val engine = textToSpeech ?: return
        if (!voiceReady) {
            queue.clear()
            updateTtsStatusText()
            return
        }
        previewJob?.cancel()
        currentSpeechJob = scope.launch {
            if (canSpeakNotice?.invoke() == false) {
                queue.removeAll { it.app.isNotEmpty() }
                if (queue.isEmpty()) return@launch
            }
            val focus = requestSpeechFocus(config.value.pauseMusic) ?: run {
                queue.clear()
                return@launch
            }
            // A short gap between sentences must not repeat the sender or chime.
            // Return audio focus between messages instead of holding music down.
            var previous = if (android.os.SystemClock.elapsedRealtime() - lastSpokenAt <= 5000L)
                lastSpokenKey else ""
            lastSpokenKey = ""
            try {
                while (queue.isNotEmpty()) {
                    val idx = if (previous.isEmpty()) 0 else queue.indexOfFirst { it.key == previous }.coerceAtLeast(0)
                    val item = queue.removeAt(idx)
                    if (item.app.isNotEmpty() && canSpeakNotice?.invoke() == false) continue
                    val follow = item.key.isNotEmpty() && item.key == previous
                    val cfg = config.value
                    if (player.target(target) == null || engine.voice?.isInstalledOffline() != true) {
                        _ttsStatus.value = "请确认 XM5 媒体输出和离线音色"
                        if (item.app.isNotEmpty()) appendLog(item.app + " · 未能确认耳机或离线音色")
                        queue.clear()
                        break
                    }
                    _isSpeaking.value = true
                    if (!follow && item.playChime && cfg.customChimeBeforeSpeech && (cfg.chimeUri.isNotEmpty() || cfg.cueStyle != SoundCueStyle.NONE)) {
                        if (!playChime(target, cfg.cueStyle)) {
                            queue.clear()
                            break
                        }
                    }
                    val success = player.speak(engine, if (follow) item.body else item.text, target, cfg.speechBoostDb)
                    if (!success) _ttsStatus.value = "语音合成失败或耳机输出已改变"
                    if (item.app.isNotEmpty()) appendLog(item.app + if (success) " · 已播报" else " · 播报失败")
                    if (!success) {
                        queue.clear()
                        break
                    }
                    previous = item.key
                    lastSpokenKey = previous
                    lastSpokenAt = android.os.SystemClock.elapsedRealtime()
                }
            } catch (e: java.io.IOException) {
                queue.clear()
                _ttsStatus.value = "无法读取语音数据"
                android.util.Log.w("XM5", "TTS audio I/O failed", e)
            } finally {
                _isSpeaking.value = false
                abandonAudioFocus(focus)
            }
        }
    }

    private fun initTts(context: Context, enginePackage: String) {
        if (textToSpeech != null) skipCurrent()
        val previous = textToSpeech
        textToSpeech = null
        ttsReady = false
        ttsInitializing = true
        val generation = ++engineGeneration
        _availableVoices.value = emptyList()
        voiceReady = false
        activeEnginePackage = enginePackage
        _ttsStatus.value = if (enginePackage.isBlank()) {
            "正在连接系统默认语音引擎…"
        } else {
            "正在连接语音引擎 $enginePackage…"
        }

        previous?.shutdown()

        val listener = TextToSpeech.OnInitListener { status ->
            if (generation != engineGeneration) return@OnInitListener
            ttsInitializing = false
            val tts = textToSpeech
            if (status == TextToSpeech.SUCCESS && tts != null) {
                applyTtsParameters(_config.value)
                tts.setOnUtteranceProgressListener(player)
                ttsReady = true
                refreshTtsEnginesAndVoices()

                scope.launch { drain() }
            } else {
                ttsReady = false
                _ttsStatus.value = "TTS 引擎初始化失败 (status=$status)，请在系统设置中检查文字转语音引擎"
                queue.clear()
            }
        }

        try {
            val engine = if (enginePackage.isBlank()) {
                TextToSpeech(context, listener)
            } else {
                TextToSpeech(context, listener, enginePackage)
            }
            textToSpeech = engine
        } catch (t: SecurityException) {
            ttsInitializing = false
            ttsReady = false
            _ttsStatus.value = "TTS 引擎创建异常：${t.message ?: t.javaClass.simpleName}"
        }
    }

    private fun android.speech.tts.Voice.isInstalledOffline() =
        !isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in features.orEmpty()

    private fun selectOfflineVoice(tts: TextToSpeech, name: String): Boolean {
        if (name.isBlank()) {
            tts.setLanguage(Locale.SIMPLIFIED_CHINESE)
            val current = tts.voice
            if (current != null && current.isInstalledOffline() &&
                current.locale.language in setOf("zh", "cmn", "chn")) return true
        }
        val voices = tts.voices.orEmpty().filter { it.isInstalledOffline() }
        val target = if (name.isNotBlank()) {
            voices.firstOrNull { it.name == name }
        } else {
            voices.filter { it.locale.language in setOf("zh", "cmn", "chn") }
                .sortedWith(compareByDescending<android.speech.tts.Voice> { it.locale.country == "CN" }
                    .thenByDescending { it.quality }.thenBy { it.name }).firstOrNull()
        } ?: return false
        return tts.setVoice(target) == TextToSpeech.SUCCESS && tts.voice?.name == target.name
    }

    /** Audition saved settings without routing incoming notifications through the test engine. */
    fun previewPreset(preset: VoicePreset) {
        val target = address
        if (target == null || player.target(target) == null) {
            _ttsStatus.value = "请先连接 XM5 并将媒体输出切换到耳机"
            return
        }
        if (currentSpeechJob?.isActive == true) return
        if (preset.engine.isNotEmpty() && availableEngines.value.none { it.packageName == preset.engine }) {
            _ttsStatus.value = "预设引擎未安装"
            return
        }
        val context = requireNotNull(appContext)
        previewJob?.cancel()
        previewJob = scope.launch {
            val ready = CompletableDeferred<Int>()
            val engine = TextToSpeech(context, { ready.complete(it) }, preset.engine.ifBlank { null })
            _isSpeaking.value = true
            _ttsStatus.value = "正在准备试听…"
            var focus: AudioFocusRequest? = null
            try {
                if (withTimeoutOrNull(8000) { ready.await() } != TextToSpeech.SUCCESS ||
                    !selectOfflineVoice(engine, preset.voice)) {
                    _ttsStatus.value = "预设音色不可用，请检查离线语音包"
                    return@launch
                }
                engine.setSpeechRate(preset.rate)
                engine.setPitch(preset.pitch)
                val samplePlayer = HeadphoneSpeech(context)
                engine.setOnUtteranceProgressListener(samplePlayer)
                focus = requestSpeechFocus(preset.pauseMusic) ?: return@launch
                if (samplePlayer.speak(engine, SAMPLE, target, preset.boostDb)) updateTtsStatusText()
                else _ttsStatus.value = "试听失败，请检查离线音色和耳机输出"
            } catch (error: java.io.IOException) {
                android.util.Log.w("XM5", "Preview audio I/O failed", error)
                _ttsStatus.value = "无法读取试听音频"
            } finally {
                focus?.let { abandonAudioFocus(it) }
                engine.shutdown()
                if (currentSpeechJob?.isActive != true) _isSpeaking.value = false
            }
        }
    }

    private fun updateTtsStatusText() {
        val tts = textToSpeech
        if (tts == null || !ttsReady) return

        if (!voiceReady) {
            _ttsStatus.value = "未找到可用的离线音色，请安装中文语音包或重新选择音色"
            return
        }
        val effectivePkg = activeEnginePackage.ifBlank {
            tts.defaultEngine.orEmpty()
        }
        val engineLabel = _availableEngines.value
            .firstOrNull { it.packageName == effectivePkg }
            ?.label
            ?.takeIf { it.isNotBlank() }
            ?: effectivePkg.ifBlank { "系统默认" }

        val activeVoiceName = _config.value.preferredVoiceName.ifBlank {
            tts.voice?.name.orEmpty()
        }
        val voiceLabel = _availableVoices.value
            .firstOrNull { it.name == activeVoiceName }
            ?.label
            ?: activeVoiceName.ifBlank { "引擎默认" }

        _ttsStatus.value = "已就绪 · 引擎: $engineLabel · 音色: $voiceLabel"
    }

    private fun applyTtsParameters(config: VoiceConfig) {
        val tts = textToSpeech ?: return
        tts.setAudioAttributes(speechAudioAttributes)
        tts.setSpeechRate(config.speechRate)
        tts.setPitch(config.pitch)
    }

    private fun requestSpeechFocus(pauseMusic: Boolean): AudioFocusRequest? {
        val gain = if (pauseMusic) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
            else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        lateinit var request: AudioFocusRequest
        request = AudioFocusRequest.Builder(gain)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener { change ->
                if (change < 0 && activeFocusRequest === request) skipCurrent()
            }
            .build()
        if (requireNotNull(audioManager).requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            _ttsStatus.value = "暂时无法获取音频焦点，已跳过播报"
            return null
        }
        activeFocusRequest = request
        return request
    }

    private fun abandonAudioFocus(request: AudioFocusRequest) {
        if (request !== activeFocusRequest) return
        activeFocusRequest = null
        requireNotNull(audioManager).abandonAudioFocusRequest(request)
    }

    private fun loadConfig(sp: SharedPreferences): VoiceConfig {
        val savedAllowed = sp.getStringSet(KEY_ALLOWED_PACKAGES, null)
        val savedBlocked = sp.getStringSet(KEY_BLOCKED_SENDERS, null)
        val savedCueStyle = sp.getString(KEY_CUE_STYLE, SoundCueStyle.SOFT_CHIME.name)
        val cueStyle = SoundCueStyle.entries.firstOrNull { it.name == savedCueStyle }
            ?: SoundCueStyle.SOFT_CHIME
        return VoiceConfig(
            enabled = sp.getBoolean(KEY_ENABLED, false),
            blockGroupChats = sp.getBoolean(KEY_BLOCK_GROUP, true),
            coalesceWindowSeconds = sp.getInt(KEY_COALESCE_SEC, 5),
            maxChars = sp.getInt(KEY_MAX_CHARS, 80),
            speechRate = sp.getFloat(KEY_SPEECH_RATE, 1.05f),
            pitch = sp.getFloat(KEY_PITCH, 1.0f),
            customChimeBeforeSpeech = sp.getBoolean(KEY_CUSTOM_CHIME, true),
            cueStyle = cueStyle,
            replaceModeSwitchTone = sp.getBoolean(KEY_REPLACE_MODE_TONE, false),
            allowedPackages = savedAllowed?.toSet() ?: VoiceConfig.DEFAULT_ALLOWED_PACKAGES,
            blockedSenders = savedBlocked?.toSet() ?: emptySet(),
            allowedGroups = sp.getStringSet("groups", emptySet()).orEmpty().toSet(),
            codeReading = CodeReading.valueOf(sp.getString("codes", CodeReading.NOTICE.name)!!),
            chimeUri = sp.getString("chime", "").orEmpty(),
            chimeVolume = sp.getInt("chime_volume", VoiceConfig().chimeVolume).coerceIn(0, 100),
            speechBoostDb = sp.getInt("speech_boost_db", VoiceConfig().speechBoostDb).coerceIn(0, 12),
            pauseMusic = sp.getBoolean("pause_music", false),
            forwardToPcWhenPcActive = false,
            preferredEnginePackage = sp.getString(KEY_PREFERRED_ENGINE, "").orEmpty(),
            preferredVoiceName = sp.getString(KEY_PREFERRED_VOICE, "").orEmpty()
        )
    }

    private fun saveConfig(sp: SharedPreferences, config: VoiceConfig) {
        sp.edit()
            .putBoolean(KEY_ENABLED, config.enabled)
            .putBoolean(KEY_BLOCK_GROUP, config.blockGroupChats)
            .putInt(KEY_COALESCE_SEC, config.coalesceWindowSeconds)
            .putInt(KEY_MAX_CHARS, config.maxChars)
            .putFloat(KEY_SPEECH_RATE, config.speechRate)
            .putFloat(KEY_PITCH, config.pitch)
            .putBoolean(KEY_CUSTOM_CHIME, config.customChimeBeforeSpeech)
            .putString(KEY_CUE_STYLE, config.cueStyle.name)
            .putBoolean(KEY_REPLACE_MODE_TONE, config.replaceModeSwitchTone)
            .putStringSet(KEY_ALLOWED_PACKAGES, config.allowedPackages.toSet())
            .putStringSet(KEY_BLOCKED_SENDERS, config.blockedSenders.toSet())
            .putBoolean(KEY_FORWARD_TO_PC, false)
            .putStringSet("groups", config.allowedGroups)
            .putString("codes", config.codeReading.name)
            .putString("chime", config.chimeUri)
            .putInt("chime_volume", config.chimeVolume)
            .putInt("speech_boost_db", config.speechBoostDb)
            .putBoolean("pause_music", config.pauseMusic)
            .putString(KEY_PREFERRED_ENGINE, config.preferredEnginePackage)
            .putString(KEY_PREFERRED_VOICE, config.preferredVoiceName)
            .apply()
    }

    internal fun appendLog(message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val entry = "[$time] $message"
        val updated = (listOf(entry) + _recentLogs.value).take(MAX_LOG_ENTRIES)
        _recentLogs.value = updated
    }
}
