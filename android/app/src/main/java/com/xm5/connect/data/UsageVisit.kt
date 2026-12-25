package com.xm5.connect.data

import java.time.Instant
import java.time.ZoneId

/** One connected visit. Short control-channel reconnects don't create a new row. */
data class UsageVisit(
    val start: Long,
    val end: Long,
    val connectedMs: Long,
    val playingMs: Long,
    val unknownMs: Long,
    val sources: List<String>,
    val lastId: String,
    val legacy: Boolean
)

internal fun recentVisits(
    newestFirst: List<ListeningSessionEntity>,
    zone: ZoneId,
    limit: Int = 30
): List<UsageVisit> {
    val visits = mutableListOf<UsageVisit>()
    var previous: ListeningSessionEntity? = null
    fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    for (row in newestFirst) {
        if (row.isExample || row.origin == "BATTERY") continue
        val legacy = row.headsetAddress == null
        val elapsed = if (legacy) row.durationMinutes.coerceAtLeast(0) * 60_000L
            else (row.endTimeMs - row.startTimeMs).coerceAtLeast(0)
        val listening = row.isListeningRecord
        val played = if (listening) elapsed else 0L
        val unknown = if (!listening && row.playing == null) elapsed else 0L
        val sources = if (listening) listOf(row.sourceApp.ifBlank { "未知来源" }) else emptyList()
        val next = previous
        if (!legacy && next != null && next.headsetAddress == row.headsetAddress &&
            next.startTimeMs - row.endTimeMs in 0L..60_000L &&
            day(row.startTimeMs) == day(next.startTimeMs)) {
            val visit = visits.last()
            visits[visits.lastIndex] = visit.copy(
                start = row.startTimeMs,
                connectedMs = visit.connectedMs + elapsed,
                playingMs = visit.playingMs + played,
                unknownMs = visit.unknownMs + unknown,
                sources = (visit.sources + sources).distinct()
            )
        } else {
            if (visits.size >= limit) break
            visits.add(UsageVisit(row.startTimeMs, row.endTimeMs,
                elapsed, played, unknown, sources, row.id, legacy))
        }
        previous = row
    }
    return visits
}
