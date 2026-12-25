package com.xm5.connect.data

import com.xm5.connect.model.ConnectionState
import com.xm5.connect.model.HeadphoneState
import com.xm5.connect.model.OperationMode
import java.util.UUID

/** A selected multipoint slot alone is not proof that a stream is playing. */
internal data class UsageReading(
    val headset: String,
    val playing: Boolean?,
    val source: String,
    val label: String,
    val battery: Int?,
    val charging: Boolean?,
    val mode: String,
    val level: Int,
    val codec: String,
    val eq: String,
    val multipoint: Boolean
)

internal fun HeadphoneState.usageReading(streamingPhone: String?): UsageReading? {
    if (operationMode != OperationMode.REAL_BLUETOOTH || connectionState != ConnectionState.CONNECTED) return null
    val headset = controlAddress ?: return null
    val active = connectedDevices.singleOrNull { it.isConnected && it.isPlayingAudio }
    val phone = streamingPhone == headset
    val playing = reportedPlaying
    val source = when {
        playing != true -> ""
        phone -> "PHONE"
        else -> active?.macAddress ?: "UNKNOWN"
    }
    val label = when (source) {
        "" -> if (playing == false) "已暂停" else "播放未确认"
        "PHONE" -> "本机"
        else -> active?.name?.takeUnless { it == active.macAddress } ?: "未知来源"
    }
    val battery = batteryLevel.takeIf { it in 0..100 }
    return UsageReading(
        headset, playing, source, label, battery, battery?.let { isCharging },
        if (ambientReported) ambientSoundMode.name else "UNKNOWN",
        if (ambientReported) ambientSoundLevel else 0, codec.name, eqPreset.name,
        connectedDevices.count { it.isConnected } >= 2
    )
}

/** Each row describes [start, end). A checkpoint updates the same row until a real change. */
internal class UsageRecorder {
    private var previous: UsageReading? = null
    private var start = 0L
    private var id = ""
    private var lastReport: Long? = null
    private var lastHeadset: String? = null
    private var lastSlot: String? = null
    private var invalid = false
    private var pcSource = false

    fun read(state: HeadphoneState, streamingPhone: String?, pcPlaying: Boolean = false): UsageReading? {
        val reading = state.usageReading(streamingPhone)
        val slot = state.connectedDevices.singleOrNull { it.isConnected && it.isPlayingAudio }?.macAddress
        if (state.playbackReportId != lastReport) {
            invalid = false
            pcSource = false
        }
        else if (reading?.headset != lastHeadset || slot != lastSlot) invalid = true
        lastHeadset = reading?.headset
        lastSlot = slot
        lastReport = state.playbackReportId
        if (reading == null) return null
        if (invalid) return reading.copy(playing = null, source = "", label = "播放未确认")
        if (reading.playing == true && reading.source != "PHONE") {
            if (pcPlaying) pcSource = true
            if (pcSource) return reading.copy(source = "PC", label = "电脑")
        }
        return reading
    }

    fun record(next: UsageReading?, now: Long, volume: Int): List<ListeningSessionEntity> {
        val rows = mutableListOf<ListeningSessionEntity>()
        fun row(value: UsageReading) = ListeningSessionEntity(
            id = id, startTimeMs = start, endTimeMs = now,
            durationMinutes = if (value.playing == true) ((now - start) / 60_000).toInt() else 0,
            ambientMode = value.mode, ambientLevel = value.level, eqPreset = value.eq,
            codec = value.codec, averageVolumePercent = if (value.source == "PHONE") volume else -1,
            sourceDevice = value.source, sourceApp = value.label, multipointUsed = value.multipoint,
            headsetAddress = value.headset, batteryLevel = value.battery,
            charging = value.charging, playing = value.playing
        )
        if (now >= start) previous?.let { rows.add(row(it)) }
        if (next != previous || now < start) {
            previous = next
            if (next != null) {
                start = now
                id = "a5_phone_" + UUID.randomUUID()
                rows.add(row(next))
            }
        }
        return rows
    }
}

data class DeviceUsage(val name: String, val millis: Long, val source: String)
data class UsageTotals(
    val connectedMs: Long,
    val unconfirmedMs: Long,
    val devices: List<DeviceUsage>
) {
    val playingMs = devices.sumOf { it.millis }

    // Room already includes everything through the last checkpoint.
    fun at(live: ListeningSessionEntity?, now: Long): UsageTotals {
        if (live == null || now <= live.endTimeMs) return this
        val delta = now - live.endTimeMs
        val connected = connectedMs + delta
        return when (live.playing) {
            false -> copy(connectedMs = connected)
            null -> copy(connectedMs = connected, unconfirmedMs = unconfirmedMs + delta)
            true -> {
                val updated = devices.toMutableList()
                val index = updated.indexOfFirst { it.source == live.sourceDevice }
                if (index == -1) updated.add(DeviceUsage(live.sourceApp, delta, live.sourceDevice))
                else updated[index] = updated[index].copy(millis = updated[index].millis + delta)
                copy(connectedMs = connected, devices = updated.sortedByDescending { it.millis })
            }
        }
    }
}

internal fun List<ListeningSessionEntity>.usageSince(from: Long, until: Long): UsageTotals {
    var connected = 0L
    var unknown = 0L
    val durations = mutableMapOf<String, Long>()
    val labels = mutableMapOf<String, String>()
    for (s in this) {
        if (s.isSample || s.headsetAddress == null) continue
        val elapsed = minOf(until, s.endTimeMs) - maxOf(from, s.startTimeMs)
        if (elapsed <= 0) continue
        connected += elapsed
        when (s.playing) {
            true -> {
                labels.putIfAbsent(s.sourceDevice, s.sourceApp)
                durations[s.sourceDevice] = durations.getOrDefault(s.sourceDevice, 0L) + elapsed
            }
            null -> unknown += elapsed
            false -> Unit
        }
    }
    val devices = durations.map { (id, ms) -> DeviceUsage(labels.getValue(id), ms, id) }
    return UsageTotals(connected, unknown, devices.sortedByDescending { it.millis })
}

fun usageTime(ms: Long): String {
    val seconds = ms / 1000
    return when {
        ms in 1..999 -> "不足 1 秒"
        seconds >= 3600 -> "${seconds / 3600} 小时 ${seconds / 60 % 60} 分 ${seconds % 60} 秒"
        seconds >= 60 -> "${seconds / 60} 分 ${seconds % 60} 秒"
        else -> "$seconds 秒"
    }
}
