package com.xm5.connect.data

import java.time.LocalDate
import kotlin.math.abs

/** One fixed combination of noise control, ambient level (if applicable) and codec. */
data class ModePeriod(
    val start: LocalDate,
    val recordedMs: Long,
    val validMs: Long,
    val drop: Int,
    val days: Int,
    val playingMs: Long,
    val unknownMs: Long
) {
    val end: LocalDate = start.plusDays(29)
    val hourlyRate = measuredRate(drop, validMs)
    val fullHours = if (days >= 3 && validMs >= 6 * HOUR_MS && drop >= 15)
        100.0 * validMs / HOUR_MS / drop else null
    val playbackShare = if (validMs == 0L || unknownMs > validMs * 0.2) null
        else playingMs.toDouble() / validMs

    private fun comparableTo(other: ModePeriod): Boolean =
        playbackShare != null && other.playbackShare != null && abs(playbackShare - other.playbackShare) <= 0.15

    fun rateChangeFrom(reference: ModePeriod): Double? {
        if (hourlyRate == null || reference.hourlyRate == null || start != reference.start ||
            !comparableTo(reference)) return null
        return (hourlyRate / reference.hourlyRate - 1) * 100
    }

    fun changeFrom(previous: ModePeriod): Double? {
        val old = previous.fullHours ?: return null
        val current = fullHours ?: return null
        if (previous.end.plusDays(1) != start || !comparableTo(previous)) return null
        return (current / old - 1) * 100
    }
}

data class ModeHistory(val name: String, val periods: List<ModePeriod>) {
    val recent get() = periods.last()
}

internal class ModeBucket {
    var recordedMs = 0L
    var validMs = 0L
    var drop = 0
    var playingMs = 0L
    var unknownMs = 0L
    val dates = mutableSetOf<LocalDate>()

    fun period(start: LocalDate) = ModePeriod(
        start, recordedMs, validMs, drop, dates.size, playingMs, unknownMs
    )
}
