package com.xm5.connect.sync

import com.xm5.connect.protocol.V2Frame
import com.xm5.connect.protocol.ParsedV2Event
import com.xm5.connect.protocol.Xm5V2Protocol
import com.xm5.connect.protocol.V2Command
import com.xm5.connect.protocol.CommandWhitelist
import org.json.JSONObject

// Keep the LAN boundary narrower than Bluetooth. Never forward arbitrary headset frames.
internal val settingQueries = mapOf(
    12 to setOf(0x0401,0x0402,0x2200,0x1202,0x6617,0x5600,0xE601,0xF60C,0xE600,
        0xFA0C,0xD6D1,0xD6D2,0x6630,0xF601,0xF604,0xF60D,0x2605),
    14 to setOf(0x3602,0x4601,0x4620,0x3601)
)

internal fun ByteArray.header(): Int = ((this[0].toInt() and 255) shl 8) or (this[1].toInt() and 255)
internal fun V2Frame.queryId(): Int? {
    if (payload.size < 2) return null
    val code = payload.header()
    val allowed = settingQueries[dataType.toInt()] ?: return null
    return listOf(code - 256, code - 768).firstOrNull { it in allowed }
}

internal fun V2Command.queryId(): Int? {
    if (payload.size < 2) return null
    val code = payload.header()
    val allowed = settingQueries[dataType.toInt()] ?: return null
    if (code in allowed) return code
    if (dataType.toInt() == 14 && code == 0x3C01) return 0x3602
    val key = code - 512
    return key.takeIf { it in allowed && it !in setOf(0x0401,0x0402,0x2200,0x1202,0x3602) }
}

// Compare payloads independently of arrival order or GET vs notification.
internal fun stateSignature(frames: Collection<V2Frame>): Long {
    val crc = java.util.zip.CRC32()
    for (frame in frames.sortedBy { it.queryId() }) {
        val id = frame.queryId() ?: continue
        val count = frame.payload.size - 2
        crc.update(id ushr 8)
        crc.update(id)
        crc.update(count ushr 8)
        crc.update(count)
        crc.update(frame.payload, 2, count)
    }
    return crc.value
}

internal fun packet(op: String, table: Byte, data: ByteArray) = JSONObject()
    .put("op", op).put("table", table.toInt())
    .put("data", data.joinToString("") { "%02x".format(it) })

internal fun JSONObject.toFrame(): V2Frame? {
    val table = optInt("table")
    val data = optString("data")
    if (table !in settingQueries || data.length !in 4..4096 || data.length % 2 != 0 ||
        !data.matches(Regex("[a-fA-F0-9]+"))) return null
    return V2Frame(table.toByte(), 0, data.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
}
internal fun V2Frame.command(): V2Command? {
    val check = CommandWhitelist.validateOutbound(dataType, payload)
    if (check !is CommandWhitelist.WhitelistResult.Allowed) return null
    val cmd = V2Command(dataType, payload, check.commandName, "Windows")
    return cmd.takeIf { it.queryId() != null }
}

// Compare the part that was written. A preset-only request has count=0, while
// the response includes all six parameters. Flags in NC/AMB are not settings.
internal fun V2Command.confirmedBy(frame: V2Frame): Boolean {
    val id = queryId() ?: return false
    if (dataType != frame.dataType || frame.payload.size < 3 || frame.payload.header() != id + 256) return false
    val reply = frame.payload
    if (id == 0x3602) {
        val devices = Xm5V2Protocol.parseInbound(frame) as? ParsedV2Event.MultipointDeviceListStatus
        val target = String(payload, 2, payload.size - 2, Charsets.US_ASCII)
        return devices?.activeMac.equals(target, ignoreCase = true)
    }
    val start = if (id == 0x6617) 3 else 2
    val end = when (id) {
        0x2605, 0xF60C, 0x4620 -> 3
        0x5600 -> if (payload.size == 4) 3 else payload.size
        else -> payload.size
    }
    return end > start && reply.size >= end && (start until end).all { reply[it] == payload[it] }
}

/** A repeated E8 may restart audio. Decide from this socket's fresh E7 only. */
internal suspend fun applyQualityChange(
    command: V2Command,
    current: () -> Boolean,
    read: suspend () -> V2Frame?,
    write: suspend () -> Boolean
): Boolean {
    if (!current()) return false
    val reply = read() ?: return false
    if (!current() || reply.dataType != command.dataType || reply.payload.size < 3 ||
        reply.payload.header() != 0xE700 || reply.payload[2].toInt() !in 0..1) return false
    return command.confirmedBy(reply) || write()
}

/** Only GET is retried. A late reply or disconnected transport cannot confirm an old write. */
internal suspend fun verifyWrite(
    command: V2Command,
    current: () -> Boolean,
    read: suspend () -> V2Frame?
): Boolean {
    val delays = if (command.queryId() == 0x3602) listOf(0L, 450L, 650L) else listOf(0L, 170L, 360L)
    for (wait in delays) {
        if (!current()) return false
        if (wait > 0) kotlinx.coroutines.delay(wait)
        if (!current()) return false
        val frame = read()
        if (!current()) return false
        if (frame != null && command.confirmedBy(frame)) return true
    }
    return false
}
