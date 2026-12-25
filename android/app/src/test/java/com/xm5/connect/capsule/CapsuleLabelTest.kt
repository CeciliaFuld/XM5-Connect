package com.xm5.connect.capsule

import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.HeadphoneState
import org.junit.Assert.assertEquals
import org.junit.Test

class CapsuleLabelTest {
    @Test fun ringReplacesOnlyTheCompactPercentage() {
        val compact = CapsuleUiMode.COMPACT_STATUS
        val publisher = NativeLiveCapsuleManager
        val modes = mapOf(
            AmbientSoundMode.NOISE_CANCELING to "降噪",
            AmbientSoundMode.AMBIENT_SOUND to "环境",
            AmbientSoundMode.OFF to "关闭"
        )
        for ((mode, label) in modes) {
            for (level in listOf(0, 20, 67, 100)) {
                val state = HeadphoneState(ambientSoundMode = mode, batteryLevel = level)
                assertEquals(label, publisher.formatShortCriticalText(state, compact, hasBatteryRing = true))
                val text = if (level == 100) "${label}100%" else "$label $level%"
                assertEquals(text, publisher.formatShortCriticalText(state, compact))
            }
        }
    }
}
