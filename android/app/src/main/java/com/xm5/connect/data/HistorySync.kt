package com.xm5.connect.data

import kotlinx.coroutines.flow.collect
import org.json.JSONArray
import org.json.JSONObject

/** Raw checkpoints stay intact. Resolve overlaps only when displaying or calculating totals. */
internal fun mergedHistory(rows: List<ListeningSessionEntity>): List<ListeningSessionEntity> {
    val result = mutableListOf<ListeningSessionEntity>()
    val rank = compareBy<ListeningSessionEntity>(
        { it.playing == true }, { it.playing != null }, { it.origin != "BATTERY" },
        { it.sourceDevice != "UNKNOWN" }, { it.startTimeMs }, { it.id }
    )
    val aligned = rows.map {
        if (it.offsetMs == 0L) it else it.copy(startTimeMs = it.startTimeMs + it.offsetMs,
            endTimeMs = it.endTimeMs + it.offsetMs, offsetMs = 0)
    }
    for (group in aligned.groupBy { it.headsetAddress }.values) {
        val starts = group.groupBy { it.startTimeMs }
        val ends = group.groupBy { it.endTimeMs }
        val active = sortedSetOf(rank)
        var previous = 0L
        for (time in (starts.keys + ends.keys).sorted()) {
            if (active.isNotEmpty()) {
                val best = active.last()
                val power = active.lastOrNull { it.batteryLevel != null }
                result.add(best.copy(
                    startTimeMs = previous, endTimeMs = time,
                    durationMinutes = if (best.playing == true) ((time - previous) / 60000).toInt() else 0,
                    batteryLevel = power?.batteryLevel, charging = power?.charging
                ))
            }
            ends[time]?.forEach { active.remove(it) }
            starts[time]?.filterTo(active) { it.endTimeMs > time }
            previous = time
        }
    }
    return result
}

private val bluetoothAddress = Regex("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}")

/** Resolve old multipoint slot IDs for display and sync, leaving Room checkpoints untouched. */
internal data class HistorySources(
    val headset: String?,
    val phoneName: String? = null,
    val pcName: String? = null
) {
    fun resolve(rows: List<ListeningSessionEntity>): List<ListeningSessionEntity> {
        val history = rows.filter { it.headsetAddress == headset }
        if (headset == null) return history

        // Only a unique exact name match can identify a slot. Do not assign other devices
        // by exclusion, and never infer playback from the selected slot.
        fun uniqueAddress(name: String?): String? {
            if (name.isNullOrBlank() || name.trim() == "未知来源") return null
            return history.asSequence().filter {
                !it.isExample && it.playing == true && it.sourceApp.trim().equals(name.trim(), ignoreCase = true) &&
                    bluetoothAddress.matches(it.sourceDevice)
            }.map { it.sourceDevice.uppercase() }.distinct().singleOrNull()
        }
        val phone = uniqueAddress(phoneName)
        val pc = uniqueAddress(pcName)
        return history.map { row ->
            if (row.playing != true) return@map row
            val id = row.sourceDevice.uppercase()
            when {
                row.sourceDevice == "PHONE" || (phone != pc && id == phone) ->
                    row.copy(sourceDevice = "PHONE", sourceApp = "手机")
                row.sourceDevice == "PC" || (pc != phone && id == pc) ->
                    row.copy(sourceDevice = "PC", sourceApp = "电脑")
                else -> row
            }
        }
    }
}

internal suspend fun Xm5Dao.publishHistory(sources: HistorySources, send: (JSONObject) -> Boolean) {
    val address = sources.headset ?: return
    val sent = mutableMapOf<String, Pair<Long, String>>()
    observeAllSessions().collect { rows ->
        val changes = sources.resolve(rows).filter {
            !it.isExample && it.origin != "PC" && sent[it.id] != (it.endTimeMs to it.sourceDevice)
        }
        for (batch in changes.chunked(20)) {
            val payload = JSONArray()
            for (row in batch) {
                val source = when {
                    row.playing != true -> ""
                    row.sourceDevice == "PHONE" || row.sourceDevice == "PC" -> row.sourceDevice
                    row.sourceDevice == "UNKNOWN" -> "UNKNOWN"
                    else -> "OTHER"
                }
                payload.put(JSONObject().put("id",row.id).put("origin",row.origin)
                    .put("start",row.startTimeMs).put("end",row.endTimeMs)
                    .put("playing",row.playing ?: JSONObject.NULL).put("source",source)
                    .put("battery",row.batteryLevel ?: JSONObject.NULL)
                    .put("charging",row.charging ?: JSONObject.NULL)
                    .put("mode",row.ambientMode).put("level",row.ambientLevel)
                    .put("codec",row.codec).put("eq",row.eqPreset)
                    .put("volume",row.averageVolumePercent).put("multi",row.multipointUsed))
            }
            if (!send(JSONObject().put("op","history5").put("address",address).put("rows",payload))) return@collect
            for (row in batch) sent[row.id] = row.endTimeMs to row.sourceDevice
        }
    }
}

internal fun pcObservation(row: JSONObject, address: String): ListeningSessionEntity? {
    val id = row.optString("id")
    val offset = row.optLong("offsetMs")
    val start = row.optLong("start")
    val end = row.optLong("end")
    if (row.optString("origin") != "PC" || !id.matches(Regex("a5_pc_[0-9a-f]{32}")) ||
        offset !in -86400000L..86400000L || start <= 0 || end < start || end > System.currentTimeMillis() + 60000 - offset) return null
    val playing = row.opt("playing") as? Boolean
    val source = if (playing == true) row.optString("source") else ""
    if (playing == true && source !in listOf("PC","PHONE","UNKNOWN")) return null
    val label = when (source) {
        "PC" -> "电脑"
        "PHONE" -> "手机"
        "UNKNOWN" -> "未知来源"
        else -> if (playing == false) "已暂停" else "播放未确认"
    }
    val battery = row.optInt("battery",-1).takeIf { it in 0..100 }
    return ListeningSessionEntity(
        id, start, end, if (playing == true) ((end-start)/60000).toInt() else 0,
        row.optString("mode").take(24), row.optInt("level").coerceIn(0,20),
        row.optString("eq").take(24), row.optString("codec").take(16),
        row.optInt("volume",-1).coerceIn(-1,100), label, source,
        row.optBoolean("multi"), false, address, battery,
        row.opt("charging") as? Boolean, playing, "PC", offset
    )
}
