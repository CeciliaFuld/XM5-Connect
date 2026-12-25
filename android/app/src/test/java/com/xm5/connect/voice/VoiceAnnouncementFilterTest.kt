package com.xm5.connect.voice

import com.xm5.connect.capsule.CapsuleConfig
import com.xm5.connect.capsule.CapsuleMode
import com.xm5.connect.capsule.CapsuleUiMode
import com.xm5.connect.capsule.NativeLiveCapsuleManager
import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.HeadphoneState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class VoiceAnnouncementFilterTest {

    private lateinit var filter: VoiceAnnouncementFilter

    private val enabledConfig = VoiceConfig(
        enabled = true,
        blockGroupChats = true,
        coalesceWindowSeconds = 5,
        maxChars = 40
    )

    @Before
    fun setUp() {
        filter = VoiceAnnouncementFilter()
    }

    @Test
    fun presetChangesOnlySpeechAndMusicSettings() {
        val active = VoiceConfig(enabled = true, allowedGroups = setOf("group"), chimeVolume = 5)
        val saved = VoiceConfig(preferredEnginePackage = GOOGLE_TTS, preferredVoiceName = "local",
            speechRate = 1.2f, pitch = 0.9f, speechBoostDb = 4, pauseMusic = true)
        val applied = VoicePreset(saved).applyTo(active)
        assertEquals(saved.copy(enabled = true, allowedGroups = active.allowedGroups, chimeVolume = 5), applied)
        assertEquals(active, VoicePreset(active).applyTo(applied))
    }

    @Test
    fun repeatedPrivateMessagesKeepTheTextWithoutTheUnreadCounter() {
        val cfg = enabledConfig.copy(coalesceWindowSeconds = 0)
        for (app in listOf(VoiceConfig.PKG_WECHAT, VoiceConfig.PKG_QQ)) {
            val dm = IncomingNotification(app, "小林", "[2条] 我在楼下")
            assertFalse(filter.isGroupChat(dm))
            val accepted = filter.evaluate(dm, cfg) as FilterResult.Accepted
            assertEquals("我在楼下", accepted.body)
            assertFalse(filter.isGroupChat(dm.copy(text = "【5条】12:30见")))
            assertTrue(filter.isGroupChat(dm.copy(text = "[2条] 小陈: 明天见")))
            assertTrue(filter.isGroupChat(dm.copy(text = "[3条] Nick 2：明天见")))
            assertTrue(filter.isGroupChat(dm.copy(isGroupConversation = true)))
            assertTrue(filter.isGroupChat(dm.copy(title = "同学群")))
            assertTrue(filter.evaluate(dm.copy(text = "[3条]"), cfg) is FilterResult.Rejected)
        }
    }

    @Test
    fun `rejects all messages when feature is disabled`() {
        val result = filter.evaluate(
            IncomingNotification(
                packageName = VoiceConfig.PKG_WECHAT,
                title = "张三",
                text = "你好",
                timestampMs = 1_000L
            ),
            enabledConfig.copy(enabled = false)
        )

        assertTrue(result is FilterResult.Rejected)
        assertEquals(RejectionReason.DISABLED, (result as FilterResult.Rejected).reason)
    }

    @Test
    fun `enforces package allowlist and rejects unapproved packages`() {
        val allowed = filter.evaluate(
            IncomingNotification(
                packageName = VoiceConfig.PKG_WECHAT,
                title = "林晓",
                text = "晚上一起吃火锅吗",
                timestampMs = 1_000L
            ),
            enabledConfig
        )
        assertTrue(allowed is FilterResult.Accepted)

        val blocked = filter.evaluate(
            IncomingNotification(
                packageName = "com.random.promo.app",
                title = "促销通知",
                text = "限时折扣",
                timestampMs = 2_000L
            ),
            enabledConfig
        )
        assertTrue(blocked is FilterResult.Rejected)
        assertEquals(RejectionReason.PACKAGE_NOT_ALLOWED, (blocked as FilterResult.Rejected).reason)
    }

    @Test
    fun `enforces sender blocklist case-insensitively`() {
        val config = enabledConfig.copy(blockedSenders = setOf("广告机器人", "BotUser"))
        val result = filter.evaluate(
            IncomingNotification(
                packageName = VoiceConfig.PKG_QQ,
                title = "botuser",
                text = "推送一条测试广告",
                timestampMs = 1_000L
            ),
            config
        )
        assertTrue(result is FilterResult.Rejected)
        assertEquals(RejectionReason.SENDER_BLOCKED, (result as FilterResult.Rejected).reason)
    }

    @Test
    fun `blocks group chats via flag, conversation title, Chinese group patterns, and count prefix`() {
        val groupCases = listOf(
            // Android EXTRA_IS_GROUP_CONVERSATION
            IncomingNotification(
                packageName = VoiceConfig.PKG_WECHAT,
                title = "开发小组",
                text = "今天下午三点评审",
                isGroupConversation = true,
                timestampMs = 1_000L
            ),
            // WeChat [N条] prefix
            IncomingNotification(
                packageName = VoiceConfig.PKG_WECHAT,
                title = "周末活动",
                text = "[3条] 李四: 我已经到地铁站了",
                timestampMs = 2_000L
            ),
            // Group keyword in title
            IncomingNotification(
                packageName = VoiceConfig.PKG_DINGTALK,
                title = "Android研发群",
                text = "新版本打包完成",
                timestampMs = 3_000L
            ),
            // Group member count suffix
            IncomingNotification(
                packageName = VoiceConfig.PKG_QQ,
                title = "羽毛球约球(16)",
                text = "明晚八点老地方",
                timestampMs = 4_000L
            ),
            // Multi-member sender colon prefix different from title
            IncomingNotification(
                packageName = VoiceConfig.PKG_FEISHU,
                title = "XM5项目组",
                text = "王五：协议测试全绿了",
                timestampMs = 5_000L
            ),
            // Distinct conversationTitle
            IncomingNotification(
                packageName = VoiceConfig.PKG_WECHAT,
                title = "小明",
                text = "收到",
                conversationTitle = "家庭频道",
                timestampMs = 6_000L
            )
        )

        for (notification in groupCases) {
            assertTrue("Expected group chat: $notification", filter.isGroupChat(notification))
            val result = filter.evaluate(notification, enabledConfig)
            assertTrue(result is FilterResult.Rejected)
            assertEquals(RejectionReason.GROUP_CHAT_BLOCKED, (result as FilterResult.Rejected).reason)
        }
    }

    @Test
    fun `does not false-positive direct messages containing times or URLs`() {
        val dmWithTime = IncomingNotification(
            packageName = VoiceConfig.PKG_WECHAT,
            title = "陈明",
            text = "明天10:30开会别忘了",
            timestampMs = 1_000L
        )
        val dmWithUrl = IncomingNotification(
            packageName = VoiceConfig.PKG_FEISHU,
            title = "产品经理",
            text = "https://example.com/spec 请看一下文档",
            timestampMs = 10_000L
        )
        val smsVerification = IncomingNotification(
            packageName = VoiceConfig.PKG_SMS,
            title = "10690001",
            text = "验证码：482910，五分钟内有效",
            timestampMs = 20_000L
        )

        assertFalse(filter.isGroupChat(dmWithTime))
        assertFalse(filter.isGroupChat(dmWithUrl))
        assertFalse(filter.isGroupChat(smsVerification))

        assertTrue(filter.evaluate(dmWithTime, enabledConfig) is FilterResult.Accepted)
        assertTrue(filter.evaluate(dmWithUrl, enabledConfig) is FilterResult.Accepted)
        assertTrue(filter.evaluate(smsVerification, enabledConfig) is FilterResult.Accepted)
    }

    @Test
    fun `allows group chat messages when blockGroupChats is disabled`() {
        val result = filter.evaluate(
            IncomingNotification(
                packageName = VoiceConfig.PKG_WECHAT,
                title = "技术交流群",
                text = "[2条] 张三: 大家好",
                isGroupConversation = true,
                timestampMs = 1_000L
            ),
            enabledConfig.copy(blockGroupChats = false)
        )
        assertTrue(result is FilterResult.Accepted)
    }

    @Test
    fun `coalesces burst messages from same sender within window and accepts after window`() {
        val first = filter.evaluate(
            IncomingNotification(
                packageName = VoiceConfig.PKG_WECHAT,
                title = "小红",
                text = "在吗",
                timestampMs = 10_000L
            ),
            enabledConfig
        )
        assertTrue(first is FilterResult.Accepted)

        // 2 seconds later (< 5s window) -> coalesced
        val second = filter.evaluate(
            IncomingNotification(
                packageName = VoiceConfig.PKG_WECHAT,
                title = "小红",
                text = "在吗在吗",
                timestampMs = 12_000L
            ),
            enabledConfig
        )
        assertTrue(second is FilterResult.Rejected)
        assertEquals(RejectionReason.COALESCED_BURST, (second as FilterResult.Rejected).reason)

        // Different sender during same window -> accepted!
        val otherSender = filter.evaluate(
            IncomingNotification(
                packageName = VoiceConfig.PKG_WECHAT,
                title = "小刚",
                text = "文档已发",
                timestampMs = 13_000L
            ),
            enabledConfig
        )
        assertTrue(otherSender is FilterResult.Accepted)

        // 6 seconds after last burst (12_000 + 6_000 = 18_000) -> accepted again!
        val afterWindow = filter.evaluate(
            IncomingNotification(
                packageName = VoiceConfig.PKG_WECHAT,
                title = "小红",
                text = "好的明天聊",
                timestampMs = 18_000L
            ),
            enabledConfig
        )
        assertTrue(afterWindow is FilterResult.Accepted)
    }

    @Test
    fun `truncates long message cleanly within maxChars and formats canonical Chinese sentence`() {
        val longBody = "这是一段非常长的测试通知内容用来验证文本截断逻辑是否会在超过字符上限时加上省略号并且不超过设定的最大长度限制"
        val result = filter.evaluate(
            IncomingNotification(
                packageName = VoiceConfig.PKG_WECHAT,
                title = "王芳",
                text = longBody,
                timestampMs = 1_000L
            ),
            enabledConfig.copy(maxChars = 20)
        )

        assertTrue(result is FilterResult.Accepted)
        val accepted = result as FilterResult.Accepted
        assertTrue(accepted.body.length <= 20)
        assertTrue(accepted.body.endsWith("…"))
        assertEquals("来自微信，王芳说：${accepted.body}", accepted.announcementText)
    }

    @Test
    fun `formats announcement correctly with and without sender`() {
        assertEquals(
            "来自微信，张三说：你好世界",
            filter.formatAnnouncement("微信", "张三", "你好世界")
        )
        assertEquals(
            "来自短信的消息：您的快递已到达",
            filter.formatAnnouncement("短信", "   ", "您的快递已到达")
        )
    }

    @Test
    fun `exposes all curated SoundCueStyle options and Chinese app presets`() {
        assertEquals(4, SoundCueStyle.entries.size)
        assertEquals("柔和提示音", SoundCueStyle.SOFT_CHIME.displayName)
        assertEquals("清脆双响", SoundCueStyle.DOUBLE_PING.displayName)
        assertEquals("索尼风格滴声", SoundCueStyle.SONY_BEEP.displayName)
        assertEquals("无提示音", SoundCueStyle.NONE.displayName)
        assertEquals(SoundCueStyle.SOFT_CHIME, VoiceConfig().cueStyle)

        val presetPackages = VoiceConfig.APP_PRESETS.map { it.packageName }.toSet()
        assertTrue(VoiceConfig.PKG_WECHAT in presetPackages)
        assertTrue(VoiceConfig.PKG_QQ in presetPackages)
        assertTrue(VoiceConfig.PKG_DINGTALK in presetPackages)
        assertTrue(VoiceConfig.PKG_FEISHU in presetPackages)
        assertTrue(VoiceConfig.PKG_WEWORK in presetPackages)
        assertTrue(VoiceConfig.PKG_SMS in presetPackages)
        assertTrue(VoiceConfig.PKG_XIAOHONGSHU in presetPackages)
        assertTrue(VoiceConfig.PKG_BILIBILI in presetPackages)
        assertEquals("企业微信", VoiceConfig.appDisplayName(VoiceConfig.PKG_WEWORK))
        assertEquals("小红书", VoiceConfig.appDisplayName(VoiceConfig.PKG_XIAOHONGSHU))
        assertEquals("哔哩哔哩", VoiceConfig.appDisplayName(VoiceConfig.PKG_BILIBILI))
    }

    @Test
    fun `toggles per-app package whitelist cleanly via VoiceAnnouncerManager`() {
        VoiceAnnouncerManager.setConfig(enabledConfig)

        // Initially Xiaohongshu is not in default allowlist
        val beforeToggle = filter.evaluate(
            IncomingNotification(
                packageName = VoiceConfig.PKG_XIAOHONGSHU,
                title = "数码博主",
                text = "回复了你的评论",
                timestampMs = 1_000L
            ),
            VoiceAnnouncerManager.config.value
        )
        assertTrue(beforeToggle is FilterResult.Rejected)
        assertEquals(RejectionReason.PACKAGE_NOT_ALLOWED, (beforeToggle as FilterResult.Rejected).reason)

        // Enable Xiaohongshu -> accepted with Chinese display name
        VoiceAnnouncerManager.toggleAllowedPackage(VoiceConfig.PKG_XIAOHONGSHU, true)
        assertTrue(VoiceConfig.PKG_XIAOHONGSHU in VoiceAnnouncerManager.config.value.allowedPackages)

        val afterEnable = filter.evaluate(
            IncomingNotification(
                packageName = VoiceConfig.PKG_XIAOHONGSHU,
                title = "数码博主",
                text = "回复了你的评论",
                timestampMs = 2_000L
            ),
            VoiceAnnouncerManager.config.value
        )
        assertTrue(afterEnable is FilterResult.Accepted)
        assertEquals("来自小红书，数码博主说：回复了你的评论", (afterEnable as FilterResult.Accepted).announcementText)

        // Disable WeChat -> rejected
        VoiceAnnouncerManager.toggleAllowedPackage(VoiceConfig.PKG_WECHAT, false)
        assertFalse(VoiceConfig.PKG_WECHAT in VoiceAnnouncerManager.config.value.allowedPackages)

        // Switching cue style to NONE disables pre-speech chime
        VoiceAnnouncerManager.setCueStyle(SoundCueStyle.SONY_BEEP, preview = false)
        assertEquals(SoundCueStyle.SONY_BEEP, VoiceAnnouncerManager.config.value.cueStyle)
        assertTrue(VoiceAnnouncerManager.config.value.customChimeBeforeSpeech)

        VoiceAnnouncerManager.setCueStyle(SoundCueStyle.NONE, preview = false)
        assertEquals(SoundCueStyle.NONE, VoiceAnnouncerManager.config.value.cueStyle)
        assertFalse(VoiceAnnouncerManager.config.value.customChimeBeforeSpeech)
    }

    @Test
    fun `sorts Chinese offline high-quality TTS voices first and formats friendly labels`() {
        val voices = listOf(
            TtsVoiceOption("en-us-x-sfg-local", "English", "en-US", isNetwork = false, quality = 400),
            TtsVoiceOption("cmn-cn-x-ccc-network", "NetHigh", "zh-CN", isNetwork = true, quality = 500),
            TtsVoiceOption("cmn-cn-x-ccd-local", "LocalMid", "zh-CN", isNetwork = false, quality = 300),
            TtsVoiceOption("cmn-cn-x-cce-local", "LocalHigh", "cmn-CN", isNetwork = false, quality = 400)
        )
        val sorted = VoiceConfig.sortAndFilterVoices(voices)
        assertEquals(3, sorted.size)
        assertEquals("cmn-cn-x-cce-local", sorted[0].name)
        assertEquals("cmn-cn-x-ccd-local", sorted[1].name)
        assertEquals("cmn-cn-x-ccc-network", sorted[2].name)

        val label = VoiceConfig.formatVoiceLabel("cmn-cn-x-cce-local", "zh-CN", isNetwork = false, quality = 400)
        assertTrue(label.contains("普通话"))
        assertTrue(label.contains("离线"))
        assertTrue(label.contains("高音质"))
        assertEquals("", VoiceConfig().preferredEnginePackage)
        assertEquals("", VoiceConfig().preferredVoiceName)
    }

    @Test
    fun `native live capsule defaults to NATIVE_LIVE_UPDATE and keeps short critical text within 7 chars`() {
        assertEquals(CapsuleMode.NATIVE_LIVE_UPDATE, CapsuleConfig().capsuleMode)

        val cases = listOf(
            HeadphoneState(batteryLevel = 87, ambientSoundMode = AmbientSoundMode.NOISE_CANCELING) to CapsuleUiMode.COMPACT_STATUS,
            HeadphoneState(batteryLevel = 100, ambientSoundMode = AmbientSoundMode.AMBIENT_SOUND) to CapsuleUiMode.COMPACT_STATUS,
            HeadphoneState(batteryLevel = 5, ambientSoundMode = AmbientSoundMode.OFF) to CapsuleUiMode.COMPACT_STATUS,
            HeadphoneState(batteryLevel = 87, ambientSoundMode = AmbientSoundMode.NOISE_CANCELING) to CapsuleUiMode.CONNECTION_POPUP,
            HeadphoneState(batteryLevel = 87, ambientSoundMode = AmbientSoundMode.NOISE_CANCELING) to CapsuleUiMode.VOICE_READING
        )

        for ((state, mode) in cases) {
            val chip = NativeLiveCapsuleManager.formatShortCriticalText(state, mode)
            assertTrue("Expected chip <= 7 chars, got '$chip'", chip.length in 1..7)
        }
        assertEquals("降噪 87%", NativeLiveCapsuleManager.formatShortCriticalText(
            HeadphoneState(batteryLevel = 87, ambientSoundMode = AmbientSoundMode.NOISE_CANCELING),
            CapsuleUiMode.COMPACT_STATUS
        ))
        assertEquals("环境100%", NativeLiveCapsuleManager.formatShortCriticalText(
            HeadphoneState(batteryLevel = 100, ambientSoundMode = AmbientSoundMode.AMBIENT_SOUND),
            CapsuleUiMode.COMPACT_STATUS
        ))
        assertEquals("播报中", NativeLiveCapsuleManager.formatShortCriticalText(
            HeadphoneState(batteryLevel = 87, ambientSoundMode = AmbientSoundMode.NOISE_CANCELING),
            CapsuleUiMode.VOICE_READING
        ))
    }

    @Test
    fun `synthesizes Bluetooth-safe chime PCM with silent pre-roll, audible peak, and post-roll`() {
        assertEquals(0, VoiceChimeSynthesizer.generateNotificationChimePcm(SoundCueStyle.NONE).size)

        val preRollSamples = (VoiceChimeSynthesizer.SAMPLE_RATE * VoiceChimeSynthesizer.PRE_ROLL_MS) / 1000
        val postRollSamples = (VoiceChimeSynthesizer.SAMPLE_RATE * VoiceChimeSynthesizer.POST_ROLL_MS) / 1000

        for (style in listOf(SoundCueStyle.SOFT_CHIME, SoundCueStyle.DOUBLE_PING, SoundCueStyle.SONY_BEEP)) {
            val pcm = VoiceChimeSynthesizer.generateNotificationChimePcm(style)
            val toneSamples = pcm.size - preRollSamples - postRollSamples
            if (style == SoundCueStyle.SOFT_CHIME) {
                assertEquals(VoiceChimeSynthesizer.SAMPLE_RATE * 210 / 1000, toneSamples)
                val first5ms = pcm.drop(preRollSamples).take(VoiceChimeSynthesizer.SAMPLE_RATE / 200)
                assertTrue(first5ms.maxOf { kotlin.math.abs(it.toInt()) } < 4500)
            } else {
                assertTrue("Expected tone >= 350ms for $style", toneSamples >= (VoiceChimeSynthesizer.SAMPLE_RATE * 350) / 1000)
            }

            // Verify 140ms silent pre-roll
            for (i in 0 until preRollSamples) {
                assertEquals("Expected silent pre-roll at $i for $style", 0.toShort(), pcm[i])
            }

            // Verify strong audible peak (> 0.5 normalized) in tone section
            var maxAbs = 0
            for (i in preRollSamples until (pcm.size - postRollSamples)) {
                val v = kotlin.math.abs(pcm[i].toInt())
                if (v > maxAbs) maxAbs = v
            }
            val normalizedPeak = maxAbs.toDouble() / Short.MAX_VALUE.toDouble()
            assertTrue("Expected audible peak > 0.5 for $style, got $normalizedPeak", normalizedPeak > 0.5)

            val playbackPeak = normalizedPeak * VoiceConfig().chimeVolume / 100
            assertTrue("Default cue gain must stay gentle", playbackPeak in 0.04..0.11)

            // Verify 180ms silent post-roll
            for (i in (pcm.size - postRollSamples) until pcm.size) {
                assertEquals("Expected silent post-roll at $i for $style", 0.toShort(), pcm[i])
            }
        }
    }
}
