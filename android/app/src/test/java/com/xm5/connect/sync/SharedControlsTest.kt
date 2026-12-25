package com.xm5.connect.sync

import com.xm5.connect.rules.SceneRuleEngine
import org.junit.Assert.assertEquals
import org.junit.Test

class SharedControlsTest {
    @Test fun idleRestoresMediaButConflictingOrStaleSignalsDoNot() {
        assertEquals(Source.PC, mediaTarget(activeSource(false,false,true), Source.PC))
        assertEquals(Source.UNKNOWN, mediaTarget(activeSource(true,true,true), Source.PC))
        assertEquals(Source.PC, mediaTarget(Source.PHONE, Source.PC))
        assertEquals(Source.PHONE, mediaTarget(Source.PC, Source.PHONE))
        assertEquals(Source.UNKNOWN, activeSource(false,true,false))
        assertEquals(Source.PHONE, activeSource(true,false,true))
        assertEquals(Source.PC, activeSource(false,true,true))
    }

    @Test fun windowsBackgroundSoundDoesNotBlockPhoneMusic() {
        assertEquals(Source.PHONE, activeSource(true, true, true, phoneMedia = true))
        assertEquals(Source.UNKNOWN, activeSource(true, true, true, phoneMedia = true, pcMedia = true))
    }

    @Test fun onlyConcurrentScenesCompete() {
        val (high, low) = SceneRuleEngine.defaultRules().sortedBy { it.priority }
        assertEquals(high, preferred(listOf(low, high)))
        assertEquals(low, preferred(listOf(low)))
    }
}
