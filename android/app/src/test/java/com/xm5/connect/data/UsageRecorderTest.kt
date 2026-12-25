package com.xm5.connect.data

import com.xm5.connect.model.ConnectionState
import com.xm5.connect.model.HeadphoneState
import com.xm5.connect.model.MultipointDevice
import com.xm5.connect.model.OperationMode
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneOffset

class UsageRecorderTest {
    private val headset = HeadphoneState(
        operationMode = OperationMode.REAL_BLUETOOTH,
        connectionState = ConnectionState.CONNECTED,
        controlAddress = "xm5",
        connectedDevices = listOf(MultipointDevice("pc", "电脑", true, true, false)),
        batteryLevel = 72
    )

    @Test fun selectedSlotAloneAndMetadataDoNotProvePlayback() {
        assertNull(headset.usageReading(null)!!.playing)
        assertNull(headset.usageReading("different headset")!!.playing)
        assertNull(headset.copy(operationMode = OperationMode.DEMO).usageReading("xm5"))
        assertNull(headset.copy(connectionState = ConnectionState.CONNECTING).usageReading("xm5"))
        val unknown = headset.copy(connectedDevices = emptyList(), reportedPlaying = true)
        assertEquals("未知来源", unknown.usageReading(null)!!.label)
    }

    @Test fun splitBySourcePauseAndReconnectWithoutDoubleCounting() {
        val recorder = UsageRecorder()
        val rows = mutableMapOf<String, ListeningSessionEntity>()
        fun sample(time: Long, reading: UsageReading?) {
            recorder.record(reading, time, 40).forEach { rows[it.id] = it }
        }
        val pc = headset.copy(reportedPlaying = true)
        sample(0, headset.usageReading(null))
        sample(5000, pc.usageReading("xm5"))
        sample(12000, pc.usageReading("xm5"))
        sample(15000, pc.usageReading(null))
        sample(25000, pc.copy(batteryLevel = 71).usageReading(null))
        sample(35000, pc.copy(reportedPlaying = false).usageReading(null))
        sample(40000, null)
        sample(80000, pc.copy(isCharging = true).usageReading(null))
        sample(82000, null)
        val history = rows.values.toList()
        val usage = history.usageSince(0, 82000)
        assertEquals(42000L, usage.connectedMs)
        assertEquals(32000L, usage.playingMs)
        assertEquals(5000L, usage.unconfirmedMs)
        assertEquals(listOf(DeviceUsage("电脑", 22000, "pc"), DeviceUsage("本机", 10000, "PHONE")), usage.devices)
        assertEquals(71, history[3].batteryLevel)
        assertEquals(true, history.last().charging)
    }

    @Test fun systemAudioNeverStartsPlaybackAndSlotChangeExpiresTheReport() {
        val recorder = UsageRecorder()
        assertNull(recorder.read(headset, "xm5")!!.playing)
        assertNull(recorder.read(headset, null, pcPlaying = true)!!.playing)
        val playing = headset.copy(reportedPlaying = true, playbackReportId = 7)
        assertEquals(true, recorder.read(playing, "xm5")!!.playing)
        val changed = playing.copy(connectedDevices = emptyList())
        assertNull(recorder.read(changed, null)!!.playing)
        assertNull(recorder.read(changed.copy(batteryLevel = 71), null)!!.playing)
        assertEquals(true, recorder.read(changed.copy(playbackReportId = 8), null)!!.playing)
        assertEquals(false, recorder.read(playing.copy(reportedPlaying = false, playbackReportId = 9), "xm5")!!.playing)
    }

    @Test fun rejectLegacyAndSampleSync() {
        val old = org.json.JSONObject().put("origin", "PC").put("id", "usage_old")
            .put("start", 1000).put("end", 2000).put("playing", true).put("source", "PC")
        assertNull(pcObservation(old, "xm5"))
        assertNull(pcObservation(old.put("id", "sample_1"), "xm5"))
        assertEquals(2000L, pcObservation(old.put("id", "a5_pc_" + "1".repeat(32)), "xm5")!!.endTimeMs)
    }

    @Test fun overlappingReportsAndBatteryArchive() {
        val phone = UsageRecorder().record(headset.copy(reportedPlaying = true).usageReading("xm5"), 1000, 30)
            .single().copy(endTimeMs = 301000)
        val pc = phone.copy(id = "pc", origin = "PC", startTimeMs = 270000, endTimeMs = 420000, offsetMs = 1000)
        val old = phone.copy(id = "old", origin = "BATTERY", startTimeMs = 0, endTimeMs = 1000, playing = null)
        val snapshot = SafeListeningCalculator.buildSnapshot(listOf(old,phone,pc,pc), 500000, ZoneOffset.UTC)
        assertEquals(420000L, snapshot.today.playingMs)
        assertEquals(420000L, snapshot.today.connectedMs)
        assertEquals(7, snapshot.weeklyMinutes)
        assertTrue(snapshot.recentSessions.none { it.id == old.id })
    }

    @Test fun splitAtMidnightAndExcludeDemoSamplesAndOldConnectionMinutes() {
        val midnight = 86400000L
        val row = UsageRecorder().record(headset.copy(reportedPlaying=true).usageReading("xm5"), midnight - 60000, 35).single()
            .copy(endTimeMs = midnight + 30000)
        val second = row.copy(id = "second", startTimeMs = row.endTimeMs, endTimeMs = midnight + 60000)
        val legacy = row.copy(id = "live_1", headsetAddress = null, playing = null, durationMinutes = 90)
        val snapshot = SafeListeningCalculator.buildSnapshot(listOf(
            row, second, legacy, legacy.copy(id = "demo", sourceApp = "XM5 演示会话"),
            legacy.copy(id = "sample", isSample = true)
        ), midnight + 60000, ZoneOffset.UTC)
        assertEquals(2, snapshot.weeklyMinutes)
        assertEquals(60000L, snapshot.today.playingMs)
        assertEquals(3, snapshot.recentSessions.size)
        assertTrue(snapshot.isSampleDataPresent)
    }
}
