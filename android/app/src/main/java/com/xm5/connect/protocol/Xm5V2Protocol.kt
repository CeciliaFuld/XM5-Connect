package com.xm5.connect.protocol

import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.AudioCodec
import com.xm5.connect.model.AutoPowerOffMode
import com.xm5.connect.model.ConnectionQualityMode
import com.xm5.connect.model.EqPreset
import com.xm5.connect.model.MultipointDevice
import com.xm5.connect.model.NcAmbButtonFunction
import com.xm5.connect.model.QuickAccessSlot
import com.xm5.connect.model.SpeakToChatDuration
import com.xm5.connect.model.SpeakToChatSensitivity
import com.xm5.connect.model.VoiceAssistantMode
import java.nio.charset.StandardCharsets

/**
 * Outbound Sony MDR V2 command ready for whitelist verification and framing.
 */
data class V2Command(
    val dataType: Byte,
    val payload: ByteArray,
    val name: String,
    val summary: String
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is V2Command) return false
        return dataType == other.dataType &&
            payload.contentEquals(other.payload) &&
            name == other.name &&
            summary == other.summary
    }

    override fun hashCode(): Int {
        var result = dataType.toInt()
        result = 31 * result + payload.contentHashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + summary.hashCode()
        return result
    }
}

/**
 * Typed inbound replies (RET) and unsolicited push notifications (NTFY) parsed from WH-1000XM5 V2 frames.
 */
sealed interface ParsedV2Event {
    data class ProtocolInfo(val isV2: Boolean, val rawVersionHex: String) : ParsedV2Event
    data class ModelName(val name: String) : ParsedV2Event
    data class FirmwareVersion(val version: String) : ParsedV2Event
    data class BatteryStatus(val level: Int, val isCharging: Boolean) : ParsedV2Event
    data class AudioCodecStatus(val codec: AudioCodec) : ParsedV2Event
    data class AmbientSoundStatus(
        val mode: AmbientSoundMode,
        val level: Int,
        val focusOnVoice: Boolean,
        val inquiredType: Byte
    ) : ParsedV2Event
    data class EqualizerStatus(
        val preset: EqPreset,
        val bands: List<Int>,
        val clearBass: Int
    ) : ParsedV2Event
    data class DseeStatus(val enabled: Boolean) : ParsedV2Event
    data class ConnectionQualityStatus(val mode: ConnectionQualityMode) : ParsedV2Event
    data class SpeakToChatEnabledStatus(val enabled: Boolean) : ParsedV2Event
    data class SpeakToChatConfigStatus(
        val sensitivity: SpeakToChatSensitivity,
        val duration: SpeakToChatDuration
    ) : ParsedV2Event
    data class GeneralSettingCapability(val slot: Byte, val subject: String) : ParsedV2Event
    data class GeneralSettingStatus(val slot: Byte, val enabled: Boolean) : ParsedV2Event
    data class NcAmbButtonFunctionStatus(val function: NcAmbButtonFunction) : ParsedV2Event
    data class PauseWhenTakenOffStatus(val enabled: Boolean) : ParsedV2Event
    data class VoiceAssistantStatus(val mode: VoiceAssistantMode) : ParsedV2Event
    data class QuickAccessStatus(
        val doublePress: QuickAccessSlot,
        val triplePress: QuickAccessSlot
    ) : ParsedV2Event
    data class AutoPowerOffStatus(val mode: AutoPowerOffMode) : ParsedV2Event
    data class VoiceGuidanceEnabledStatus(val enabled: Boolean) : ParsedV2Event
    data class VoiceGuidanceVolumeStatus(val volume: Int) : ParsedV2Event
    data class MultipointDeviceListStatus(
        val devices: List<MultipointDevice>,
        val activeMac: String?
    ) : ParsedV2Event
    data class SourceSwitchResult(val macAddress: String, val resultCode: Int) : ParsedV2Event
    data class AutoSourceSwitchStatus(val enabled: Boolean) : ParsedV2Event
    data class FixedMessageAlert(val messageType: Byte, val actionType: Byte) : ParsedV2Event
    data class SupportFunctions(val table: Int, val rawHex: String) : ParsedV2Event
    data class QuickAccessTriggered(val isTriplePress: Boolean, val rawHex: String) : ParsedV2Event
    data class PlaybackStatus(val isPlaying: Boolean) : ParsedV2Event
    data class PlaybackMetadata(
        val lyric: String,
        val album: String,
        val trackAndArtist: String
    ) : ParsedV2Event
    data class AuxStatus0x45(val rawHex: String) : ParsedV2Event
    data class UnknownNotification(val dataType: Byte, val opcodeHex: String, val rawHex: String) : ParsedV2Event
}

/**
 * Sony WH-1000XM5 MDR V2 protocol command builders & inbound frame parsers.
 *
 * All opcodes and byte layouts are cross-verified against:
 * - Gadgetbridge (`SonyProtocolImplV2.java`, `PayloadTypeV2.java`, `PayloadTypeV1.java`)
 * - `sony-xm4-xm5-xm6-control` (`PROTOCOL.md`, tested on WH-1000XM5)
 * - `omarchy-sony-xm5` (`docs/protocol.md`, tested on WH-1000XM5 fw 2.5.1)
 * - `mos9527/SonyHeadphonesClient` (`libmdr` ProtocolV2 T1/T2 definitions)
 */
object Xm5V2Protocol {

    private val T1 = V2FrameCodec.DATA_TYPE_MDR_T1
    private val T2 = V2FrameCodec.DATA_TYPE_MDR_T2

    // Confirmed on WH-1000XM5 fw 2.5.1 (omarchy-sony-xm5 §3.4 & sony-xm4-xm5-xm6-control §6.2)
    const val NCASM_INQUIRED_TYPE_XM5: Byte = 0x17
    const val NCASM_INQUIRED_TYPE_FALLBACK: Byte = 0x15

    // Confirmed default General Setting slots on WH-1000XM5 fw 2.5.1 (omarchy-sony-xm5 §5.13, §5.17)
    const val DEFAULT_SLOT_TOUCH_PANEL: Byte = 0xD1.toByte()
    const val DEFAULT_SLOT_MULTIPOINT: Byte = 0xD2.toByte()

    // Fixed-message alert codes for Multipoint toggling (omarchy-sony-xm5 §5.13)
    const val ALERT_MULTIPOINT_DISCONNECT: Byte = 0x07
    const val ALERT_MULTIPOINT_LDAC_DISABLE: Byte = 0x06

    // -------------------------------------------------------------------------
    // 1. Handshake, Identity & Capabilities
    // -------------------------------------------------------------------------

    /** T1 `00 00` — CONNECT_GET_PROTOCOL_INFO (reply `01 00 ...`, 8 bytes = V2). */
    fun getProtocolInfo(): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0x00, 0x00),
        name = "CONNECT_GET_PROTOCOL_INFO",
        summary = "Query Sony MDR protocol version (V2 handshake)"
    )

    /** T1 `04 01` — CONNECT_GET_DEVICE_INFO (MODEL_NAME). */
    fun getModelName(): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0x04, 0x01),
        name = "CONNECT_GET_MODEL_NAME",
        summary = "Query headphone model name"
    )

    /** T1 `04 02` — CONNECT_GET_DEVICE_INFO (FW_VERSION). */
    fun getFirmwareVersion(): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0x04, 0x02),
        name = "CONNECT_GET_FW_VERSION",
        summary = "Query firmware version"
    )

    /** T1 `06 00` — CONNECT_GET_SUPPORT_FUNCTION (Table 1). */
    fun getSupportFunctionsT1(): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0x06, 0x00),
        name = "CONNECT_GET_SUPPORT_FUNCTION_T1",
        summary = "Query Table 1 supported feature flags"
    )

    /** T2 `06 00` — CONNECT_GET_SUPPORT_FUNCTION (Table 2). */
    fun getSupportFunctionsT2(): V2Command = V2Command(
        dataType = T2,
        payload = byteArrayOf(0x06, 0x00),
        name = "CONNECT_GET_SUPPORT_FUNCTION_T2",
        summary = "Query Table 2 supported feature flags"
    )

    /** T1 `94 00 00` — Enable FIXED_MESSAGE confirmation alerts (needed for Multipoint toggle). */
    fun enableFixedMessageAlerts(): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0x94.toByte(), 0x00, 0x00),
        name = "ALERT_ENABLE_FIXED_MESSAGE",
        summary = "Subscribe to fixed-message confirmation alerts"
    )

    // -------------------------------------------------------------------------
    // 2. Battery & Audio Codec
    // -------------------------------------------------------------------------

    /** T1 `22 00` — POWER_GET_STATUS (BATTERY single, WH-1000XM5). */
    fun getBattery(): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0x22, 0x00),
        name = "POWER_GET_BATTERY",
        summary = "Query battery level & charging status"
    )

    /** T1 `12 02` — COMMON_GET_STATUS (AUDIO_CODEC, Gadgetbridge `SonyProtocolImplV2.getAudioCodec`). */
    fun getAudioCodec(): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0x12, 0x02),
        name = "COMMON_GET_AUDIO_CODEC",
        summary = "Query active Bluetooth A2DP audio codec"
    )

    // -------------------------------------------------------------------------
    // 3. Ambient Sound Control V2 (NC / Ambient / Off, Level 1..20, Focus on Voice)
    // -------------------------------------------------------------------------

    /** T1 `66 17` (or `66 15` fallback) — NCASM_GET_PARAM. */
    fun getAmbientSound(inquiredType: Byte = NCASM_INQUIRED_TYPE_XM5): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0x66, inquiredType),
        name = "NCASM_GET_PARAM",
        summary = "Query Noise Canceling / Ambient Sound state (type 0x${inquiredType.toHexByte()})"
    )

    /**
     * T1 `68 <17|15> 01 <TE> <MO> <AM> <LV>` — NCASM_SET_PARAM.
     *
     * Verified on WH-1000XM5 fw 2.5.1:
     * - `TE` (total effect): `00` = OFF, `01` = ON (NC or Ambient)
     * - `MO` (mode): `00` = Noise Canceling, `01` = Ambient Sound
     * - `AM` (ambient mode): `00` = Normal, `01` = Focus on Voice
     * - `LV`: clamped to `1..20` because WH-1000XM5 firmware promotes 0 to 1.
     */
    fun setAmbientSound(
        mode: AmbientSoundMode,
        level: Int,
        focusOnVoice: Boolean,
        inquiredType: Byte = NCASM_INQUIRED_TYPE_XM5
    ): V2Command {
        val clampedLevel = level.coerceIn(1, 20).toByte()
        val totalEffect: Byte = if (mode == AmbientSoundMode.OFF) 0x00 else 0x01
        val ncAsmMode: Byte = if (mode == AmbientSoundMode.AMBIENT_SOUND) 0x01 else 0x00
        val voiceByte: Byte = if (focusOnVoice) 0x01 else 0x00
        return V2Command(
            dataType = T1,
            payload = byteArrayOf(
                0x68,
                inquiredType,
                0x01, // ValueChangeStatus.CHANGED
                totalEffect,
                ncAsmMode,
                voiceByte,
                clampedLevel
            ),
            name = "NCASM_SET_PARAM",
            summary = "Set mode=$mode, ambientLevel=${clampedLevel.toInt()}, focusOnVoice=$focusOnVoice"
        )
    }

    // -------------------------------------------------------------------------
    // 4. Equalizer (5-band + Clear Bass) & DSEE Extreme
    // -------------------------------------------------------------------------

    /** T1 `56 00` — EQEBB_GET_PARAM (PRESET_EQ). */
    fun getEqualizer(): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0x56, 0x00),
        name = "EQEBB_GET_PARAM",
        summary = "Query active EQ preset, 5 bands & Clear Bass"
    )

    /** T1 `58 00 <presetCode> 00` — EQEBB_SET_PARAM (switch preset). */
    fun setEqPreset(preset: EqPreset): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0x58, 0x00, encodeEqPreset(preset), 0x00),
        name = "EQEBB_SET_PRESET",
        summary = "Set EQ preset=$preset"
    )

    /**
     * T1 `58 00 <A0|A1|A2> 06 <CB+10> <400Hz+10> <1kHz+10> <2.5kHz+10> <6.3kHz+10> <16kHz+10>`
     * Verified on WH-1000XM5 fw 2.5.1 (Gadgetbridge & omarchy-sony-xm5 §5.3).
     */
    fun setCustomEq(
        bands: List<Int>,
        clearBass: Int,
        slotPreset: EqPreset = EqPreset.MANUAL
    ): V2Command {
        val targetSlot = when (slotPreset) {
            EqPreset.CUSTOM_1 -> 0xA1.toByte()
            EqPreset.CUSTOM_2 -> 0xA2.toByte()
            else -> 0xA0.toByte()
        }
        val normalizedBands = List(5) { idx ->
            (bands.getOrElse(idx) { 0 }.coerceIn(-10, 10) + 10).toByte()
        }
        val normalizedBass = (clearBass.coerceIn(-10, 10) + 10).toByte()
        val payload = byteArrayOf(
            0x58,
            0x00,
            targetSlot,
            0x06,
            normalizedBass,
            normalizedBands[0],
            normalizedBands[1],
            normalizedBands[2],
            normalizedBands[3],
            normalizedBands[4]
        )
        return V2Command(
            dataType = T1,
            payload = payload,
            name = "EQEBB_SET_CUSTOM_BANDS",
            summary = "Set custom EQ bands=${bands.take(5)}, clearBass=$clearBass"
        )
    }

    /** T1 `E6 01` — AUDIO_GET_PARAM (DSEE Extreme). */
    fun getDseeExtreme(): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0xE6.toByte(), 0x01),
        name = "AUDIO_GET_DSEE",
        summary = "Query DSEE Extreme state"
    )

    /** T1 `E8 01 <01=auto | 00=off>` — AUDIO_SET_PARAM (DSEE Extreme). */
    fun setDseeExtreme(enabled: Boolean): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0xE8.toByte(), 0x01, if (enabled) 0x01 else 0x00),
        name = "AUDIO_SET_DSEE",
        summary = "Set DSEE Extreme=${if (enabled) "AUTO" else "OFF"}"
    )

    // -------------------------------------------------------------------------
    // 5. Speak-to-Chat
    // -------------------------------------------------------------------------

    /** T1 `F6 0C` — SYSTEM_GET_PARAM (Speak-to-Chat on/off). */
    fun getSpeakToChatEnabled(): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0xF6.toByte(), 0x0C),
        name = "SYSTEM_GET_SPEAK_TO_CHAT",
        summary = "Query Speak-to-Chat toggle"
    )

    /** T1 `F8 0C <00=on | 01=off> 01` — SYSTEM_SET_PARAM (Speak-to-Chat on/off, inverted V2 boolean). */
    fun setSpeakToChatEnabled(enabled: Boolean): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0xF8.toByte(), 0x0C, if (enabled) 0x00 else 0x01, 0x01),
        name = "SYSTEM_SET_SPEAK_TO_CHAT_ENABLED",
        summary = "Set Speak-to-Chat enabled=$enabled"
    )

    /** T1 `FA 0C` — SYSTEM_GET_EXT_PARAM (Speak-to-Chat sensitivity & timeout). */
    fun getSpeakToChatConfig(): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0xFA.toByte(), 0x0C),
        name = "SYSTEM_GET_SPEAK_TO_CHAT_CONFIG",
        summary = "Query Speak-to-Chat sensitivity & duration"
    )

    /** T1 `FC 0C <sensitivity> <timeout>` — SYSTEM_SET_EXT_PARAM (Speak-to-Chat config). */
    fun setSpeakToChatConfig(
        sensitivity: SpeakToChatSensitivity,
        duration: SpeakToChatDuration
    ): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(
            0xFC.toByte(),
            0x0C,
            encodeSpeakToChatSensitivity(sensitivity),
            encodeSpeakToChatDuration(duration)
        ),
        name = "SYSTEM_SET_SPEAK_TO_CHAT_CONFIG",
        summary = "Set Speak-to-Chat sensitivity=$sensitivity, duration=$duration"
    )

    // -------------------------------------------------------------------------
    // 6. Bluetooth Connection Quality Priority
    // -------------------------------------------------------------------------

    /** T1 `E6 00` — AUDIO_GET_PARAM (Connection Quality, WH-1000XM5 fw 2.5.1 uses subtype 0x00). */
    fun getConnectionQuality(): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0xE6.toByte(), 0x00),
        name = "AUDIO_GET_CONNECTION_QUALITY",
        summary = "Query Bluetooth connection quality priority"
    )

    /** T1 `E8 00 <00=sound quality | 01=stable connection>` — AUDIO_SET_PARAM. */
    fun setConnectionQuality(mode: ConnectionQualityMode): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(
            0xE8.toByte(),
            0x00,
            if (mode == ConnectionQualityMode.SOUND_QUALITY) 0x00 else 0x01
        ),
        name = "AUDIO_SET_CONNECTION_QUALITY",
        summary = "Set connection quality=$mode"
    )

    // -------------------------------------------------------------------------
    // 7. Multipoint & Touch Panel (General Settings D1/D2 + Table 2 Peripheral)
    // -------------------------------------------------------------------------

    /** T1 `D0 <slot> 01` — GS_GET_CAPABILITY (discovers TOUCH_PANEL_SETTING vs MULTIPOINT_SETTING). */
    fun getGeneralSettingCapability(slot: Byte): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0xD0.toByte(), slot, 0x01),
        name = "GS_GET_CAPABILITY",
        summary = "Query general setting slot 0x${slot.toHexByte()} capability"
    )

    /** T1 `D6 <slot>` — GS_GET_PARAM. */
    fun getGeneralSetting(slot: Byte): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0xD6.toByte(), slot),
        name = "GS_GET_PARAM",
        summary = "Query general setting slot 0x${slot.toHexByte()}"
    )

    /** T1 `D8 <slot> 00 <00=on | 01=off>` — GS_SET_PARAM (boolean, inverted V2 value). */
    fun setGeneralSetting(slot: Byte, enabled: Boolean, label: String): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0xD8.toByte(), slot, 0x00, if (enabled) 0x00 else 0x01),
        name = "GS_SET_PARAM_$label",
        summary = "Set $label (slot 0x${slot.toHexByte()})=$enabled"
    )

    /** T1 `98 00 <MT> 01` — ALERT_SET_PARAM positive confirmation for Multipoint toggle. */
    fun confirmMultipointAlert(messageType: Byte = ALERT_MULTIPOINT_DISCONNECT): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0x98.toByte(), 0x00, messageType, 0x01),
        name = "ALERT_SET_MULTIPOINT_CONFIRM",
        summary = "Confirm multipoint alert (msgType=0x${messageType.toHexByte()})"
    )

    /** T2 `36 02` — PERI_GET_PARAM (Multipoint paired & connected device list with COD). */
    fun getMultipointDevices(): V2Command = V2Command(
        dataType = T2,
        payload = byteArrayOf(0x36, 0x02),
        name = "T2_PERI_GET_DEVICES",
        summary = "Query Multipoint connected devices & active audio source"
    )

    /** T2 `3C 01 <17 ASCII MAC>` — PERI_SET_EXTENDED_PARAM (SOURCE_SWITCH_CONTROL). */
    fun switchActiveAudioDevice(macAddress: String): V2Command {
        val normalized = macAddress.trim().uppercase()
        val macBytes = normalized.toByteArray(StandardCharsets.US_ASCII)
        val payload = ByteArray(2 + macBytes.size)
        payload[0] = 0x3C
        payload[1] = 0x01
        System.arraycopy(macBytes, 0, payload, 2, macBytes.size)
        return V2Command(
            dataType = T2,
            payload = payload,
            name = "T2_PERI_SOURCE_SWITCH",
            summary = "Switch active audio playback source to $normalized"
        )
    }

    /** T2 `36 01` — PERI_GET_PARAM (automatic audio source switching / playback lock). */
    fun getAutoSourceSwitch(): V2Command = V2Command(
        dataType = T2,
        payload = byteArrayOf(0x36, 0x01),
        name = "T2_PERI_GET_AUTO_SWITCH",
        summary = "Query Multipoint automatic source switching state"
    )

    /** T2 `38 01 <01=auto-switch on | 00=locked>` — PERI_SET_PARAM. */
    fun setAutoSourceSwitch(enabled: Boolean): V2Command = V2Command(
        dataType = T2,
        payload = byteArrayOf(0x38, 0x01, if (enabled) 0x01 else 0x00),
        name = "T2_PERI_SET_AUTO_SWITCH",
        summary = "Set Multipoint auto source switch=$enabled (playbackLock=${!enabled})"
    )

    // -------------------------------------------------------------------------
    // 8. Controls, Voice Assistant & Quick Access
    // -------------------------------------------------------------------------

    /** T1 `66 30` — NC/AMB button cycle GET (confirmed on WH-1000XM5 fw 2.5.1, omarchy §5.8). */
    fun getNcAmbButtonCycle(): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0x66, 0x30),
        name = "NCASM_GET_BUTTON_CYCLE",
        summary = "Query NC/AMB physical button cycle configuration"
    )

    /** T1 `68 30 <01..04>` — NC/AMB button cycle SET (confirmed on WH-1000XM5 fw 2.5.1). */
    fun setNcAmbButtonFunction(func: NcAmbButtonFunction): V2Command {
        val code: Byte = when (func) {
            NcAmbButtonFunction.NC_AMB_OFF -> 0x01
            NcAmbButtonFunction.NC_AMB -> 0x02
            NcAmbButtonFunction.NC_OFF -> 0x03
            NcAmbButtonFunction.AMB_OFF -> 0x04
        }
        return V2Command(
            dataType = T1,
            payload = byteArrayOf(0x68, 0x30, code),
            name = "NCASM_SET_BUTTON_CYCLE",
            summary = "Set NC/AMB button cycle=$func (code=0x${code.toHexByte()})"
        )
    }

    /** T1 `F6 01` — SYSTEM_GET_PARAM (Pause when headphones are taken off). */
    fun getPauseWhenTakenOff(): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0xF6.toByte(), 0x01),
        name = "SYSTEM_GET_PAUSE_WHEN_REMOVED",
        summary = "Query auto-pause wearing detection setting"
    )

    /** T1 `F8 01 <00=on | 01=off>` — SYSTEM_SET_PARAM (Pause when taken off). */
    fun setPauseWhenTakenOff(enabled: Boolean): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0xF8.toByte(), 0x01, if (enabled) 0x00 else 0x01),
        name = "SYSTEM_SET_PAUSE_WHEN_REMOVED",
        summary = "Set pause-when-taken-off=$enabled"
    )

    /** T1 `F6 04` — SYSTEM_GET_PARAM (Voice Assistant mode). */
    fun getVoiceAssistant(): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0xF6.toByte(), 0x04),
        name = "SYSTEM_GET_VOICE_ASSISTANT",
        summary = "Query voice assistant configuration"
    )

    /** T1 `F8 04 <30|31|32|FF>` — SYSTEM_SET_PARAM (Voice Assistant mode). */
    fun setVoiceAssistant(mode: VoiceAssistantMode): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0xF8.toByte(), 0x04, encodeVoiceAssistant(mode)),
        name = "SYSTEM_SET_VOICE_ASSISTANT",
        summary = "Set voice assistant=$mode"
    )

    /** T1 `F6 0D` — SYSTEM_GET_PARAM (Quick Access double/triple press slots). */
    fun getQuickAccess(): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0xF6.toByte(), 0x0D),
        name = "SYSTEM_GET_QUICK_ACCESS",
        summary = "Query Quick Access double/triple press assignments"
    )

    /** T1 `F8 0D 02 <double> <triple>` — SYSTEM_SET_PARAM (Quick Access slots, verified on XM5 fw 2.5.1). */
    fun setQuickAccess(
        doublePress: QuickAccessSlot,
        triplePress: QuickAccessSlot
    ): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(
            0xF8.toByte(),
            0x0D,
            0x02,
            encodeQuickAccessSlot(doublePress),
            encodeQuickAccessSlot(triplePress)
        ),
        name = "SYSTEM_SET_QUICK_ACCESS",
        summary = "Set Quick Access double=$doublePress, triple=$triplePress"
    )

    // -------------------------------------------------------------------------
    // 9. Auto Power Off, Voice Guidance & Power Off
    // -------------------------------------------------------------------------

    /** T1 `26 05` — POWER_GET_PARAM (Auto Power Off with wearing detection). */
    fun getAutoPowerOff(): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0x26, 0x05),
        name = "POWER_GET_AUTO_POWER_OFF",
        summary = "Query auto power off mode"
    )

    /** T1 `28 05 <CU> <LA>` — POWER_SET_PARAM (Auto Power Off). */
    fun setAutoPowerOff(mode: AutoPowerOffMode): V2Command {
        val (cu, la) = encodeAutoPowerOff(mode)
        return V2Command(
            dataType = T1,
            payload = byteArrayOf(0x28, 0x05, cu, la),
            name = "POWER_SET_AUTO_POWER_OFF",
            summary = "Set auto power off=$mode"
        )
    }

    /** T2 `46 01` — VOICE_GUIDANCE_GET (on/off). */
    fun getVoiceGuidanceEnabled(): V2Command = V2Command(
        dataType = T2,
        payload = byteArrayOf(0x46, 0x01),
        name = "T2_VOICE_GUIDANCE_GET",
        summary = "Query notification & voice guidance toggle"
    )

    /** T2 `48 01 <00=on | 01=off>` — VOICE_GUIDANCE_SET (on/off). */
    fun setVoiceGuidanceEnabled(enabled: Boolean): V2Command = V2Command(
        dataType = T2,
        payload = byteArrayOf(0x48, 0x01, if (enabled) 0x00 else 0x01),
        name = "T2_VOICE_GUIDANCE_SET_ENABLED",
        summary = "Set notification & voice guidance=$enabled"
    )

    /** T2 `48 20 <signed -2..+2> 00` — VOICE_GUIDANCE_SET (volume). */
    fun setVoiceGuidanceVolume(volume: Int): V2Command {
        val clamped = volume.coerceIn(-2, 2)
        return V2Command(
            dataType = T2,
            payload = byteArrayOf(0x48, 0x20, clamped.toByte(), 0x00),
            name = "T2_VOICE_GUIDANCE_SET_VOLUME",
            summary = "Set voice guidance volume=$clamped"
        )
    }

    /** T1 `24 03 01` — POWER_SET_STATUS (USER_POWER_OFF). */
    fun powerOff(): V2Command = V2Command(
        dataType = T1,
        payload = byteArrayOf(0x24, 0x03, 0x01),
        name = "POWER_SET_OFF",
        summary = "Power off WH-1000XM5"
    )

    // -------------------------------------------------------------------------
    // 10. Inbound RET / NTFY Frame Parser
    // -------------------------------------------------------------------------

    fun parseInbound(frame: V2Frame): ParsedV2Event? {
        val p = frame.payload
        if (p.isEmpty()) return null
        return when (frame.dataType) {
            T1 -> parseTable1(p)
            T2 -> parseTable2(p)
            else -> null
        }
    }

    private fun parseTable1(p: ByteArray): ParsedV2Event? {
        val cmd = p[0].toInt() and 0xFF
        val sub = if (p.size > 1) p[1].toInt() and 0xFF else -1
        return when (cmd) {
            // CONNECT_RET_PROTOCOL_INFO: 01 00 <4B version> <t1> <t2> (8 bytes = V2)
            0x01 -> {
                val isV2 = p.size >= 8
                ParsedV2Event.ProtocolInfo(isV2 = isV2, rawVersionHex = p.toHexString())
            }

            // CONNECT_RET_DEVICE_INFO: 05 <01=model | 02=fw> <len> <ascii...>
            0x05 -> {
                if (p.size < 4) return null
                val strLen = p[2].toInt() and 0xFF
                if (3 + strLen > p.size) return null
                val text = String(p, 3, strLen, StandardCharsets.UTF_8)
                when (sub) {
                    0x01 -> ParsedV2Event.ModelName(text)
                    0x02 -> ParsedV2Event.FirmwareVersion(text)
                    else -> null
                }
            }

            // CONNECT_RET_SUPPORT_FUNCTION (Table 1): 07 00 <count> <ids...>
            0x07 -> ParsedV2Event.SupportFunctions(table = 1, rawHex = p.toHexString())

            // COMMON_RET_STATUS / COMMON_NTFY_STATUS: 13/15 02 <codec>
            0x13, 0x15 -> {
                if (p.size >= 3 && sub == 0x02) {
                    ParsedV2Event.AudioCodecStatus(decodeAudioCodec(p[2]))
                } else null
            }

            // POWER_RET_STATUS / POWER_NTFY_STATUS: 23/25 <00|08> <level> <charging> [threshold]
            0x23, 0x25 -> {
                if (p.size >= 4 && (sub == 0x00 || sub == 0x08)) {
                    val level = (p[2].toInt() and 0xFF).takeIf { it <= 100 } ?: return null
                    val chargingCode = p[3].toInt() and 0xFF
                    ParsedV2Event.BatteryStatus(
                        level = level,
                        isCharging = chargingCode == 0x01 || chargingCode == 0x03
                    )
                } else null
            }

            // POWER_RET_PARAM / POWER_NTFY_PARAM (Auto Power Off): 27/29 05 <CU> <LA>
            0x27, 0x29 -> {
                if (p.size >= 4 && sub == 0x05) {
                    ParsedV2Event.AutoPowerOffStatus(decodeAutoPowerOff(p[2]))
                } else null
            }

            // AUX_STATUS_0x45 (read-only LEA / auxiliary status push on WH-1000XM5 fw 2.5.1, e.g. 45 01 00 02)
            0x45 -> ParsedV2Event.AuxStatus0x45(rawHex = p.toHexString())

            // EQEBB_RET_PARAM / EQEBB_NTFY_PARAM: 57/59 00 <preset> <count> [CB, b1..b5]
            0x57, 0x59 -> {
                if (p.size < 4 || sub != 0x00) return null
                val preset = decodeEqPreset(p[2])
                val count = p[3].toInt() and 0xFF
                if (encodeEqPreset(preset) != p[2]) return null
                if (count == 6 && p.size >= 10 && (4..9).all { p[it].toInt() in 0..20 }) {
                    val clearBass = ((p[4].toInt() and 0xFF) - 10).coerceIn(-10, 10)
                    val bands = (5..9).map { ((p[it].toInt() and 0xFF) - 10).coerceIn(-10, 10) }
                    ParsedV2Event.EqualizerStatus(preset = preset, bands = bands, clearBass = clearBass)
                } else if (count == 0 && p.size == 4 && (p[2].toInt() and 255) < 0xA0) {
                    ParsedV2Event.EqualizerStatus(preset, preset.defaultBands, preset.defaultClearBass)
                } else null
            }

            // NCASM_RET_PARAM / NCASM_NTFY_PARAM:
            // - 67/69 <15|17> <VS> <TE> <MO> <AM> <LV>
            // - 67/69 30 <FN> (NC/AMB button cycle)
            0x67, 0x69 -> {
                when {
                    (sub == 0x15 || sub == 0x17) && p.size >= 7 -> {
                        val totalEffect = p[3].toInt() and 0xFF
                        val ncAsmMode = p[4].toInt() and 0xFF
                        val focusVoice = (p[p.size - 2].toInt() and 0xFF) == 0x01
                        val level = (p[p.size - 1].toInt() and 0xFF).coerceIn(0, 20)
                        val mode = when {
                            totalEffect == 0x00 -> AmbientSoundMode.OFF
                            ncAsmMode == 0x01 -> AmbientSoundMode.AMBIENT_SOUND
                            else -> AmbientSoundMode.NOISE_CANCELING
                        }
                        ParsedV2Event.AmbientSoundStatus(
                            mode = mode,
                            level = level,
                            focusOnVoice = focusVoice,
                            inquiredType = p[1]
                        )
                    }
                    sub == 0x30 && p.size >= 3 && p[2].toInt() in 1..4 -> {
                        ParsedV2Event.NcAmbButtonFunctionStatus(decodeNcAmbCycle(p[2]))
                    }
                    else -> null
                }
            }

            // ALERT_NTFY_PARAM: 99 00 <MT> <AT>
            0x99 -> {
                if (p.size >= 4 && sub == 0x00) {
                    ParsedV2Event.FixedMessageAlert(messageType = p[2], actionType = p[3])
                } else null
            }

            // PLAY_NTFY_STATUS: A5 01 00 <status: 01=playing, 02=paused> 00
            0xA5 -> {
                if (p.size >= 4 && sub == 0x01 && p[2].toInt() == 0) {
                    val statusCode = p[3].toInt() and 0xFF
                    if (statusCode == 0x01 || statusCode == 0x02) {
                        ParsedV2Event.PlaybackStatus(isPlaying = statusCode == 0x01)
                    } else null
                } else null
            }

            // PLAY_NTFY_PARAM / PLAY_RET_PARAM: A9/A7 01 followed by 3 TLV UTF-8 strings
            // Confirmed on WH-1000XM5 fw 2.5.1 (debug2.txt):
            // Slot 1 = lyric, Slot 2 = album, Slot 3 = trackAndArtist, optional 2B trailer.
            0xA7, 0xA9 -> {
                if (sub == 0x01 && p.size >= 4) {
                    parsePlaybackMetadata(p)
                } else null
            }

            // SERVICE_LINK_NOTIFY (Quick Access trigger on XM5): B9 ...
            // B9 10 is SAR Auto Play / GATT readiness, not a button press.
            0xC9 -> {
                if (p.size >= 4 && sub == 0x01) {
                    val strLen = p[2].toInt() and 0xFF
                    if (3 + strLen <= p.size) {
                        val logText = String(p, 3, strLen, StandardCharsets.UTF_8)
                        val lower = logText.lowercase()
                        if (lower == "quickaccessdouble" || lower == "quickaccesstriple") {
                            return ParsedV2Event.QuickAccessTriggered(
                                isTriplePress = lower == "quickaccesstriple",
                                rawHex = p.toHexString()
                            )
                        }
                    }
                }
                ParsedV2Event.UnknownNotification(
                    dataType = T1,
                    opcodeHex = "0x${p[0].toHexByte()}",
                    rawHex = p.toHexString()
                )
            }

            // GS_RET_CAPABILITY: D1 <slot> <ST> <SF> <subjectLen> <subject...>
            0xD1 -> {
                if (p.size >= 6 && sub in 0xD1..0xD4) {
                    val subjectLen = p[4].toInt() and 0xFF
                    if (5 + subjectLen <= p.size) {
                        val subject = String(p, 5, subjectLen, StandardCharsets.UTF_8)
                        ParsedV2Event.GeneralSettingCapability(slot = p[1], subject = subject)
                    } else null
                } else null
            }

            // GS_RET_PARAM / GS_NTFY_PARAM: D7/D9 <slot> 00 <00=on | 01=off>
            0xD7, 0xD9 -> {
                if (p.size >= 4 && sub in 0xD1..0xD4) {
                    ParsedV2Event.GeneralSettingStatus(slot = p[1], enabled = (p[3].toInt() and 0xFF) == 0x00)
                } else null
            }

            // AUDIO_RET_PARAM / AUDIO_NTFY_PARAM: E7/E9 <00|01|02> <val>
            0xE7, 0xE9 -> {
                if (p.size < 3) return null
                val value = p[2].toInt() and 0xFF
                if (value !in 0..1) return null
                when (sub) {
                    0x01 -> ParsedV2Event.DseeStatus(enabled = value == 0x01)
                    0x00, 0x02 -> ParsedV2Event.ConnectionQualityStatus(
                        if (value == 0x00) ConnectionQualityMode.SOUND_QUALITY
                        else ConnectionQualityMode.STABLE_CONNECTION
                    )
                    else -> null
                }
            }

            // SYSTEM_RET_PARAM / SYSTEM_NTFY_PARAM: F7/F9 <sub...>
            0xF7, 0xF9 -> parseSystemRet(p)

            // SYSTEM_RET_EXT_PARAM / SYSTEM_NTFY_EXT_PARAM: FB/FD <0C|03> ...
            0xFB, 0xFD -> {
                when {
                    sub == 0x0C && p.size >= 4 -> ParsedV2Event.SpeakToChatConfigStatus(
                        sensitivity = decodeSpeakToChatSensitivity(p[2]),
                        duration = decodeSpeakToChatDuration(p[3])
                    )
                    sub == 0x03 && p.size >= 7 -> ParsedV2Event.NcAmbButtonFunctionStatus(
                        decodeNcAmbCycle(p[6])
                    )
                    else -> null
                }
            }

            else -> ParsedV2Event.UnknownNotification(
                dataType = T1,
                opcodeHex = "0x${p[0].toHexByte()}",
                rawHex = p.toHexString()
            )
        }
    }

    private fun parsePlaybackMetadata(p: ByteArray): ParsedV2Event.PlaybackMetadata? {
        var cursor = 2
        val slots = MutableList(3) { "" }
        var parsedAny = false
        for (i in 0 until 3) {
            if (cursor >= p.size) break
            val fieldType = p[cursor].toInt() and 0xFF
            cursor += 1
            if (fieldType == 0x02) {
                if (cursor >= p.size) break
                val strLen = p[cursor].toInt() and 0xFF
                cursor += 1
                if (cursor + strLen > p.size) break
                slots[i] = String(p, cursor, strLen, StandardCharsets.UTF_8)
                cursor += strLen
                parsedAny = true
            } else {
                // Empty / unsettled slot: skip optional zero-length byte if present
                if (cursor < p.size && (p[cursor].toInt() and 0xFF) == 0x00) {
                    cursor += 1
                }
            }
        }
        return if (parsedAny) {
            ParsedV2Event.PlaybackMetadata(
                lyric = slots[0],
                album = slots[1],
                trackAndArtist = slots[2]
            )
        } else null
    }

    private fun parseSystemRet(p: ByteArray): ParsedV2Event? {
        if (p.size < 3) return null
        val sub = p[1].toInt() and 0xFF
        if (sub in listOf(0x01, 0x0C) && p[2].toInt() !in 0..1) return null
        return when (sub) {
            0x01 -> ParsedV2Event.PauseWhenTakenOffStatus(enabled = (p[2].toInt() and 0xFF) == 0x00)
            0x04 -> ParsedV2Event.VoiceAssistantStatus(decodeVoiceAssistant(p[2]))
            0x0C -> if (p.size >= 4) {
                ParsedV2Event.SpeakToChatEnabledStatus(enabled = (p[2].toInt() and 0xFF) == 0x00)
            } else null
            0x0D -> if (p.size >= 5 && (p[2].toInt() and 0xFF) == 0x02) {
                ParsedV2Event.QuickAccessStatus(
                    doublePress = decodeQuickAccessSlot(p[3]),
                    triplePress = decodeQuickAccessSlot(p[4])
                )
            } else null
            else -> null
        }
    }

    private fun parseTable2(p: ByteArray): ParsedV2Event? {
        val cmd = p[0].toInt() and 0xFF
        val sub = if (p.size > 1) p[1].toInt() and 0xFF else -1
        return when (cmd) {
            // CONNECT_RET_SUPPORT_FUNCTION (Table 2): 07 00 <count> <ids...>
            0x07 -> ParsedV2Event.SupportFunctions(table = 2, rawHex = p.toHexString())

            // PERI_RET_PARAM / PERI_NTFY_PARAM:
            // - 37/39 01 <autoSwitch>
            // - 37/39 <00|02> <count> (ADDR[17] CS [COD[3]] nameLen name...) x count <PB>
            0x37, 0x39 -> when (sub) {
                0x01 -> if (p.size >= 3) {
                    ParsedV2Event.AutoSourceSwitchStatus(enabled = (p[2].toInt() and 0xFF) != 0x00)
                } else null
                0x00, 0x02 -> parseMultipointDeviceList(p, hasCod = (sub == 0x02))
                else -> null
            }

            // PERI_NTFY_EXTENDED_PARAM: 3D 01 <RS> <ADDR[17]>
            0x3D -> if (sub == 0x01 && p.size >= 20) {
                val resultCode = p[2].toInt() and 0xFF
                val mac = String(p, 3, 17, StandardCharsets.US_ASCII)
                ParsedV2Event.SourceSwitchResult(macAddress = mac, resultCode = resultCode)
            } else null

            // VOICE_GUIDANCE_RET / VOICE_GUIDANCE_NTFY:
            // - 47/49 01 <00=on | 01=off> [lang]
            // - 47/49 20 <signed volume> [00]
            0x47, 0x49 -> when (sub) {
                0x01 -> if (p.size >= 3) {
                    ParsedV2Event.VoiceGuidanceEnabledStatus(enabled = (p[2].toInt() and 0xFF) == 0x00)
                } else null
                0x20 -> if (p.size >= 3) {
                    ParsedV2Event.VoiceGuidanceVolumeStatus(volume = p[2].toInt().coerceIn(-2, 2))
                } else null
                else -> null
            }

            else -> ParsedV2Event.UnknownNotification(
                dataType = T2,
                opcodeHex = "0x${p[0].toHexByte()}",
                rawHex = p.toHexString()
            )
        }
    }

    private fun parseMultipointDeviceList(p: ByteArray, hasCod: Boolean): ParsedV2Event.MultipointDeviceListStatus? {
        if (p.size < 4) return null
        val count = p[2].toInt() and 0xFF
        var cursor = 3
        val rawEntries = mutableListOf<Triple<String, Int, String>>()
        for (i in 0 until count) {
            val minEntryHeader = 17 + 1 + (if (hasCod) 3 else 0) + 1
            if (cursor + minEntryHeader > p.size) return null
            val mac = String(p, cursor, 17, StandardCharsets.US_ASCII)
            cursor += 17
            val connSlot = p[cursor].toInt() and 0xFF
            cursor += 1
            if (hasCod) {
                cursor += 3
            }
            val nameLen = p[cursor].toInt() and 0xFF
            cursor += 1
            if (cursor + nameLen > p.size) return null
            val name = String(p, cursor, nameLen, StandardCharsets.UTF_8)
            cursor += nameLen
            rawEntries += Triple(mac, connSlot, name)
        }
        val playbackSlot = if (cursor < p.size) (p[cursor].toInt() and 0xFF) else 0
        var activeMac: String? = null
        val devices = rawEntries.map { (mac, slot, name) ->
            val connected = slot != 0
            val playing = connected && playbackSlot != 0 && slot == playbackSlot
            if (playing) activeMac = mac
            MultipointDevice(
                macAddress = mac,
                name = name.ifBlank { mac },
                isConnected = connected,
                isPlayingAudio = playing,
                isLocked = false
            )
        }
        return ParsedV2Event.MultipointDeviceListStatus(devices = devices, activeMac = activeMac)
    }

    // -------------------------------------------------------------------------
    // Enum <-> Wire Byte Mapping Helpers
    // -------------------------------------------------------------------------

    fun encodeEqPreset(preset: EqPreset): Byte = when (preset) {
        EqPreset.OFF -> 0x00
        EqPreset.BRIGHT -> 0x10
        EqPreset.EXCITED -> 0x11
        EqPreset.MELLOW -> 0x12
        EqPreset.RELAXED -> 0x13
        EqPreset.VOCAL -> 0x14
        EqPreset.TREBLE_BOOST -> 0x15
        EqPreset.BASS_BOOST -> 0x16
        EqPreset.SPEECH -> 0x17
        EqPreset.MANUAL -> 0xA0.toByte()
        EqPreset.CUSTOM_1 -> 0xA1.toByte()
        EqPreset.CUSTOM_2 -> 0xA2.toByte()
    }

    fun decodeEqPreset(code: Byte): EqPreset = when (code.toInt() and 0xFF) {
        0x00 -> EqPreset.OFF
        0x10 -> EqPreset.BRIGHT
        0x11 -> EqPreset.EXCITED
        0x12 -> EqPreset.MELLOW
        0x13 -> EqPreset.RELAXED
        0x14 -> EqPreset.VOCAL
        0x15 -> EqPreset.TREBLE_BOOST
        0x16 -> EqPreset.BASS_BOOST
        0x17 -> EqPreset.SPEECH
        0xA0 -> EqPreset.MANUAL
        0xA1 -> EqPreset.CUSTOM_1
        0xA2 -> EqPreset.CUSTOM_2
        else -> EqPreset.OFF
    }

    fun decodeAudioCodec(code: Byte): AudioCodec = when (code.toInt() and 0xFF) {
        0x01 -> AudioCodec.SBC
        0x02 -> AudioCodec.AAC
        0x10 -> AudioCodec.LDAC
        else -> AudioCodec.UNKNOWN
    }

    fun encodeSpeakToChatSensitivity(sensitivity: SpeakToChatSensitivity): Byte = when (sensitivity) {
        SpeakToChatSensitivity.AUTO -> 0x00
        SpeakToChatSensitivity.HIGH -> 0x01
        SpeakToChatSensitivity.LOW -> 0x02
    }

    fun decodeSpeakToChatSensitivity(code: Byte): SpeakToChatSensitivity = when (code.toInt() and 0xFF) {
        0x01 -> SpeakToChatSensitivity.HIGH
        0x02 -> SpeakToChatSensitivity.LOW
        else -> SpeakToChatSensitivity.AUTO
    }

    fun encodeSpeakToChatDuration(duration: SpeakToChatDuration): Byte = when (duration) {
        SpeakToChatDuration.SHORT_5S -> 0x00
        SpeakToChatDuration.STANDARD_15S -> 0x01
        SpeakToChatDuration.LONG_30S -> 0x02
        SpeakToChatDuration.MANUAL -> 0x03
    }

    fun decodeSpeakToChatDuration(code: Byte): SpeakToChatDuration = when (code.toInt() and 0xFF) {
        0x00 -> SpeakToChatDuration.SHORT_5S
        0x02 -> SpeakToChatDuration.LONG_30S
        0x03 -> SpeakToChatDuration.MANUAL
        else -> SpeakToChatDuration.STANDARD_15S
    }

    fun encodeAutoPowerOff(mode: AutoPowerOffMode): Pair<Byte, Byte> = when (mode) {
        AutoPowerOffMode.OFF_WHEN_REMOVED -> 0x10.toByte() to 0x00.toByte()
        AutoPowerOffMode.DO_NOT_TURN_OFF -> 0x11.toByte() to 0x00.toByte()
        AutoPowerOffMode.UNKNOWN -> error("Unknown power settings cannot be sent")
    }

    fun decodeAutoPowerOff(code: Byte): AutoPowerOffMode = when (code.toInt() and 0xFF) {
        0x10 -> AutoPowerOffMode.OFF_WHEN_REMOVED
        0x11 -> AutoPowerOffMode.DO_NOT_TURN_OFF
        else -> AutoPowerOffMode.UNKNOWN
    }

    fun encodeVoiceAssistant(mode: VoiceAssistantMode): Byte = when (mode) {
        VoiceAssistantMode.SYSTEM_DEFAULT -> 0x30
        VoiceAssistantMode.GOOGLE_ASSISTANT -> 0x31
        VoiceAssistantMode.ALEXA -> 0x32
        VoiceAssistantMode.OFF -> 0xFF.toByte()
        VoiceAssistantMode.XIAOWEI, VoiceAssistantMode.UNKNOWN -> error("Read-only voice assistant")
    }

    fun decodeVoiceAssistant(code: Byte): VoiceAssistantMode = when (code.toInt() and 0xFF) {
        0x30 -> VoiceAssistantMode.SYSTEM_DEFAULT
        0x31 -> VoiceAssistantMode.GOOGLE_ASSISTANT
        0x32 -> VoiceAssistantMode.ALEXA
        0x33 -> VoiceAssistantMode.XIAOWEI
        0xFF -> VoiceAssistantMode.OFF
        else -> VoiceAssistantMode.UNKNOWN
    }

    fun encodeQuickAccessSlot(slot: QuickAccessSlot): Byte = when (slot) {
        QuickAccessSlot.NONE -> 0x00
        QuickAccessSlot.SPOTIFY_TAP -> 0x01
        QuickAccessSlot.ENDEL -> 0x02
        QuickAccessSlot.QQ_MUSIC, QuickAccessSlot.UNKNOWN -> error("Read-only Quick Access service")
    }

    fun decodeQuickAccessSlot(code: Byte): QuickAccessSlot = when (code.toInt() and 0xFF) {
        0x01 -> QuickAccessSlot.SPOTIFY_TAP
        0x02 -> QuickAccessSlot.ENDEL
        0x00 -> QuickAccessSlot.NONE
        0x07 -> QuickAccessSlot.QQ_MUSIC
        else -> QuickAccessSlot.UNKNOWN
    }

    fun decodeNcAmbCycle(code: Byte): NcAmbButtonFunction = when (code.toInt() and 0xFF) {
        0x02 -> NcAmbButtonFunction.NC_AMB
        0x03 -> NcAmbButtonFunction.NC_OFF
        0x04 -> NcAmbButtonFunction.AMB_OFF
        else -> NcAmbButtonFunction.NC_AMB_OFF
    }
}
