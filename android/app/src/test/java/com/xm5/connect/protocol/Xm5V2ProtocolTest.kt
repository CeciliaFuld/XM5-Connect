package com.xm5.connect.protocol

import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.AudioCodec
import com.xm5.connect.model.AutoPowerOffMode
import com.xm5.connect.model.ConnectionQualityMode
import com.xm5.connect.model.EqPreset
import com.xm5.connect.model.NcAmbButtonFunction
import com.xm5.connect.model.QuickAccessSlot
import com.xm5.connect.model.SpeakToChatDuration
import com.xm5.connect.model.SpeakToChatSensitivity
import com.xm5.connect.model.VoiceAssistantMode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class Xm5V2ProtocolTest {

    @Test
    fun ambientSoundEncodeAndNotificationRoundTrip() {
        val cmd = Xm5V2Protocol.setAmbientSound(
            mode = AmbientSoundMode.AMBIENT_SOUND,
            level = 16,
            focusOnVoice = true
        )
        assertArrayEquals(
            byteArrayOf(0x68, 0x17, 0x01, 0x01, 0x01, 0x01, 16),
            cmd.payload
        )

        // Simulate physical button NTFY (opcode 0x69) switching to Noise Canceling
        val ntfyPayload = byteArrayOf(0x69, 0x17, 0x01, 0x01, 0x00, 0x01, 16)
        val parsed = Xm5V2Protocol.parseInbound(V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, ntfyPayload))
        assertEquals(
            ParsedV2Event.AmbientSoundStatus(
                mode = AmbientSoundMode.NOISE_CANCELING,
                level = 16,
                focusOnVoice = true,
                inquiredType = 0x17
            ),
            parsed
        )

        // Simulate OFF mode
        val offPayload = byteArrayOf(0x67, 0x17, 0x01, 0x00, 0x00, 0x00, 20)
        val parsedOff = Xm5V2Protocol.parseInbound(V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 1, offPayload))
        assertEquals(
            ParsedV2Event.AmbientSoundStatus(
                mode = AmbientSoundMode.OFF,
                level = 20,
                focusOnVoice = false,
                inquiredType = 0x17
            ),
            parsedOff
        )
    }

    @Test
    fun equalizerCustomBandsAndPresetRoundTrip() {
        val bands = listOf(-4, 0, 2, 5, -1)
        val clearBass = 6
        val cmd = Xm5V2Protocol.setCustomEq(bands, clearBass, EqPreset.MANUAL)
        assertArrayEquals(
            byteArrayOf(0x58, 0x00, 0xA0.toByte(), 0x06, 16, 6, 10, 12, 15, 9),
            cmd.payload
        )

        val retPayload = cmd.payload.copyOf().also { it[0] = 0x57 }
        val parsed = Xm5V2Protocol.parseInbound(V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, retPayload))
        assertEquals(
            ParsedV2Event.EqualizerStatus(
                preset = EqPreset.MANUAL,
                bands = bands,
                clearBass = clearBass
            ),
            parsed
        )

        val presetCmd = Xm5V2Protocol.setEqPreset(EqPreset.VOCAL)
        assertArrayEquals(byteArrayOf(0x58, 0x00, 0x14, 0x00), presetCmd.payload)
    }

    @Test
    fun speakToChatEncodeAndDecode() {
        val toggleCmd = Xm5V2Protocol.setSpeakToChatEnabled(true)
        assertArrayEquals(byteArrayOf(0xF8.toByte(), 0x0C, 0x00, 0x01), toggleCmd.payload)

        val toggleNtfy = Xm5V2Protocol.parseInbound(
            V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, byteArrayOf(0xF9.toByte(), 0x0C, 0x00, 0x01))
        )
        assertEquals(ParsedV2Event.SpeakToChatEnabledStatus(true), toggleNtfy)

        val cfgCmd = Xm5V2Protocol.setSpeakToChatConfig(
            SpeakToChatSensitivity.HIGH,
            SpeakToChatDuration.LONG_30S
        )
        assertArrayEquals(byteArrayOf(0xFC.toByte(), 0x0C, 0x01, 0x02), cfgCmd.payload)

        val cfgRet = Xm5V2Protocol.parseInbound(
            V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 1, byteArrayOf(0xFB.toByte(), 0x0C, 0x01, 0x02))
        )
        assertEquals(
            ParsedV2Event.SpeakToChatConfigStatus(
                SpeakToChatSensitivity.HIGH,
                SpeakToChatDuration.LONG_30S
            ),
            cfgRet
        )
    }

    @Test
    fun batteryCodecConnectionQualityAndPowerOff() {
        // Real WH-1000XM5 battery reply: 23 00 56 01 -> 86%, charging
        val bat = Xm5V2Protocol.parseInbound(
            V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, byteArrayOf(0x23, 0x00, 86, 0x01))
        )
        assertEquals(ParsedV2Event.BatteryStatus(level = 86, isCharging = true), bat)

        // Real WH-1000XM5 codec reply: 13 02 10 -> LDAC
        val codec = Xm5V2Protocol.parseInbound(
            V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, byteArrayOf(0x13, 0x02, 0x10))
        )
        assertEquals(ParsedV2Event.AudioCodecStatus(AudioCodec.LDAC), codec)

        // Connection quality SET & RET
        val cqSet = Xm5V2Protocol.setConnectionQuality(ConnectionQualityMode.STABLE_CONNECTION)
        assertArrayEquals(byteArrayOf(0xE8.toByte(), 0x00, 0x01), cqSet.payload)
        val cqRet = Xm5V2Protocol.parseInbound(
            V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, byteArrayOf(0xE7.toByte(), 0x00, 0x01))
        )
        assertEquals(ParsedV2Event.ConnectionQualityStatus(ConnectionQualityMode.STABLE_CONNECTION), cqRet)

        // Power off exact 3-byte payload
        assertArrayEquals(byteArrayOf(0x24, 0x03, 0x01), Xm5V2Protocol.powerOff().payload)
    }

    @Test
    fun multipointDeviceListAndSourceSwitchParsing() {
        // Build authentic Table 2 `37 02` device list payload with 2 connected devices
        val mac1 = "02:00:00:00:00:01"
        val name1 = "realme GT6"
        val mac2 = "02:00:00:00:00:02"
        val name2 = "Windows PC"

        val out = ByteArrayOutputStream()
        out.write(0x37)
        out.write(0x02)
        out.write(0x02) // 2 devices
        // Device 1: slot 1, COD 5A 42 0C
        out.write(mac1.toByteArray(Charsets.US_ASCII))
        out.write(0x01)
        out.write(byteArrayOf(0x5A, 0x42, 0x0C))
        out.write(name1.length)
        out.write(name1.toByteArray(Charsets.UTF_8))
        // Device 2: slot 2, COD 6C 01 04
        out.write(mac2.toByteArray(Charsets.US_ASCII))
        out.write(0x02)
        out.write(byteArrayOf(0x6C, 0x01, 0x04))
        out.write(name2.length)
        out.write(name2.toByteArray(Charsets.UTF_8))
        // PB = 01 (Device 1 playing)
        out.write(0x01)

        val parsed = Xm5V2Protocol.parseInbound(
            V2Frame(V2FrameCodec.DATA_TYPE_MDR_T2, 0, out.toByteArray())
        )
        assertTrue(parsed is ParsedV2Event.MultipointDeviceListStatus)
        val listEvent = parsed as ParsedV2Event.MultipointDeviceListStatus
        assertEquals(2, listEvent.devices.size)
        assertEquals(mac1, listEvent.activeMac)
        assertTrue(listEvent.devices[0].isPlayingAudio)
        assertTrue(!listEvent.devices[1].isPlayingAudio)
        assertEquals("Windows PC", listEvent.devices[1].name)

        // Source switch command encoding & frame escaping of leading 0x3C
        val switchCmd = Xm5V2Protocol.switchActiveAudioDevice(mac2)
        assertEquals(V2FrameCodec.DATA_TYPE_MDR_T2, switchCmd.dataType)
        assertEquals(19, switchCmd.payload.size)
        assertEquals(0x3C.toByte(), switchCmd.payload[0])
        val wire = V2FrameCodec.encode(V2Frame(switchCmd.dataType, 0, switchCmd.payload))
        val decoded = V2FrameCodec.decodeSingle(wire)
        assertTrue(decoded is DecodeResult.Success)
        assertArrayEquals(switchCmd.payload, (decoded as DecodeResult.Success).frame.payload)
    }

    @Test
    fun systemControlsFirmwareAndQuickAccessRoundTrip() {
        // Firmware version reply: 05 02 05 "2.5.1"
        val fwPayload = byteArrayOf(0x05, 0x02, 0x05) + "2.5.1".toByteArray(Charsets.US_ASCII)
        assertEquals(
            ParsedV2Event.FirmwareVersion("2.5.1"),
            Xm5V2Protocol.parseInbound(V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, fwPayload))
        )

        // Quick Access
        val qaSet = Xm5V2Protocol.setQuickAccess(QuickAccessSlot.SPOTIFY_TAP, QuickAccessSlot.ENDEL)
        assertArrayEquals(byteArrayOf(0xF8.toByte(), 0x0D, 0x02, 0x01, 0x02), qaSet.payload)
        val qaRet = Xm5V2Protocol.parseInbound(
            V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, byteArrayOf(0xF7.toByte(), 0x0D, 0x02, 0x01, 0x02))
        )
        assertEquals(
            ParsedV2Event.QuickAccessStatus(QuickAccessSlot.SPOTIFY_TAP, QuickAccessSlot.ENDEL),
            qaRet
        )

        // Auto power off
        val apoSet = Xm5V2Protocol.setAutoPowerOff(AutoPowerOffMode.OFF_WHEN_REMOVED)
        assertArrayEquals(byteArrayOf(0x28, 0x05, 0x10, 0x00), apoSet.payload)
        val apoRet = Xm5V2Protocol.parseInbound(
            V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, byteArrayOf(0x27, 0x05, 0x10, 0x00))
        )
        assertEquals(ParsedV2Event.AutoPowerOffStatus(AutoPowerOffMode.OFF_WHEN_REMOVED), apoRet)

        // Voice assistant & NC/AMB button cycle
        val vaSet = Xm5V2Protocol.setVoiceAssistant(VoiceAssistantMode.ALEXA)
        assertArrayEquals(byteArrayOf(0xF8.toByte(), 0x04, 0x32), vaSet.payload)
        val btnSet = Xm5V2Protocol.setNcAmbButtonFunction(NcAmbButtonFunction.NC_OFF)
        assertArrayEquals(byteArrayOf(0x68, 0x30, 0x03), btnSet.payload)
    }

    @Test
    fun quickAccessTriggerAndSupportFunctionFramesParseCleanly() {
        // SAR_AUTO_PLAY_NTFY_PARAM must not trigger a local action.
        val doubleEvt = Xm5V2Protocol.parseInbound(
            V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, byteArrayOf(0xB9.toByte(), 0x10, 0x01))
        )
        assertTrue(doubleEvt is ParsedV2Event.UnknownNotification)

        val service = Xm5V2Protocol.parseInbound(
            V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, byteArrayOf(0xF7.toByte(), 0x0D, 2, 7, 7))
        )
        assertEquals(ParsedV2Event.QuickAccessStatus(QuickAccessSlot.QQ_MUSIC, QuickAccessSlot.QQ_MUSIC), service)

        // Operation log C9 01 <len> "quickAccessTriple"
        val logText = "quickAccessTriple".toByteArray(Charsets.UTF_8)
        val opLogPayload = byteArrayOf(0xC9.toByte(), 0x01, logText.size.toByte()) + logText
        val tripleEvt = Xm5V2Protocol.parseInbound(
            V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 1, opLogPayload)
        )
        assertTrue(tripleEvt is ParsedV2Event.QuickAccessTriggered)
        assertEquals(true, (tripleEvt as ParsedV2Event.QuickAccessTriggered).isTriplePress)

        // Support function capability capture T1 07 00 ...
        val capEvt = Xm5V2Protocol.parseInbound(
            V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, byteArrayOf(0x07, 0x00, 0x02, 0x20, 0x6B))
        )
        assertTrue(capEvt is ParsedV2Event.SupportFunctions)
        assertEquals(1, (capEvt as ParsedV2Event.SupportFunctions).table)

        // Known read-only 0x45 auxiliary status push parses cleanly without UnknownNotification
        val auxEvt = Xm5V2Protocol.parseInbound(
            V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, byteArrayOf(0x45, 0x01, 0x00, 0x02))
        )
        assertTrue(auxEvt is ParsedV2Event.AuxStatus0x45)
        assertEquals("45 01 00 02", (auxEvt as ParsedV2Event.AuxStatus0x45).rawHex)

        // Unrecognized opcode logs cleanly as UnknownNotification instead of silently dropping
        val unknownEvt = Xm5V2Protocol.parseInbound(
            V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, byteArrayOf(0x7F, 0x01, 0x00))
        )
        assertTrue(unknownEvt is ParsedV2Event.UnknownNotification)
        assertEquals("0x7F", (unknownEvt as ParsedV2Event.UnknownNotification).opcodeHex)
    }

    @Test
    fun realDevicePlaybackStatus0xA5AndMetadata0xA9DecodeFromDebug2Capture() {
        fun hex(s: String): ByteArray =
            s.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()

        // 0xA5 playing (debug2.txt line 20): A5 01 00 01 00
        val playingEvt = Xm5V2Protocol.parseInbound(
            V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, hex("A5 01 00 01 00"))
        )
        assertEquals(ParsedV2Event.PlaybackStatus(isPlaying = true), playingEvt)

        // 0xA5 paused (debug2.txt line 33): A5 01 00 02 00
        val pausedEvt = Xm5V2Protocol.parseInbound(
            V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 1, hex("A5 01 00 02 00"))
        )
        assertEquals(ParsedV2Event.PlaybackStatus(isPlaying = false), pausedEvt)

        // Exact 107B 0xA9 payload from debug2.txt line 22
        val rawA9 = hex(
            "A9 01 02 0C E6 88 91 E7 88 B1 E4 BD A0 E5 93 A6 " +
                "02 13 4B C2 B7 4F C2 B7 49 E9 87 8D E5 BA A6 E4 BE 9D E8 B5 96 " +
                "02 42 E7 8C AE E7 BB 99 E4 BD A0 E7 9A 84 E8 8D 86 E6 A3 98 E4 B9 8B E6 AD 8C " +
                "28 66 65 61 74 2E 20 E6 9C AC E5 A2 A8 E7 BD AE E5 AD 90 29 2D " +
                "E6 B8 B8 E6 88 8F E8 84 89 E5 86 B2 47 41 4D 45 50 55 4C 53 45 01 00"
        )
        val metaEvt = Xm5V2Protocol.parseInbound(V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 1, rawA9))
        assertEquals(
            ParsedV2Event.PlaybackMetadata(
                lyric = "我爱你哦",
                album = "K·O·I重度依赖",
                trackAndArtist = "献给你的荆棘之歌(feat. 本墨置子)-游戏脉冲GAMEPULSE"
            ),
            metaEvt
        )

        // Verify 0x44 write remains blocked by CommandWhitelist
        assertTrue(
            CommandWhitelist.validateOutbound(byteArrayOf(0x44, 0x01, 0x00, 0x02))
                is CommandWhitelist.WhitelistResult.Blocked
        )
    }
}
