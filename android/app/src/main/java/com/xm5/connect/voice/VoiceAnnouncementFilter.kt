package com.xm5.connect.voice

/**
 * Platform-independent notification snapshot fed into [VoiceAnnouncementFilter].
 */
data class IncomingNotification(
    val packageName: String,
    val title: String,
    val text: String,
    val appName: String? = null,
    val conversationTitle: String? = null,
    val isGroupConversation: Boolean = false,
    val timestampMs: Long = 0L
)

/**
 * Reason why an incoming notification was filtered out from voice announcement.
 */
enum class RejectionReason {
    DISABLED,
    PACKAGE_NOT_ALLOWED,
    EMPTY_CONTENT,
    SENDER_BLOCKED,
    GROUP_CHAT_BLOCKED,
    COALESCED_BURST
}

/**
 * Result of evaluating an [IncomingNotification] against [VoiceConfig].
 */
sealed interface FilterResult {
    data class Accepted(
        val announcementText: String,
        val appDisplayName: String,
        val sender: String,
        val body: String,
        val coalescedCount: Int = 1
    ) : FilterResult

    data class Rejected(
        val reason: RejectionReason,
        val detail: String
    ) : FilterResult
}

/**
 * Pure Kotlin notification filter, group-chat detector, burst coalescer,
 * text truncator, and Chinese announcement formatter.
 */
class VoiceAnnouncementFilter {

    private data class BurstRecord(
        var lastTimestampMs: Long,
        var count: Int
    )

    private val recentBursts = mutableMapOf<String, BurstRecord>()

    fun reset() {
        recentBursts.clear()
    }

    /**
     * Evaluates whether a notification should be spoken and builds its formatted announcement.
     */
    fun evaluate(notification: IncomingNotification, config: VoiceConfig): FilterResult {
        if (!config.enabled) {
            return FilterResult.Rejected(RejectionReason.DISABLED, "语音播报已关闭")
        }

        if (notification.packageName !in config.allowedPackages) {
            return FilterResult.Rejected(
                RejectionReason.PACKAGE_NOT_ALLOWED,
                "应用 ${notification.packageName} 不在播报白名单中"
            )
        }

        val sender = normalizeWhitespace(notification.title)
        val rawBody = messageBody(notification)
        if (rawBody.isEmpty()) {
            return FilterResult.Rejected(RejectionReason.EMPTY_CONTENT, "通知正文为空")
        }

        if (sender.isNotEmpty() && config.blockedSenders.any { it.equals(sender, ignoreCase = true) }) {
            return FilterResult.Rejected(
                RejectionReason.SENDER_BLOCKED,
                "联系人「$sender」在黑名单中"
            )
        }

        if (config.blockGroupChats && isGroupChat(notification)) {
            return FilterResult.Rejected(
                RejectionReason.GROUP_CHAT_BLOCKED,
                "已屏蔽群聊消息（${sender.ifEmpty { notification.packageName }}）"
            )
        }

        val burstKey = "${notification.packageName}|${sender.lowercase()}"
        val windowMs = config.coalesceWindowSeconds.coerceAtLeast(0) * 1000L
        pruneStaleBursts(notification.timestampMs)

        if (windowMs > 0L) {
            val previous = recentBursts[burstKey]
            if (previous != null) {
                val elapsed = notification.timestampMs - previous.lastTimestampMs
                if (elapsed in 0 until windowMs) {
                    previous.count += 1
                    previous.lastTimestampMs = notification.timestampMs
                    return FilterResult.Rejected(
                        RejectionReason.COALESCED_BURST,
                        "已合并来自「${sender.ifEmpty { "同一联系人" }}」的连续刷屏（第 ${previous.count} 条）"
                    )
                }
            }
        }
        recentBursts[burstKey] = BurstRecord(notification.timestampMs, 1)

        val appDisplay = notification.appName?.takeIf { it.isNotBlank() }
            ?: VoiceConfig.appDisplayName(notification.packageName)
        val truncatedBody = truncateText(rawBody, config.maxChars)
        val formatted = formatAnnouncement(appDisplay, sender, truncatedBody)

        return FilterResult.Accepted(
            announcementText = formatted,
            appDisplayName = appDisplay,
            sender = sender,
            body = truncatedBody,
            coalescedCount = 1
        )
    }

    /**
     * Detects group chats via Android notification flags and common Chinese IM heuristics
     * (WeChat, QQ, DingTalk, Feishu).
     */
    fun isGroupChat(notification: IncomingNotification): Boolean {
        if (notification.isGroupConversation) return true

        val title = normalizeWhitespace(notification.title)
        val text = messageBody(notification)
        val convTitle = normalizeWhitespace(notification.conversationTitle.orEmpty())

        if (convTitle.isNotEmpty() && !convTitle.equals(title, ignoreCase = true)) {
            return true
        }

        if (GROUP_TITLE_KEYWORD_REGEX.containsMatchIn(title) ||
            GROUP_MEMBER_COUNT_SUFFIX_REGEX.containsMatchIn(title)
        ) {
            return true
        }

        if (GROUP_INVITE_SYSTEM_REGEX.containsMatchIn(text)) {
            return true
        }

        // Detect "MemberName: message" inside group notifications without false-triggering URLs, times, or direct labels
        val senderPrefixMatch = if (UNREAD_COUNT.containsMatchIn(notification.text.trimStart()))
            COUNTED_MEMBER_REGEX.find(text) else MULTI_MEMBER_SENDER_PREFIX_REGEX.find(text)
        if (senderPrefixMatch != null) {
            val candidateSender = senderPrefixMatch.groupValues[1].trim()
            val separator = senderPrefixMatch.groupValues[2]
            val afterColon = senderPrefixMatch.groupValues[3].trim()
            val isTimeOrRatio = separator == ":" &&
                candidateSender.lastOrNull()?.isDigit() == true &&
                afterColon.firstOrNull()?.isDigit() == true
            val isUrl = afterColon.startsWith("//")
            val isExcludedLabel = candidateSender.lowercase() in NON_GROUP_PREFIX_LABELS
            val matchesTitle = title.isNotEmpty() && candidateSender.equals(title, ignoreCase = true)
            if (!isTimeOrRatio && !isUrl && !isExcludedLabel && !matchesTitle) {
                return true
            }
        }

        return false
    }

    /**
     * Truncates [text] cleanly so its length never exceeds [maxChars] (appending "…" when clipped).
     */
    fun truncateText(text: String, maxChars: Int): String {
        val cleaned = normalizeWhitespace(text)
        if (maxChars <= 0) return ""
        if (cleaned.length <= maxChars) return cleaned
        if (maxChars == 1) return "…"
        return cleaned.take(maxChars - 1).trimEnd() + "…"
    }

    /**
     * Formats the spoken Chinese sentence in the canonical format:
     * `"来自{app}，{sender}说：{body}"`
     */
    fun formatAnnouncement(appDisplayName: String, sender: String, body: String): String {
        val cleanApp = normalizeWhitespace(appDisplayName).ifEmpty { "通知" }
        val cleanSender = normalizeWhitespace(sender)
        val cleanBody = normalizeWhitespace(body)
        return if (cleanSender.isNotEmpty()) {
            "来自${cleanApp}，${cleanSender}说：${cleanBody}"
        } else {
            "来自${cleanApp}的消息：${cleanBody}"
        }
    }

    private fun pruneStaleBursts(nowMs: Long) {
        if (recentBursts.size <= 32) return
        val cutoff = nowMs - STALE_BURST_TTL_MS
        val iterator = recentBursts.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value.lastTimestampMs < cutoff) {
                iterator.remove()
            }
        }
    }

    private fun messageBody(notification: IncomingNotification): String {
        val body = normalizeWhitespace(notification.text)
        return when (notification.packageName) {
            VoiceConfig.PKG_WECHAT, VoiceConfig.PKG_QQ -> body.replaceFirst(UNREAD_COUNT, "")
            else -> body
        }
    }

    private fun normalizeWhitespace(input: String): String {
        return input.trim().replace(WHITESPACE_REGEX, " ")
    }

    companion object {
        private const val STALE_BURST_TTL_MS = 5 * 60 * 1000L
        private val WHITESPACE_REGEX = Regex("\\s+")

        // e.g. "技术交流群", "产品群聊", "项目讨论组"
        private val GROUP_TITLE_KEYWORD_REGEX = Regex("(群聊|讨论组|群$|群[（(]\\d+[）)])")

        // e.g. "周末爬山(8)", "家庭（5）"
        private val GROUP_MEMBER_COUNT_SUFFIX_REGEX = Regex("[（(]\\d{2,4}[）)]$")

        // The unread count is also present in repeated private messages.
        private val UNREAD_COUNT = Regex("""^(?:[\[【][0-9]+条(?:新消息)?[\]】])\s*""")

        // e.g. "邀请你加入群聊"
        private val GROUP_INVITE_SYSTEM_REGEX = Regex("(加入群聊|移出群聊|群公告)")

        // e.g. "张三: 晚上一起吃饭" or "Alice：收到"
        private val COUNTED_MEMBER_REGEX = Regex("""^([^:：]{1,40})([:：]\s*)(.+)$""")
        private val MULTI_MEMBER_SENDER_PREFIX_REGEX =
            Regex("^([\\u4e00-\\u9fa5A-Za-z_][\\u4e00-\\u9fa5A-Za-z0-9_]{0,11})([:：]\\s*)(.+)$")

        private val NON_GROUP_PREFIX_LABELS = setOf(
            "http", "https", "ftp", "mailto", "tel",
            "验证码", "提醒", "通知", "警告", "提示", "备注", "主题", "标题", "摘要",
            "note", "tip", "warning", "alert", "re", "fwd"
        )
    }
}
