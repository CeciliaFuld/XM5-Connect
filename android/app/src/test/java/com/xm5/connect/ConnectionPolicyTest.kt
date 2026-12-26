package com.xm5.connect

import com.xm5.connect.bluetooth.RfcommTransport
import com.xm5.connect.sync.QualityRecovery
import org.junit.Assert.*
import org.junit.Test

class ConnectionPolicyTest {
    @Test fun automaticStartRequiresTheSelectedAudioConnection() {
        for (mode in ConnectMode.entries) {
            assertFalse(mode.shouldConnect(true, true, paused = true))
            assertFalse(mode.shouldConnect(true, false, paused = false))
        }
        assertTrue(ConnectMode.AUTO.shouldConnect(false, true, false))
        assertFalse(ConnectMode.OPEN.shouldConnect(false, true, false))
        assertTrue(ConnectMode.OPEN.shouldConnect(true, true, false))
        assertFalse(ConnectMode.MANUAL.shouldConnect(true, true, false))
    }

    @Test fun noSixthConnectionAttempt() {
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, null),
            (1..5).map { RfcommTransport.retryDelayAfter(it) })
    }

    @Test fun shortHandshakesAndFailedDialsShareOneBackoffBudget() {
        val retries = RfcommTransport.ReconnectBackoff(singleAttempt = false)
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, null),
            listOf(850L, 0L, 974L, 842L, 14_999L).map(retries::afterLoss))
    }

    @Test fun onlyStableControlRestoresImmediateRetryAndANewBudget() {
        val retries = RfcommTransport.ReconnectBackoff(singleAttempt = false)
        assertEquals(1000L, retries.afterLoss(900L))
        assertEquals(0L, retries.afterLoss(15_000L))
        assertEquals(1000L, retries.afterLoss(550L))
        assertEquals(2000L, retries.afterLoss(0L))
    }

    @Test fun tentativeOwnershipCannotTurnAShortHandshakeIntoUnboundedRedials() {
        val tentative = RfcommTransport.ReconnectBackoff(singleAttempt = true)
        assertNull(tentative.afterLoss(774L))
        val stable = RfcommTransport.ReconnectBackoff(singleAttempt = true)
        assertEquals(0L, stable.afterLoss(22_000L))
        assertEquals(1000L, stable.afterLoss(700L))
    }

    @Test fun qualityRecoveryCanStartBeforeAudioButStillRespectsUserChoice() {
        assertTrue(ConnectMode.AUTO.shouldConnect(false, false, false, recoveringQuality = true))
        assertTrue(ConnectMode.OPEN.shouldConnect(true, false, false, recoveringQuality = true))
        assertFalse(ConnectMode.OPEN.shouldConnect(false, false, false, recoveringQuality = true))
        assertFalse(ConnectMode.MANUAL.shouldConnect(true, false, false, recoveringQuality = true))
        for (mode in ConnectMode.entries) {
            assertFalse(mode.shouldConnect(true, true, paused = true, recoveringQuality = true))
        }
    }

    @Test fun qualityRecoveryExpiresAndNeverTargetsAnotherHeadset() {
        val recovery = QualityRecovery("XM5-A", 1000L)
        assertTrue(recovery.active("XM5-A", 1000L))
        assertTrue(recovery.pollAudio("XM5-A", 10999L))
        assertFalse(recovery.pollAudio("XM5-A", 11000L))
        assertFalse(recovery.pollAudio("XM5-B", 2000L))
        assertFalse(recovery.pollAudio("XM5-A", 999L))
        assertTrue(recovery.active("XM5-A", 45999L))
        assertFalse(recovery.active("XM5-A", 46000L))
        assertFalse(recovery.active("XM5-A", 999L))
        assertFalse(recovery.active("XM5-B", 2000L))
        assertFalse(QualityRecovery(null, 0L).active(null, 1000L))
    }
}
