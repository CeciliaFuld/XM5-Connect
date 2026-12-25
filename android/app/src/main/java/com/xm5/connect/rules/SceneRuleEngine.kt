package com.xm5.connect.rules

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.view.KeyEvent
import com.xm5.connect.data.SceneRuleEntity
import com.xm5.connect.data.Xm5Dao
import com.xm5.connect.data.Xm5Database
import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.EqPreset
import com.xm5.connect.model.HeadphoneRepository
import com.xm5.connect.ui.model.EqLibrary
import com.xm5.connect.ui.model.Preset
import com.xm5.connect.ui.model.labelZh
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Phase 3 local Adaptive Sound Control & Scene-based Listening engine.
 *
 * 100% on-device: matches sensor or manually overridden [UserActivityState] and explicit
 * scene triggers against local [SceneRuleEntity] rules, applies NC/AMB/EQ/Speak-to-Chat
 * presets directly to [HeadphoneRepository], and optionally dispatches media play / app launch.
 */
class SceneRuleEngine internal constructor(
    private val repository: HeadphoneRepository,
    private val dao: Xm5Dao?,
    val activityDetector: AdaptiveActivityDetector,
    private val mediaDispatcher: (targetPackageName: String?) -> Boolean,
    private val ioScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    internal val resolveEq: (String) -> Preset? = { id ->
        EqPreset.entries.find { it.name == id }?.let { Preset(id, it.labelZh(), it) }
    },
    private val markEq: (String?) -> Unit = {}
) {

    constructor(context: Context, repository: HeadphoneRepository) : this(
        repository = repository,
        dao = Xm5Database.getInstance(context.applicationContext).xm5Dao(),
        activityDetector = AdaptiveActivityDetector(context.applicationContext),
        mediaDispatcher = { pkg -> dispatchSystemMediaPlay(context.applicationContext, pkg) },
        resolveEq = { id -> EqLibrary.get(context.applicationContext).entries.find { it.id == id } },
        markEq = EqLibrary.get(context.applicationContext)::mark
    )

    private val _engineEnabled = MutableStateFlow(true)
    val engineEnabled: StateFlow<Boolean> = _engineEnabled.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    val adaptiveActivity: StateFlow<UserActivityState> = activityDetector.currentActivity
    val isManualActivityOverride: StateFlow<Boolean> = activityDetector.isManualOverride

    private val _rules = MutableStateFlow(defaultRules())
    val rules: StateFlow<List<SceneRuleEntity>> = _rules.asStateFlow()

    private val _recentTriggers = MutableStateFlow<List<String>>(emptyList())
    val recentTriggers: StateFlow<List<String>> = _recentTriggers.asStateFlow()

    private var activityObserverJob: Job? = null

    init {
        if (dao != null) {
            ioScope.launch {
                if (dao.getRuleCount() == 0) {
                    dao.upsertRules(defaultRules())
                }
                dao.observeAllRules().collect { stored ->
                    _rules.value = stored
                }
            }
        }
    }

    /**
     * Starts local activity detection and begins reacting to sensor activity transitions.
     */
    fun start() {
        if (_engineEnabled.value) {
            activityDetector.start()
        }
        if (activityObserverJob?.isActive == true) return
        activityObserverJob = ioScope.launch {
            adaptiveActivity.drop(1).collect { activity ->
                evaluateActivity(activity, triggeredBySensor = !isManualActivityOverride.value)
            }
        }
    }

    /**
     * Stops hardware sensor listeners and automatic rule observation.
     */
    fun stop() {
        activityObserverJob?.cancel()
        activityObserverJob = null
        activityDetector.stop()
    }

    /**
     * Master switch for the local adaptive & scene engine.
     */
    fun setEngineEnabled(enabled: Boolean) {
        _engineEnabled.value = enabled
        repository.toggleAdaptiveSoundPreview(enabled)
        if (enabled) {
            activityDetector.start()
            appendTriggerLog("已启用本地场景引擎")
        } else {
            activityDetector.stop()
            appendTriggerLog("已关闭本地场景引擎")
        }
    }

    /**
     * Temporarily pauses or resumes automatic rule execution without deleting or disabling rules.
     */
    fun setPaused(paused: Boolean) {
        _isPaused.value = paused
        appendTriggerLog(if (paused) "已临时暂停自动场景切换" else "已恢复自动场景切换")
    }

    /**
     * Enables or disables a single rule by [id] and persists the change to Room.
     */
    fun toggleRule(id: String, enabled: Boolean) {
        _rules.update { list ->
            list.map { if (it.id == id) it.copy(enabled = enabled) else it }
        }
        dao?.let { localDao ->
            ioScope.launch {
                localDao.updateRuleEnabled(id, enabled)
            }
        }
    }

    /**
     * Creates and persists a new custom local rule in Room and updates [rules].
     */
    fun addCustomRule(
        name: String,
        triggerType: String,
        triggerParam: String,
        targetAmbientMode: AmbientSoundMode,
        targetAmbientLevel: Int,
        targetFocusOnVoice: Boolean,
        targetEqPreset: EqPreset,
        autoPlayPackage: String? = null
    ): SceneRuleEntity = addCustomRule(
        name, triggerType, triggerParam, targetAmbientMode, targetAmbientLevel, targetFocusOnVoice,
        requireNotNull(resolveEq(targetEqPreset.name)), autoPlayPackage
    )

    internal fun addCustomRule(
        name: String,
        triggerType: String,
        triggerParam: String,
        targetAmbientMode: AmbientSoundMode,
        targetAmbientLevel: Int,
        targetFocusOnVoice: Boolean,
        preset: Preset,
        autoPlayPackage: String? = null
    ): SceneRuleEntity {
        val cleanName = name.trim().ifBlank { "自定义场景" }
        val cleanTriggerType = triggerType.trim().ifBlank { "CUSTOM" }.uppercase()
        val cleanTriggerParam = triggerParam.trim().ifBlank { cleanName }
        val cleanPackage = autoPlayPackage?.trim()?.takeIf { it.isNotEmpty() }
        val clampedLevel = targetAmbientLevel.coerceIn(0, 20)
        val category = if (cleanTriggerType.equals(TRIGGER_ACTIVITY, ignoreCase = true)) {
            CATEGORY_ADAPTIVE
        } else {
            CATEGORY_SCENE
        }

        val triggerSummary = when (cleanTriggerType) {
            TRIGGER_ACTIVITY -> {
                val actLabel = runCatching { UserActivityState.valueOf(cleanTriggerParam).labelZh }
                    .getOrDefault(cleanTriggerParam)
                "活动状态：$actLabel"
            }
            "MANUAL" -> "手动应用"
            "WIFI" -> "Wi-Fi 条件：$cleanTriggerParam"
            "TIME_RANGE", "TIME" -> "时间段：$cleanTriggerParam"
            "APP", "FOREGROUND_APP" -> "应用触发：$cleanTriggerParam"
            else -> "自定义条件：$cleanTriggerParam"
        }

        val modeLabel = when (targetAmbientMode) {
            AmbientSoundMode.NOISE_CANCELING -> "降噪"
            AmbientSoundMode.AMBIENT_SOUND ->
                if (targetFocusOnVoice) "环境声 $clampedLevel + 人声聚焦" else "环境声 $clampedLevel"
            AmbientSoundMode.OFF -> "关闭环境声"
        }
        val playSuffix = if (cleanPackage != null) " + 自动播放" else ""
        val actionSummary = "$modeLabel + EQ ${preset.name}$playSuffix"

        val nextPriority = (_rules.value.maxOfOrNull { it.priority } ?: 10) + 1
        val newRule = SceneRuleEntity(
            id = "custom_${UUID.randomUUID().toString().take(8)}",
            title = cleanName,
            category = category,
            triggerType = cleanTriggerType,
            triggerValue = cleanTriggerParam,
            triggerSummary = triggerSummary,
            actionSummary = actionSummary,
            targetAmbientMode = targetAmbientMode.name,
            targetAmbientLevel = clampedLevel,
            targetFocusOnVoice = targetFocusOnVoice,
            targetEqPreset = preset.id,
            enableSpeakToChat = null,
            autoPlayMedia = cleanPackage != null,
            targetPackageName = cleanPackage,
            enabled = true,
            priority = nextPriority
        )

        _rules.update { it + newRule }
        dao?.let { localDao ->
            ioScope.launch {
                localDao.upsertRule(newRule)
            }
        }
        appendTriggerLog("新增自定义规则「$cleanName」")
        return newRule
    }

    /**
     * Deletes a rule by [ruleId] from memory and Room. Returns `true` if a rule was removed.
     */
    fun deleteRule(ruleId: String): Boolean {
        val existing = _rules.value.firstOrNull { it.id == ruleId } ?: return false
        _rules.update { list -> list.filterNot { it.id == ruleId } }
        dao?.let { localDao ->
            ioScope.launch {
                localDao.deleteRuleById(ruleId)
            }
        }
        appendTriggerLog("已删除规则「${existing.title}」")
        return true
    }

    /**
     * Sets or clears a manual [UserActivityState] override.
     * When setting a non-null activity while engine is active & unpaused, evaluates immediately.
     */
    fun setActivityOverride(activity: UserActivityState?) {
        activityDetector.setManualOverride(activity)
        val effective = activity ?: adaptiveActivity.value
        evaluateActivity(effective, triggeredBySensor = false)
    }

    /**
     * Evaluates the matching enabled ADAPTIVE rule for [activity] if engine is enabled and not paused.
     * Returns the applied [SceneRuleEntity], or `null` if suppressed or no enabled rule matched.
     */
    fun evaluateActivity(
        activity: UserActivityState,
        triggeredBySensor: Boolean = false
    ): SceneRuleEntity? {
        if (!_engineEnabled.value || _isPaused.value) {
            return null
        }
        val matched = _rules.value
            .asSequence()
            .filter {
                it.enabled &&
                    it.triggerType.equals(TRIGGER_ACTIVITY, ignoreCase = true) &&
                    it.triggerValue.equals(activity.name, ignoreCase = true)
            }
            .sortedBy { it.priority }
            .firstOrNull() ?: return null

        if (!settingsReady(matched)) return null
        if (coordinate?.invoke(matched) == true) return matched
        val applied = applyRuleActions(
            rule = matched,
            originLabel = if (triggeredBySensor) "传感器判定「${activity.labelZh}」" else "状态切换「${activity.labelZh}」"
        )
        return matched.takeIf { applied }
    }

    /**
     * Immediately triggers any scene rule by [id], applying NC/AMB/EQ to [HeadphoneRepository]
     * and dispatching media play / optional app launch intent safely if configured.
     */
    fun triggerSceneManually(id: String): Boolean {
        val rule = _rules.value.firstOrNull { it.id == id } ?: return false
        return applyRuleActions(rule = rule, originLabel = "手动触发")
    }

    /**
     * Exports all current local rules as formatted JSON for backup or sharing.
     */
    fun exportRulesJson(): String {
        return RuleJsonCodec.encodeRules(_rules.value)
    }

    /**
     * Imports rules from JSON, replacing current rules if valid.
     * Returns `true` on success, `false` without mutating existing rules if malformed.
     */
    fun importRulesJson(json: String): Boolean {
        val parsed = RuleJsonCodec.decodeRules(json) ?: return false
        _rules.value = parsed
        dao?.let { localDao ->
            ioScope.launch {
                localDao.clearAllRules()
                localDao.upsertRules(parsed)
            }
        }
        appendTriggerLog("已导入 ${parsed.size} 条本地场景规则")
        return true
    }

    /**
     * Restores the pre-populated default XM5 Connect rules.
     */
    fun resetDefaultRules() {
        val defaults = defaultRules()
        _rules.value = defaults
        dao?.let { localDao ->
            ioScope.launch {
                localDao.clearAllRules()
                localDao.upsertRules(defaults)
            }
        }
        appendTriggerLog("已恢复默认本地场景规则")
    }

    @Volatile var coordinate: ((SceneRuleEntity) -> Boolean)? = null

    fun applyShared(rule: SceneRuleEntity, phoneAction: Boolean) {
        val effective = if (phoneAction) rule else rule.copy(autoPlayMedia = false, targetPackageName = null)
        applyRuleActions(effective, if (phoneAction) "手机自动场景" else "电脑场景")
    }

    fun changeRuleEq(ruleId: String, presetId: String) {
        val rule = rules.value.find { it.id == ruleId } ?: return
        val preset = resolveEq(presetId) ?: return
        val mode = AmbientSoundMode.entries.find { it.name == rule.targetAmbientMode } ?: return
        saveShared(rule.copy(targetEqPreset = preset.id, actionSummary = mode.labelZh() + " · EQ " + preset.name))
    }

    fun saveShared(rule: SceneRuleEntity) {
        _rules.update { list -> (list.filterNot { it.id == rule.id } + rule).sortedBy { it.priority } }
        dao?.let { ioScope.launch { it.upsertRule(rule) } }
    }

    fun moveRule(id: String, step: Int) {
        val ordered = _rules.value.sortedWith(compareBy({it.priority},{it.id})).toMutableList()
        val index = ordered.indexOfFirst { it.id == id }
        if (index == -1 || step !in listOf(-1,1) || index + step !in ordered.indices) return
        java.util.Collections.swap(ordered, index, index + step)
        val updated = ordered.mapIndexed { n, rule -> rule.copy(priority = n + 1) }
        _rules.value = updated
        dao?.let { ioScope.launch { it.upsertRules(updated) } }
    }

    private fun settingsReady(rule: SceneRuleEntity): Boolean {
        val current = repository.state.value
        return current.received(0x6617) && current.received(0x5600) &&
            (rule.enableSpeakToChat == null || current.received(0xF60C))
    }

    private fun applyRuleActions(rule: SceneRuleEntity, originLabel: String): Boolean {
        // Recheck after the shared-scene debounce. Never queue work for a future connection.
        if (!settingsReady(rule)) {
            if (originLabel == "手动触发") appendTriggerLog("已跳过「${rule.title}」 · 耳机未连接或状态尚未读齐")
            return false
        }
        // A deleted or not-yet-synced curve must never fall back to a different hardware slot.
        val targetMode = AmbientSoundMode.entries.find { it.name == rule.targetAmbientMode }
        val targetEq = resolveEq(rule.targetEqPreset)
        if (targetMode == null || targetEq == null) {
            val reason = if (targetEq == null) "EQ 预设不可用" else "环境声设置不可用"
            appendTriggerLog("已跳过「${rule.title}」 · $reason")
            return false
        }
        repository.setAmbientSound(
            mode = targetMode,
            level = rule.targetAmbientLevel.coerceIn(0, 20),
            focusOnVoice = rule.targetFocusOnVoice
        )
        if (targetEq.builtin != null) {
            markEq(null)
            repository.setEqPreset(targetEq.builtin)
        } else {
            markEq(targetEq.id)
            repository.setCustomEq(targetEq.curve.take(5), targetEq.curve.last(), useManual = true)
        }

        rule.enableSpeakToChat?.let { stcEnabled ->
            val current = repository.state.value
            repository.setSpeakToChat(
                enabled = stcEnabled,
                sensitivity = current.speakToChatSensitivity,
                duration = current.speakToChatDuration
            )
        }

        val mediaNote = if (rule.autoPlayMedia) {
            val dispatched = runCatching { mediaDispatcher(rule.targetPackageName) }.getOrDefault(false)
            if (dispatched) " · 已发送播放指令" else " · 未发送播放指令"
        } else {
            ""
        }

        appendTriggerLog("$originLabel → 「${rule.title}」 · EQ ${targetEq.name}$mediaNote")
        return true
    }

    private fun appendTriggerLog(message: String) {
        val timeText = runCatching { LocalTime.now().format(TIME_FORMATTER) }.getOrDefault("--:--")
        val entry = "$timeText · $message"
        _recentTriggers.update { existing ->
            (listOf(entry) + existing).take(MAX_TRIGGER_HISTORY)
        }
    }

    companion object {
        const val CATEGORY_ADAPTIVE = "ADAPTIVE"
        const val CATEGORY_SCENE = "SCENE"

        const val TRIGGER_ACTIVITY = "ACTIVITY"
        const val TRIGGER_COMMUTE = "COMMUTE"
        const val TRIGGER_FOCUS_OFFICE = "FOCUS_OFFICE"
        const val TRIGGER_WEAR_RESUME = "WEAR_RESUME"

        private const val MAX_TRIGGER_HISTORY = 20
        private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

        /**
         * Pre-populated default Adaptive Sound Control & Scene-based Listening rules.
         */
        fun defaultRules(): List<SceneRuleEntity> = listOf(
            SceneRuleEntity(
                id = "adaptive_still",
                title = "静止 · 深度降噪",
                category = CATEGORY_ADAPTIVE,
                triggerType = TRIGGER_ACTIVITY,
                triggerValue = UserActivityState.STILL.name,
                triggerSummary = "活动状态：正在停留",
                actionSummary = "降噪 + 手动 EQ",
                targetAmbientMode = AmbientSoundMode.NOISE_CANCELING.name,
                targetAmbientLevel = 0,
                targetFocusOnVoice = false,
                targetEqPreset = EqPreset.MANUAL.name,
                enableSpeakToChat = null,
                autoPlayMedia = false,
                targetPackageName = null,
                enabled = true,
                priority = 1
            ),
            SceneRuleEntity(
                id = "adaptive_walking",
                title = "步行 · 安全环境声",
                category = CATEGORY_ADAPTIVE,
                triggerType = TRIGGER_ACTIVITY,
                triggerValue = UserActivityState.WALKING.name,
                triggerSummary = "活动状态：正在步行",
                actionSummary = "环境声 12 + 人声聚焦",
                targetAmbientMode = AmbientSoundMode.AMBIENT_SOUND.name,
                targetAmbientLevel = 12,
                targetFocusOnVoice = true,
                targetEqPreset = EqPreset.VOCAL.name,
                enableSpeakToChat = null,
                autoPlayMedia = false,
                targetPackageName = null,
                enabled = true,
                priority = 2
            ),
            SceneRuleEntity(
                id = "adaptive_running",
                title = "跑步 · 户外通透",
                category = CATEGORY_ADAPTIVE,
                triggerType = TRIGGER_ACTIVITY,
                triggerValue = UserActivityState.RUNNING.name,
                triggerSummary = "活动状态：正在跑步",
                actionSummary = "环境声 16 + 欢快 EQ",
                targetAmbientMode = AmbientSoundMode.AMBIENT_SOUND.name,
                targetAmbientLevel = 16,
                targetFocusOnVoice = false,
                targetEqPreset = EqPreset.EXCITED.name,
                enableSpeakToChat = null,
                autoPlayMedia = false,
                targetPackageName = null,
                enabled = true,
                priority = 3
            ),
            SceneRuleEntity(
                id = "adaptive_in_vehicle",
                title = "乘车 · 隔绝轰鸣",
                category = CATEGORY_ADAPTIVE,
                triggerType = TRIGGER_ACTIVITY,
                triggerValue = UserActivityState.IN_VEHICLE.name,
                triggerSummary = "活动状态：正在乘车",
                actionSummary = "降噪 + 低音增强",
                targetAmbientMode = AmbientSoundMode.NOISE_CANCELING.name,
                targetAmbientLevel = 0,
                targetFocusOnVoice = false,
                targetEqPreset = EqPreset.BASS_BOOST.name,
                enableSpeakToChat = null,
                autoPlayMedia = false,
                targetPackageName = null,
                enabled = true,
                priority = 4
            ),
            SceneRuleEntity(
                id = "scene_commute_autoplay",
                title = "通勤自动播放",
                category = CATEGORY_SCENE,
                triggerType = TRIGGER_COMMUTE,
                triggerValue = "COMMUTE_START",
                triggerSummary = "场景：开始通勤 / 乘车出发",
                actionSummary = "降噪 + 低音增强 + 自动播放音乐",
                targetAmbientMode = AmbientSoundMode.NOISE_CANCELING.name,
                targetAmbientLevel = 0,
                targetFocusOnVoice = false,
                targetEqPreset = EqPreset.BASS_BOOST.name,
                enableSpeakToChat = false,
                autoPlayMedia = true,
                targetPackageName = null,
                enabled = true,
                priority = 10
            ),
            SceneRuleEntity(
                id = "scene_focus_office",
                title = "专注办公",
                category = CATEGORY_SCENE,
                triggerType = TRIGGER_FOCUS_OFFICE,
                triggerValue = "WORKDAY_FOCUS",
                triggerSummary = "场景：工作日专注学习/办公",
                actionSummary = "降噪 + 智能免摘 + 人声 EQ",
                targetAmbientMode = AmbientSoundMode.NOISE_CANCELING.name,
                targetAmbientLevel = 0,
                targetFocusOnVoice = false,
                targetEqPreset = EqPreset.VOCAL.name,
                enableSpeakToChat = true,
                autoPlayMedia = false,
                targetPackageName = null,
                enabled = true,
                priority = 11
            ),
            SceneRuleEntity(
                id = "scene_wear_resume",
                title = "戴上耳机继续播放",
                category = CATEGORY_SCENE,
                triggerType = TRIGGER_WEAR_RESUME,
                triggerValue = "HEADPHONE_WORN",
                triggerSummary = "场景：检测到佩戴耳机且媒体暂停",
                actionSummary = "降噪 + 手动 EQ + 恢复媒体播放",
                targetAmbientMode = AmbientSoundMode.NOISE_CANCELING.name,
                targetAmbientLevel = 0,
                targetFocusOnVoice = false,
                targetEqPreset = EqPreset.MANUAL.name,
                enableSpeakToChat = null,
                autoPlayMedia = true,
                targetPackageName = null,
                enabled = true,
                priority = 12
            )
        )

        private fun dispatchSystemMediaPlay(context: Context, targetPackageName: String?): Boolean {
            var launchedOrDispatched = false

            if (!targetPackageName.isNullOrBlank()) {
                runCatching {
                    val launchIntent = context.packageManager?.getLaunchIntentForPackage(targetPackageName)
                    if (launchIntent != null) {
                        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(launchIntent)
                        launchedOrDispatched = true
                    }
                }
            }

            runCatching {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                if (audioManager != null) {
                    val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY)
                    val up = KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY)
                    audioManager.dispatchMediaKeyEvent(down)
                    audioManager.dispatchMediaKeyEvent(up)
                    launchedOrDispatched = true
                }
            }

            return launchedOrDispatched
        }
    }
}
