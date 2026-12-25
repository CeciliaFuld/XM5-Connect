package com.xm5.connect.capsule

import com.xm5.connect.sessionStopped

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.ContextCompat
import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.ConnectionState
import com.xm5.connect.model.HeadphoneState
import com.xm5.connect.ui.model.EqLibrary
import com.xm5.connect.voice.VoiceAnnouncerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

internal fun HeadphoneState.canControl(id: Int): Boolean =
    connectionState == ConnectionState.CONNECTED && received(0x6617) && received(id)

/**
 * Singleton state machine & lifecycle controller for the Live Capsule feature.
 *
 * Defaults to [CapsuleMode.NATIVE_LIVE_UPDATE] (Android 16+ Native Live Updates /
 * realme GT6 Fluid Cloud via [NativeLiveCapsuleManager]) so it never conflicts with
 * native system capsules. [CapsuleMode.LEGACY_OVERLAY] remains opt-in only.
 */
object DynamicCapsuleController {

    private const val PREFS_NAME = "xm5_dynamic_capsule_prefs"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_CAPSULE_MODE = "capsule_mode"
    private const val KEY_USE_ACCESSIBILITY = "use_accessibility_overlay"
    private const val KEY_OFFSET_X = "offset_x_dp"
    private const val KEY_OFFSET_Y = "offset_y_dp"
    private const val KEY_PILL_WIDTH = "pill_width_dp"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val initialized = AtomicBoolean(false)

    private var prefs: SharedPreferences? = null
    private var appContext: Context? = null
    private var stateCollectorJob: Job? = null
    private var autoCollapseJob: Job? = null
    private var accessibilityServiceRef: WeakReference<CapsuleAccessibilityService>? = null

    @Volatile
    private var onCycleEqAction: (() -> Unit)? = null

    @Volatile
    private var onModeChangeAction: ((AmbientSoundMode) -> Unit)? = null

    @Volatile
    private var onToggleVoiceAction: (() -> Unit)? = null

    @Volatile
    private var onSkipVoiceAction: (() -> Unit)? = null

    private var lastConnectionState: ConnectionState = ConnectionState.DISCONNECTED

    private val _config = MutableStateFlow(CapsuleConfig())
    val config: StateFlow<CapsuleConfig> = _config.asStateFlow()

    private val _activeMode = MutableStateFlow(CapsuleUiMode.HIDDEN)
    val activeMode: StateFlow<CapsuleUiMode> = _activeMode.asStateFlow()

    private val _isOverlayRunning = MutableStateFlow(false)
    val isOverlayRunning: StateFlow<Boolean> = _isOverlayRunning.asStateFlow()

    private val _isAccessibilityServiceBound = MutableStateFlow(false)
    val isAccessibilityServiceBound: StateFlow<Boolean> = _isAccessibilityServiceBound.asStateFlow()

    val nativeCapsuleDiagnostics: StateFlow<String> = NativeLiveCapsuleManager.diagnostics

    private val _headphoneState = MutableStateFlow(HeadphoneState())
    internal val headphoneState: StateFlow<HeadphoneState> = _headphoneState.asStateFlow()

    private val _voicePreviewOverride = MutableStateFlow<String?>(null)
    internal val voicePreviewOverride: StateFlow<String?> = _voicePreviewOverride.asStateFlow()

    /**
     * Loads persisted capsule settings and subscribes to [VoiceAnnouncerManager] speech updates.
     */
    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (!initialized.compareAndSet(false, true)) return

        prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _config.value = loadConfig(prefs!!)
        NativeLiveCapsuleManager.refreshDiagnostics(ctx)

        scope.launch {
            VoiceAnnouncerManager.isSpeaking.collect { speaking ->
                if (!_config.value.enabled && !_isOverlayRunning.value) return@collect
                if (speaking) {
                    autoCollapseJob?.cancel()
                    _voicePreviewOverride.value = null
                    _activeMode.value = CapsuleUiMode.VOICE_READING
                    syncNativeCapsuleIfActive()
                } else if (_activeMode.value == CapsuleUiMode.VOICE_READING &&
                    _voicePreviewOverride.value == null
                ) {
                    _activeMode.value = if (_config.value.enabled) {
                        CapsuleUiMode.COMPACT_STATUS
                    } else {
                        CapsuleUiMode.HIDDEN
                    }
                    syncNativeCapsuleIfActive()
                }
            }
        }
    }

    /**
     * Updates capsule configuration and persists it.
     */
    fun updateConfig(transform: (CapsuleConfig) -> CapsuleConfig) {
        updateConfig(transform(_config.value))
    }

    fun updateConfig(newConfig: CapsuleConfig) {
        val prev = _config.value
        val clamped = newConfig.clamped()
        _config.value = clamped
        prefs?.let { saveConfig(it, clamped) }

        val ctx = appContext ?: return
        val modeChanged = prev.capsuleMode != clamped.capsuleMode
        val a11yChanged = prev.useAccessibilityOverlay != clamped.useAccessibilityOverlay

        if (clamped.enabled && (modeChanged || a11yChanged)) {
            startCapsule(ctx)
        } else if (!clamped.enabled && prev.enabled) {
            stopCapsule(ctx)
        }
    }

    /**
     * Convenience helper to switch between [CapsuleMode.NATIVE_LIVE_UPDATE] and [CapsuleMode.LEGACY_OVERLAY].
     */
    fun setCapsuleMode(mode: CapsuleMode, context: Context? = null) {
        context?.let { init(it) }
        updateConfig { it.copy(capsuleMode = mode) }
    }

    /**
     * Starts the Live Capsule in the configured [CapsuleMode].
     * - In [CapsuleMode.NATIVE_LIVE_UPDATE]: publishes the native Android 16 Live Update /
     *   realme GT6 Fluid Cloud notification and shuts down any legacy overlay.
     * - In [CapsuleMode.LEGACY_OVERLAY]: starts the opt-in WindowManager overlay.
     */
    fun startCapsule(context: Context): Boolean {
        init(context)
        val ctx = context.applicationContext
        val current = _config.value

        return when (current.capsuleMode) {
            CapsuleMode.NATIVE_LIVE_UPDATE -> {
                // Ensure legacy overlay never runs alongside native Fluid Cloud.
                stopLegacyOverlayHosts(ctx)

                val updated = current.copy(enabled = true)
                _config.value = updated
                prefs?.let { saveConfig(it, updated) }

                if (_activeMode.value == CapsuleUiMode.HIDDEN) {
                    _activeMode.value = CapsuleUiMode.COMPACT_STATUS
                }
                val published = NativeLiveCapsuleManager.publishOrUpdate(
                    context = ctx,
                    state = _headphoneState.value,
                    uiMode = _activeMode.value,
                    voicePreview = _voicePreviewOverride.value
                        ?: VoiceAnnouncerManager.currentUtterancePreview.value
                )
                _isOverlayRunning.value = published
                published
            }

            CapsuleMode.LEGACY_OVERLAY -> {
                NativeLiveCapsuleManager.cancel(ctx)
                val useA11y = current.useAccessibilityOverlay && isAccessibilityServiceEnabled(ctx)
                if (!useA11y && !canDrawOverlays(ctx)) {
                    return false
                }

                val updated = current.copy(enabled = true)
                _config.value = updated
                prefs?.let { saveConfig(it, updated) }

                if (_activeMode.value == CapsuleUiMode.HIDDEN) {
                    _activeMode.value = CapsuleUiMode.COMPACT_STATUS
                }

                if (useA11y) {
                    ctx.stopService(Intent(ctx, DynamicCapsuleService::class.java))
                    val service = accessibilityServiceRef?.get()
                    if (service != null) {
                        service.showOverlay()
                        true
                    } else if (canDrawOverlays(ctx)) {
                        startForegroundCapsuleService(ctx)
                        true
                    } else {
                        false
                    }
                } else {
                    accessibilityServiceRef?.get()?.hideOverlay()
                    startForegroundCapsuleService(ctx)
                    true
                }
            }
        }
    }

    /**
     * Stops both the native Live Update capsule and any legacy overlay service.
     */
    fun stopCapsule(context: Context, preserveSetting: Boolean = false) {
        init(context)
        val ctx = context.applicationContext
        autoCollapseJob?.cancel()
        _voicePreviewOverride.value = null

        if (preserveSetting) {
            onModeChangeAction = null
            onCycleEqAction = null
            onToggleVoiceAction = null
            onSkipVoiceAction = null
            stateCollectorJob?.cancel()
        } else {
            val updated = _config.value.copy(enabled = false)
            _config.value = updated
            prefs?.let { saveConfig(it, updated) }
        }
        _activeMode.value = CapsuleUiMode.HIDDEN

        NativeLiveCapsuleManager.cancel(ctx)
        stopLegacyOverlayHosts(ctx)
        _isOverlayRunning.value = false
    }

    /**
     * Previews the WH-1000XM5 connection capsule for 3.2 seconds.
     */
    fun previewConnectionPopup(context: Context) {
        ensureRunningForPreview(context)
        _voicePreviewOverride.value = null
        _activeMode.value = CapsuleUiMode.CONNECTION_POPUP
        syncNativeCapsuleIfActive()
        scheduleAutoCollapse(durationMs = 3_200L)
    }

    /**
     * Previews the voice-reading state (native `"播报中"` chip + `跳过播报` button, or legacy waveform).
     */
    fun previewVoiceWaveform(context: Context) {
        ensureRunningForPreview(context)
        _voicePreviewOverride.value = "微信 · 测试联系人：正在播报语音消息…"
        _activeMode.value = CapsuleUiMode.VOICE_READING
        syncNativeCapsuleIfActive()
        scheduleAutoCollapse(durationMs = 4_200L, clearPreviewText = true)
    }

    fun collapseToCompact() {
        autoCollapseJob?.cancel()
        _voicePreviewOverride.value = null
        _activeMode.value = if (_config.value.enabled || _isOverlayRunning.value) {
            CapsuleUiMode.COMPACT_STATUS
        } else {
            CapsuleUiMode.HIDDEN
        }
        syncNativeCapsuleIfActive()
    }

    /**
     * Binds headphone repository controls and live [HeadphoneState] flow into the capsule.
     */
    fun bindHeadphoneActions(
        onModeChange: (AmbientSoundMode) -> Unit,
        onCycleEq: () -> Unit,
        onToggleVoice: () -> Unit,
        onSkipVoice: () -> Unit,
        stateFlow: StateFlow<HeadphoneState>
    ) {
        onModeChangeAction = onModeChange
        onCycleEqAction = onCycleEq
        onToggleVoiceAction = onToggleVoice
        onSkipVoiceAction = onSkipVoice

        stateCollectorJob?.cancel()
        lastConnectionState = stateFlow.value.connectionState
        _headphoneState.value = stateFlow.value

        stateCollectorJob = scope.launch {
            // Two named curves can have identical values and share the MANUAL hardware slot.
            appContext?.let { context ->
                val library = EqLibrary.get(context)
                launch {
                    snapshotFlow { library.entries to library.activeId }.drop(1).collect {
                        if (_headphoneState.value.canControl(0x5600)) syncNativeCapsuleIfActive()
                    }
                }
            }
            stateFlow.collect { state ->
                val previous = _headphoneState.value
                val previousConnection = lastConnectionState
                lastConnectionState = state.connectionState
                _headphoneState.value = state

                if (previousConnection != ConnectionState.CONNECTED &&
                    state.connectionState == ConnectionState.CONNECTED &&
                    (_isOverlayRunning.value || _config.value.enabled) &&
                    _activeMode.value != CapsuleUiMode.VOICE_READING
                ) {
                    _activeMode.value = CapsuleUiMode.CONNECTION_POPUP
                    syncNativeCapsuleIfActive()
                    scheduleAutoCollapse(durationMs = 3_200L)
                } else if (previousConnection != state.connectionState ||
                    previous.ambientSoundMode != state.ambientSoundMode ||
                    previous.ambientSoundLevel != state.ambientSoundLevel ||
                    previous.batteryLevel != state.batteryLevel || previous.isCharging != state.isCharging ||
                    previous.codec != state.codec || previous.colorway != state.colorway ||
                    previous.deviceName != state.deviceName ||
                    previous.eqPreset != state.eqPreset || previous.eqBands != state.eqBands ||
                    previous.clearBass != state.clearBass || previous.received(0x5600) != state.received(0x5600)) {
                    // Refresh only when the visible controls change.
                    syncNativeCapsuleIfActive()
                }
            }
        }
    }

    // --- Native Android 16 Live Updates / Fluid Cloud helpers ---

    fun isPromotedOngoingSupported(): Boolean = NativeLiveCapsuleManager.isPromotedOngoingSupported()

    fun hasPostNotificationsPermission(context: Context): Boolean =
        NativeLiveCapsuleManager.hasPostNotificationsPermission(context)

    fun canPostPromotedNotifications(context: Context): Boolean =
        NativeLiveCapsuleManager.canPostPromotedNotifications(context)

    fun openPromotedNotificationSettings(context: Context) =
        NativeLiveCapsuleManager.openPromotedNotificationSettings(context)

    fun refreshNativeDiagnostics(context: Context): String =
        NativeLiveCapsuleManager.refreshDiagnostics(context)

    // --- Legacy overlay permission helpers ---

    fun canDrawOverlays(context: Context): Boolean {
        return Settings.canDrawOverlays(context)
    }

    fun openOverlayPermissionSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val expected = ComponentName(context, CapsuleAccessibilityService::class.java)
        val flat = expected.flattenToString()
        val shortFlat = expected.flattenToShortString()
        return enabledServices.split(':').any { entry ->
            entry.equals(flat, ignoreCase = true) ||
                entry.equals(shortFlat, ignoreCase = true) ||
                entry.endsWith(CapsuleAccessibilityService::class.java.simpleName)
        }
    }

    fun openAccessibilitySettings(context: Context) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    internal fun cycleMode() {
        val next = when (headphoneState.value.ambientSoundMode) {
            AmbientSoundMode.NOISE_CANCELING -> AmbientSoundMode.AMBIENT_SOUND
            AmbientSoundMode.AMBIENT_SOUND -> AmbientSoundMode.OFF
            AmbientSoundMode.OFF -> AmbientSoundMode.NOISE_CANCELING
        }
        dispatchModeChange(next)
    }

    internal fun dispatchModeChange(mode: AmbientSoundMode) {
        if (!headphoneState.value.canControl(0x6617)) return
        onModeChangeAction?.invoke(mode)
        scheduleAutoCollapse(durationMs = 6_000L)
    }

    internal fun cycleEq() {
        if (!headphoneState.value.canControl(0x5600)) return
        onCycleEqAction?.invoke()
        scheduleAutoCollapse(durationMs = 6_000L)
    }

    internal fun dispatchToggleVoice() {
        val customAction = onToggleVoiceAction
        if (customAction != null) {
            customAction.invoke()
        } else {
            VoiceAnnouncerManager.setEnabled(!VoiceAnnouncerManager.config.value.enabled)
        }
        scheduleAutoCollapse(durationMs = 4_500L)
    }

    internal fun dispatchSkipVoice() {
        _voicePreviewOverride.value = null
        val customAction = onSkipVoiceAction
        if (customAction != null) {
            customAction.invoke()
        } else {
            VoiceAnnouncerManager.skipCurrent()
        }
        collapseToCompact()
    }

    internal fun setOverlayRunning(running: Boolean) {
        _isOverlayRunning.value = running
        if (!running && !_config.value.enabled) {
            _activeMode.value = CapsuleUiMode.HIDDEN
        }
    }

    internal fun onAccessibilityServiceConnected(service: CapsuleAccessibilityService) {
        accessibilityServiceRef = WeakReference(service)
        _isAccessibilityServiceBound.value = true
        if (service.sessionStopped()) return
        init(service)
        val cfg = _config.value
        if (cfg.enabled &&
            cfg.capsuleMode == CapsuleMode.LEGACY_OVERLAY &&
            cfg.useAccessibilityOverlay
        ) {
            service.stopService(Intent(service, DynamicCapsuleService::class.java))
            if (_activeMode.value == CapsuleUiMode.HIDDEN) {
                _activeMode.value = CapsuleUiMode.COMPACT_STATUS
            }
            service.showOverlay()
        }
    }

    internal fun onAccessibilityServiceDisconnected() {
        accessibilityServiceRef = null
        _isAccessibilityServiceBound.value = false
    }

    private fun syncNativeCapsuleIfActive() {
        val ctx = appContext ?: return
        val cfg = _config.value
        if (cfg.capsuleMode != CapsuleMode.NATIVE_LIVE_UPDATE) return
        if (!cfg.enabled && !NativeLiveCapsuleManager.isActive.value) return

        val mode = _activeMode.value
        if (mode == CapsuleUiMode.HIDDEN || mode == CapsuleUiMode.VOICE_READING) {
            NativeLiveCapsuleManager.cancel(ctx)
            _isOverlayRunning.value = false
        } else {
            val ok = NativeLiveCapsuleManager.publishOrUpdate(
                context = ctx,
                state = _headphoneState.value,
                uiMode = mode,
                voicePreview = _voicePreviewOverride.value
                    ?: VoiceAnnouncerManager.currentUtterancePreview.value
            )
            _isOverlayRunning.value = ok
        }
    }

    private fun stopLegacyOverlayHosts(context: Context) {
        accessibilityServiceRef?.get()?.hideOverlay()
        context.stopService(Intent(context, DynamicCapsuleService::class.java))
    }

    private fun ensureRunningForPreview(context: Context) {
        init(context)
        if (!_isOverlayRunning.value) {
            startCapsule(context)
        }
    }

    private fun startForegroundCapsuleService(context: Context) {
        val intent = Intent(context, DynamicCapsuleService::class.java)
        runCatching {
            ContextCompat.startForegroundService(context, intent)
        }.onFailure {
            runCatching { context.startService(intent) }
        }
    }

    private fun scheduleAutoCollapse(durationMs: Long, clearPreviewText: Boolean = false) {
        autoCollapseJob?.cancel()
        autoCollapseJob = scope.launch {
            delay(durationMs)
            if (clearPreviewText) {
                _voicePreviewOverride.value = null
            }
            if (!VoiceAnnouncerManager.isSpeaking.value) {
                _activeMode.value = if (_config.value.enabled || _isOverlayRunning.value) {
                    CapsuleUiMode.COMPACT_STATUS
                } else {
                    CapsuleUiMode.HIDDEN
                }
                syncNativeCapsuleIfActive()
            }
        }
    }

    private fun loadConfig(sp: SharedPreferences): CapsuleConfig {
        val savedMode = sp.getString(KEY_CAPSULE_MODE, CapsuleMode.NATIVE_LIVE_UPDATE.name)
        val capsuleMode = CapsuleMode.entries.firstOrNull { it.name == savedMode }
            ?: CapsuleMode.NATIVE_LIVE_UPDATE
        return CapsuleConfig(
            enabled = sp.getBoolean(KEY_ENABLED, false),
            capsuleMode = capsuleMode,
            useAccessibilityOverlay = sp.getBoolean(KEY_USE_ACCESSIBILITY, false),
            offsetXdp = sp.getInt(KEY_OFFSET_X, 0),
            offsetYdp = sp.getInt(KEY_OFFSET_Y, 6),
            pillWidthDp = sp.getInt(KEY_PILL_WIDTH, 156)
        ).clamped()
    }

    private fun saveConfig(sp: SharedPreferences, config: CapsuleConfig) {
        sp.edit()
            .putBoolean(KEY_ENABLED, config.enabled)
            .putString(KEY_CAPSULE_MODE, config.capsuleMode.name)
            .putBoolean(KEY_USE_ACCESSIBILITY, config.useAccessibilityOverlay)
            .putInt(KEY_OFFSET_X, config.offsetXdp)
            .putInt(KEY_OFFSET_Y, config.offsetYdp)
            .putInt(KEY_PILL_WIDTH, config.pillWidthDp)
            .apply()
    }
}
