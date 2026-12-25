package com.xm5.connect.sync

import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.ConnectionQualityMode
import com.xm5.connect.model.ConnectionState
import com.xm5.connect.model.EqPreset
import com.xm5.connect.model.HeadphoneState
import com.xm5.connect.model.MultipointDevice
import com.xm5.connect.model.SpeakToChatDuration
import com.xm5.connect.model.SpeakToChatSensitivity

/**
 * Which endpoint currently owns the exclusive Sony WH-1000XM5 RFCOMM control link.
 */
enum class ControlHolder {
    PHONE,
    PC
}

/**
 * Shared LAN WebSocket JSON envelope & 5 message types between Android ("XM5 Connect")
 * and Windows Desktop Companion (`xm5_desktop/sync_protocol.py`, port 18556).
 *
 * Envelope format:
 * ```json
 * {
 *   "type": "state_update" | "command" | "notification" | "control_handoff" | "session_sync",
 *   "timestampMs": 1734660000000,
 *   "payload": { ... }
 * }
 * ```
 *
 * Uses a self-contained pure-Kotlin JSON serializer/parser so it runs identically
 * on Android runtime and pure JVM unit tests without `org.json` mocking issues.
 */
object LanSyncProtocol {

    const val TYPE_STATE_UPDATE = "state_update"
    const val TYPE_COMMAND = "command"
    const val TYPE_NOTIFICATION = "notification"
    const val TYPE_CONTROL_HANDOFF = "control_handoff"
    const val TYPE_SESSION_SYNC = "session_sync"

    sealed interface SyncMessage {
        val type: String
        val timestampMs: Long

        data class StateUpdate(
            val deviceName: String,
            val firmwareVersion: String,
            val connectionState: String,
            val batteryLevel: Int,
            val isCharging: Boolean,
            val codec: String,
            val ambientSoundMode: String,
            val ambientSoundLevel: Int,
            val focusOnVoice: Boolean,
            val eqPreset: String,
            val eqBands: List<Int>,
            val clearBass: Int,
            val dseeExtreme: Boolean,
            val speakToChatEnabled: Boolean,
            val speakToChatSensitivity: String,
            val speakToChatDuration: String,
            val connectionQualityMode: String,
            val multipointEnabled: Boolean,
            val controlHolder: ControlHolder,
            val connectedDevices: List<MultipointDevice>,
            override val timestampMs: Long = System.currentTimeMillis()
        ) : SyncMessage {
            override val type: String = TYPE_STATE_UPDATE
        }

        data class Command(
            val action: String,
            val params: Map<String, Any?> = emptyMap(),
            override val timestampMs: Long = System.currentTimeMillis()
        ) : SyncMessage {
            override val type: String = TYPE_COMMAND
        }

        data class Notification(
            val app: String,
            val sender: String,
            val text: String,
            val speak: Boolean = true,
            override val timestampMs: Long = System.currentTimeMillis()
        ) : SyncMessage {
            override val type: String = TYPE_NOTIFICATION
        }

        data class ControlHandoff(
            val target: ControlHolder,
            val action: String = "request", // "request" | "release" | "ack"
            val reason: String = "",
            override val timestampMs: Long = System.currentTimeMillis()
        ) : SyncMessage {
            override val type: String = TYPE_CONTROL_HANDOFF
        }

        data class SessionSync(
            val device: ControlHolder,
            val sessionsJsonArray: String,
            override val timestampMs: Long = System.currentTimeMillis()
        ) : SyncMessage {
            override val type: String = TYPE_SESSION_SYNC
        }
    }

    fun buildStateUpdate(
        state: HeadphoneState,
        controlHolder: ControlHolder,
        timestampMs: Long = System.currentTimeMillis()
    ): SyncMessage.StateUpdate {
        val connLabel = when (state.connectionState) {
            is ConnectionState.CONNECTED -> "CONNECTED"
            is ConnectionState.CONNECTING -> "CONNECTING"
            is ConnectionState.SCANNING -> "SCANNING"
            is ConnectionState.DISCONNECTED -> "DISCONNECTED"
            is ConnectionState.ERROR -> "ERROR"
        }
        return SyncMessage.StateUpdate(
            deviceName = state.deviceName,
            firmwareVersion = state.firmwareVersion,
            connectionState = connLabel,
            batteryLevel = state.batteryLevel,
            isCharging = state.isCharging,
            codec = state.codec.name,
            ambientSoundMode = state.ambientSoundMode.name,
            ambientSoundLevel = state.ambientSoundLevel,
            focusOnVoice = state.focusOnVoice,
            eqPreset = state.eqPreset.name,
            eqBands = state.eqBands,
            clearBass = state.clearBass,
            dseeExtreme = state.dseeExtreme,
            speakToChatEnabled = state.speakToChatEnabled,
            speakToChatSensitivity = state.speakToChatSensitivity.name,
            speakToChatDuration = state.speakToChatDuration.name,
            connectionQualityMode = state.connectionQualityMode.name,
            multipointEnabled = state.multipointEnabled,
            controlHolder = controlHolder,
            connectedDevices = state.connectedDevices,
            timestampMs = timestampMs
        )
    }

    fun encode(message: SyncMessage): String {
        val payloadJson = when (message) {
            is SyncMessage.StateUpdate -> buildString {
                val devicesJson = message.connectedDevices.joinToString(prefix = "[", postfix = "]") { dev ->
                    "{\"macAddress\":${quote(dev.macAddress)}," +
                        "\"name\":${quote(dev.name)}," +
                        "\"isConnected\":${dev.isConnected}," +
                        "\"isPlayingAudio\":${dev.isPlayingAudio}," +
                        "\"isLocked\":${dev.isLocked}}"
                }
                append("{")
                append("\"deviceName\":${quote(message.deviceName)},")
                append("\"firmwareVersion\":${quote(message.firmwareVersion)},")
                append("\"connectionState\":${quote(message.connectionState)},")
                append("\"batteryLevel\":${message.batteryLevel},")
                append("\"isCharging\":${message.isCharging},")
                append("\"codec\":${quote(message.codec)},")
                append("\"ambientSoundMode\":${quote(message.ambientSoundMode)},")
                append("\"ambientSoundLevel\":${message.ambientSoundLevel},")
                append("\"focusOnVoice\":${message.focusOnVoice},")
                append("\"eqPreset\":${quote(message.eqPreset)},")
                append("\"eqBands\":[${message.eqBands.joinToString(",")}],")
                append("\"clearBass\":${message.clearBass},")
                append("\"dseeExtreme\":${message.dseeExtreme},")
                append("\"speakToChatEnabled\":${message.speakToChatEnabled},")
                append("\"speakToChatSensitivity\":${quote(message.speakToChatSensitivity)},")
                append("\"speakToChatDuration\":${quote(message.speakToChatDuration)},")
                append("\"connectionQualityMode\":${quote(message.connectionQualityMode)},")
                append("\"multipointEnabled\":${message.multipointEnabled},")
                append("\"controlHolder\":${quote(message.controlHolder.name)},")
                append("\"connectedDevices\":$devicesJson")
                append("}")
            }

            is SyncMessage.Command -> {
                "{\"action\":${quote(message.action)},\"params\":${SimpleJson.stringify(message.params)}}"
            }

            is SyncMessage.Notification -> buildString {
                append("{")
                append("\"app\":${quote(message.app)},")
                append("\"sender\":${quote(message.sender)},")
                append("\"text\":${quote(message.text)},")
                append("\"speak\":${message.speak}")
                append("}")
            }

            is SyncMessage.ControlHandoff -> buildString {
                append("{")
                append("\"target\":${quote(message.target.name)},")
                append("\"action\":${quote(message.action)},")
                append("\"reason\":${quote(message.reason)}")
                append("}")
            }

            is SyncMessage.SessionSync -> {
                val safeArray = message.sessionsJsonArray.trim().let {
                    if (it.startsWith("[") && it.endsWith("]")) it else "[]"
                }
                "{\"device\":${quote(message.device.name)},\"sessions\":$safeArray}"
            }
        }
        return "{\"type\":${quote(message.type)},\"timestampMs\":${message.timestampMs},\"payload\":$payloadJson}"
    }

    @Suppress("UNCHECKED_CAST")
    fun decode(rawJson: String): SyncMessage? {
        val root = try {
            SimpleJson.parse(rawJson) as? Map<String, Any?>
        } catch (_: Exception) {
            null
        } ?: return null

        val type = root["type"] as? String ?: return null
        val ts = (root["timestampMs"] as? Number)?.toLong() ?: System.currentTimeMillis()
        val payload = root["payload"] as? Map<String, Any?> ?: return null

        return when (type) {
            TYPE_STATE_UPDATE -> {
                val devices = (payload["connectedDevices"] as? List<*>)?.mapNotNull { item ->
                    val map = item as? Map<String, Any?> ?: return@mapNotNull null
                    MultipointDevice(
                        macAddress = map["macAddress"] as? String ?: return@mapNotNull null,
                        name = map["name"] as? String ?: "",
                        isConnected = map["isConnected"] as? Boolean ?: false,
                        isPlayingAudio = map["isPlayingAudio"] as? Boolean ?: false,
                        isLocked = map["isLocked"] as? Boolean ?: false
                    )
                } ?: emptyList()
                SyncMessage.StateUpdate(
                    deviceName = payload["deviceName"] as? String ?: "WH-1000XM5",
                    firmwareVersion = payload["firmwareVersion"] as? String ?: "2.5.1",
                    connectionState = payload["connectionState"] as? String ?: "CONNECTED",
                    batteryLevel = (payload["batteryLevel"] as? Number)?.toInt() ?: 0,
                    isCharging = payload["isCharging"] as? Boolean ?: false,
                    codec = payload["codec"] as? String ?: "UNKNOWN",
                    ambientSoundMode = payload["ambientSoundMode"] as? String ?: AmbientSoundMode.NOISE_CANCELING.name,
                    ambientSoundLevel = (payload["ambientSoundLevel"] as? Number)?.toInt() ?: 12,
                    focusOnVoice = payload["focusOnVoice"] as? Boolean ?: false,
                    eqPreset = payload["eqPreset"] as? String ?: EqPreset.MANUAL.name,
                    eqBands = (payload["eqBands"] as? List<*>)?.mapNotNull { (it as? Number)?.toInt() }
                        ?: listOf(0, 0, 0, 0, 0),
                    clearBass = (payload["clearBass"] as? Number)?.toInt() ?: 0,
                    dseeExtreme = payload["dseeExtreme"] as? Boolean ?: false,
                    speakToChatEnabled = payload["speakToChatEnabled"] as? Boolean ?: false,
                    speakToChatSensitivity = payload["speakToChatSensitivity"] as? String
                        ?: SpeakToChatSensitivity.AUTO.name,
                    speakToChatDuration = payload["speakToChatDuration"] as? String
                        ?: SpeakToChatDuration.STANDARD_15S.name,
                    connectionQualityMode = payload["connectionQualityMode"] as? String
                        ?: ConnectionQualityMode.SOUND_QUALITY.name,
                    multipointEnabled = payload["multipointEnabled"] as? Boolean ?: false,
                    controlHolder = parseHolder(payload["controlHolder"] as? String),
                    connectedDevices = devices,
                    timestampMs = ts
                )
            }

            TYPE_COMMAND -> {
                val action = payload["action"] as? String ?: return null
                val nestedParams = payload["params"] as? Map<String, Any?>
                val resolvedParams = nestedParams ?: payload.filterKeys { it != "action" }
                SyncMessage.Command(
                    action = action,
                    params = resolvedParams,
                    timestampMs = ts
                )
            }

            TYPE_NOTIFICATION -> SyncMessage.Notification(
                app = payload["app"] as? String ?: "",
                sender = payload["sender"] as? String ?: "",
                text = payload["text"] as? String ?: "",
                speak = payload["speak"] as? Boolean ?: (payload["speakOnPc"] as? Boolean ?: true),
                timestampMs = ts
            )

            TYPE_CONTROL_HANDOFF -> {
                val targetStr = payload["target"] as? String ?: return null
                SyncMessage.ControlHandoff(
                    target = parseHolder(targetStr),
                    action = payload["action"] as? String ?: "request",
                    reason = payload["reason"] as? String ?: "",
                    timestampMs = ts
                )
            }

            TYPE_SESSION_SYNC -> {
                val device = parseHolder((payload["device"] ?: payload["source"]) as? String)
                val sessionsList = payload["sessions"] as? List<*> ?: emptyList<Any?>()
                SyncMessage.SessionSync(
                    device = device,
                    sessionsJsonArray = SimpleJson.stringify(sessionsList),
                    timestampMs = ts
                )
            }

            else -> null
        }
    }

    private fun parseHolder(raw: String?): ControlHolder =
        if (raw.equals("PC", ignoreCase = true)) ControlHolder.PC else ControlHolder.PHONE

    private fun quote(value: String): String = SimpleJson.quote(value)
}

/**
 * Minimal RFC-8259 JSON parser & serializer with zero Android/external dependencies.
 */
internal object SimpleJson {

    fun quote(s: String): String = buildString(s.length + 2) {
        append('"')
        for (ch in s) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) {
                    append("\\u%04x".format(ch.code))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    fun stringify(value: Any?): String = when (value) {
        null -> "null"
        is Boolean, is Number -> value.toString()
        is String -> quote(value)
        is List<*> -> value.joinToString(prefix = "[", postfix = "]") { stringify(it) }
        is Map<*, *> -> value.entries.joinToString(prefix = "{", postfix = "}") { (k, v) ->
            "${quote(k.toString())}:${stringify(v)}"
        }
        else -> quote(value.toString())
    }

    fun parse(json: String): Any? = Parser(json).parseValue()

    private class Parser(private val src: String) {
        private var pos = 0

        fun parseValue(): Any? {
            skipWs()
            if (pos >= src.length) throw IllegalArgumentException("Unexpected end of JSON")
            return when (val ch = src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> expectLiteral("true", true)
                'f' -> expectLiteral("false", false)
                'n' -> expectLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected char '$ch' at $pos")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // '{'
            skipWs()
            val map = linkedMapOf<String, Any?>()
            if (peek() == '}') {
                pos++
                return map
            }
            while (true) {
                skipWs()
                val key = parseString()
                skipWs()
                if (peek() != ':') throw IllegalArgumentException("Expected ':' at $pos")
                pos++
                map[key] = parseValue()
                skipWs()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            pos++ // '['
            skipWs()
            val list = mutableListOf<Any?>()
            if (peek() == ']') {
                pos++
                return list
            }
            while (true) {
                list += parseValue()
                skipWs()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
                }
            }
        }

        private fun parseString(): String {
            if (peek() != '"') throw IllegalArgumentException("Expected '\"' at $pos")
            pos++
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) throw IllegalArgumentException("Unterminated escape")
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) throw IllegalArgumentException("Bad unicode escape")
                                val hex = src.substring(pos, pos + 4)
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (peek() == '-') pos++
            while (pos < src.length && src[pos] in '0'..'9') pos++
            var isFloat = false
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos++
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            val token = src.substring(start, pos)
            return if (isFloat) token.toDouble() else token.toLong()
        }

        private fun expectLiteral(word: String, result: Any?): Any? {
            if (!src.startsWith(word, pos)) throw IllegalArgumentException("Expected $word at $pos")
            pos += word.length
            return result
        }

        private fun skipWs() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        private fun peek(): Char = if (pos < src.length) src[pos] else '\u0000'
    }
}
