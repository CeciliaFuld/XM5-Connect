package com.xm5.connect.protocol

import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.AutoPowerOffMode
import com.xm5.connect.model.ConnectionQualityMode
import com.xm5.connect.model.EqPreset
import com.xm5.connect.model.NcAmbButtonFunction
import com.xm5.connect.model.QuickAccessSlot
import com.xm5.connect.model.SpeakToChatDuration
import com.xm5.connect.model.SpeakToChatSensitivity
import com.xm5.connect.model.VoiceAssistantMode
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandWhitelistTest {

    @Test
    fun allSafeXm5V2ProtocolCommandsAreAllowed() {
        val safeCommands = listOf(
            Xm5V2Protocol.getProtocolInfo(),
            Xm5V2Protocol.getModelName(),
            Xm5V2Protocol.getFirmwareVersion(),
            Xm5V2Protocol.getSupportFunctionsT1(),
            Xm5V2Protocol.getSupportFunctionsT2(),
            Xm5V2Protocol.enableFixedMessageAlerts(),
            Xm5V2Protocol.getBattery(),
            Xm5V2Protocol.getAudioCodec(),
            Xm5V2Protocol.getAmbientSound(),
            Xm5V2Protocol.setAmbientSound(AmbientSoundMode.NOISE_CANCELING, 12, false),
            Xm5V2Protocol.setAmbientSound(AmbientSoundMode.AMBIENT_SOUND, 20, true),
            Xm5V2Protocol.setAmbientSound(AmbientSoundMode.OFF, 1, false),
            Xm5V2Protocol.getEqualizer(),
            Xm5V2Protocol.setEqPreset(EqPreset.BRIGHT),
            Xm5V2Protocol.setCustomEq(listOf(-2, 0, 3, 4, 1), clearBass = 5),
            Xm5V2Protocol.getDseeExtreme(),
            Xm5V2Protocol.setDseeExtreme(true),
            Xm5V2Protocol.getConnectionQuality(),
            Xm5V2Protocol.setConnectionQuality(ConnectionQualityMode.STABLE_CONNECTION),
            Xm5V2Protocol.getSpeakToChatEnabled(),
            Xm5V2Protocol.setSpeakToChatEnabled(true),
            Xm5V2Protocol.getSpeakToChatConfig(),
            Xm5V2Protocol.setSpeakToChatConfig(SpeakToChatSensitivity.HIGH, SpeakToChatDuration.LONG_30S),
            Xm5V2Protocol.getGeneralSettingCapability(Xm5V2Protocol.DEFAULT_SLOT_TOUCH_PANEL),
            Xm5V2Protocol.getGeneralSetting(Xm5V2Protocol.DEFAULT_SLOT_MULTIPOINT),
            Xm5V2Protocol.setGeneralSetting(Xm5V2Protocol.DEFAULT_SLOT_TOUCH_PANEL, false, "TOUCH"),
            Xm5V2Protocol.setGeneralSetting(Xm5V2Protocol.DEFAULT_SLOT_MULTIPOINT, true, "MULTIPOINT"),
            Xm5V2Protocol.confirmMultipointAlert(),
            Xm5V2Protocol.getMultipointDevices(),
            Xm5V2Protocol.switchActiveAudioDevice("02:00:00:00:00:01"),
            Xm5V2Protocol.getAutoSourceSwitch(),
            Xm5V2Protocol.setAutoSourceSwitch(false),
            Xm5V2Protocol.getNcAmbButtonCycle(),
            Xm5V2Protocol.setNcAmbButtonFunction(NcAmbButtonFunction.NC_AMB),
            Xm5V2Protocol.getPauseWhenTakenOff(),
            Xm5V2Protocol.setPauseWhenTakenOff(true),
            Xm5V2Protocol.getVoiceAssistant(),
            Xm5V2Protocol.setVoiceAssistant(VoiceAssistantMode.GOOGLE_ASSISTANT),
            Xm5V2Protocol.getQuickAccess(),
            Xm5V2Protocol.setQuickAccess(QuickAccessSlot.SPOTIFY_TAP, QuickAccessSlot.ENDEL),
            Xm5V2Protocol.getAutoPowerOff(),
            Xm5V2Protocol.setAutoPowerOff(AutoPowerOffMode.OFF_WHEN_REMOVED),
            Xm5V2Protocol.getVoiceGuidanceEnabled(),
            Xm5V2Protocol.setVoiceGuidanceEnabled(true),
            Xm5V2Protocol.setVoiceGuidanceVolume(-1),
            Xm5V2Protocol.powerOff()
        )

        for (cmd in safeCommands) {
            val verdict = CommandWhitelist.validateOutbound(cmd.dataType, cmd.payload)
            assertTrue(
                "Expected ${cmd.name} (${cmd.payload.toHexString()}) to be ALLOWED, got $verdict",
                verdict is CommandWhitelist.WhitelistResult.Allowed
            )
        }
    }

    @Test
    fun otaFirmwareUpdateCommandsAreHardBlocked() {
        for (opcode in 0x30..0x3F) {
            val payload = byteArrayOf(opcode.toByte(), 0x00, 0x01)
            val verdict = CommandWhitelist.validateOutbound(payload)
            assertTrue(
                "Expected OTA opcode 0x${opcode.toString(16)} to be BLOCKED",
                verdict is CommandWhitelist.WhitelistResult.Blocked
            )
        }
    }

    @Test
    fun factoryResetRebootAndUnpairAreHardBlocked() {
        // Factory reset: T1 F8 09 01
        val factoryReset = CommandWhitelist.validateOutbound(byteArrayOf(0xF8.toByte(), 0x09, 0x01))
        assertTrue("Factory reset must be BLOCKED", factoryReset is CommandWhitelist.WhitelistResult.Blocked)

        // Reboot: T1 98 00 16 01
        val reboot = CommandWhitelist.validateOutbound(byteArrayOf(0x98.toByte(), 0x00, 0x16, 0x01))
        assertTrue("Reboot must be BLOCKED", reboot is CommandWhitelist.WhitelistResult.Blocked)

        // Legacy V1 NC optimizer start: T1 84 00
        val ncOpt = CommandWhitelist.validateOutbound(byteArrayOf(0x84.toByte(), 0x00))
        assertTrue("Legacy NC optimizer must be BLOCKED", ncOpt is CommandWhitelist.WhitelistResult.Blocked)

        // Table 2 unpair device: T2 3C 02 02 <MAC>
        val macBytes = "02:00:00:00:00:01".toByteArray(Charsets.US_ASCII)
        val unpair = CommandWhitelist.validateOutbound(
            V2FrameCodec.DATA_TYPE_MDR_T2,
            byteArrayOf(0x3C, 0x02, 0x02) + macBytes
        )
        assertTrue("Unpair must be BLOCKED", unpair is CommandWhitelist.WhitelistResult.Blocked)
    }

    @Test
    fun unknownWriteOpcodesAndOutOfRangeParametersAreBlocked() {
        // Unknown command 0x77
        assertTrue(
            CommandWhitelist.validateOutbound(byteArrayOf(0x77, 0x01, 0x02))
                is CommandWhitelist.WhitelistResult.Blocked
        )

        // Unknown 0xF8 subtype 0x7F
        assertTrue(
            CommandWhitelist.validateOutbound(byteArrayOf(0xF8.toByte(), 0x7F, 0x01))
                is CommandWhitelist.WhitelistResult.Blocked
        )

        // Ambient sound level 0 (invalid on WH-1000XM5) and level 25 (out of bounds)
        assertTrue(
            CommandWhitelist.validateOutbound(byteArrayOf(0x68, 0x17, 0x01, 0x01, 0x01, 0x00, 0x00))
                is CommandWhitelist.WhitelistResult.Blocked
        )
        assertTrue(
            CommandWhitelist.validateOutbound(byteArrayOf(0x68, 0x17, 0x01, 0x01, 0x01, 0x00, 25))
                is CommandWhitelist.WhitelistResult.Blocked
        )

        // EQ custom band out of bounds (> 20)
        assertTrue(
            CommandWhitelist.validateOutbound(
                byteArrayOf(0x58, 0x00, 0xA0.toByte(), 0x06, 25, 10, 10, 10, 10, 10)
            ) is CommandWhitelist.WhitelistResult.Blocked
        )

        // Empty data frame payload
        assertTrue(
            CommandWhitelist.validateOutbound(ByteArray(0))
                is CommandWhitelist.WhitelistResult.Blocked
        )
    }
}
