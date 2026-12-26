package com.xm5.connect.sync

import com.xm5.connect.model.AudioCodec
import com.xm5.connect.model.ConnectionQualityMode
import com.xm5.connect.model.AutoPowerOffMode
import com.xm5.connect.model.HeadphoneState
import com.xm5.connect.model.MultipointDevice
import com.xm5.connect.model.OperationMode
import com.xm5.connect.model.withPhoneLink
import com.xm5.connect.protocol.CommandWhitelist
import com.xm5.connect.protocol.V2Frame
import com.xm5.connect.protocol.Xm5V2Protocol
import org.junit.Assert.*
import org.junit.Test

class HeadsetLinkTest {
    @Test fun qualityChangeUsesFreshReadAndNeverRestartsAudioForTheSameMode() = kotlinx.coroutines.test.runTest {
        val set = Xm5V2Protocol.setConnectionQuality(ConnectionQualityMode.SOUND_QUALITY)
        fun report(code: Int, mode: Int) = V2Frame(set.dataType, 0, byteArrayOf(code.toByte(), 0, mode.toByte()))
        var writes = 0
        val write: suspend () -> Boolean = { writes++; true }
        assertTrue(applyQualityChange(set, { true }, { report(0xE7, 0) }, write))
        assertFalse(applyQualityChange(set, { true }, { report(0xE9, 1) }, write))
        assertFalse(applyQualityChange(set, { true }, { null }, write))
        var connected = true
        assertFalse(applyQualityChange(set, { connected }, { connected = false; report(0xE7, 1) }, write))
        assertEquals(0, writes)
        assertTrue(applyQualityChange(set, { true }, { report(0xE7, 1) }, write))
        assertEquals(1, writes)
    }

    @Test fun delayedEqReadbackUsesOnlyFreshReplies() = kotlinx.coroutines.test.runTest {
        val set = Xm5V2Protocol.setEqPreset(com.xm5.connect.model.EqPreset.BASS_BOOST)
        val stale = set.payload.copyOf().apply { this[0] = 0x57; this[2] = 0 }
        val notification = set.payload.copyOf().apply { this[0] = 0x59 }
        val confirmed = set.payload.copyOf().apply { this[0] = 0x57 }
        val replies = listOf(stale, notification, confirmed).iterator()
        assertTrue(verifyWrite(set, { true }) { V2Frame(set.dataType, 0, replies.next()) })
        assertFalse(replies.hasNext())
        var calls = 0
        assertFalse(verifyWrite(set, { true }) { calls++; null })
        assertEquals(3, calls)
    }

    @Test fun disconnectDuringReadbackInvalidatesEvenAMatchingResponse() = kotlinx.coroutines.test.runTest {
        val set = Xm5V2Protocol.setEqPreset(com.xm5.connect.model.EqPreset.VOCAL)
        var active = true
        var reads = 0
        assertFalse(verifyWrite(set, { active }) {
            reads++
            active = false
            V2Frame(set.dataType, 0, set.payload.copyOf().apply { this[0] = 0x57 })
        })
        assertFalse(verifyWrite(set, { active }) { error("no work after disconnect") })
        assertEquals(1, reads)
    }

    @Test fun aLatePhoneNeverAsksAnEstablishedPcToRelease() {
        for (canRecover in listOf(false, true)) for (yielded in listOf(false, true)) {
            for (phoneReady in listOf(false, true)) for (pcConnecting in listOf(false, true)) {
                assertEquals(LinkDecision.MIRROR_PC, decideLink(
                    pcReady = true, pcConnecting, phoneReady, yielded, canRecover))
            }
        }
    }

    @Test fun aPendingPcDialDoesNotDisplaceAnEstablishedPhone() {
        assertEquals(LinkDecision.KEEP_PHONE, decideLink(false, true, true, false, true))
        assertEquals(LinkDecision.FINISH_PC, decideLink(false, true, false, false, true))
        assertEquals(LinkDecision.RECOVER_PHONE, decideLink(false, false, false, true, true))
        assertEquals(LinkDecision.KEEP_PHONE, decideLink(false, false, false, true, false))
        assertEquals(LinkDecision.KEEP_PHONE, decideLink(false, false, false, false, true))
    }

    private val phone = MultipointDevice("10:10:10:10:10:01", "Phone", true, false, false)
    private val pc = MultipointDevice("10:10:10:10:10:02", "Computer", true, true, false)
    private val dual = HeadphoneState(
        operationMode = OperationMode.REAL_BLUETOOTH, connectedDevices = listOf(phone, pc),
        codec = AudioCodec.AAC, codecSourceMac = pc.macAddress
    )

    @Test fun theHeadsetSourceAndPhoneCodecMayDiffer() {
        val known = dual.withPhoneLink(true, "Phone", false, AudioCodec.LDAC)
        assertEquals(AudioCodec.LDAC, known.phoneCodec)
        assertEquals(AudioCodec.AAC, known.codec)
        assertFalse(known.phoneIsSource)
        assertEquals(phone.macAddress, known.phoneSourceMac)
        assertEquals(AudioCodec.UNKNOWN, dual.withPhoneLink(true, "Phone", false, AudioCodec.UNKNOWN).phoneCodec)
        assertEquals(AudioCodec.UNKNOWN, dual.withPhoneLink(false, "Phone", true, AudioCodec.LDAC).phoneCodec)
    }

    @Test fun coldStartRequiresUniqueSourceAndFreshCodec() {
        val active = dual.copy(connectedDevices = listOf(phone.copy(isPlayingAudio = true), pc.copy(isPlayingAudio = false)))
        assertEquals(AudioCodec.UNKNOWN, active.withPhoneLink(true, "Phone", true, AudioCodec.UNKNOWN).phoneCodec)
        val fresh = active.copy(codec = AudioCodec.LDAC, codecSourceMac = phone.macAddress)
        assertEquals(AudioCodec.LDAC, fresh.withPhoneLink(true, "phone", false, AudioCodec.UNKNOWN).phoneCodec)
        val duplicates = dual.copy(connectedDevices = listOf(phone, pc.copy(name = "Phone")))
            .withPhoneLink(true, "Phone", true, AudioCodec.UNKNOWN)
        assertEquals(AudioCodec.UNKNOWN, duplicates.phoneCodec)
        assertNull(duplicates.phoneSourceMac)
    }

    @Test fun eqReadbackConfirmsAllSixGainsAndTheCorrectSlot() {
        val write = Xm5V2Protocol.setCustomEq(listOf(-4, 1, 3, 2, 3), 0)
        fun reply(payload: ByteArray) = V2Frame(write.dataType, 0, payload)
        val actual = write.payload.copyOf().apply { this[0] = 0x57 }
        assertEquals(0x5600, write.queryId())
        assertTrue(write.confirmedBy(reply(actual)))
        for (index in listOf(2, 4, 5, 6, 7, 8, 9)) {
            val wrong = actual.copyOf()
            wrong[index]++
            assertFalse(write.confirmedBy(reply(wrong)))
        }
        assertFalse(write.confirmedBy(reply(actual.copyOf(5))))
        assertFalse(write.confirmedBy(reply(actual.copyOf().apply { this[0] = 0x59 })))
    }

    @Test fun xm5PowerPolicyCannotWriteTimersOrChangePlaybackPause() {
        val pause = Xm5V2Protocol.setPauseWhenTakenOff(true)
        assertEquals(0xF601, pause.queryId())
        for (mode in listOf(AutoPowerOffMode.OFF_WHEN_REMOVED, AutoPowerOffMode.DO_NOT_TURN_OFF)) {
            val power = Xm5V2Protocol.setAutoPowerOff(mode)
            assertEquals(0x2605, power.queryId())
            assertEquals(mode, Xm5V2Protocol.decodeAutoPowerOff(power.payload[2]))
            assertTrue(CommandWhitelist.validateOutbound(power.dataType, power.payload) is CommandWhitelist.WhitelistResult.Allowed)
        }
        for (timer in 0..4) {
            assertEquals(AutoPowerOffMode.UNKNOWN, Xm5V2Protocol.decodeAutoPowerOff(timer.toByte()))
            assertTrue(CommandWhitelist.validateOutbound(12, byteArrayOf(0x28, 5, timer.toByte(), 0))
                is CommandWhitelist.WhitelistResult.Blocked)
        }
    }
}
