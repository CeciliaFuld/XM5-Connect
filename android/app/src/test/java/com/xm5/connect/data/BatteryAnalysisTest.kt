package com.xm5.connect.data

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class BatteryAnalysisTest {
    private val hour = 3_600_000L
    private val day = hour * 24
    private val now = 10 * day
    private val zone = ZoneOffset.UTC

    private fun sample(start: Long, end: Long, level: Int) = ListeningSessionEntity(
        id = "row-$start", startTimeMs = start, endTimeMs = end, durationMinutes = 0,
        ambientMode = "NOISE_CANCELING", codec = "AAC", eqPreset = "MANUAL",
        averageVolumePercent = 20, sourceApp = "本机", headsetAddress = "xm5",
        batteryLevel = level, charging = false, playing = true
    )

    @Test fun ratesAndThresholdDateUseOnlyObservedDaysAndCurrentHeadset() {
        val live = sample(now, now, 60)
        val rows = (1..3).flatMap { n ->
            val start = now - n * day
            listOf(sample(start, start + hour, 90), sample(start + hour, start + hour, 85))
        } + listOf(live, live.copy(headsetAddress = "other"), live.copy(isSample = true))
        val data = analyzeBattery(rows, live, now, zone)!!
        assertEquals(7, data.spans.size)
        assertEquals(3, data.observedDays)
        assertEquals(3 * hour, data.observedMs)
        assertEquals(15, data.drop)
        assertEquals(5.0, data.hourlyRate!!, 0.001)
        assertEquals(12.0, data.modeHours!!, 0.001)
        assertEquals(12.0, data.remainingHours!!, 0.001)
        assertEquals(LocalDate.ofEpochDay(18), data.chargeDate(20))
        assertEquals(LocalDate.ofEpochDay(16), data.chargeDate(30))
        assertEquals(data.today, data.chargeDate(60))
        assertEquals(12.0, data.remainingHours!!, 0.001)
    }

    @Test fun gapsAndChargingNeverCountAsDischarge() {
        val rows = listOf(sample(0, hour, 96), sample(2*hour, 3*hour, 67),
            sample(3*hour, 4*hour, 62).copy(charging = true), sample(4*hour, 5*hour, 92))
        val data = analyzeBattery(rows, rows.last(), 5*hour, zone)!!
        assertEquals(0, data.drop)
        assertEquals(96, data.spans.first().endLevel)
        assertNull(data.remainingHours)
        assertNull(data.chargeDate(20))
        val plugged = rows[2]
        assertNull(analyzeBattery(rows.take(3), plugged, 4*hour, zone)!!.chargeDate(80))
    }

    @Test fun mixedModeDataCannotPredictCurrentModeOrAnOfflineHeadset() {
        val live = sample(hour, hour, 84).copy(codec = "LDAC")
        val rows = listOf(sample(0, hour, 90), live)
        val data = analyzeBattery(rows, live, hour, zone)!!
        assertEquals(14.0, data.remainingHours!!, 0.001)
        assertNull(data.modeHours)
        assertNull(data.chargeDate(20))
        assertNull(analyzeBattery(rows, null, hour, zone)!!.remainingHours)
    }

    @Test fun mixedModePlateauDoesNotDiluteLaterComparableSamples() {
        val live = sample(4 * hour, 4 * hour, 84)
        val rows = listOf(
            sample(0, hour, 90), sample(hour, 2 * hour, 90),
            sample(2 * hour, 3 * hour, 90).copy(codec = "LDAC"),
            sample(3 * hour, 4 * hour, 87), live
        )
        val data = analyzeBattery(rows, live, 4 * hour, zone)!!
        assertEquals(3.0, data.modeRate!!, 0.001)
        assertEquals(1.5, data.hourlyRate!!, 0.001)
    }

    @Test fun shortOrSmallDropsCannotPredict() {
        for ((time, level) in listOf(hour / 4 to 85, hour to 88)) {
            val live = sample(time, time, level)
            val rows = listOf(sample(0, time, 90), live)
            assertNull(analyzeBattery(rows, live, time, zone)!!.hourlyRate)
        }
    }

    @Test fun liveClockAddsOnlyTheUnwrittenTailAndFreezesAfterDisconnect() {
        val active = sample(0, 15000, 70)
        val base = listOf(active).usageSince(0, 15000)
        assertEquals(16000L, base.at(active, 16000).playingMs)
        assertEquals(15000L, base.at(null, 22000).connectedMs)
        val paused = active.copy(playing = false)
        assertEquals(15000L, base.at(paused, 18000).playingMs)
        assertEquals(18000L, base.at(paused, 18000).connectedMs)
        val saved = active.copy(endTimeMs = 18000)
        assertEquals(19000L, listOf(saved).usageSince(0, 18000).at(saved, 19000).playingMs)
        assertTrue(usageTime(hour + 2000).endsWith("2 秒"))
    }

    @Test fun modeComparisonKeepsCodecsLevelsAndSamplesSeparate() {
        fun block(start: Long, mode: String, level: Int, codec: String, drop: Int) =
            listOf(sample(start, start + hour, 80), sample(start + hour, start + hour, 80 - drop))
                .map { it.copy(ambientMode = mode, ambientLevel = level, codec = codec) }
        val records = block(0, "NOISE_CANCELING", 0, "AAC", 4) +
            block(day, "NOISE_CANCELING", 0, "LDAC", 5) +
            block(day * 2, "AMBIENT_SOUND", 12, "AAC", 3) +
            block(day * 3, "AMBIENT_SOUND", 15, "AAC", 2) +
            block(day * 4, "OFF", 0, "AAC", 6) +
            block(day * 5, "OFF", 0, "UNKNOWN", 6) +
            block(day * 6, "OFF", 0, "AAC", 9).map { it.copy(isSample = true) }
        val data = analyzeBattery(records.reversed(), records.first(), now, zone)!!
        val comparison = data.modes.associate { it.name to it.recent.hourlyRate }
        assertEquals(5, comparison.size)
        assertEquals(4.0, comparison.getValue("降噪 · AAC")!!, 0.001)
        assertEquals(5.0, comparison.getValue("降噪 · LDAC")!!, 0.001)
        assertEquals(3.0, comparison.getValue("环境声 12 · AAC")!!, 0.001)
        assertNull(comparison.getValue("环境声 15 · AAC"))
        assertEquals(6.0, comparison.getValue("关闭环境声 · AAC")!!, 0.001)
        assertEquals(comparison.getValue(data.mode!!), data.modeRate)
    }

    @Test fun compareLikeForLikeAcrossSixThirtyDayWindows() {
        val end = day * 220
        fun window(offset: Int, drop: Int) = (1..3).flatMap { n ->
            val start = end - (offset + n) * day
            listOf(sample(start, start + 2 * hour, 80), sample(start + 2 * hour, start + 2 * hour, 80 - drop))
        }
        val records = window(0, 5) + window(30, 6) + window(180, 7)
        val data = analyzeBattery(records, null, end, zone)!!
        val periods = data.modes.single().periods
        assertEquals(6, periods.size)
        assertTrue(periods.take(4).all { it.recordedMs == 0L && it.fullHours == null })
        val latest = periods.last()
        val earlier = periods[4]
        assertEquals(40.0, latest.fullHours!!, 0.001)
        assertEquals(20.0, latest.copy(drop = 18).rateChangeFrom(latest)!!, 0.001)
        assertNull(latest.copy(playingMs = hour).rateChangeFrom(latest))
        assertEquals(20.0, latest.changeFrom(earlier)!!, 0.001)
        assertEquals(15, data.drop)
        assertEquals(6, data.spans.size)
        assertEquals(2.5, data.hourlyRate!!, 0.001)
        assertNull(latest.changeFrom(earlier.copy(playingMs = hour)))
        assertNull(latest.changeFrom(earlier.copy(unknownMs = 3 * hour, playingMs = 3 * hour)))
        assertNull(latest.changeFrom(earlier.copy(start = earlier.start.minusDays(30))))
        assertNull(latest.copy(days = 2).fullHours)
        assertNull(latest.copy(validMs = 5 * hour).fullHours)
        assertNull(latest.copy(drop = 14).fullHours)
    }

    @Test fun mixedIntervalsAndChargingAreNeverRanked() {
        val records = listOf(sample(0, hour, 91),
            sample(hour, 2 * hour, 91).copy(codec = "LDAC"),
            sample(2 * hour, 3 * hour, 85).copy(codec = "LDAC"),
            sample(4 * hour, 5 * hour, 80).copy(charging = true),
            sample(5 * hour, 6 * hour, 95))
        val result = analyzeBattery(records, null, now, zone)!!
        assertEquals(6, result.drop)
        assertTrue(result.modes.all { it.recent.hourlyRate == null })
        assertEquals(2 * hour, result.modes.sumOf { it.recent.validMs })
    }

    @Test fun crossWindowDropIsExcludedButEachPeriodKeepsItsOwnCoverage() {
        val end = 220 * day
        val boundary = end - 29 * day
        val rows = listOf(sample(boundary - hour, boundary + hour, 90),
            sample(boundary + hour, boundary + 2 * hour, 83))
        val periods = analyzeBattery(rows, null, end, zone)!!.modes.single().periods
        assertEquals(hour, periods[4].recordedMs)
        assertEquals(2 * hour, periods[5].recordedMs)
        assertEquals(0, periods.sumOf { it.drop })
        assertEquals(hour, periods[5].validMs)
    }
}
