package com.xm5.connect

import com.xm5.connect.bluetooth.RfcommTransport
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
}
