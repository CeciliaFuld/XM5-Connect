package com.xm5.connect.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.ceil

internal const val HOUR_MS = 3_600_000L

data class BatterySpan(
    val start: Long, val end: Long, val level: Int, val endLevel: Int, val charging: Boolean
)

data class BatteryAnalysis(
    val spans: List<BatterySpan>,
    val liveLevel: Int?,
    val charging: Boolean,
    val mode: String?,
    val observedMs: Long,
    val drop: Int,
    val hourlyRate: Double?,
    val modeRate: Double?,
    val observedDays: Int,
    val dailyHours: Double?,
    val today: LocalDate,
    val modes: List<ModeHistory>
) {
    val remainingHours = if (charging || hourlyRate == null) null else liveLevel?.div(hourlyRate)
    val modeHours = if (charging || modeRate == null) null else liveLevel?.div(modeRate)

    fun chargeDate(threshold: Int): LocalDate? {
        val level = liveLevel ?: return null
        if (charging) return null
        if (level <= threshold) return today
        if (hourlyRate == null || dailyHours == null) return null
        val days = (level - threshold) / (hourlyRate * dailyHours)
        return today.plusDays(ceil(days).toLong())
    }
}

private fun ListeningSessionEntity.modeKey(): String? {
    if (codec == "UNKNOWN") return null
    val label = when (ambientMode) {
        "NOISE_CANCELING" -> "降噪"
        "AMBIENT_SOUND" -> "环境声 $ambientLevel"
        "OFF" -> "关闭环境声"
        else -> return null
    }
    return "$label · $codec"
}

// Percentage readings are quantized. Wait for multiple drops and enough elapsed time.
internal fun measuredRate(drop: Int, millis: Long): Double? =
    if (drop >= 3 && millis >= HOUR_MS / 2) drop * HOUR_MS.toDouble() / millis else null

internal fun analyzeBattery(
    history: List<ListeningSessionEntity>, live: ListeningSessionEntity?, now: Long, zone: ZoneId
): BatteryAnalysis? {
    val address = live?.headsetAddress ?: history.asSequence()
        .filter { !it.isExample && it.headsetAddress != null }
        .maxByOrNull { it.endTimeMs }?.headsetAddress ?: return null
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val starts = List(6) { today.minusDays(179L - 30L * it) }
    val boundaries = starts.map { it.atStartOfDay(zone).toInstant().toEpochMilli() }
    val cutoff = boundaries.last()
    val rows = history.filter {
        it.headsetAddress == address && !it.isExample && it.endTimeMs >= boundaries.first() &&
            it.startTimeMs <= now && it.batteryLevel != null && it.charging != null
    }.sortedWith(compareBy({ it.startTimeMs }, { it.endTimeMs }))
    if (rows.isEmpty()) return null

    val mode = live?.modeKey()
    val spans = mutableListOf<BatterySpan>()
    val dailyMs = mutableMapOf<LocalDate, Long>()
    var observed = 0L
    var totalDrop = 0
    val buckets = mutableMapOf<String, List<ModeBucket>>()
    // Hold the whole interval between two percentage changes. Playback and EQ events
    // may have split it into multiple rows without a new battery measurement.
    var firstRow = 0
    var mixed = false
    for ((i, row) in rows.withIndex()) {
        val level = row.batteryLevel!!
        val next = rows.getOrNull(i + 1)
        val adjacent = next?.takeIf { row.endTimeMs == it.startTimeMs }
        val endLevel = adjacent?.batteryLevel ?: level
        val start = row.startTimeMs
        val end = minOf(row.endTimeMs, now)
        val charging = row.charging == true
        if (end >= cutoff) spans.add(BatterySpan(maxOf(start, cutoff), end, level, endLevel, charging))

        // Only the observed endpoints count. Never assign a disconnected gap or
        // an increase in level to a discharge measurement.
        if (charging || adjacent?.charging == true || level < endLevel || end <= start) {
            firstRow = i + 1
            mixed = false
            continue
        }
        val duration = end - start
        val change = level - endLevel
        val key = row.modeKey()
        val index = boundaries.indexOfLast { it <= start }
        val windows = key?.let { buckets.getOrPut(it) { List(starts.size) { ModeBucket() } } }
        val bucket = windows?.getOrNull(index)
        // Split coverage at calendar boundaries but never split a measured percentage point.
        if (windows != null) {
            for (n in maxOf(index, 0)..boundaries.lastIndex) {
                if (boundaries[n] >= end) break
                val stop = minOf(end, boundaries.getOrNull(n + 1) ?: end)
                windows[n].recordedMs += stop - maxOf(start, boundaries[n])
            }
        }
        if (bucket == null || (adjacent != null && key != adjacent.modeKey()) ||
            (index < boundaries.lastIndex && end > boundaries[index + 1])) mixed = true

        if (change > 0 || adjacent == null) {
            if (!mixed && bucket != null && rows[firstRow].startTimeMs >= boundaries[index]) {
                bucket.drop += change
                for (k in firstRow..i) {
                    val part = rows[k]
                    val ms = minOf(part.endTimeMs, now) - part.startTimeMs
                    bucket.validMs += ms
                    if (part.playing == true) bucket.playingMs += ms
                    if (part.playing == null) bucket.unknownMs += ms
                    var date = Instant.ofEpochMilli(part.startTimeMs).atZone(zone).toLocalDate()
                    val lastDate = Instant.ofEpochMilli(part.startTimeMs + ms - 1).atZone(zone).toLocalDate()
                    while (date <= lastDate) {
                        bucket.dates.add(date)
                        date = date.plusDays(1)
                    }
                }
            }
            firstRow = i + 1
            mixed = false
        }

        if (start < cutoff) continue
        observed += duration
        totalDrop += change
        var cursor = start
        while (cursor < end) {
            val date = Instant.ofEpochMilli(cursor).atZone(zone).toLocalDate()
            val stop = minOf(end, date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
            if (date < today) dailyMs[date] = dailyMs.getOrDefault(date, 0L) + stop - cursor
            cursor = stop
        }
    }
    val dailyHours = if (dailyMs.size >= 3 && dailyMs.values.sum() >= 3 * HOUR_MS) dailyMs.values.average() / HOUR_MS else null
    val modes = buckets.map { (name, windows) ->
        ModeHistory(name, windows.mapIndexed { i, bucket -> bucket.period(starts[i]) })
    }.sortedBy { it.name }
    val currentRate = modes.find { it.name == mode }?.recent?.hourlyRate
    return BatteryAnalysis(
        spans, live?.batteryLevel, live?.charging == true, mode, observed, totalDrop,
        measuredRate(totalDrop, observed), currentRate, dailyMs.size, dailyHours, today, modes
    )
}
