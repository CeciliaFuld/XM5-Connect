package com.xm5.connect.sync

import com.xm5.connect.protocol.V2Frame
import org.junit.Assert.*
import org.junit.Test

class StateSignatureTest {
    @Test fun changeDetectionMatchesWindowsIncludingNotificationsAndReordering() {
        val battery = V2Frame(12, 0, byteArrayOf(0x23, 0, 52, 0))
        val ambient = V2Frame(12, 0, byteArrayOf(0x67, 0x17, 1, 1, 0, 1, 12))
        val notify = V2Frame(12, 1, byteArrayOf(0x69, 0x17, 1, 1, 0, 1, 12))
        assertEquals(530794745L, stateSignature(listOf(battery, ambient)))
        assertEquals(530794745L, stateSignature(listOf(notify, battery)))
        assertNotEquals(530794745L, stateSignature(listOf(ambient)))
    }
}
