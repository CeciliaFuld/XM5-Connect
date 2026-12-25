package com.xm5.connect.rules

import com.xm5.connect.data.SceneRuleEntity

/**
 * Self-contained pure Kotlin JSON serializer/parser for [SceneRuleEntity] lists.
 * Works identically on Android runtime and local JVM unit tests without depending on
 * stubbed Android `org.json` classes.
 */
internal object RuleJsonCodec {

    private const val SCHEMA_VERSION = 1

    fun encodeRules(rules: List<SceneRuleEntity>): String {
        val sb = StringBuilder()
        sb.append("{\n")
        sb.append("  \"version\": ").append(SCHEMA_VERSION).append(",\n")
        sb.append("  \"rules\": [\n")
        rules.forEachIndexed { index, rule ->
            sb.append("    {\n")
            appendField(sb, "id", rule.id, trailingComma = true)
            appendField(sb, "title", rule.title, trailingComma = true)
            appendField(sb, "category", rule.category, trailingComma = true)
            appendField(sb, "triggerType", rule.triggerType, trailingComma = true)
            appendField(sb, "triggerValue", rule.triggerValue, trailingComma = true)
            appendField(sb, "triggerSummary", rule.triggerSummary, trailingComma = true)
            appendField(sb, "actionSummary", rule.actionSummary, trailingComma = true)
            appendField(sb, "targetAmbientMode", rule.targetAmbientMode, trailingComma = true)
            appendNumberField(sb, "targetAmbientLevel", rule.targetAmbientLevel, trailingComma = true)
            appendBoolField(sb, "targetFocusOnVoice", rule.targetFocusOnVoice, trailingComma = true)
            appendField(sb, "targetEqPreset", rule.targetEqPreset, trailingComma = true)
            appendNullableBoolField(sb, "enableSpeakToChat", rule.enableSpeakToChat, trailingComma = true)
            appendBoolField(sb, "autoPlayMedia", rule.autoPlayMedia, trailingComma = true)
            appendNullableStringField(sb, "targetPackageName", rule.targetPackageName, trailingComma = true)
            appendBoolField(sb, "enabled", rule.enabled, trailingComma = true)
            appendNumberField(sb, "priority", rule.priority, trailingComma = false)
            sb.append("    }")
            if (index < rules.lastIndex) sb.append(',')
            sb.append('\n')
        }
        sb.append("  ]\n")
        sb.append("}")
        return sb.toString()
    }

    fun decodeRules(json: String): List<SceneRuleEntity>? {
        return runCatching {
            val parsed = JsonParser(json).parseRoot()
            val array = when (parsed) {
                is Map<*, *> -> parsed["rules"] as? List<*>
                is List<*> -> parsed
                else -> null
            } ?: return null

            val result = mutableListOf<SceneRuleEntity>()
            for (item in array) {
                val obj = item as? Map<*, *> ?: return null
                val id = (obj["id"] as? String)?.takeIf { it.isNotBlank() } ?: return null
                val title = (obj["title"] as? String)?.takeIf { it.isNotBlank() } ?: return null
                val category = (obj["category"] as? String) ?: "SCENE"
                val triggerType = (obj["triggerType"] as? String) ?: "SCENE"
                val triggerValue = (obj["triggerValue"] as? String) ?: id
                val triggerSummary = (obj["triggerSummary"] as? String) ?: ""
                val actionSummary = (obj["actionSummary"] as? String) ?: ""
                val targetAmbientMode = (obj["targetAmbientMode"] as? String) ?: "NOISE_CANCELING"
                val targetAmbientLevel = ((obj["targetAmbientLevel"] as? Number)?.toInt() ?: 0).coerceIn(0, 20)
                val targetFocusOnVoice = (obj["targetFocusOnVoice"] as? Boolean) ?: false
                val targetEqPreset = (obj["targetEqPreset"] as? String) ?: "MANUAL"
                val enableSpeakToChat = obj["enableSpeakToChat"] as? Boolean
                val autoPlayMedia = (obj["autoPlayMedia"] as? Boolean) ?: false
                val targetPackageName = obj["targetPackageName"] as? String
                val enabled = (obj["enabled"] as? Boolean) ?: true
                val priority = (obj["priority"] as? Number)?.toInt() ?: 10

                result.add(
                    SceneRuleEntity(
                        id = id,
                        title = title,
                        category = category,
                        triggerType = triggerType,
                        triggerValue = triggerValue,
                        triggerSummary = triggerSummary,
                        actionSummary = actionSummary,
                        targetAmbientMode = targetAmbientMode,
                        targetAmbientLevel = targetAmbientLevel,
                        targetFocusOnVoice = targetFocusOnVoice,
                        targetEqPreset = targetEqPreset,
                        enableSpeakToChat = enableSpeakToChat,
                        autoPlayMedia = autoPlayMedia,
                        targetPackageName = targetPackageName,
                        enabled = enabled,
                        priority = priority
                    )
                )
            }
            if (result.isEmpty()) null else result
        }.getOrNull()
    }

    private fun appendField(sb: StringBuilder, key: String, value: String, trailingComma: Boolean) {
        sb.append("      ").append(quote(key)).append(": ").append(quote(value))
        if (trailingComma) sb.append(',')
        sb.append('\n')
    }

    private fun appendNullableStringField(sb: StringBuilder, key: String, value: String?, trailingComma: Boolean) {
        sb.append("      ").append(quote(key)).append(": ")
        if (value == null) sb.append("null") else sb.append(quote(value))
        if (trailingComma) sb.append(',')
        sb.append('\n')
    }

    private fun appendNumberField(sb: StringBuilder, key: String, value: Int, trailingComma: Boolean) {
        sb.append("      ").append(quote(key)).append(": ").append(value)
        if (trailingComma) sb.append(',')
        sb.append('\n')
    }

    private fun appendBoolField(sb: StringBuilder, key: String, value: Boolean, trailingComma: Boolean) {
        sb.append("      ").append(quote(key)).append(": ").append(value)
        if (trailingComma) sb.append(',')
        sb.append('\n')
    }

    private fun appendNullableBoolField(sb: StringBuilder, key: String, value: Boolean?, trailingComma: Boolean) {
        sb.append("      ").append(quote(key)).append(": ").append(value?.toString() ?: "null")
        if (trailingComma) sb.append(',')
        sb.append('\n')
    }

    private fun quote(text: String): String {
        val out = StringBuilder(text.length + 2)
        out.append('"')
        for (ch in text) {
            when (ch) {
                '\\' -> out.append("\\\\")
                '"' -> out.append("\\\"")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> {
                    if (ch.code < 0x20) {
                        out.append("\\u%04x".format(ch.code))
                    } else {
                        out.append(ch)
                    }
                }
            }
        }
        out.append('"')
        return out.toString()
    }

    private class JsonParser(private val src: String) {
        private var pos = 0

        fun parseRoot(): Any? {
            skipWhitespace()
            val value = parseValue()
            skipWhitespace()
            if (pos != src.length) error("Trailing characters at $pos")
            return value
        }

        private fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= src.length) error("Unexpected EOF")
            return when (src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> error("Unexpected char '${src[pos]}' at $pos")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            expect('{')
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                expect(':')
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> error("Expected ',' or '}' at $pos")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            expect('[')
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> error("Expected ',' or ']' at $pos")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) error("Unterminated escape")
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
                                if (pos + 4 > src.length) error("Invalid unicode escape")
                                val hex = src.substring(pos, pos + 4)
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> error("Invalid escape '\\$esc'")
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            error("Unterminated string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (peek() == '-') pos++
            while (pos < src.length && src[pos].isDigit()) pos++
            var isFloat = false
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            val token = src.substring(start, pos)
            return if (isFloat) token.toDouble() else token.toLong()
        }

        private fun parseLiteral(literal: String, value: Any?): Any? {
            if (!src.startsWith(literal, pos)) error("Expected '$literal' at $pos")
            pos += literal.length
            return value
        }

        private fun expect(expected: Char) {
            if (pos >= src.length || src[pos] != expected) {
                error("Expected '$expected' at $pos")
            }
            pos++
        }

        private fun peek(): Char? = if (pos < src.length) src[pos] else null

        private fun skipWhitespace() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }
    }
}
