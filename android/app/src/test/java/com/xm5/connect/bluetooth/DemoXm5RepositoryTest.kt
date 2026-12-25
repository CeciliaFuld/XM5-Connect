package com.xm5.connect.bluetooth

import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.AudioCodec
import com.xm5.connect.model.ConnectionQualityMode
import com.xm5.connect.model.ConnectionState
import com.xm5.connect.model.EqPreset
import com.xm5.connect.model.LogDirection
import com.xm5.connect.model.OperationMode
import com.xm5.connect.model.QuickAccessAction
import com.xm5.connect.model.SpeakToChatDuration
import com.xm5.connect.model.SpeakToChatSensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DemoXm5RepositoryTest {

    @Test
    fun initialDemoStateAndLogsArePopulated() {
        val repo = DemoXm5Repository()
        val s = repo.state.value

        assertEquals(OperationMode.DEMO, s.operationMode)
        assertEquals(ConnectionState.CONNECTED, s.connectionState)
        assertEquals(86, s.batteryLevel)
        assertEquals(AudioCodec.LDAC, s.codec)
        assertEquals("2.5.1", s.firmwareVersion)
        assertEquals(2, s.connectedDevices.size)
        assertEquals("realme GT6", s.connectedDevices[0].name)
        assertTrue(s.connectedDevices[0].isPlayingAudio)
        assertTrue(s.connectedDevices[0].isLocked)
        assertNotNull(s.playbackLockedMac)
        assertTrue(repo.protocolLogs.value.any { it.direction == LogDirection.TX && it.rawHex.startsWith("3E") })
    }

    @Test
    fun demoMutationsUpdateStateAndEmitValidV2HexLogs() {
        val repo = DemoXm5Repository()
        repo.clearLogs()

        repo.setAmbientSound(AmbientSoundMode.AMBIENT_SOUND, 15, focusOnVoice = true)
        assertEquals(AmbientSoundMode.AMBIENT_SOUND, repo.state.value.ambientSoundMode)
        assertEquals(15, repo.state.value.ambientSoundLevel)
        assertTrue(repo.state.value.focusOnVoice)

        repo.setEqPreset(EqPreset.BASS_BOOST)
        assertEquals(EqPreset.BASS_BOOST, repo.state.value.eqPreset)

        repo.setCustomEq(listOf(3, 1, 0, 2, 4), clearBass = 5)
        assertEquals(EqPreset.MANUAL, repo.state.value.eqPreset)
        assertEquals(listOf(3, 1, 0, 2, 4), repo.state.value.eqBands)
        assertEquals(5, repo.state.value.clearBass)

        repo.setSpeakToChat(true, SpeakToChatSensitivity.HIGH, SpeakToChatDuration.SHORT_5S)
        assertTrue(repo.state.value.speakToChatEnabled)
        assertEquals(SpeakToChatSensitivity.HIGH, repo.state.value.speakToChatSensitivity)

        repo.setConnectionQuality(ConnectionQualityMode.STABLE_CONNECTION)
        assertEquals(ConnectionQualityMode.STABLE_CONNECTION, repo.state.value.connectionQualityMode)
        assertEquals(AudioCodec.AAC, repo.state.value.codec)

        // Switch active audio source to Windows PC and toggle lock off
        val pcMac = repo.state.value.connectedDevices[1].macAddress
        repo.switchActiveAudioDevice(pcMac)
        assertTrue(repo.state.value.connectedDevices[1].isPlayingAudio)

        repo.togglePlaybackLock(pcMac)
        assertNull(repo.state.value.playbackLockedMac)

        val txLogs = repo.protocolLogs.value.filter { it.direction == LogDirection.TX }
        assertTrue("Expected real V2 TX frames in Demo logs", txLogs.size >= 6)
        assertTrue(txLogs.all { it.rawHex.startsWith("3E ") && it.rawHex.endsWith(" 3C") })
    }

    @Test
    fun quickAccessCustomActionsDispatchAndDiagnosticsExportWork() {
        val repo = DemoXm5Repository()
        val fired = mutableListOf<QuickAccessAction>()
        repo.setOnQuickAccessActionTriggered { fired += it }

        repo.setQuickAccessActions(
            doubleAction = QuickAccessAction.ANNOUNCE_BATTERY_AND_TIME,
            tripleAction = QuickAccessAction.TOGGLE_VOICE_ANNOUNCEMENT
        )
        assertEquals(QuickAccessAction.ANNOUNCE_BATTERY_AND_TIME, repo.state.value.quickAccessDoubleAction)
        assertEquals(QuickAccessAction.TOGGLE_VOICE_ANNOUNCEMENT, repo.state.value.quickAccessTripleAction)

        repo.simulateQuickAccessTrigger(isTriplePress = false)
        repo.simulateQuickAccessTrigger(isTriplePress = true)

        assertEquals(
            listOf(
                QuickAccessAction.ANNOUNCE_BATTERY_AND_TIME,
                QuickAccessAction.TOGGLE_VOICE_ANNOUNCEMENT
            ),
            fired
        )
        assertNotNull(repo.state.value.lastQuickAccessTriggerEvent)
        assertTrue(repo.state.value.lastQuickAccessTriggerEvent!!.contains("三击"))

        val report = repo.exportDiagnosticsReport()
        assertTrue(report.contains("=== XM5 Connect Protocol Diagnostics Report ==="))
        assertTrue(report.contains("WH-1000XM5 / 2.5.1"))
        assertTrue(report.contains("LDAC"))
        assertTrue(report.contains("QUICK_ACCESS_TRIGGER"))
        assertTrue(report.contains("3E "))
    }
}
