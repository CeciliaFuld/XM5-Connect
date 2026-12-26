package com.xm5.connect.ui

import android.app.Application
import android.content.Context
import android.bluetooth.*
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import com.xm5.connect.*
import com.xm5.connect.model.AudioCodec
import com.xm5.connect.model.withPhoneLink
import com.xm5.connect.model.ConnectionState
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xm5.connect.bluetooth.DualModeHeadphoneRepository
import com.xm5.connect.capsule.CapsuleConfig
import com.xm5.connect.capsule.CapsuleMode
import com.xm5.connect.capsule.CapsuleUiMode
import com.xm5.connect.capsule.DynamicCapsuleController
import com.xm5.connect.data.AnalyticsRepository
import com.xm5.connect.data.AnalyticsSnapshot
import com.xm5.connect.data.SceneRuleEntity
import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.AutoPowerOffMode
import com.xm5.connect.model.ConnectionQualityMode
import com.xm5.connect.model.EqPreset
import com.xm5.connect.model.HeadphoneColorway
import com.xm5.connect.model.HeadphoneRepository
import com.xm5.connect.model.HeadphoneState
import com.xm5.connect.model.NcAmbButtonFunction
import com.xm5.connect.model.OperationMode
import com.xm5.connect.model.PairedBluetoothDevice
import com.xm5.connect.model.ProtocolLogEntry
import com.xm5.connect.model.QuickAccessAction
import com.xm5.connect.model.QuickAccessSlot
import com.xm5.connect.model.ShortcutCardId
import com.xm5.connect.model.SpeakToChatDuration
import com.xm5.connect.model.SpeakToChatSensitivity
import com.xm5.connect.model.VoiceAssistantMode
import com.xm5.connect.rules.SceneRuleEngine
import com.xm5.connect.rules.UserActivityState
import com.xm5.connect.sync.ControlHolder
import com.xm5.connect.sync.LanSyncServer
import com.xm5.connect.sync.LanSyncState
import com.xm5.connect.ui.media.SystemMediaController
import com.xm5.connect.ui.media.SystemMediaState
import com.xm5.connect.ui.model.EqLibrary
import com.xm5.connect.ui.model.labelZh
import com.xm5.connect.voice.SoundCueStyle
import com.xm5.connect.voice.TtsEngineOption
import com.xm5.connect.voice.TtsVoiceOption
import com.xm5.connect.voice.VoiceAnnouncerManager
import com.xm5.connect.voice.VoiceConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class Xm5ViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val prefs = appContext.getSharedPreferences("xm5_connect_ui", Context.MODE_PRIVATE)

    private val session = appContext.sessionPrefs()
    val connectMode = MutableStateFlow(ConnectMode.valueOf(session.getString("mode", "AUTO")!!))
    @Volatile private var selected = session.getString("address", null)
    private var demo = session.getBoolean("demo", false)
    private val phoneConnected = MutableStateFlow(false)
    private var localAdapterName: String? = null
    private var audioConnected: Boolean
        get() = phoneConnected.value
        set(value) {
            localAdapterName = if (value) runCatching { adapter?.name }.getOrNull() else null
            phoneConnected.value = value
            if (!value) {
                osCodec.value = AudioCodec.UNKNOWN
                streamingPhone.value = null
            }
        }
    private var connecting = false
    private var automaticDial: kotlinx.coroutines.Job? = null
    private var retryConnection: kotlinx.coroutines.Job? = null
    private var started = false
    private var profile: BluetoothProfile? = null
    private val streamingPhone = MutableStateFlow<String?>(null)

    private val osCodec = MutableStateFlow(AudioCodec.UNKNOWN)
    private var streamRefresh: kotlinx.coroutines.Job? = null

    // The framework only broadcasts changes. Never infer a negotiated codec from
    // "HD audio" capability, quality preference, or another Bluetooth device.
    @androidx.annotation.RequiresApi(33)
    @Suppress("DEPRECATION")
    private fun codecFrom(intent: Intent): AudioCodec {
        val status = intent.getParcelableExtra(BluetoothCodecStatus.EXTRA_CODEC_STATUS,
            BluetoothCodecStatus::class.java)
        return when (status?.codecConfig?.codecType) {
            BluetoothCodecConfig.SOURCE_CODEC_TYPE_LDAC -> AudioCodec.LDAC
            BluetoothCodecConfig.SOURCE_CODEC_TYPE_AAC -> AudioCodec.AAC
            BluetoothCodecConfig.SOURCE_CODEC_TYPE_SBC -> AudioCodec.SBC
            else -> AudioCodec.UNKNOWN
        }
    }

    private fun scheduleStreamRefresh() {
        streamRefresh?.cancel()
        streamRefresh = viewModelScope.launch {
            kotlinx.coroutines.delay(450)
            if (!demo && !released) {
                updatePhoneStream()
                real.refreshLinkInfo()
            }
        }
    }
    private fun updatePhoneStream() {
        val a2dp = profile as? BluetoothA2dp
        if (android.os.Build.VERSION.SDK_INT >= 31 &&
            appContext.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            streamingPhone.value = null
            return
        }
        streamingPhone.value = a2dp?.connectedDevices?.firstOrNull {
            it.address == selected && a2dp.isA2dpPlaying(it)
        }?.address
    }
    private var released = false
    private val adapter = appContext.getSystemService(BluetoothManager::class.java).adapter

    private val receiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(context: Context, intent: Intent) {
            if (!context.canConnect()) return
            if (intent.action == Intent.ACTION_SCREEN_ON) {
                recheckAudioLink(false)
                real.refreshAmbient()
                return
            }
            val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
            if (device.address != selected || demo) return
            if (intent.action == CODEC_CHANGED && android.os.Build.VERSION.SDK_INT >= 33) {
                osCodec.value = runCatching { codecFrom(intent) }.getOrDefault(AudioCodec.UNKNOWN)
                scheduleStreamRefresh()
                return
            }
            if (intent.action == BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED) {
                updatePhoneStream()
                scheduleStreamRefresh()
                return
            }
            when (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)) {
                BluetoothProfile.STATE_CONNECTED -> {
                    audioConnected = true
                    autoConnect(false)
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    recheckJob?.cancel()
                    streamingPhone.value = null
                    audioConnected = false
                    // A quality SET restarts A2DP. Keep the RFCOMM backoff and
                    // any in-flight ownership handoff alive during this gap.
                    if (!lanSyncServer.recoveringQuality && !lanSyncState.value.moving) {
                        session.edit().putBoolean("paused", false).apply()
                        stopControl()
                    }
                    lanSyncServer.clearOfflineOwner()
                    recheckAudioLink(false, afterDisconnect = true)
                }
            }
        }
    }

    // Phase 1: Core Headphone Repository & System Media
    private val real = com.xm5.connect.bluetooth.RealXm5Repository(appContext,
        kotlinx.coroutines.CoroutineScope(viewModelScope.coroutineContext + kotlinx.coroutines.Dispatchers.IO))
    val settingFailures = real.settingFailures
    fun currentFailure(failure: com.xm5.connect.bluetooth.RealXm5Repository.SettingFailure) =
        !released && !demo && !session.getBoolean("paused", false) && real.currentFailure(failure)
    val repository: HeadphoneRepository = DualModeHeadphoneRepository(
        appContext,
        realRepo = real,
        scope = viewModelScope
    )
    val mediaController: SystemMediaController = SystemMediaController(appContext).apply { start() }

    // Phase 2: Room Analytics Repository
    val analyticsRepository: AnalyticsRepository = AnalyticsRepository(appContext, viewModelScope)

    // Phase 3: Local Adaptive & Scene Rule Engine
    val sceneRuleEngine: SceneRuleEngine = SceneRuleEngine(appContext, repository)

    // Phase 4: LAN WebSocket Sync & Control Arbitration Server
    val lanSyncServer: LanSyncServer = LanSyncServer(appContext, repository, real = real, analytics = analyticsRepository,
        address = { selected.takeUnless { demo } },
        eligible = { !demo && selected != null && appContext.canConnect() && !session.getBoolean("paused", false) },
        paused = { session.getBoolean("paused", false) },
        releasePhone = { stopControl() }, connectPhone = { connect(selected, true) })
    private var lanStarted = false

    // Live StateFlows exposed to Compose UI
    // Keep a last observation per headset. It is never a current connection report.
    private fun rememberPhoneCodec(hp: HeadphoneState): HeadphoneState {
        val target = selected ?: return hp
        if (!hp.phoneConnected || demo) return hp
        val key = "lastPhoneCodec.$target"
        val previous = prefs.getString(key, null)
        if (hp.phoneCodec != AudioCodec.UNKNOWN) {
            if (previous != hp.phoneCodec.name) prefs.edit().putString(key, hp.phoneCodec.name).apply()
            return hp
        }
        val last = AudioCodec.entries.firstOrNull { it.name == previous } ?: AudioCodec.UNKNOWN
        return hp.copy(lastPhoneCodec = last)
    }

    val headphoneState: StateFlow<HeadphoneState> =
        combine(repository.state, osCodec, phoneConnected, streamingPhone) { state, codec, linked, playing ->
            val phone = state.withPhoneLink(linked, localAdapterName, playing != null && playing == selected, codec)
            rememberPhoneCodec(phone)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, repository.state.value)
    val protocolLogs: StateFlow<List<ProtocolLogEntry>> = repository.protocolLogs
    val pairedDevices: StateFlow<List<PairedBluetoothDevice>> = repository.pairedDevices
    private val shared = com.xm5.connect.sync.SharedControls(
        viewModelScope, prefs, lanSyncServer, mediaController, streamingPhone, headphoneState, sceneRuleEngine)
    val mediaState: StateFlow<SystemMediaState> = shared.display

    val chargeThreshold = MutableStateFlow(prefs.getInt("charge_threshold", 20))

    fun changeChargeThreshold(percent: Int) {
        chargeThreshold.value = percent
        prefs.edit().putInt("charge_threshold", percent).apply()
    }

    private val music = com.xm5.connect.ui.media.MusicSessions(appContext, viewModelScope, selected)
    val musicPlays = music.plays
    val analyticsSnapshot: StateFlow<AnalyticsSnapshot> = analyticsRepository.snapshot

    val rulesEngineEnabled: StateFlow<Boolean> = sceneRuleEngine.engineEnabled
    val rulesPaused: StateFlow<Boolean> = sceneRuleEngine.isPaused
    val adaptiveActivity: StateFlow<UserActivityState> = sceneRuleEngine.adaptiveActivity
    val isManualActivityOverride: StateFlow<Boolean> = sceneRuleEngine.isManualActivityOverride
    val sceneRules: StateFlow<List<SceneRuleEntity>> = sceneRuleEngine.rules
    val recentRuleTriggers: StateFlow<List<String>> = sceneRuleEngine.recentTriggers

    val voiceConfig: StateFlow<VoiceConfig> = VoiceAnnouncerManager.config
    val isVoiceSpeaking: StateFlow<Boolean> = VoiceAnnouncerManager.isSpeaking
    val currentUtterancePreview: StateFlow<String?> = VoiceAnnouncerManager.currentUtterancePreview
    val voiceRecentLogs: StateFlow<List<String>> = VoiceAnnouncerManager.recentLogs
    val availableTtsEngines: StateFlow<List<TtsEngineOption>> = VoiceAnnouncerManager.availableEngines
    val availableTtsVoices: StateFlow<List<TtsVoiceOption>> = VoiceAnnouncerManager.availableVoices
    val ttsStatus: StateFlow<String> = VoiceAnnouncerManager.ttsStatus

    val capsuleConfig: StateFlow<CapsuleConfig> = DynamicCapsuleController.config
    val capsuleActiveMode: StateFlow<CapsuleUiMode> = DynamicCapsuleController.activeMode
    val isCapsuleOverlayRunning: StateFlow<Boolean> = DynamicCapsuleController.isOverlayRunning
    val nativeCapsuleDiagnostics: StateFlow<String> = DynamicCapsuleController.nativeCapsuleDiagnostics

    val lanSyncState: StateFlow<LanSyncState> = lanSyncServer.syncState

    private val _shortcutOrder = MutableStateFlow(loadShortcutOrder())
    val shortcutOrder: StateFlow<List<ShortcutCardId>> = _shortcutOrder.asStateFlow()

    private val _hiddenShortcuts = MutableStateFlow(loadHiddenShortcuts())
    val hiddenShortcuts: StateFlow<Set<ShortcutCardId>> = _hiddenShortcuts.asStateFlow()

    init {
        real.changingOwner = { lanSyncServer.syncState.value.moving }
        repository.setOperationMode(if (demo) OperationMode.DEMO else OperationMode.REAL_BLUETOOTH)
        viewModelScope.launch {
            headphoneState.collect { state ->
                if (demo || state.operationMode != OperationMode.REAL_BLUETOOTH) return@collect
                when (state.connectionState) {
                    ConnectionState.CONNECTED -> {
                        connecting = false
                        retryConnection?.cancel()
                    }
                    is ConnectionState.ERROR, ConnectionState.DISCONNECTED -> connecting = false
                    else -> Unit
                }
                VoiceAnnouncerManager.setControl(selected.takeIf {
                    !session.getBoolean("paused", false) &&
                        (state.connectionState == ConnectionState.CONNECTED || lanSyncServer.yielded && audioConnected)
                })
            }
        }
        // A2DP broadcasts normally arrive first. If the system misses the
        // reconnect broadcast, query only this device. Only a confirmed
        // transition runs the normal control connection policy.
        viewModelScope.launch {
            combine(lanSyncServer.qualityRecovery, phoneConnected) { recovery, linked ->
                recovery.takeUnless { linked }
            }.distinctUntilChanged().collectLatest { recovery ->
                val target = recovery?.headset ?: return@collectLatest
                if (!recovery.pollAudio(selected, System.currentTimeMillis())) return@collectLatest
                if (!BluetoothAdapter.checkBluetoothAddress(target)) return@collectLatest
                val device = adapter?.getRemoteDevice(target) ?: return@collectLatest
                repeat(20) {
                    kotlinx.coroutines.delay(500L)
                    if (released || demo || audioConnected || !appContext.canConnect() ||
                        !recovery.pollAudio(selected, System.currentTimeMillis())) return@collectLatest
                    if (profile?.getConnectionState(device) == BluetoothProfile.STATE_CONNECTED) {
                        audioConnected = true
                        updatePhoneStream()
                        autoConnect(false)
                        return@collectLatest
                    }
                }
            }
        }
        // A failed handoff can finish in DISCONNECTED after A2DP is already
        // back. No second Bluetooth broadcast is then guaranteed.
        viewModelScope.launch {
            combine(real.state, lanSyncState) { state, link -> state.connectionState to link.moving }
                .distinctUntilChanged()
                .collectLatest { (state, moving) ->
                    if (moving || !started || demo || released || session.getBoolean("paused", false)) return@collectLatest
                    val target = selected ?: return@collectLatest
                    if (state == ConnectionState.CONNECTING && lanSyncServer.recoveringQuality) {
                        // Trying every secure and insecure UUID can outlast the
                        // entire recovery window. Give the paired PC one turn.
                        kotlinx.coroutines.delay(14000L)
                        if (target == selected && !session.getBoolean("paused", false) &&
                            real.state.value.connectionState == state) lanSyncServer.tryRestoreComputer()
                        return@collectLatest
                    }
                    if (state != real.state.value.connectionState) return@collectLatest
                    if (state is ConnectionState.ERROR && lanSyncServer.tryRestoreComputer()) return@collectLatest
                    if (state != ConnectionState.DISCONNECTED && state !is ConnectionState.ERROR) return@collectLatest
                    if (connectMode.value != ConnectMode.AUTO || retryConnection?.isActive == true) return@collectLatest
                    retryConnection = viewModelScope.launch {
                        kotlinx.coroutines.delay(if (lanSyncServer.recoveringQuality) 3500L else 12000L)
                        if (target == selected) autoConnect(false)
                    }
                }
        }
        // Initialize Phase 3 Voice & Dynamic Capsule singletons
        VoiceAnnouncerManager.init(appContext)
        VoiceAnnouncerManager.canSpeakNotice = shared::canSpeakHere
        VoiceAnnouncerManager.routeNotice = shared::consumeNotice
        VoiceAnnouncerManager.canForwardAt = { time ->
            !demo && !released && !session.getBoolean("paused", false) && shared.canForwardAt(time)
        }
        DynamicCapsuleController.init(appContext)

        // Bind Dynamic Capsule mini-controls to real HeadphoneRepository & VoiceAnnouncerManager
        DynamicCapsuleController.bindHeadphoneActions(
            onModeChange = { mode ->
                val cur = headphoneState.value
                val level = if (mode == AmbientSoundMode.AMBIENT_SOUND) {
                    cur.ambientSoundLevel.coerceAtLeast(1)
                } else {
                    cur.ambientSoundLevel
                }
                setAmbientSound(mode, level, cur.focusOnVoice)
            },
            onCycleEq = { handleQuickAccessAction(QuickAccessAction.CYCLE_EQ_PRESET) },
            onToggleVoice = {
                VoiceAnnouncerManager.setEnabled(!VoiceAnnouncerManager.config.value.enabled)
            },
            onSkipVoice = {
                VoiceAnnouncerManager.skipCurrent()
            },
            stateFlow = headphoneState
        )

        music.start(viewModelScope, streamingPhone, mediaController.mediaPlaying) {
            !demo && !session.getBoolean("paused", false) && !shared.pcPlaying.value
        }
        analyticsRepository.selectHeadset(selected)
        analyticsRepository.observeHeadphoneState(
            scope = viewModelScope,
            // Mirrored settings are not a second Bluetooth observation on this phone.
            stateFlow = combine(real.state, lanSyncServer.syncState) { state, link ->
                if (link.moving || link.controlHolder == ControlHolder.PC || real.relay != null)
                    state.copy(controlAddress = null) else state
            },
            streamingPhone = streamingPhone,
            pcPlaying = shared.pcPlaying,
            volumeProvider = { mediaController.mediaState.value.volumePercent }
        )

        // Wire Quick Access custom trigger actions to real Voice / EQ / Multipoint actions
        repository.setOnQuickAccessActionTriggered { action ->
            handleQuickAccessAction(action)
        }

        // Start local adaptive activity + scene rule engine
        sceneRuleEngine.start()
    }

    private fun handleQuickAccessAction(action: QuickAccessAction) {
        val current = headphoneState.value
        when (action) {
            QuickAccessAction.NONE -> Unit
            QuickAccessAction.TOGGLE_VOICE_ANNOUNCEMENT -> {
                VoiceAnnouncerManager.setEnabled(!VoiceAnnouncerManager.config.value.enabled)
            }
            QuickAccessAction.CYCLE_EQ_PRESET -> {
                if (!current.received(0x5600) || lanSyncState.value.moving) return
                EqLibrary.get(appContext).cycle(current, repository)
            }
            QuickAccessAction.TOGGLE_MULTIPOINT_LOCK -> {
                val activeDevice = current.connectedDevices.firstOrNull { it.isPlayingAudio }
                    ?: current.connectedDevices.firstOrNull()
                if (activeDevice != null) {
                    repository.togglePlaybackLock(activeDevice.macAddress)
                }
            }
            QuickAccessAction.ANNOUNCE_BATTERY_AND_TIME -> {
                if (current.batteryLevel < 0) return
                VoiceAnnouncerManager.announceBatteryAndStatus(
                    battery = current.batteryLevel,
                    modeLabel = current.ambientSoundMode.labelZh(),
                    context = appContext
                )
            }
        }
    }

    // --- Headphone repository delegations ---
    fun openSession(userOpened: Boolean) {
        if (!appContext.canConnect() || released) return
        val previouslyPaired = appContext.getSharedPreferences("xm5_lan_pair", Context.MODE_PRIVATE).contains("peer")
        if ((userOpened || previouslyPaired) && !demo && !session.getBoolean("lanPaused", false)) {
            if (!lanStarted) lanSyncServer.restoreOwner()
            lanStarted = true
            lanSyncServer.startServer()
        }
        if (started) {
            // A Bluetooth broadcast can precede A2DP readiness by several seconds.
            recheckAudioLink(userOpened)
            if (userOpened) real.refreshAmbient()
            return
        }
        started = true
        if (userOpened) appContext.startForegroundService(Intent(appContext, ControlService::class.java))
        if (DynamicCapsuleController.config.value.enabled) DynamicCapsuleController.startCapsule(appContext)
        androidx.core.content.ContextCompat.registerReceiver(appContext, receiver,
            IntentFilter(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED).apply {
                addAction(BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED)
                addAction(Intent.ACTION_SCREEN_ON)
                if (android.os.Build.VERSION.SDK_INT >= 33) addAction(CODEC_CHANGED)
            },
            androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
        adapter?.getProfileProxy(appContext, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(type: Int, proxy: BluetoothProfile) {
                if (released) {
                    adapter.closeProfileProxy(type, proxy)
                    return
                }
                profile = proxy
                updatePhoneStream()
                audioConnected = appContext.canConnect() && proxy.connectedDevices.any { it.address == selected }
                autoConnect(userOpened)
            }
            override fun onServiceDisconnected(type: Int) {
                profile = null
                streamingPhone.value = null
                audioConnected = false
            }
        }, BluetoothProfile.A2DP)
    }

    private var recheckJob: kotlinx.coroutines.Job? = null

    private fun recheckAudioLink(opened: Boolean, afterDisconnect: Boolean = false) {
        recheckJob?.cancel()
        recheckJob = viewModelScope.launch {
            for (wait in listOf(0L, 450L, 1200L, 2500L, 5000L, 8000L, 12000L, 15000L)) {
                // The profile proxy may still expose the old device in this broadcast.
                if (afterDisconnect && wait == 0L) continue
                if (wait > 0) kotlinx.coroutines.delay(wait)
                if (released || demo || selected == null || !appContext.canConnect()) return@launch
                val recovering = lanSyncServer.recoveringQuality
                if (wait >= 8000L && !recovering) return@launch
                if (profile?.connectedDevices?.any { it.address == selected } == true) {
                    audioConnected = true
                    updatePhoneStream()
                    autoConnect(opened)
                    return@launch
                }
                if (recovering && wait >= 1200L) autoConnect(opened)
            }
        }
    }

    private fun canAutoConnect(opened: Boolean): Boolean {
        if (released || demo || connecting || selected == null || !appContext.canConnect()) return false
        if (lanSyncServer.syncState.value.moving) return false
        if (lanSyncServer.yielded && !(lanSyncServer.recoveringQuality && lanSyncServer.waitingForComputer)) return false
        val current = real.state.value.connectionState
        if (current == ConnectionState.CONNECTED || current == ConnectionState.CONNECTING ||
            current == ConnectionState.SCANNING) return false
        return connectMode.value.shouldConnect(opened, audioConnected, session.getBoolean("paused", false),
            lanSyncServer.recoveringQuality)
    }

    private fun autoConnect(opened: Boolean) {
        if (automaticDial?.isActive == true || !canAutoConnect(opened)) return
        val target = selected ?: return
        automaticDial = viewModelScope.launch {
            if (lanStarted) lanSyncServer.awaitDecision()
            if (target == selected && lanSyncServer.recoveringQuality && lanSyncServer.waitingForComputer) {
                lanSyncServer.clearOfflineOwner()
            }
            if (target == selected && canAutoConnect(opened)) {
                android.util.Log.i("XM5Link", "automatic phone dial")
                connect(target, handoff = false, automatic = true)
            }
        }
    }

    fun changeConnectMode(mode: ConnectMode) {
        connectMode.value = mode
        session.edit().putString("mode", mode.name).apply()
        autoConnect(true)
    }

    fun setOperationMode(mode: OperationMode) {
        if (mode == OperationMode.DEMO) lanSyncServer.stopServer()
        demo = mode == OperationMode.DEMO
        session.edit().putBoolean("demo", demo).apply()
        if (demo) {
            lanSyncServer.cancelQualityRecovery()
            connecting = false
            audioConnected = false
            VoiceAnnouncerManager.setControl(null)
        }
        repository.setOperationMode(mode)
        if (!demo && appContext.canConnect()) {
            audioConnected = profile?.connectedDevices?.any { it.address == selected } == true
            autoConnect(true)
        }
    }
    fun hasTarget() = demo || selected != null
    fun refreshPairedDevices() = repository.refreshPairedDevices()
    fun connect(address: String? = null) = connect(address, false)

    private fun connect(address: String?, handoff: Boolean, automatic: Boolean = false) {
        if (!automatic) automaticDial?.cancel()
        if (demo) return repository.connect(address)
        if (lanSyncServer.yielded) {
            if (automatic) return
            session.edit().putBoolean("paused", false).apply()
            if (!lanSyncServer.resumeMirror()) lanSyncServer.requestControlHandoff(ControlHolder.PHONE)
            return
        }
        val target = address ?: selected ?: return
        if (!appContext.canConnect()) return
        if (!handoff && selected == target && (connecting || real.state.value.connectionState == ConnectionState.CONNECTED)) return
        retryConnection?.cancel()
        VoiceAnnouncerManager.setControl(null)
        if (target != selected) {
            osCodec.value = AudioCodec.UNKNOWN
            lanSyncServer.cancelQualityRecovery()
        }
        selected = target
        music.selected.value = target
        analyticsRepository.selectHeadset(target)
        updatePhoneStream()
        audioConnected = profile?.connectedDevices?.any { it.address == target } == true
        connecting = true
        session.edit().putString("address", target).putBoolean("paused", false).apply()
        // If LAN ownership is still unknown, do not run repeated Bluetooth
        // backoffs against a computer that may already hold the control slot.
        if (handoff || (automatic && lanStarted && lanSyncServer.waitingForComputer)) {
            real.connect(target, singleAttempt = true)
        } else {
            repository.connect(target)
        }
    }

    private fun stopControl() {
        automaticDial?.cancel()
        retryConnection?.cancel()
        connecting = false
        if (!lanSyncServer.yielded || session.getBoolean("paused", false) || released)
            VoiceAnnouncerManager.setControl(null)
        repository.disconnect()
    }

    fun disconnect() {
        if (!demo) {
            lanSyncServer.cancelQualityRecovery()
            session.edit().putBoolean("paused", true).apply()
            lanSyncServer.pauseMirror()
        }
        stopControl()
    }
    fun setColorway(colorway: HeadphoneColorway) = repository.setColorway(colorway)

    fun setAmbientSound(mode: AmbientSoundMode, level: Int, focusOnVoice: Boolean) {
        if (!headphoneState.value.received(0x6617) || lanSyncState.value.moving) return
        val previousMode = headphoneState.value.ambientSoundMode
        repository.setAmbientSound(mode, level, focusOnVoice)
        if (mode != previousMode && VoiceAnnouncerManager.config.value.replaceModeSwitchTone) {
            VoiceAnnouncerManager.playModeSwitchCue(mode.labelZh(), appContext)
        }
    }

    fun setEqPreset(preset: EqPreset) = repository.setEqPreset(preset)
    fun setCustomEq(bands: List<Int>, clearBass: Int, useManual: Boolean) = repository.setCustomEq(bands, clearBass, useManual)
    fun setDseeExtreme(enabled: Boolean) = repository.setDseeExtreme(enabled)

    fun setSpeakToChat(
        enabled: Boolean,
        sensitivity: SpeakToChatSensitivity,
        duration: SpeakToChatDuration
    ) = repository.setSpeakToChat(enabled, sensitivity, duration)

    fun setMultipointEnabled(enabled: Boolean) = repository.setMultipointEnabled(enabled)
    fun switchActiveAudioDevice(macAddress: String) = repository.switchActiveAudioDevice(macAddress)
    fun togglePlaybackLock(macAddress: String) = repository.togglePlaybackLock(macAddress)
    fun refreshLinkInfo() {
        if (headphoneState.value.operationMode == OperationMode.REAL_BLUETOOTH) {
            updatePhoneStream()
            real.refreshLinkInfo()
        }
    }

    fun setConnectionQuality(mode: ConnectionQualityMode) = repository.setConnectionQuality(mode)
    fun setTouchSensor(enabled: Boolean) = repository.setTouchSensor(enabled)
    fun setNcAmbButtonFunction(func: NcAmbButtonFunction) = repository.setNcAmbButtonFunction(func)
    fun setPauseWhenTakenOff(enabled: Boolean) = repository.setPauseWhenTakenOff(enabled)
    fun setVoiceAssistant(mode: VoiceAssistantMode) = repository.setVoiceAssistant(mode)
    fun setQuickAccess(doublePress: QuickAccessSlot, triplePress: QuickAccessSlot) =
        repository.setQuickAccess(doublePress, triplePress)

    fun setQuickAccessActions(doubleAction: QuickAccessAction, tripleAction: QuickAccessAction) =
        repository.setQuickAccessActions(doubleAction, tripleAction)

    fun simulateQuickAccessTrigger(isTriplePress: Boolean) =
        repository.simulateQuickAccessTrigger(isTriplePress)

    fun exportDiagnosticsReport(): String = repository.exportDiagnosticsReport()

    fun setAutoPowerOff(mode: AutoPowerOffMode) = repository.setAutoPowerOff(mode)
    fun setVoiceGuidance(enabled: Boolean, volume: Int) = repository.setVoiceGuidance(enabled, volume)
    fun powerOff() = repository.powerOff()
    fun toggleAdaptiveSoundPreview(enabled: Boolean) {
        repository.toggleAdaptiveSoundPreview(enabled)
        sceneRuleEngine.setEngineEnabled(enabled)
    }

    fun clearLogs() = repository.clearLogs()

    // --- System media controls ---
    fun playPauseMedia() = shared.control("toggle")
    fun previousMedia() = shared.control("prev")
    fun nextMedia() = shared.control("next")
    fun setSystemVolumePercent(percent: Int) = shared.control("volume", percent)
    fun refreshMediaState() = mediaController.refresh()

    // --- Phase 2: Analytics actions ---
    fun clearSampleAnalyticsData() {
        viewModelScope.launch {
            analyticsRepository.clearSampleSessions()
        }
    }

    fun exportListeningSummaryText(): String = analyticsRepository.exportListeningSummaryText()

    // --- Phase 3: Scene Rule Engine actions ---
    fun setRulesEngineEnabled(enabled: Boolean) {
        sceneRuleEngine.setEngineEnabled(enabled)
        repository.toggleAdaptiveSoundPreview(enabled)
    }

    fun setRulesPaused(paused: Boolean) = sceneRuleEngine.setPaused(paused)
    fun setActivityOverride(activity: UserActivityState?) = sceneRuleEngine.setActivityOverride(activity)
    fun toggleSceneRule(id: String, enabled: Boolean) = sceneRuleEngine.toggleRule(id, enabled)
    fun triggerSceneManually(id: String) {
        sceneRuleEngine.triggerSceneManually(id)
    }

    fun addCustomSceneRule(
        name: String,
        triggerType: String,
        triggerParam: String,
        targetAmbientMode: AmbientSoundMode,
        targetAmbientLevel: Int,
        targetFocusOnVoice: Boolean,
        targetEqPreset: String
    ) {
        val preset = sceneRuleEngine.resolveEq(targetEqPreset) ?: return
        sceneRuleEngine.addCustomRule(
            name = name,
            triggerType = triggerType,
            triggerParam = triggerParam,
            targetAmbientMode = targetAmbientMode,
            targetAmbientLevel = targetAmbientLevel,
            targetFocusOnVoice = targetFocusOnVoice,
            preset = preset
        )
    }

    fun deleteSceneRule(ruleId: String) {
        sceneRuleEngine.deleteRule(ruleId)
    }

    fun exportRulesJson(): String = sceneRuleEngine.exportRulesJson()
    fun resetDefaultRules() = sceneRuleEngine.resetDefaultRules()

    // --- Phase 3.1: Voice Announcement actions ---
    fun updateVoiceConfig(transform: (VoiceConfig) -> VoiceConfig) =
        VoiceAnnouncerManager.updateConfig(transform)

    fun setVoiceAnnouncementEnabled(enabled: Boolean) = VoiceAnnouncerManager.setEnabled(enabled)
    fun toggleVoiceAllowedPackage(pkg: String, allowed: Boolean) =
        VoiceAnnouncerManager.toggleAllowedPackage(pkg, allowed)

    fun setVoiceCueStyle(style: SoundCueStyle) =
        VoiceAnnouncerManager.setCueStyle(style, preview = true)

    fun previewVoiceChime() = VoiceAnnouncerManager.previewChime()

    fun refreshTtsEnginesAndVoices() = VoiceAnnouncerManager.refreshTtsEnginesAndVoices()
    fun setPreferredTtsEngine(packageName: String) = VoiceAnnouncerManager.setPreferredEngine(packageName)
    fun setPreferredTtsVoice(voiceName: String) = VoiceAnnouncerManager.setPreferredVoice(voiceName, preview = true)

    fun announceTestVoiceMessage() = VoiceAnnouncerManager.announceTestMessage(appContext)
    fun skipCurrentVoice() = VoiceAnnouncerManager.skipCurrent()
    fun clearVoiceLogs() = VoiceAnnouncerManager.clearLogs()

    // --- Phase 3.2: Native Fluid Cloud / Dynamic Capsule actions ---
    fun updateCapsuleConfig(transform: (CapsuleConfig) -> CapsuleConfig) =
        DynamicCapsuleController.updateConfig(transform)

    fun setCapsuleMode(mode: CapsuleMode) = DynamicCapsuleController.setCapsuleMode(mode, appContext)
    fun refreshNativeCapsuleDiagnostics() {
        DynamicCapsuleController.refreshNativeDiagnostics(appContext)
    }

    fun toggleDynamicCapsule(enabled: Boolean) {
        DynamicCapsuleController.updateConfig { it.copy(enabled = enabled) }
        if (enabled) {
            DynamicCapsuleController.startCapsule(appContext)
        } else {
            DynamicCapsuleController.stopCapsule(appContext)
        }
    }

    fun toggleCapsuleAccessibilityElevation(enabled: Boolean) {
        DynamicCapsuleController.updateConfig { it.copy(useAccessibilityOverlay = enabled) }
        if (DynamicCapsuleController.config.value.enabled) {
            DynamicCapsuleController.startCapsule(appContext)
        }
    }

    fun previewCapsuleConnectionPopup() = DynamicCapsuleController.previewConnectionPopup(appContext)
    fun previewCapsuleVoiceWaveform() = DynamicCapsuleController.previewVoiceWaveform(appContext)

    // --- Phase 4: LAN WebSocket Sync actions ---
    fun startLanSyncServer() {
        session.edit().putBoolean("lanPaused", false).apply()
        lanStarted = true
        lanSyncServer.startServer()
    }
    fun stopLanSyncServer() {
        session.edit().putBoolean("lanPaused", true).apply()
        lanStarted = false
        lanSyncServer.stopServer()
        lanSyncServer.clearOfflineOwner()
    }
    fun requestControlHandoff(target: ControlHolder) = lanSyncServer.requestControlHandoff(target)
    fun setForwardNotificationsToPc(enabled: Boolean) = lanSyncServer.setForwardNotificationsToPc(enabled)

    // --- Shortcut customization ---
    fun toggleShortcutVisibility(cardId: ShortcutCardId) {
        _hiddenShortcuts.update { current ->
            val next = if (cardId in current) current - cardId else current + cardId
            saveHiddenShortcuts(next)
            next
        }
    }

    fun moveShortcutUp(cardId: ShortcutCardId) {
        _shortcutOrder.update { list ->
            val idx = list.indexOf(cardId)
            if (idx <= 0) return@update list
            val mutable = list.toMutableList()
            val item = mutable.removeAt(idx)
            mutable.add(idx - 1, item)
            saveShortcutOrder(mutable)
            mutable
        }
    }

    fun moveShortcutDown(cardId: ShortcutCardId) {
        _shortcutOrder.update { list ->
            val idx = list.indexOf(cardId)
            if (idx < 0 || idx >= list.lastIndex) return@update list
            val mutable = list.toMutableList()
            val item = mutable.removeAt(idx)
            mutable.add(idx + 1, item)
            saveShortcutOrder(mutable)
            mutable
        }
    }

    fun resetShortcuts() {
        val defaultOrder = defaultShortcutOrder
        _shortcutOrder.value = defaultOrder
        _hiddenShortcuts.value = emptySet()
        saveShortcutOrder(defaultOrder)
        saveHiddenShortcuts(emptySet())
    }

    private fun loadShortcutOrder(): List<ShortcutCardId> {
        val raw = prefs.getString(KEY_SHORTCUT_ORDER, null) ?: return defaultShortcutOrder
        val parsed = raw.split(",")
            .mapNotNull { name -> ShortcutCardId.entries.firstOrNull { it.name == name } }
            .distinct()
        val missing = ShortcutCardId.entries.filterNot { it in parsed }
        return parsed + missing
    }

    private fun saveShortcutOrder(order: List<ShortcutCardId>) {
        prefs.edit().putString(KEY_SHORTCUT_ORDER, order.joinToString(",") { it.name }).apply()
    }

    private fun loadHiddenShortcuts(): Set<ShortcutCardId> {
        val raw = prefs.getString(KEY_SHORTCUT_HIDDEN, null) ?: return emptySet()
        return raw.split(",")
            .mapNotNull { name -> ShortcutCardId.entries.firstOrNull { it.name == name } }
            .toSet()
    }

    private fun saveHiddenShortcuts(hidden: Set<ShortcutCardId>) {
        prefs.edit().putString(KEY_SHORTCUT_HIDDEN, hidden.joinToString(",") { it.name }).apply()
    }

    override fun onCleared() {
        lanSyncServer.cancelQualityRecovery()
        VoiceAnnouncerManager.canSpeakNotice = null
        VoiceAnnouncerManager.routeNotice = null
        VoiceAnnouncerManager.canForwardAt = null
        sceneRuleEngine.stop()
        lanSyncServer.stopServer()
        mediaController.stop()
        released = true
        stopControl()
        if (started) appContext.unregisterReceiver(receiver)
        profile?.let { adapter?.closeProfileProxy(BluetoothProfile.A2DP, it) }
        DynamicCapsuleController.stopCapsule(appContext, preserveSetting = true)
        super.onCleared()
    }

    private companion object {
        const val CODEC_CHANGED = "android.bluetooth.a2dp.profile.action.CODEC_CONFIG_CHANGED"
        val defaultShortcutOrder = listOf(
            ShortcutCardId.AMBIENT_SOUND, ShortcutCardId.EQUALIZER, ShortcutCardId.MEDIA_PLAYER,
            ShortcutCardId.ADAPTIVE_SOUND, ShortcutCardId.MULTIPOINT, ShortcutCardId.SPEAK_TO_CHAT,
            ShortcutCardId.CONNECTION_QUALITY, ShortcutCardId.VOICE_ANNOUNCEMENT, ShortcutCardId.DYNAMIC_CAPSULE
        )
        const val KEY_SHORTCUT_ORDER = "shortcut_order"
        const val KEY_SHORTCUT_HIDDEN = "shortcut_hidden"
    }
}
