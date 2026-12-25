package com.xm5.connect.ui.screens

import com.xm5.connect.data.BatterySpan

internal data class LevelPoint(val time: Long, val level: Int)
internal data class LevelSegment(
    val from: LevelPoint, val to: LevelPoint,
    val control1: Float, val control2: Float,
    val gap: Boolean
)

/**
 * Keep one reading per time on screen. Playback, EQ changes and recorder
 * checkpoints can all split a single battery reading into many rows.
 * These segments are only used to draw the chart, never to estimate runtime.
 */
internal fun batteryLine(spans: List<BatterySpan>, cutoff: Long): List<LevelSegment> {
    val points = mutableListOf<LevelPoint>()
    val breaks = mutableSetOf<Long>()
    fun record(time: Long, level: Int) {
        val last = points.lastOrNull()
        if (last != null && time < last.time) return
        if (last?.time == time) points.removeAt(points.lastIndex)
        points.add(LevelPoint(time, level.coerceIn(0, 100)))
    }
    for (span in spans) {
        if (span.end < cutoff || span.end < span.start) continue
        val last = points.lastOrNull()
        if (last != null && span.start > last.time) breaks.add(span.start)
        record(maxOf(cutoff, span.start), span.level)
        record(span.end, span.endLevel)
    }
    if (points.size < 2) return emptyList()

    // A repeated 1% report is a plateau, not a row of separate bends.
    // Keep the ends of long plateaus and both sides of visible gaps.
    val period = points.last().time - points.first().time
    val minStep = period / 120
    val gaps = mutableSetOf<Long>()
    for (i in 1..points.lastIndex) {
        val time = points[i].time
        if (time in breaks && time - points[i - 1].time > minStep) gaps.add(time)
    }
    val knots = mutableListOf<LevelPoint>()
    var index = 0
    while (index < points.size) {
        val first = points[index]
        var end = index
        while (end < points.lastIndex && points[end + 1].level == first.level &&
            points[end + 1].time !in gaps) {
            end++
        }
        val last = points[end]
        val keepStart = index == 0 || first.time in gaps
        val keepEnd = end == points.lastIndex || points[end + 1].time in gaps
        when {
            end == index -> knots.add(first)
            keepStart && keepEnd || last.time - first.time > period / 8 -> {
                knots.add(first)
                knots.add(last)
            }
            keepStart -> knots.add(first)
            keepEnd -> knots.add(last)
            else -> knots.add(LevelPoint(first.time + (last.time - first.time) / 2, first.level))
        }
        index = end + 1
    }

    // A dense cluster can occupy a single pixel. Keep the actual extrema
    // even when a discharge and the next recharge appear very close together.
    val samples = mutableListOf(knots.first())
    for (i in 1 until knots.lastIndex) {
        val point = knots[i]
        val turning = (point.level - knots[i - 1].level) * (knots[i + 1].level - point.level) <= 0
        val visible = point.time - samples.last().time >= minStep && knots.last().time - point.time >= minStep
        if (visible || turning || point.time in gaps || knots[i + 1].time in gaps) samples.add(point)
    }
    samples.add(knots.last())
    val slope = samples.zipWithNext { a, b -> (b.level - a.level).toFloat() / (b.time - a.time) }
    fun tangent(index: Int): Float {
        if (index == 0 || index == samples.lastIndex) return 0f
        val before = slope[index - 1]
        val after = slope[index]
        if (before * after <= 0f) return 0f
        // Harmonic mean bounds both handles, so a curve cannot overshoot
        // a measured peak, dip below zero or suggest a spurious recharge.
        return 2f * before * after / (before + after)
    }
    return List(samples.lastIndex) { i ->
        val from = samples[i]
        val to = samples[i + 1]
        val handle = (to.time - from.time) / 3f
        LevelSegment(from, to, from.level + tangent(i) * handle, to.level - tangent(i + 1) * handle,
            gap = to.time in gaps)
    }
}
