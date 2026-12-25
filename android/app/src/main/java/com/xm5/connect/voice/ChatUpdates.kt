package com.xm5.connect.voice

enum class CodeReading(val label: String) {
    NOTICE("仅提示收到验证码"), SKIP("完全跳过"), FULL("完整朗读")
}

internal data class ChatLine(val text: String, val sender: String, val time: Long)

internal class ChatUpdates {
    private val latest = object : LinkedHashMap<String, Pair<Long, Int>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, Int>>) = size > 100
    }

    // Notifications often contain the entire conversation again. Count messages with
    // identical timestamps to preserve two genuine copies of the same short reply.
    fun fresh(conversation: String, lines: List<ChatLine>): List<ChatLine> {
        val previous = latest[conversation]
        val ordered = lines.sortedBy { it.time }
        val time = ordered.lastOrNull()?.time ?: return emptyList()
        val count = ordered.count { it.time == time }
        if (previous == null || time > previous.first || time == previous.first && count > previous.second)
            latest[conversation] = time to count
        if (previous == null) return ordered
        var equal = 0
        return ordered.filter { it.time > previous.first || it.time == previous.first && ++equal > previous.second }
    }
}

internal fun groupKey(pkg: String, shortcut: String?, name: String) =
    if (shortcut.isNullOrBlank()) "$pkg/name/$name" else "$pkg/id/$shortcut"

internal fun spokenBody(title: String, text: String, body: String, mode: CodeReading): String? {
    val sensitive = listOf("验证码", "校验码", "动态码", "动态口令", "verification code", "one-time code", "OTP")
        .any { text.contains(it, true) || title.contains(it, true) }
    if (!sensitive || mode == CodeReading.FULL) return body
    return if (mode == CodeReading.NOTICE) "收到一条验证码消息" else null
}


// QQ updates the unread counter in the notification title on each arrival.
// Preserve real nickname suffixes such as (16) and do not change other apps.
private val qqCount = Regex("""\s*[(（]\s*\d+\+?\s*条(?:新)?消息\s*[)）]\s*$""")

internal fun conversationName(pkg: String, name: String): String =
    if (pkg == VoiceConfig.PKG_QQ) name.replaceFirst(qqCount, "").trimEnd() else name
