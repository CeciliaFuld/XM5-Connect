package com.xm5.connect.data

import com.xm5.connect.ui.screens.batteryLine
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class HistoryPresentationTest {
    private val minute = 60_000L

    @Test fun flatBatteryCheckpointsDoNotAddBends() {
        val rows = List(100) { BatterySpan(it * minute, (it + 1) * minute, 100, 100, false) }
        val flat = batteryLine(rows, cutoff = 15 * minute).single()
        assertEquals(15 * minute, flat.from.time)
        assertEquals(100 * minute, flat.to.time)
        assertEquals(100f, flat.control1, 0f)
        assertEquals(100f, flat.control2, 0f)
        assertFalse(flat.gap)
        assertTrue(batteryLine(rows, cutoff = 101 * minute).isEmpty())
        assertTrue(batteryLine(listOf(BatterySpan(0, 0, 40, 40, false)), 0).isEmpty())
    }

    @Test fun curveKeepsTurnaroundsAndGapsWithoutOvershooting() {
        val rows = listOf(
            BatterySpan(0, 100, 85, 80, false),
            BatterySpan(100, 101, 80, 50, false),
            BatterySpan(101, 600, 50, 45, false),
            BatterySpan(600, 601, 45, 42, false),
            BatterySpan(601, 602, 42, 80, true),
            BatterySpan(602, 610, 80, 95, true),
            BatterySpan(800, 900, 90, 88, false)
        )
        val line = batteryLine(rows, 0)
        assertTrue(line.any { it.to.level == 42 })
        assertEquals(610L, line.single { it.gap }.from.time)
        assertEquals(800L, line.single { it.gap }.to.time)
        for (segment in line) {
            assertTrue(segment.to.time > segment.from.time)
            val range = minOf(segment.from.level, segment.to.level).toFloat()..
                maxOf(segment.from.level, segment.to.level).toFloat()
            assertTrue(segment.control1 in range && segment.control2 in range)
        }
    }

    private fun row(start: Long, end: Long, playing: Boolean?) = ListeningSessionEntity(
        id = "row-$start", startTimeMs = start, endTimeMs = end, durationMinutes = 0,
        ambientMode = "OFF", codec = "AAC", eqPreset = "MANUAL",
        averageVolumePercent = -1, sourceApp = "本机", headsetAddress = "xm5", playing = playing
    )

    @Test fun recentVisitsCountOnlyMeasuredTimeAndSeparateOtherDevices() {
        val visits = recentVisits(listOf(
            row(8 * minute, 9 * minute, null).copy(origin = "BATTERY"),
            row(7 * minute, 8 * minute, false).copy(isSample = true),
            row(6 * minute, 7 * minute, true).copy(headsetAddress = "other"),
            row(4 * minute, 6 * minute, null),
            row(2 * minute, 3 * minute, true),
            row(minute, 2 * minute, false),
            row(0, minute, true)
        ), ZoneOffset.UTC)
        assertEquals(2, visits.size)
        val session = visits.last()
        assertEquals(5 * minute, session.connectedMs)
        assertEquals(2 * minute, session.playingMs)
        assertEquals(2 * minute, session.unknownMs)
        assertEquals(listOf("本机"), session.sources)
        assertEquals("row-240000", session.lastId)
    }

    @Test fun namedBluetoothSlotsJoinTheirDevicesInHistoryAndLiveTime() {
        val pc = row(0, minute, true).copy(sourceDevice = "PC", sourceApp = "电脑")
        val laptop = row(minute, 2 * minute, true).copy(sourceDevice = "AA:BB:CC:00:00:01", sourceApp = "LAPTOP")
        val local = row(2 * minute, 3 * minute, true)
        val phone = row(4 * minute, 5 * minute, true).copy(sourceDevice = "AA:BB:CC:00:00:02", sourceApp = "手机GT")
        val unknown = row(3 * minute, 4 * minute, true).copy(sourceDevice = "UNKNOWN", sourceApp = "未知来源")
        val sources = HistorySources("xm5", "手机gt", " laptop ")
        val history = sources.resolve(listOf(pc, laptop, local, phone, unknown,
            laptop.copy(headsetAddress = "other", sourceDevice = "AA:BB:CC:00:00:03")))
        val snapshot = SafeListeningCalculator.buildSnapshot(history, 5 * minute, ZoneOffset.UTC, liveId = phone.id)
        assertEquals(5 * minute, snapshot.today.playingMs)
        assertEquals(setOf(DeviceUsage("电脑", 2 * minute, "PC"), DeviceUsage("手机", 2 * minute, "PHONE"),
            DeviceUsage("未知来源", minute, "UNKNOWN")), snapshot.today.devices.toSet())
        assertEquals(setOf("电脑", "手机", "未知来源"), snapshot.visits.single().sources.toSet())
        assertEquals(DeviceUsage("手机", 3 * minute, "PHONE"),
            snapshot.today.at(snapshot.liveSession, 6 * minute).devices.first())
        assertEquals("AA:BB:CC:00:00:01", laptop.sourceDevice)
    }

    @Test fun ambiguousOrPartialNamesNeverClaimAnotherDevice() {
        val first = row(0, minute, true).copy(sourceDevice = "AA:BB:CC:00:00:01", sourceApp = "Laptop")
        val second = first.copy(sourceDevice = "AA:BB:CC:00:00:02")
        val rows = listOf(first, second)
        assertEquals(rows, HistorySources("xm5", "Phone", "Laptop").resolve(rows))
        assertEquals(listOf(first), HistorySources("xm5", "Laptop", "Laptop").resolve(listOf(first)))
        assertEquals(listOf(first), HistorySources("xm5", "Phone", "Lap").resolve(listOf(first)))
    }

    @Test fun missingVolumeIsNotAZeroDoseAward() {
        val stats = SafeListeningCalculator.buildSnapshot(
            listOf(row(0, 90 * minute, true)), 91 * minute, ZoneOffset.UTC
        )
        assertFalse(stats.hasVolumeData)
        assertFalse(stats.badges.first { it.id == "ear_guard" }.unlocked)
        assertFalse(SafeListeningCalculator.formatListeningSummaryText(stats).contains("健康区间"))
    }
}
