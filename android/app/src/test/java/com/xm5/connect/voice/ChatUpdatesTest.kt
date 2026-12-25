package com.xm5.connect.voice

import org.junit.Assert.*
import org.junit.Test

class ChatUpdatesTest {
    @Test fun qqUnreadCountIsNotPartOfTheSenderOrThreadName() {
        val qq = VoiceConfig.PKG_QQ
        val names = listOf("小林", "小林(2条新消息)", "小林 （3条新消息）", "小林(99+条消息)")
        assertEquals(listOf("小林"), names.map { conversationName(qq, it) }.distinct())
        assertEquals("小林(16)", conversationName(qq, "小林(16)"))
        assertEquals("小陈", conversationName(qq, "小陈(5条新消息)"))
        assertEquals("小林(2条新消息)", conversationName(VoiceConfig.PKG_WECHAT, names[1]))
    }

    @Test fun replayAndRealDuplicatesAreDifferent() {
        val history = ChatUpdates()
        val a = ChatLine("好", "小林", 11)
        val b = a.copy(time = 12)
        assertEquals(listOf(a), history.fresh("微信", listOf(a)))
        assertEquals(listOf(b), history.fresh("微信", listOf(a, b)))
        assertTrue(history.fresh("微信", listOf(a, b)).isEmpty())
        assertEquals(listOf(b), history.fresh("微信", listOf(a, b, b)))
        assertEquals(listOf(a), history.fresh("QQ", listOf(a)))
    }

    @Test fun exactNamesAndIdsAreScopedToOneApp() {
        assertNotEquals(groupKey("wx", null, "同学群"), groupKey("qq", null, "同学群"))
        assertNotEquals(groupKey("wx", null, "同学群"), groupKey("wx", null, "同学群2"))
        assertEquals(groupKey("wx", "a", "同学群"), groupKey("wx", "a", "改名"))
        assertNotEquals(groupKey("wx", "a", "同学群"), groupKey("wx", "b", "同学群"))
    }

    @Test fun sensitiveMessagesAndOrdinaryNumbers() {
        val code = "验证码 123456"
        assertEquals("收到一条验证码消息", spokenBody("",code,code,CodeReading.NOTICE))
        assertEquals(code, spokenBody("",code,code,CodeReading.FULL))
        assertNull(spokenBody("",code,code,CodeReading.SKIP))
        assertEquals("房号 123456", spokenBody("", "房号 123456", "房号 123456",CodeReading.NOTICE))
    }
}