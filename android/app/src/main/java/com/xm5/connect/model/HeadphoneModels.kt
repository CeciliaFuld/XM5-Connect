package com.xm5.connect.model

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Operating mode for XM5 Connect:
 * - [DEMO]: Local virtual WH-1000XM5 simulator with authentic V2 hex frame logging.
 * - [REAL_BLUETOOTH]: Classic Bluetooth RFCOMM/SPP connection to a real Sony WH-1000XM5.
 */
enum class OperationMode {
    DEMO,
    REAL_BLUETOOTH
}

/**
 * Connection lifecycle state for the headphone RFCOMM link.
 */
sealed interface ConnectionState {
    data object DISCONNECTED : ConnectionState
    data object SCANNING : ConnectionState
    data object CONNECTING : ConnectionState
    data object CONNECTED : ConnectionState
    data class ERROR(val message: String) : ConnectionState
}

/**
 * Official WH-1000XM5 colorways selectable in the UI hero header.
 */
enum class HeadphoneColorway {
    BLACK,
    PLATINUM_SILVER,
    MIDNIGHT_BLUE,
    SMOKY_PINK
}

/**
 * Ambient Sound Control top-level mode.
 */
enum class AmbientSoundMode {
    NOISE_CANCELING,
    AMBIENT_SOUND,
    OFF
}

/**
 * Active Bluetooth A2DP audio codec reported by the headphones.
 */
enum class AudioCodec {
    LDAC,
    AAC,
    SBC,
    UNKNOWN
}

/**
 * Bluetooth connection priority mode (sound quality / LDAC vs stable connection).
 */
enum class ConnectionQualityMode {
    SOUND_QUALITY,
    STABLE_CONNECTION
}

/**
 * Speak-to-Chat voice detection sensitivity.
 */
enum class SpeakToChatSensitivity {
    AUTO,
    HIGH,
    LOW
}

/**
 * Duration before Speak-to-Chat automatically closes after speech ends.
 */
enum class SpeakToChatDuration {
    SHORT_5S,
    STANDARD_15S,
    LONG_30S,
    MANUAL
}

/** WH-1000XM5 has two choices. UNKNOWN is read-only until the first valid report. */
enum class AutoPowerOffMode {
    OFF_WHEN_REMOVED,
    DO_NOT_TURN_OFF,
    UNKNOWN
}

/**
 * Physical NC/AMB button cycling configuration.
 */
enum class NcAmbButtonFunction {
    NC_AMB_OFF,
    NC_AMB,
    AMB_OFF,
    NC_OFF
}

/**
 * Voice assistant integration mode.
 */
enum class VoiceAssistantMode {
    SYSTEM_DEFAULT,
    GOOGLE_ASSISTANT,
    ALEXA,
    OFF,
    XIAOWEI,
    UNKNOWN
}

/**
 * Quick Access slot assignment (double-press or triple-press of NC/AMB button).
 */
enum class QuickAccessSlot {
    NONE,
    SPOTIFY_TAP,
    ENDEL,
    QQ_MUSIC,
    UNKNOWN
}

/**
 * Local companion action executed when a Quick Access double/triple press triggers.
 */
enum class QuickAccessAction {
    NONE,
    TOGGLE_VOICE_ANNOUNCEMENT,
    CYCLE_EQ_PRESET,
    TOGGLE_MULTIPOINT_LOCK,
    ANNOUNCE_BATTERY_AND_TIME
}

/**
 * Sony WH-1000XM5 5-band Equalizer presets (400Hz, 1kHz, 2.5kHz, 6.3kHz, 16kHz + Clear Bass).
 */
enum class EqPreset(
    val defaultBands: List<Int>,
    val defaultClearBass: Int
) {
    OFF(listOf(0, 0, 0, 0, 0), 0),
    BRIGHT(listOf(0, 2, 4, 5, 4), 0),
    EXCITED(listOf(3, 1, 0, 3, 4), 4),
    MELLOW(listOf(-2, 0, 1, -1, -2), 1),
    RELAXED(listOf(-1, -1, 0, -2, -3), 0),
    VOCAL(listOf(-2, 1, 4, 2, -1), 0),
    TREBLE_BOOST(listOf(-1, 0, 2, 5, 6), 0),
    BASS_BOOST(listOf(4, 2, 0, 0, 0), 6),
    SPEECH(listOf(-3, 2, 5, 3, -2), -2),
    MANUAL(listOf(1, 2, 1, 2, 3), 2),
    CUSTOM_1(listOf(2, 1, 0, 2, 3), 3),
    CUSTOM_2(listOf(-1, 1, 3, 2, 1), 1)
}

/**
 * One of up to 2 paired devices simultaneously connected via Multipoint.
 */
data class MultipointDevice(
    val macAddress: String,
    val name: String,
    val isConnected: Boolean,
    val isPlayingAudio: Boolean,
    val isLocked: Boolean
)

/**
 * Reorderable / toggleable shortcut cards on the Home ("我的设备") screen.
 */
enum class ShortcutCardId {
    AMBIENT_SOUND,
    EQUALIZER,
    ADAPTIVE_SOUND,
    MULTIPOINT,
    SPEAK_TO_CHAT,
    CONNECTION_QUALITY,
    MEDIA_PLAYER,
    VOICE_ANNOUNCEMENT,
    DYNAMIC_CAPSULE
}

/**
 * Direction or classification of an entry in the read-only protocol debug log.
 */
enum class LogDirection {
    TX,
    RX,
    INFO,
    BLOCKED,
    ERROR
}

/**
 * Single protocol trace event shown in the Menu -> Protocol Debug Log view.
 */
data class ProtocolLogEntry(
    val id: Long,
    val timestampMs: Long,
    val direction: LogDirection,
    val frameType: String,
    val commandName: String,
    val rawHex: String,
    val summary: String,
    val blockedByWhitelist: Boolean = false
)

/**
 * Bonded classic Bluetooth device discovered via Android BluetoothAdapter.
 */
data class PairedBluetoothDevice(
    val name: String,
    val address: String,
    val isLikelyXm5: Boolean
)

/**
 * Live playback metadata & status pushed by WH-1000XM5 over V2 Table 1
 * (`0xA5` PLAY_NTFY_STATUS and `0xA9` PLAY_NTFY_PARAM).
 */
data class MediaTrackInfo(
    val trackAndArtist: String = "",
    val album: String = "",
    val lyric: String = "",
    val isPlaying: Boolean = false
)

/**
 * Immutable snapshot of all live WH-1000XM5 state fields.
 */
data class HeadphoneState(
    val deviceName: String = "WH-1000XM5",
    val firmwareVersion: String = "2.5.1",
    val operationMode: OperationMode = OperationMode.DEMO,
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val colorway: HeadphoneColorway = HeadphoneColorway.BLACK,
    val batteryLevel: Int = 86,
    val isCharging: Boolean = false,
    val codec: AudioCodec = AudioCodec.LDAC,
    // Separate from the codec reported by the headset for its current audio input.
    val phoneCodec: AudioCodec = AudioCodec.UNKNOWN,
    val lastPhoneCodec: AudioCodec = AudioCodec.UNKNOWN,
    val phoneConnected: Boolean = false,
    val phoneStreaming: Boolean = false,
    val phoneIsSource: Boolean = false,
    val phoneSourceMac: String? = null,
    val codecSourceMac: String? = null,
    val reportedSettings: Set<Int> = emptySet(),
    val ambientSoundMode: AmbientSoundMode = AmbientSoundMode.NOISE_CANCELING,
    val ambientSoundLevel: Int = 12,
    val focusOnVoice: Boolean = false,
    val eqPreset: EqPreset = EqPreset.MANUAL,
    val eqBands: List<Int> = listOf(1, 2, 1, 2, 3),
    val clearBass: Int = 2,
    val dseeExtreme: Boolean = true,
    val speakToChatEnabled: Boolean = false,
    val speakToChatSensitivity: SpeakToChatSensitivity = SpeakToChatSensitivity.AUTO,
    val speakToChatDuration: SpeakToChatDuration = SpeakToChatDuration.STANDARD_15S,
    val multipointEnabled: Boolean = true,
    val connectedDevices: List<MultipointDevice> = emptyList(),
    val playbackLockedMac: String? = null,
    val connectionQualityMode: ConnectionQualityMode = ConnectionQualityMode.SOUND_QUALITY,
    val touchSensorEnabled: Boolean = true,
    val ncAmbButtonFunction: NcAmbButtonFunction = NcAmbButtonFunction.NC_AMB_OFF,
    val pauseWhenTakenOff: Boolean = true,
    val voiceAssistantMode: VoiceAssistantMode = VoiceAssistantMode.SYSTEM_DEFAULT,
    val quickAccessDoublePress: QuickAccessSlot = QuickAccessSlot.SPOTIFY_TAP,
    val quickAccessTriplePress: QuickAccessSlot = QuickAccessSlot.ENDEL,
    val quickAccessDoubleAction: QuickAccessAction = QuickAccessAction.ANNOUNCE_BATTERY_AND_TIME,
    val quickAccessTripleAction: QuickAccessAction = QuickAccessAction.CYCLE_EQ_PRESET,
    val lastQuickAccessTriggerEvent: String? = null,
    val autoPowerOffMode: AutoPowerOffMode = AutoPowerOffMode.UNKNOWN,
    val notificationAndVoiceGuidanceEnabled: Boolean = true,
    val guidanceVolume: Int = 0,
    val adaptiveSoundPreviewEnabled: Boolean = true,
    val adaptiveSoundStatusText: String = "正在停留",
    val mediaTrackInfo: MediaTrackInfo? = null,
    val controlAddress: String? = null,
    val reportedPlaying: Boolean? = null,
    val playbackReportId: Long = 0,
    val ambientReported: Boolean = false
) {
    fun received(query: Int): Boolean = operationMode == OperationMode.DEMO ||
        (connectionState == ConnectionState.CONNECTED && query in reportedSettings)
}

/**
 * Unified repository contract implemented by both Demo and Real Bluetooth backends
 * and orchestrated by [com.xm5.connect.bluetooth.DualModeHeadphoneRepository].
 */
interface HeadphoneRepository {
    val state: StateFlow<HeadphoneState>
    val protocolLogs: StateFlow<List<ProtocolLogEntry>>
    val pairedDevices: StateFlow<List<PairedBluetoothDevice>>
    val quickAccessEvents: SharedFlow<QuickAccessAction>

    fun setOperationMode(mode: OperationMode)
    fun refreshPairedDevices()
    fun connect(address: String? = null)
    fun disconnect()
    fun setColorway(colorway: HeadphoneColorway)
    fun setAmbientSound(mode: AmbientSoundMode, level: Int, focusOnVoice: Boolean)
    fun setEqPreset(preset: EqPreset)
    fun setCustomEq(bands: List<Int>, clearBass: Int, useManual: Boolean = false)
    fun setDseeExtreme(enabled: Boolean)
    fun setSpeakToChat(
        enabled: Boolean,
        sensitivity: SpeakToChatSensitivity,
        duration: SpeakToChatDuration
    )
    fun setMultipointEnabled(enabled: Boolean)
    fun switchActiveAudioDevice(macAddress: String)
    fun togglePlaybackLock(macAddress: String)
    fun setConnectionQuality(mode: ConnectionQualityMode)
    fun setTouchSensor(enabled: Boolean)
    fun setNcAmbButtonFunction(func: NcAmbButtonFunction)
    fun setPauseWhenTakenOff(enabled: Boolean)
    fun setVoiceAssistant(mode: VoiceAssistantMode)
    fun setQuickAccess(doublePress: QuickAccessSlot, triplePress: QuickAccessSlot)
    fun setQuickAccessActions(doubleAction: QuickAccessAction, tripleAction: QuickAccessAction)
    fun simulateQuickAccessTrigger(isTriplePress: Boolean)
    fun setOnQuickAccessActionTriggered(callback: ((QuickAccessAction) -> Unit)?)
    fun exportDiagnosticsReport(): String
    fun setAutoPowerOff(mode: AutoPowerOffMode)
    fun setVoiceGuidance(enabled: Boolean, volume: Int)
    fun powerOff()
    fun toggleAdaptiveSoundPreview(enabled: Boolean)
    fun clearLogs()
}
