package com.xm5.connect.bluetooth

import android.content.Context
import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.AutoPowerOffMode
import com.xm5.connect.model.ConnectionQualityMode
import com.xm5.connect.model.ConnectionState
import com.xm5.connect.model.EqPreset
import com.xm5.connect.model.HeadphoneColorway
import com.xm5.connect.model.HeadphoneRepository
import com.xm5.connect.model.HeadphoneState
import com.xm5.connect.model.LogDirection
import com.xm5.connect.model.AudioCodec
import com.xm5.connect.model.MediaTrackInfo
import com.xm5.connect.model.NcAmbButtonFunction
import com.xm5.connect.model.OperationMode
import com.xm5.connect.model.PairedBluetoothDevice
import com.xm5.connect.model.ProtocolLogEntry
import com.xm5.connect.model.QuickAccessAction
import com.xm5.connect.model.QuickAccessSlot
import com.xm5.connect.model.SpeakToChatDuration
import com.xm5.connect.model.SpeakToChatSensitivity
import com.xm5.connect.model.VoiceAssistantMode
import com.xm5.connect.protocol.ParsedV2Event
import com.xm5.connect.protocol.V2Frame
import com.xm5.connect.protocol.V2Command
import com.xm5.connect.sync.queryId
import com.xm5.connect.sync.header
import com.xm5.connect.sync.applyQualityChange
import com.xm5.connect.sync.verifyWrite
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.xm5.connect.protocol.Xm5V2Protocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Real Bluetooth Sony WH-1000XM5 repository powered by [RfcommTransport] + [Xm5V2Protocol].
 *
 * - Runs the verified WH-1000XM5 V2 initialization & state-sync sequence on connect.
 * - Continuously parses unsolicited inbound V2 notifications (e.g. physical NC/AMB button
 *   presses, battery updates, codec switches, multipoint changes) into [state].
 * - Automatically confirms Multipoint fixed-message alerts when toggling Multipoint.
 */
class RealXm5Repository(
    context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val transport: RfcommTransport = RfcommTransport(context.applicationContext, scope)
) : HeadphoneRepository {

    @Volatile var relay: (suspend (V2Command) -> Boolean)? = null
        private set
    @Volatile var onReport: ((V2Frame) -> Unit)? = null
    @Volatile var onQualityChanging: (() -> Unit)? = null
    private val latest = java.util.concurrent.ConcurrentHashMap<Int, V2Frame>()
    private val settingsLock = Mutex()
    data class SettingFailure(val generation: Long, val message: String)

    private val failures = MutableSharedFlow<SettingFailure>(extraBufferCapacity = 4)
    val settingFailures = failures.asSharedFlow()
    var changingOwner: () -> Boolean = { false }
    private var initialRefresh: kotlinx.coroutines.Job? = null
    private var sourceRefresh: kotlinx.coroutines.Job? = null
    private val session = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var connectedAt = 0L
    @Volatile private var lastAmbient = 0L
    private val clock = android.os.SystemClock::elapsedRealtime
    private val power = context.getSystemService(android.os.PowerManager::class.java)
    private val expected = com.xm5.connect.sync.settingQueries.values.flatten().toSet() - 0x4620
    private var initialComplete = false

    // Always mirror source slots before their codec, even after a reconnect.
    fun reports() = latest.values.sortedBy { if (it.queryId() == 0x1202) 1 else 0 }

    @Synchronized fun beginMirror(send: suspend (V2Command) -> Boolean) {
        relay = send
        clearReports()
        _state.update { it.copy(connectionState = ConnectionState.CONNECTING) }
    }

    @Synchronized fun mirror(frame: V2Frame) {
        if (relay == null || frame.queryId() == null) return
        acceptReport(frame)
        if (frame.queryId() == 0x6617 && _state.value.ambientReported) {
            _state.update { it.copy(connectionState = ConnectionState.CONNECTED) }
        }
    }

    private fun clearReports() {
        session.incrementAndGet()
        connectedAt = 0L
        lastAmbient = 0L
        initialComplete = false
        latest.clear()
        pendingRead?.second?.complete(null)
        initialRefresh?.cancel()
        sourceRefresh?.cancel()
        _state.update { it.copy(
            reportedSettings = emptySet(), ambientReported = false, batteryLevel = -1,
            codec = AudioCodec.UNKNOWN, codecSourceMac = null, connectedDevices = emptyList(), reportedPlaying = null,
            playbackLockedMac = null, firmwareVersion = "—", mediaTrackInfo = null,
            autoPowerOffMode = AutoPowerOffMode.UNKNOWN
        ) }
    }

    @Synchronized fun endMirror() {
        relay = null
        clearReports()
        _state.update { it.copy(connectionState = ConnectionState.DISCONNECTED) }
    }

    private fun acceptReport(frame: V2Frame) {
        val event = Xm5V2Protocol.parseInbound(frame) ?: return
        handleInboundFrame(event)
        val id = frame.queryId() ?: return
        if (event is ParsedV2Event.UnknownNotification) return
        latest[id] = frame
        if (id == 0x6617) {
            lastAmbient = clock()
            if (connectedAt == 0L) {
                connectedAt = lastAmbient
                android.util.Log.i("XM5Link", if (relay == null) "phone ready" else "PC mirror ready")
            }
        }
        if (!initialComplete && connectedAt != 0L && latest.keys.containsAll(expected)) {
            initialComplete = true
            android.util.Log.i("XM5Link", "20 settings loaded in " + (clock() - connectedAt) + " ms after ambient")
        }
        if (id !in _state.value.reportedSettings) {
            _state.update { it.copy(reportedSettings = it.reportedSettings + id) }
        }
        if (relay == null) onReport?.invoke(frame)
        // A notification updates the UI, but cannot complete a pending GET.
        if (frame.payload.header() == id + 256) {
            pendingRead?.takeIf { it.first == id }?.second?.complete(frame)
        }
    }

    @Volatile private var pendingRead: Pair<Int, CompletableDeferred<V2Frame?>>? = null

    private suspend fun readDirect(query: V2Command): V2Frame? {
        val id = query.queryId() ?: return null
        val reply = CompletableDeferred<V2Frame?>()
        pendingRead = id to reply
        return try {
            if (!transport.sendCommand(query)) null
            else kotlinx.coroutines.withTimeoutOrNull(1450) { reply.await() }
        } finally {
            pendingRead = null
        }
    }

    // The requesting PC follows its SET with a correlated GET and compares the actual bytes.
    suspend fun applyFromPc(cmd: V2Command, stillOwner: () -> Boolean): Boolean = settingsLock.withLock {
        val id = cmd.queryId() ?: return@withLock false
        if (!stillOwner() || relay != null || transport.connectionState.value != ConnectionState.CONNECTED) {
            return@withLock false
        }
        if (cmd.payload.header() == id) return@withLock readDirect(cmd) != null
        if (id !in latest.keys) return@withLock false
        writeSetting(cmd, session.get(), stillOwner)
    }

    // Both local and relayed writes can drop the Bluetooth link before the ACK.
    private suspend fun writeSetting(
        cmd: V2Command, generation: Long, stillOwner: () -> Boolean = { true }
    ): Boolean {
        when (cmd.payload.header()) {
            0xD8D2 -> awaitingMultipointAlertUntilMs = System.currentTimeMillis() + 6000
            0xE800 -> return applyQualityChange(
                cmd,
                current = { connected(generation) && relay == null && stillOwner() },
                read = { readDirect(Xm5V2Protocol.getConnectionQuality()) },
                write = {
                    onQualityChanging?.invoke()
                    transport.sendCommand(cmd)
                }
            )
        }
        return transport.sendCommand(cmd)
    }

    private fun connected(generation: Long): Boolean =
        generation == session.get() && !changingOwner() &&
            state.value.connectionState == ConnectionState.CONNECTED && state.value.ambientReported &&
            (relay != null || transport.connectionState.value == ConnectionState.CONNECTED)

    fun currentFailure(failure: SettingFailure) = connected(failure.generation)

    private fun warn(message: String, generation: Long = session.get()) {
        if (connected(generation)) failures.tryEmit(SettingFailure(generation, message))
    }

    private suspend fun execute(
        cmd: V2Command, channel: (suspend (V2Command) -> Boolean)?, generation: Long
    ): Boolean {
        val id = cmd.queryId() ?: return false
        val query = cmd.payload.header() == id
        if (!query && id !in latest.keys) return false
        if (channel != null) {
            // A paired PC verifies its own SET with a fresh GET. Never repeat
            // the write or treat an asynchronously mirrored snapshot as its ACK.
            return channel(cmd)
        }
        if (transport.connectionState.value != ConnectionState.CONNECTED) return false
        if (query) return readDirect(cmd) != null

        if (!writeSetting(cmd, generation)) return false
        val get = V2Command(cmd.dataType, byteArrayOf((id ushr 8).toByte(), id.toByte()),
            "VERIFY_" + cmd.name, "Read back " + cmd.name)
        return verifyWrite(cmd, { connected(generation) && relay == null }) { readDirect(get) }
    }

    private fun settings(vararg commands: V2Command) {
        val generation = session.get()
        val channel = relay
        if (!connected(generation)) return
        // Register in gesture order, then do all socket work off the UI thread.
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            settingsLock.withLock {
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    for (command in commands) {
                        val id = command.queryId() ?: break
                        val write = id != command.payload.header()
                        if (!connected(generation) || channel !== relay) break
                        if (write && !state.value.received(id)) break
                        if (!execute(command, channel, generation) && write) {
                            if (channel === relay && connected(generation)) {
                                val label = when (id) {
                                    0x6617 -> "降噪模式"
                                    0x5600 -> "均衡器"
                                    0x3602 -> "音源"
                                    else -> "设置"
                                }
                                warn("耳机未确认" + label + "，请核对当前状态", generation)
                            }
                            break
                        }
                    }
                }
            }
        }
    }

    private fun refreshSourceSoon() {
        if (initialRefresh?.isActive == true) return
        if (relay != null || transport.connectionState.value != ConnectionState.CONNECTED) return
        sourceRefresh?.cancel()
        sourceRefresh = scope.launch {
            delay(500)
            settings(Xm5V2Protocol.getMultipointDevices(), Xm5V2Protocol.getAudioCodec())
        }
    }

    private val _state = MutableStateFlow(
        HeadphoneState(
            operationMode = OperationMode.REAL_BLUETOOTH,
            batteryLevel = -1,
            firmwareVersion = "—",
            codec = AudioCodec.UNKNOWN,
            connectionState = ConnectionState.DISCONNECTED
        )
    )
    override val state: StateFlow<HeadphoneState> = _state.asStateFlow()

    override val protocolLogs: StateFlow<List<ProtocolLogEntry>> = transport.protocolLogs
    override val pairedDevices: StateFlow<List<PairedBluetoothDevice>> = transport.pairedDevices

    private val _quickAccessEvents = MutableSharedFlow<QuickAccessAction>(extraBufferCapacity = 16)
    override val quickAccessEvents: SharedFlow<QuickAccessAction> = _quickAccessEvents.asSharedFlow()

    @Volatile
    private var onQuickAccessActionTriggered: ((QuickAccessAction) -> Unit)? = null

    private val capturedCapabilities = CopyOnWriteArrayList<String>()

    @Volatile
    private var ncAsmInquiredType: Byte = Xm5V2Protocol.NCASM_INQUIRED_TYPE_XM5

    @Volatile
    private var touchPanelSlot: Byte = Xm5V2Protocol.DEFAULT_SLOT_TOUCH_PANEL

    @Volatile
    private var multipointSlot: Byte = Xm5V2Protocol.DEFAULT_SLOT_MULTIPOINT

    @Volatile
    private var awaitingMultipointAlertUntilMs: Long = 0L

    init {
        transport.setOnConnectedCallback { performInitialHandshakeAndSync() }

        scope.launch {
            while (kotlinx.coroutines.currentCoroutineContext().isActive) {
                delay(5000)
                if (clock() - lastAmbient >= (if (power.isInteractive) 4800L else 24000L)) refreshAmbient()
            }
        }

        scope.launch {
            transport.connectionState.collect { connState ->
                synchronized(this@RealXm5Repository) {
                    if (relay != null || connState != transport.connectionState.value) return@collect
                    if (connState != ConnectionState.CONNECTED) clearReports()
                    _state.update {
                        if (connState == ConnectionState.CONNECTED) it.copy(connectionState = connState)
                        else it.copy(
                            connectionState = connState, batteryLevel = -1, isCharging = false,
                            connectedDevices = emptyList(), mediaTrackInfo = null, reportedPlaying = null,
                            codec = AudioCodec.UNKNOWN, ambientReported = false
                        )
                    }
                    if (connState == ConnectionState.CONNECTED) loadRemainingSettings()
                }
            }
        }

        scope.launch {
            transport.inboundFrames.collect { frame ->
                synchronized(this@RealXm5Repository) {
                    if (relay == null) acceptReport(frame)
                }
            }
        }
    }

    // Also check the real headset after screen-on. Neither cached frames nor
    // the opposite endpoint's state summary can acknowledge a hardware query.
    fun refreshAmbient() {
        if (relay == null && clock() - lastAmbient > 1500L && initialRefresh?.isActive != true &&
            transport.connectionState.value == ConnectionState.CONNECTED) {
            settings(Xm5V2Protocol.getAmbientSound(ncAsmInquiredType))
        }
    }

    private suspend fun performInitialHandshakeAndSync(): Boolean {
        // Validate a live GET before claiming ownership. No cached notification
        // or ACK alone can make a new socket ready.
        if (!transport.sendCommand(Xm5V2Protocol.getProtocolInfo())) return false
        val ambient = Xm5V2Protocol.getAmbientSound(ncAsmInquiredType)
        return settingsLock.withLock {
            if (readDirect(ambient) != null) return@withLock true
            delay(120)
            readDirect(ambient) != null
        }
    }

    private fun loadRemainingSettings() {
        val generation = session.get()
        initialRefresh = scope.launch {
            // Only the 19 missing live values are on the critical path.
            // Accessory capabilities and diagnostics are queried afterwards.
            val commands = listOf(
                Xm5V2Protocol.getBattery(),
                Xm5V2Protocol.getEqualizer(),
                Xm5V2Protocol.getMultipointDevices(),
                Xm5V2Protocol.getAudioCodec(),
                Xm5V2Protocol.getFirmwareVersion(),
                Xm5V2Protocol.getModelName(),
                Xm5V2Protocol.getDseeExtreme(),
                Xm5V2Protocol.getConnectionQuality(),
                Xm5V2Protocol.getSpeakToChatEnabled(),
                Xm5V2Protocol.getSpeakToChatConfig(),
                Xm5V2Protocol.getGeneralSetting(touchPanelSlot),
                Xm5V2Protocol.getGeneralSetting(multipointSlot),
                Xm5V2Protocol.getAutoSourceSwitch(),
                Xm5V2Protocol.getNcAmbButtonCycle(),
                Xm5V2Protocol.getPauseWhenTakenOff(),
                Xm5V2Protocol.getVoiceAssistant(),
                Xm5V2Protocol.getQuickAccess(),
                Xm5V2Protocol.getAutoPowerOff(),
                Xm5V2Protocol.getVoiceGuidanceEnabled()
            )
            suspend fun query(cmd: V2Command, missingOnly: Boolean): Boolean = settingsLock.withLock {
                if (generation != session.get() || relay != null ||
                    transport.connectionState.value != ConnectionState.CONNECTED) return@withLock false
                val id = cmd.queryId()
                if (missingOnly && id != null && latest.containsKey(id)) return@withLock true
                transport.sendCommand(cmd)
            }
            // One command at a time. Drop the mutex between commands for UI changes.
            for (cmd in commands) if (!query(cmd, true)) return@launch
            if (!latest.keys.containsAll(expected)) delay(120)
            // Await the ACK only, so a lost payload cannot stall all other settings.
            for (cmd in commands) if (!query(cmd, true)) return@launch
            val optional = listOf(
                Xm5V2Protocol.enableFixedMessageAlerts(),
                Xm5V2Protocol.getSupportFunctionsT1(),
                Xm5V2Protocol.getSupportFunctionsT2(),
                Xm5V2Protocol.getGeneralSettingCapability(Xm5V2Protocol.DEFAULT_SLOT_TOUCH_PANEL),
                Xm5V2Protocol.getGeneralSettingCapability(Xm5V2Protocol.DEFAULT_SLOT_MULTIPOINT)
            )
            for (cmd in optional) if (!query(cmd, false)) return@launch
            // Only missing values require a blocking fresh-read retry.
            for (cmd in commands) {
                val id = cmd.queryId() ?: continue
                if (latest.containsKey(id)) continue
                settingsLock.withLock {
                    if (generation != session.get() || relay != null ||
                        transport.connectionState.value != ConnectionState.CONNECTED) return@launch
                    if (!latest.containsKey(id)) readDirect(cmd)
                }
            }
        }
    }

    private fun handleInboundFrame(event: ParsedV2Event) {
        when (event) {
            is ParsedV2Event.ProtocolInfo -> {
                transport.log(
                    direction = LogDirection.INFO,
                    frameType = "V2",
                    commandName = "PROTOCOL_INFO",
                    rawHex = event.rawVersionHex,
                    summary = if (event.isV2) "Sony MDR V2 protocol verified" else "Unexpected V1 reply"
                )
            }
            is ParsedV2Event.ModelName -> {
                _state.update { it.copy(deviceName = event.name) }
            }
            is ParsedV2Event.FirmwareVersion -> {
                _state.update { it.copy(firmwareVersion = event.version) }
            }
            is ParsedV2Event.BatteryStatus -> {
                _state.update { it.copy(batteryLevel = event.level, isCharging = event.isCharging) }
            }
            is ParsedV2Event.AudioCodecStatus -> {
                _state.update { state ->
                    state.copy(codec = event.codec,
                        codecSourceMac = state.connectedDevices.firstOrNull { it.isPlayingAudio }?.macAddress)
                }
            }
            is ParsedV2Event.AmbientSoundStatus -> {
                ncAsmInquiredType = event.inquiredType
                _state.update {
                    it.copy(
                        ambientReported = true,
                        ambientSoundMode = event.mode,
                        ambientSoundLevel = event.level,
                        focusOnVoice = event.focusOnVoice
                    )
                }
            }
            is ParsedV2Event.EqualizerStatus -> {
                _state.update {
                    it.copy(
                        eqPreset = event.preset,
                        eqBands = event.bands,
                        clearBass = event.clearBass
                    )
                }
            }
            is ParsedV2Event.DseeStatus -> {
                _state.update { it.copy(dseeExtreme = event.enabled) }
            }
            is ParsedV2Event.ConnectionQualityStatus -> {
                _state.update { it.copy(connectionQualityMode = event.mode) }
            }
            is ParsedV2Event.SpeakToChatEnabledStatus -> {
                _state.update { it.copy(speakToChatEnabled = event.enabled) }
            }
            is ParsedV2Event.SpeakToChatConfigStatus -> {
                _state.update {
                    it.copy(
                        speakToChatSensitivity = event.sensitivity,
                        speakToChatDuration = event.duration
                    )
                }
            }
            is ParsedV2Event.GeneralSettingCapability -> {
                when (event.subject) {
                    "TOUCH_PANEL_SETTING" -> touchPanelSlot = event.slot
                    "MULTIPOINT_SETTING" -> multipointSlot = event.slot
                }
            }
            is ParsedV2Event.GeneralSettingStatus -> {
                when (event.slot) {
                    touchPanelSlot -> _state.update { it.copy(touchSensorEnabled = event.enabled) }
                    multipointSlot -> _state.update { it.copy(multipointEnabled = event.enabled) }
                }
            }
            is ParsedV2Event.NcAmbButtonFunctionStatus -> {
                _state.update { it.copy(ncAmbButtonFunction = event.function) }
            }
            is ParsedV2Event.PauseWhenTakenOffStatus -> {
                _state.update { it.copy(pauseWhenTakenOff = event.enabled) }
            }
            is ParsedV2Event.VoiceAssistantStatus -> {
                _state.update { it.copy(voiceAssistantMode = event.mode) }
            }
            is ParsedV2Event.QuickAccessStatus -> {
                _state.update {
                    it.copy(
                        quickAccessDoublePress = event.doublePress,
                        quickAccessTriplePress = event.triplePress
                    )
                }
            }
            is ParsedV2Event.AutoPowerOffStatus -> {
                _state.update { it.copy(autoPowerOffMode = event.mode) }
            }
            is ParsedV2Event.VoiceGuidanceEnabledStatus -> {
                _state.update { it.copy(notificationAndVoiceGuidanceEnabled = event.enabled) }
            }
            is ParsedV2Event.VoiceGuidanceVolumeStatus -> {
                _state.update { it.copy(guidanceVolume = event.volume) }
            }
            is ParsedV2Event.MultipointDeviceListStatus -> {
                val previousSource = _state.value.connectedDevices.firstOrNull { it.isPlayingAudio }?.macAddress
                if (previousSource != event.activeMac) {
                    latest.remove(0x1202)
                    refreshSourceSoon()
                }
                _state.update { current ->
                    val lockedMac = current.playbackLockedMac
                    val merged = event.devices.map { dev ->
                        dev.copy(isLocked = lockedMac != null && dev.macAddress.equals(lockedMac, ignoreCase = true))
                    }
                    val previous = current.connectedDevices.firstOrNull { it.isPlayingAudio }
                    current.copy(
                        connectedDevices = merged,
                        codec = if (previousSource == event.activeMac) current.codec else AudioCodec.UNKNOWN,
                        codecSourceMac = if (previousSource == event.activeMac) current.codecSourceMac else null,
                        reportedPlaying = if (previous?.macAddress == event.activeMac)
                            current.reportedPlaying else null
                    )
                }
            }
            is ParsedV2Event.SourceSwitchResult -> {
                if (event.resultCode == 0) {
                    refreshSourceSoon()
                }
            }
            is ParsedV2Event.AutoSourceSwitchStatus -> {
                _state.update { current ->
                    val activeMac = current.connectedDevices.firstOrNull { it.isPlayingAudio }?.macAddress
                    val newLocked = if (event.enabled) null else (current.playbackLockedMac ?: activeMac)
                    current.copy(
                        playbackLockedMac = newLocked,
                        connectedDevices = current.connectedDevices.map { dev ->
                            dev.copy(isLocked = newLocked != null && dev.macAddress.equals(newLocked, ignoreCase = true))
                        }
                    )
                }
            }
            is ParsedV2Event.FixedMessageAlert -> {
                val needsConfirmation = (event.actionType.toInt() and 0xFF) == 0x01
                if (needsConfirmation && event.messageType == Xm5V2Protocol.ALERT_MULTIPOINT_DISCONNECT &&
                    System.currentTimeMillis() <= awaitingMultipointAlertUntilMs) {
                    awaitingMultipointAlertUntilMs = 0L
                    scope.launch {
                        transport.sendCommand(Xm5V2Protocol.confirmMultipointAlert(event.messageType))
                    }
                }
            }
            is ParsedV2Event.SupportFunctions -> {
                val entry = "T${event.table} SupportFunctions: ${event.rawHex}"
                if (capturedCapabilities.size < 16) capturedCapabilities.add(entry)
                transport.log(
                    direction = LogDirection.INFO,
                    frameType = "V2_T${event.table}",
                    commandName = "SUPPORT_FUNCTIONS",
                    rawHex = event.rawHex,
                    summary = "Captured Table ${event.table} device capability table"
                )
            }
            is ParsedV2Event.QuickAccessTriggered -> {
                dispatchQuickAccessAction(event.isTriplePress, event.rawHex)
            }
            is ParsedV2Event.PlaybackStatus -> {
                if (event.isPlaying && _state.value.reportedPlaying != true) refreshSourceSoon()
                _state.update { current ->
                    val existing = current.mediaTrackInfo ?: MediaTrackInfo()
                    current.copy(
                        reportedPlaying = event.isPlaying,
                        playbackReportId = current.playbackReportId + 1,
                        mediaTrackInfo = existing.copy(isPlaying = event.isPlaying)
                    )
                }
            }
            is ParsedV2Event.PlaybackMetadata -> {
                _state.update { current ->
                    val existing = current.mediaTrackInfo ?: MediaTrackInfo(isPlaying = true)
                    current.copy(
                        mediaTrackInfo = existing.copy(
                            lyric = event.lyric,
                            album = event.album,
                            trackAndArtist = event.trackAndArtist
                        )
                    )
                }
            }
            is ParsedV2Event.AuxStatus0x45 -> {
                // Known read-only auxiliary status push on WH-1000XM5 fw 2.5.1 (already logged as RX)
            }
            is ParsedV2Event.UnknownNotification -> {
                transport.log(
                    direction = LogDirection.INFO,
                    frameType = "V2_RAW",
                    commandName = "UNMAPPED_${event.opcodeHex}",
                    rawHex = event.rawHex,
                    summary = "Captured unrecognized inbound V2 frame for real-device/BTSnoop diagnostics"
                )
            }
        }
    }

    private fun dispatchQuickAccessAction(isTriplePress: Boolean, rawHex: String) {
        val current = _state.value
        val action = if (isTriplePress) current.quickAccessTripleAction else current.quickAccessDoubleAction
        val pressLabel = if (isTriplePress) "三击 NC/AMB" else "双击 NC/AMB"
        transport.log(
            direction = LogDirection.INFO,
            frameType = "V2",
            commandName = "QUICK_ACCESS_TRIGGER",
            rawHex = rawHex,
            summary = "$pressLabel -> $action"
        )
        _state.update { it.copy(lastQuickAccessTriggerEvent = "$pressLabel · $action") }
        if (action != QuickAccessAction.NONE) {
            _quickAccessEvents.tryEmit(action)
            onQuickAccessActionTriggered?.invoke(action)
        }
    }

    override fun setOperationMode(mode: OperationMode) {
        _state.update { it.copy(operationMode = mode) }
    }

    override fun refreshPairedDevices() {
        transport.refreshPairedDevices()
    }

    override fun connect(address: String?) = connect(address, singleAttempt = false)

    fun connect(address: String?, singleAttempt: Boolean) {
        clearReports()
        _state.update { it.copy(controlAddress = address, connectionState = ConnectionState.CONNECTING,
            ambientReported = false) }
        transport.connect(address, singleAttempt)
    }

    override fun disconnect() {
        if (relay == null) {
            clearReports()
            _state.update { it.copy(connectionState = ConnectionState.DISCONNECTED) }
        }
        transport.disconnect(userInitiated = true)
    }

    override fun setColorway(colorway: HeadphoneColorway) {
        _state.update { it.copy(colorway = colorway) }
    }

    override fun setAmbientSound(mode: AmbientSoundMode, level: Int, focusOnVoice: Boolean) =
        settings(Xm5V2Protocol.setAmbientSound(mode, level.coerceIn(1, 20), focusOnVoice, ncAsmInquiredType))

    override fun setEqPreset(preset: EqPreset) = settings(Xm5V2Protocol.setEqPreset(preset))

    override fun setCustomEq(bands: List<Int>, clearBass: Int, useManual: Boolean) {
        val preset = _state.value.eqPreset
        val slot = if (!useManual && preset in listOf(EqPreset.CUSTOM_1, EqPreset.CUSTOM_2)) preset else EqPreset.MANUAL
        settings(Xm5V2Protocol.setCustomEq(bands, clearBass, slot))
    }

    override fun setDseeExtreme(enabled: Boolean) = settings(Xm5V2Protocol.setDseeExtreme(enabled))

    override fun setSpeakToChat(enabled: Boolean, sensitivity: SpeakToChatSensitivity, duration: SpeakToChatDuration) {
        val current = _state.value
        val commands = buildList {
            if (current.speakToChatEnabled != enabled) add(Xm5V2Protocol.setSpeakToChatEnabled(enabled))
            if (current.speakToChatSensitivity != sensitivity || current.speakToChatDuration != duration) {
                add(Xm5V2Protocol.setSpeakToChatConfig(sensitivity, duration))
            }
        }
        settings(*commands.toTypedArray())
    }

    override fun setMultipointEnabled(enabled: Boolean) =
        settings(Xm5V2Protocol.setGeneralSetting(multipointSlot, enabled, "MULTIPOINT"))

    override fun switchActiveAudioDevice(macAddress: String) =
        settings(Xm5V2Protocol.switchActiveAudioDevice(macAddress), Xm5V2Protocol.getAudioCodec())

    override fun togglePlaybackLock(macAddress: String) {
        val state = _state.value
        val unlock = state.playbackLockedMac.equals(macAddress, ignoreCase = true)
        if (!unlock && state.connectedDevices.none { it.isPlayingAudio && it.macAddress.equals(macAddress, true) }) {
            warn("请先切换到要锁定的音源")
            return
        }
        settings(Xm5V2Protocol.setAutoSourceSwitch(unlock))
    }

    fun refreshLinkInfo() {
        if (initialRefresh?.isActive == true) return
        if (_state.value.connectionState == ConnectionState.CONNECTED) {
            settings(Xm5V2Protocol.getMultipointDevices(), Xm5V2Protocol.getAudioCodec(), Xm5V2Protocol.getConnectionQuality())
        }
    }

    override fun setConnectionQuality(mode: ConnectionQualityMode) =
        settings(Xm5V2Protocol.setConnectionQuality(mode), Xm5V2Protocol.getAudioCodec())

    override fun setTouchSensor(enabled: Boolean) =
        settings(Xm5V2Protocol.setGeneralSetting(touchPanelSlot, enabled, "TOUCH_PANEL"))

    override fun setNcAmbButtonFunction(func: NcAmbButtonFunction) =
        settings(Xm5V2Protocol.setNcAmbButtonFunction(func))

    override fun setPauseWhenTakenOff(enabled: Boolean) = settings(Xm5V2Protocol.setPauseWhenTakenOff(enabled))

    override fun setVoiceAssistant(mode: VoiceAssistantMode) = settings(Xm5V2Protocol.setVoiceAssistant(mode))

    override fun setQuickAccess(doublePress: QuickAccessSlot, triplePress: QuickAccessSlot) =
        settings(Xm5V2Protocol.setQuickAccess(doublePress, triplePress))

    override fun setQuickAccessActions(
        doubleAction: QuickAccessAction,
        tripleAction: QuickAccessAction
    ) {
        _state.update {
            it.copy(
                quickAccessDoubleAction = doubleAction,
                quickAccessTripleAction = tripleAction
            )
        }
    }

    override fun simulateQuickAccessTrigger(isTriplePress: Boolean) {
        dispatchQuickAccessAction(isTriplePress, rawHex = "SIMULATED")
    }

    override fun setOnQuickAccessActionTriggered(callback: ((QuickAccessAction) -> Unit)?) {
        onQuickAccessActionTriggered = callback
    }

    override fun exportDiagnosticsReport(): String = formatDiagnosticsReport(
        state = _state.value,
        capabilityFrames = capturedCapabilities.toList(),
        logs = protocolLogs.value
    )

    override fun setAutoPowerOff(mode: AutoPowerOffMode) = settings(Xm5V2Protocol.setAutoPowerOff(mode))

    override fun setVoiceGuidance(enabled: Boolean, volume: Int) {
        val current = _state.value
        if (enabled != current.notificationAndVoiceGuidanceEnabled) {
            settings(Xm5V2Protocol.setVoiceGuidanceEnabled(enabled))
        }
        if (volume != current.guidanceVolume && 0x4620 in current.reportedSettings) {
            settings(Xm5V2Protocol.setVoiceGuidanceVolume(volume))
        }
    }

    override fun powerOff() {
        scope.launch {
            settingsLock.withLock {
                if (relay == null && transport.sendCommand(Xm5V2Protocol.powerOff())) {
                    transport.disconnect(userInitiated = true)
                } else warn("关机需要手机直连耳机")
            }
        }
    }

    override fun toggleAdaptiveSoundPreview(enabled: Boolean) {
        _state.update {
            it.copy(
                adaptiveSoundPreviewEnabled = enabled,
                adaptiveSoundStatusText = if (enabled) "正在停留" else "已暂停检测"
            )
        }
    }

    override fun clearLogs() {
        transport.clearLogs()
    }
}
