package com.xm5.connect.bluetooth

import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.AudioCodec
import com.xm5.connect.model.AutoPowerOffMode
import com.xm5.connect.model.ConnectionQualityMode
import com.xm5.connect.model.ConnectionState
import com.xm5.connect.model.EqPreset
import com.xm5.connect.model.HeadphoneColorway
import com.xm5.connect.model.HeadphoneRepository
import com.xm5.connect.model.HeadphoneState
import com.xm5.connect.model.LogDirection
import com.xm5.connect.model.MediaTrackInfo
import com.xm5.connect.model.MultipointDevice
import com.xm5.connect.model.NcAmbButtonFunction
import com.xm5.connect.model.OperationMode
import com.xm5.connect.model.PairedBluetoothDevice
import com.xm5.connect.model.ProtocolLogEntry
import com.xm5.connect.model.QuickAccessAction
import com.xm5.connect.model.QuickAccessSlot
import com.xm5.connect.model.SpeakToChatDuration
import com.xm5.connect.model.SpeakToChatSensitivity
import com.xm5.connect.model.VoiceAssistantMode
import com.xm5.connect.protocol.CommandWhitelist
import com.xm5.connect.protocol.V2Command
import com.xm5.connect.protocol.V2Frame
import com.xm5.connect.protocol.V2FrameCodec
import com.xm5.connect.protocol.Xm5V2Protocol
import com.xm5.connect.protocol.toHexString
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

/**
 * Virtual Sony WH-1000XM5 simulator for instant out-of-the-box Demo mode.
 *
 * Every state mutation passes through the real [Xm5V2Protocol] command builders,
 * [CommandWhitelist.validateOutbound], and [V2FrameCodec.encode] so that authentic
 * Sony MDR V2 TX/RX hex frames appear in [protocolLogs] even without physical hardware.
 */
class DemoXm5Repository : HeadphoneRepository {

    companion object {
        private const val MAC_PHONE = "02:00:00:00:00:01"
        private const val MAC_PC = "02:00:00:00:00:02"
        private const val MAX_LOGS = 250
    }

    private val defaultDevices = listOf(
        MultipointDevice(
            macAddress = MAC_PHONE,
            name = "realme GT6",
            isConnected = true,
            isPlayingAudio = true,
            isLocked = true
        ),
        MultipointDevice(
            macAddress = MAC_PC,
            name = "Windows PC",
            isConnected = true,
            isPlayingAudio = false,
            isLocked = false
        )
    )

    private val _state = MutableStateFlow(
        HeadphoneState(
            deviceName = "WH-1000XM5",
            firmwareVersion = "2.5.1",
            operationMode = OperationMode.DEMO,
            connectionState = ConnectionState.CONNECTED,
            colorway = HeadphoneColorway.BLACK,
            batteryLevel = 86,
            isCharging = false,
            codec = AudioCodec.LDAC,
            ambientSoundMode = AmbientSoundMode.NOISE_CANCELING,
            ambientSoundLevel = 12,
            focusOnVoice = false,
            eqPreset = EqPreset.MANUAL,
            eqBands = listOf(1, 2, 1, 2, 3),
            clearBass = 2,
            dseeExtreme = true,
            speakToChatEnabled = false,
            speakToChatSensitivity = SpeakToChatSensitivity.AUTO,
            speakToChatDuration = SpeakToChatDuration.STANDARD_15S,
            multipointEnabled = true,
            connectedDevices = defaultDevices,
            playbackLockedMac = MAC_PHONE,
            connectionQualityMode = ConnectionQualityMode.SOUND_QUALITY,
            touchSensorEnabled = true,
            ncAmbButtonFunction = NcAmbButtonFunction.NC_AMB_OFF,
            pauseWhenTakenOff = true,
            voiceAssistantMode = VoiceAssistantMode.SYSTEM_DEFAULT,
            quickAccessDoublePress = QuickAccessSlot.SPOTIFY_TAP,
            quickAccessTriplePress = QuickAccessSlot.ENDEL,
            autoPowerOffMode = AutoPowerOffMode.OFF_WHEN_REMOVED,
            notificationAndVoiceGuidanceEnabled = true,
            guidanceVolume = 0,
            adaptiveSoundPreviewEnabled = true,
            adaptiveSoundStatusText = "正在停留",
            mediaTrackInfo = MediaTrackInfo(
                trackAndArtist = "夜曲 - 周杰伦",
                album = "十一月的萧邦",
                lyric = "为你弹奏萧邦的夜曲",
                isPlaying = true
            )
        )
    )
    override val state: StateFlow<HeadphoneState> = _state.asStateFlow()

    private val _protocolLogs = MutableStateFlow<List<ProtocolLogEntry>>(emptyList())
    override val protocolLogs: StateFlow<List<ProtocolLogEntry>> = _protocolLogs.asStateFlow()

    private val _pairedDevices = MutableStateFlow(
        listOf(
            PairedBluetoothDevice(
                name = "WH-1000XM5 (Virtual Demo)",
                address = "02:00:00:00:00:03",
                isLikelyXm5 = true
            )
        )
    )
    override val pairedDevices: StateFlow<List<PairedBluetoothDevice>> = _pairedDevices.asStateFlow()

    private val _quickAccessEvents = MutableSharedFlow<QuickAccessAction>(extraBufferCapacity = 16)
    override val quickAccessEvents: SharedFlow<QuickAccessAction> = _quickAccessEvents.asSharedFlow()

    @Volatile
    private var onQuickAccessActionTriggered: ((QuickAccessAction) -> Unit)? = null

    private val logId = AtomicLong(1L)
    private var simSeq: Byte = 0
    private var simDeviceSeq: Byte = 0

    init {
        seedInitialHandshakeLogs()
    }

    private fun seedInitialHandshakeLogs() {
        appendLog(
            direction = LogDirection.INFO,
            frameType = "DEMO",
            commandName = "SIM_READY",
            rawHex = "",
            summary = "Virtual WH-1000XM5 (fw 2.5.1, LDAC, 86%) ready in Demo Mode"
        )
        simulateExchange(
            cmd = Xm5V2Protocol.getProtocolInfo(),
            replyPayload = byteArrayOf(0x01, 0x00, 0x03, 0x00, 0x20, 0x16, 0x00, 0x00),
            replySummary = "V2 protocol confirmed (8B protocol info)"
        )
        simulateExchange(
            cmd = Xm5V2Protocol.getBattery(),
            replyPayload = byteArrayOf(0x23, 0x00, 86.toByte(), 0x00),
            replySummary = "Battery 86%, not charging"
        )
        simulateExchange(
            cmd = Xm5V2Protocol.getAudioCodec(),
            replyPayload = byteArrayOf(0x13, 0x02, 0x10),
            replySummary = "Audio codec = LDAC"
        )
    }

    override fun setOperationMode(mode: OperationMode) {
        _state.update { it.copy(operationMode = mode) }
    }

    override fun refreshPairedDevices() {
        appendLog(
            direction = LogDirection.INFO,
            frameType = "DEMO",
            commandName = "SCAN_BONDED",
            rawHex = "",
            summary = "Demo mode showing virtual WH-1000XM5 (02:00:00:00:00:03)"
        )
    }

    override fun connect(address: String?) {
        _state.update { it.copy(connectionState = ConnectionState.CONNECTED) }
        appendLog(
            direction = LogDirection.INFO,
            frameType = "DEMO",
            commandName = "SIM_CONNECT",
            rawHex = "",
            summary = "Connected to virtual WH-1000XM5 (${address ?: "02:00:00:00:00:03"})"
        )
        simulateExchange(
            cmd = Xm5V2Protocol.getBattery(),
            replyPayload = byteArrayOf(0x23, 0x00, _state.value.batteryLevel.toByte(), 0x00),
            replySummary = "Battery ${_state.value.batteryLevel}%"
        )
    }

    override fun disconnect() {
        _state.update { it.copy(connectionState = ConnectionState.DISCONNECTED) }
        appendLog(
            direction = LogDirection.INFO,
            frameType = "DEMO",
            commandName = "SIM_DISCONNECT",
            rawHex = "",
            summary = "Disconnected virtual WH-1000XM5"
        )
    }

    override fun setColorway(colorway: HeadphoneColorway) {
        _state.update { it.copy(colorway = colorway) }
    }

    override fun setAmbientSound(mode: AmbientSoundMode, level: Int, focusOnVoice: Boolean) {
        val clamped = level.coerceIn(0, 20)
        val cmd = Xm5V2Protocol.setAmbientSound(mode, clamped.coerceAtLeast(1), focusOnVoice)
        val notifyPayload = cmd.payload.copyOf().also { it[0] = 0x69 }
        if (simulateExchange(cmd, notifyPayload, "NTFY NC/ASM mode=$mode, level=${clamped.coerceAtLeast(1)}, voice=$focusOnVoice")) {
            _state.update {
                it.copy(
                    ambientSoundMode = mode,
                    ambientSoundLevel = clamped,
                    focusOnVoice = focusOnVoice
                )
            }
        }
    }

    override fun setEqPreset(preset: EqPreset) {
        val cmd = Xm5V2Protocol.setEqPreset(preset)
        val bands = if (preset == EqPreset.MANUAL || preset == EqPreset.CUSTOM_1 || preset == EqPreset.CUSTOM_2) {
            _state.value.eqBands
        } else {
            preset.defaultBands
        }
        val bass = if (preset == EqPreset.MANUAL || preset == EqPreset.CUSTOM_1 || preset == EqPreset.CUSTOM_2) {
            _state.value.clearBass
        } else {
            preset.defaultClearBass
        }
        val reply = byteArrayOf(
            0x59, 0x00, Xm5V2Protocol.encodeEqPreset(preset), 0x06,
            (bass + 10).toByte(),
            (bands[0] + 10).toByte(),
            (bands[1] + 10).toByte(),
            (bands[2] + 10).toByte(),
            (bands[3] + 10).toByte(),
            (bands[4] + 10).toByte()
        )
        if (simulateExchange(cmd, reply, "NTFY EQ preset=$preset, clearBass=$bass")) {
            _state.update { it.copy(eqPreset = preset, eqBands = bands, clearBass = bass) }
        }
    }

    override fun setCustomEq(bands: List<Int>, clearBass: Int, useManual: Boolean) {
        val normalizedBands = List(5) { idx -> bands.getOrElse(idx) { 0 }.coerceIn(-10, 10) }
        val normalizedBass = clearBass.coerceIn(-10, 10)
        val targetPreset = if (useManual) EqPreset.MANUAL else when (_state.value.eqPreset) {
            EqPreset.CUSTOM_1, EqPreset.CUSTOM_2 -> _state.value.eqPreset
            else -> EqPreset.MANUAL
        }
        val cmd = Xm5V2Protocol.setCustomEq(normalizedBands, normalizedBass, targetPreset)
        val reply = cmd.payload.copyOf().also { it[0] = 0x59 }
        if (simulateExchange(cmd, reply, "NTFY Custom EQ $normalizedBands, ClearBass=$normalizedBass")) {
            _state.update {
                it.copy(
                    eqPreset = targetPreset,
                    eqBands = normalizedBands,
                    clearBass = normalizedBass
                )
            }
        }
    }

    override fun setDseeExtreme(enabled: Boolean) {
        val cmd = Xm5V2Protocol.setDseeExtreme(enabled)
        val reply = byteArrayOf(0xE9.toByte(), 0x01, if (enabled) 0x01 else 0x00)
        if (simulateExchange(cmd, reply, "NTFY DSEE Extreme=${if (enabled) "AUTO" else "OFF"}")) {
            _state.update { it.copy(dseeExtreme = enabled) }
        }
    }

    override fun setSpeakToChat(
        enabled: Boolean,
        sensitivity: SpeakToChatSensitivity,
        duration: SpeakToChatDuration
    ) {
        val toggleCmd = Xm5V2Protocol.setSpeakToChatEnabled(enabled)
        val toggleReply = byteArrayOf(0xF9.toByte(), 0x0C, if (enabled) 0x00 else 0x01, 0x01)
        val ok1 = simulateExchange(toggleCmd, toggleReply, "NTFY Speak-to-Chat enabled=$enabled")

        val cfgCmd = Xm5V2Protocol.setSpeakToChatConfig(sensitivity, duration)
        val cfgReply = byteArrayOf(
            0xFD.toByte(), 0x0C,
            Xm5V2Protocol.encodeSpeakToChatSensitivity(sensitivity),
            Xm5V2Protocol.encodeSpeakToChatDuration(duration)
        )
        val ok2 = simulateExchange(cfgCmd, cfgReply, "NTFY Speak-to-Chat sensitivity=$sensitivity, duration=$duration")

        if (ok1 && ok2) {
            _state.update {
                it.copy(
                    speakToChatEnabled = enabled,
                    speakToChatSensitivity = sensitivity,
                    speakToChatDuration = duration
                )
            }
        }
    }

    override fun setMultipointEnabled(enabled: Boolean) {
        val cmd = Xm5V2Protocol.setGeneralSetting(
            slot = Xm5V2Protocol.DEFAULT_SLOT_MULTIPOINT,
            enabled = enabled,
            label = "MULTIPOINT"
        )
        val reply = byteArrayOf(0xD9.toByte(), Xm5V2Protocol.DEFAULT_SLOT_MULTIPOINT, 0x00, if (enabled) 0x00 else 0x01)
        if (simulateExchange(cmd, reply, "NTFY Multipoint enabled=$enabled")) {
            val confirmCmd = Xm5V2Protocol.confirmMultipointAlert()
            simulateExchange(confirmCmd, null, "Confirmed multipoint fixed-message alert")
            _state.update { state ->
                val updatedDevices = if (enabled) {
                    state.connectedDevices.map { it.copy(isConnected = true) }
                } else {
                    state.connectedDevices.mapIndexed { idx, dev ->
                        dev.copy(isConnected = idx == 0, isPlayingAudio = idx == 0)
                    }
                }
                state.copy(multipointEnabled = enabled, connectedDevices = updatedDevices)
            }
        }
    }

    override fun switchActiveAudioDevice(macAddress: String) {
        val normalized = macAddress.trim().uppercase()
        val cmd = Xm5V2Protocol.switchActiveAudioDevice(normalized)
        val replyPayload = ByteArray(20)
        replyPayload[0] = 0x3D
        replyPayload[1] = 0x01
        replyPayload[2] = 0x00 // success
        val macBytes = normalized.toByteArray(Charsets.US_ASCII)
        System.arraycopy(macBytes, 0, replyPayload, 3, minOf(17, macBytes.size))
        if (simulateExchange(cmd, replyPayload, "NTFY Source switched to $normalized (result=0x00 OK)")) {
            _state.update { current ->
                val newLocked = if (current.playbackLockedMac != null) normalized else null
                current.copy(
                    playbackLockedMac = newLocked,
                    connectedDevices = current.connectedDevices.map { dev ->
                        val active = dev.macAddress.equals(normalized, ignoreCase = true)
                        dev.copy(
                            isPlayingAudio = active,
                            isLocked = active && newLocked != null
                        )
                    }
                )
            }
        }
    }

    override fun togglePlaybackLock(macAddress: String) {
        val normalized = macAddress.trim().uppercase()
        val currentlyLocked = _state.value.playbackLockedMac?.equals(normalized, ignoreCase = true) == true
        val newLockedMac = if (currentlyLocked) null else normalized
        val autoSwitchEnabled = (newLockedMac == null)
        val cmd = Xm5V2Protocol.setAutoSourceSwitch(autoSwitchEnabled)
        val reply = byteArrayOf(0x39, 0x01, if (autoSwitchEnabled) 0x01 else 0x00)
        if (simulateExchange(cmd, reply, "NTFY AutoSourceSwitch=$autoSwitchEnabled (lockedMac=$newLockedMac)")) {
            _state.update { current ->
                current.copy(
                    playbackLockedMac = newLockedMac,
                    connectedDevices = current.connectedDevices.map { dev ->
                        dev.copy(isLocked = newLockedMac != null && dev.macAddress.equals(newLockedMac, ignoreCase = true))
                    }
                )
            }
        }
    }

    override fun setConnectionQuality(mode: ConnectionQualityMode) {
        val cmd = Xm5V2Protocol.setConnectionQuality(mode)
        val reply = byteArrayOf(0xE9.toByte(), 0x00, if (mode == ConnectionQualityMode.SOUND_QUALITY) 0x00 else 0x01)
        if (simulateExchange(cmd, reply, "NTFY ConnectionQuality=$mode")) {
            val newCodec = if (mode == ConnectionQualityMode.SOUND_QUALITY) AudioCodec.LDAC else AudioCodec.AAC
            _state.update { it.copy(connectionQualityMode = mode, codec = newCodec) }
        }
    }

    override fun setTouchSensor(enabled: Boolean) {
        val cmd = Xm5V2Protocol.setGeneralSetting(
            slot = Xm5V2Protocol.DEFAULT_SLOT_TOUCH_PANEL,
            enabled = enabled,
            label = "TOUCH_PANEL"
        )
        val reply = byteArrayOf(0xD9.toByte(), Xm5V2Protocol.DEFAULT_SLOT_TOUCH_PANEL, 0x00, if (enabled) 0x00 else 0x01)
        if (simulateExchange(cmd, reply, "NTFY TouchSensor=$enabled")) {
            _state.update { it.copy(touchSensorEnabled = enabled) }
        }
    }

    override fun setNcAmbButtonFunction(func: NcAmbButtonFunction) {
        val cmd = Xm5V2Protocol.setNcAmbButtonFunction(func)
        val reply = cmd.payload.copyOf().also { it[0] = 0x69 }
        if (simulateExchange(cmd, reply, "NTFY NC/AMB button function=$func")) {
            _state.update { it.copy(ncAmbButtonFunction = func) }
        }
    }

    override fun setPauseWhenTakenOff(enabled: Boolean) {
        val cmd = Xm5V2Protocol.setPauseWhenTakenOff(enabled)
        val reply = byteArrayOf(0xF9.toByte(), 0x01, if (enabled) 0x00 else 0x01)
        if (simulateExchange(cmd, reply, "NTFY PauseWhenTakenOff=$enabled")) {
            _state.update { it.copy(pauseWhenTakenOff = enabled) }
        }
    }

    override fun setVoiceAssistant(mode: VoiceAssistantMode) {
        val cmd = Xm5V2Protocol.setVoiceAssistant(mode)
        val reply = byteArrayOf(0xF9.toByte(), 0x04, Xm5V2Protocol.encodeVoiceAssistant(mode))
        if (simulateExchange(cmd, reply, "NTFY VoiceAssistant=$mode")) {
            _state.update { it.copy(voiceAssistantMode = mode) }
        }
    }

    override fun setQuickAccess(doublePress: QuickAccessSlot, triplePress: QuickAccessSlot) {
        val cmd = Xm5V2Protocol.setQuickAccess(doublePress, triplePress)
        val reply = cmd.payload.copyOf().also { it[0] = 0xF9.toByte() }
        if (simulateExchange(cmd, reply, "NTFY QuickAccess double=$doublePress, triple=$triplePress")) {
            _state.update {
                it.copy(
                    quickAccessDoublePress = doublePress,
                    quickAccessTriplePress = triplePress
                )
            }
        }
    }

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
        appendLog(
            direction = LogDirection.INFO,
            frameType = "LOCAL",
            commandName = "QUICK_ACCESS_MAP",
            rawHex = "",
            summary = "Mapped Quick Access actions: double=$doubleAction, triple=$tripleAction"
        )
    }

    override fun simulateQuickAccessTrigger(isTriplePress: Boolean) {
        val current = _state.value
        val action = if (isTriplePress) current.quickAccessTripleAction else current.quickAccessDoubleAction
        val pressLabel = if (isTriplePress) "三击 NC/AMB" else "双击 NC/AMB"
        val rxPayload = byteArrayOf(0xB9.toByte(), 0x10, if (isTriplePress) 0x02 else 0x01)
        val rxWire = V2FrameCodec.encode(V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, simDeviceSeq, rxPayload))
        simDeviceSeq = V2FrameCodec.nextSeq(simDeviceSeq)
        appendLog(
            direction = LogDirection.RX,
            frameType = V2FrameCodec.dataTypeLabel(V2FrameCodec.DATA_TYPE_MDR_T1),
            commandName = "QUICK_ACCESS_TRIGGER",
            rawHex = rxWire.toHexString(),
            summary = "$pressLabel -> $action"
        )
        _state.update { it.copy(lastQuickAccessTriggerEvent = "$pressLabel · $action") }
        if (action != QuickAccessAction.NONE) {
            _quickAccessEvents.tryEmit(action)
            onQuickAccessActionTriggered?.invoke(action)
        }
    }

    override fun setOnQuickAccessActionTriggered(callback: ((QuickAccessAction) -> Unit)?) {
        onQuickAccessActionTriggered = callback
    }

    override fun exportDiagnosticsReport(): String = formatDiagnosticsReport(
        state = _state.value,
        capabilityFrames = listOf("T1(Demo): 07 00 ... (WH-1000XM5 fw 2.5.1 simulated capabilities)"),
        logs = _protocolLogs.value
    )

    override fun setAutoPowerOff(mode: AutoPowerOffMode) {
        val cmd = Xm5V2Protocol.setAutoPowerOff(mode)
        val reply = cmd.payload.copyOf().also { it[0] = 0x29 }
        if (simulateExchange(cmd, reply, "NTFY AutoPowerOff=$mode")) {
            _state.update { it.copy(autoPowerOffMode = mode) }
        }
    }

    override fun setVoiceGuidance(enabled: Boolean, volume: Int) {
        val clampedVol = volume.coerceIn(-2, 2)
        val cmdToggle = Xm5V2Protocol.setVoiceGuidanceEnabled(enabled)
        val replyToggle = byteArrayOf(0x47, 0x01, if (enabled) 0x00 else 0x01, 0x01)
        val ok1 = simulateExchange(cmdToggle, replyToggle, "RET VoiceGuidance enabled=$enabled")

        val cmdVol = Xm5V2Protocol.setVoiceGuidanceVolume(clampedVol)
        val replyVol = byteArrayOf(0x47, 0x20, clampedVol.toByte(), 0x00)
        val ok2 = simulateExchange(cmdVol, replyVol, "RET VoiceGuidance volume=$clampedVol")

        if (ok1 && ok2) {
            _state.update {
                it.copy(
                    notificationAndVoiceGuidanceEnabled = enabled,
                    guidanceVolume = clampedVol
                )
            }
        }
    }

    override fun powerOff() {
        val cmd = Xm5V2Protocol.powerOff()
        if (simulateExchange(cmd, null, "Headphones powering off")) {
            _state.update { it.copy(connectionState = ConnectionState.DISCONNECTED) }
        }
    }

    override fun toggleAdaptiveSoundPreview(enabled: Boolean) {
        _state.update {
            it.copy(
                adaptiveSoundPreviewEnabled = enabled,
                adaptiveSoundStatusText = if (enabled) "正在停留" else "已暂停检测"
            )
        }
        appendLog(
            direction = LogDirection.INFO,
            frameType = "LOCAL",
            commandName = "ADAPTIVE_SOUND_PREVIEW",
            rawHex = "",
            summary = "Local Adaptive Sound Control preview=${if (enabled) "ON (正在停留)" else "PAUSED"}"
        )
    }

    override fun clearLogs() {
        _protocolLogs.value = emptyList()
    }

    /**
     * Runs the exact same whitelist + V2 framing path as Real mode, recording real TX/RX hex frames.
     */
    private fun simulateExchange(
        cmd: V2Command,
        replyPayload: ByteArray?,
        replySummary: String
    ): Boolean {
        when (val verdict = CommandWhitelist.validateOutbound(cmd.dataType, cmd.payload)) {
            is CommandWhitelist.WhitelistResult.Blocked -> {
                appendLog(
                    direction = LogDirection.BLOCKED,
                    frameType = V2FrameCodec.dataTypeLabel(cmd.dataType),
                    commandName = verdict.commandName,
                    rawHex = cmd.payload.toHexString(),
                    summary = "BLOCKED: ${verdict.reason}",
                    blockedByWhitelist = true
                )
                return false
            }
            is CommandWhitelist.WhitelistResult.Allowed -> Unit
        }

        val txFrame = V2Frame(cmd.dataType, simSeq, cmd.payload)
        val txWire = V2FrameCodec.encode(txFrame)
        appendLog(
            direction = LogDirection.TX,
            frameType = V2FrameCodec.dataTypeLabel(cmd.dataType),
            commandName = cmd.name,
            rawHex = txWire.toHexString(),
            summary = cmd.summary
        )

        // Toggle 1-bit ARQ seq as if ACK arrived
        simSeq = V2FrameCodec.nextSeq(simSeq)

        if (replyPayload != null) {
            val rxFrame = V2Frame(cmd.dataType, simDeviceSeq, replyPayload)
            simDeviceSeq = V2FrameCodec.nextSeq(simDeviceSeq)
            val rxWire = V2FrameCodec.encode(rxFrame)
            appendLog(
                direction = LogDirection.RX,
                frameType = V2FrameCodec.dataTypeLabel(cmd.dataType),
                commandName = "${cmd.name}_ACK",
                rawHex = rxWire.toHexString(),
                summary = replySummary
            )
        }
        return true
    }

    private fun appendLog(
        direction: LogDirection,
        frameType: String,
        commandName: String,
        rawHex: String,
        summary: String,
        blockedByWhitelist: Boolean = false
    ) {
        val entry = ProtocolLogEntry(
            id = logId.getAndIncrement(),
            timestampMs = System.currentTimeMillis(),
            direction = direction,
            frameType = frameType,
            commandName = commandName,
            rawHex = rawHex,
            summary = summary,
            blockedByWhitelist = blockedByWhitelist
        )
        _protocolLogs.update { (it + entry).takeLast(MAX_LOGS) }
    }
}
