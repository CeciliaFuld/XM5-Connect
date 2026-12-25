package com.xm5.connect.data

import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.AudioCodec
import com.xm5.connect.model.EqPreset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class SafeListeningCalculatorTest {

    private val utc = ZoneOffset.UTC
    private val fixedNowMs: Long = LocalDate.of(2026, 12, 20)
        .atTime(15, 0)
        .toInstant(utc)
        .toEpochMilli()

    private fun makeSession(
        id: String,
        daysAgo: Int,
        durationMinutes: Int,
        volumePercent: Int = 65,
        mode: AmbientSoundMode = AmbientSoundMode.NOISE_CANCELING,
        codec: AudioCodec = AudioCodec.LDAC,
        multipoint: Boolean = false,
        isSample: Boolean = false
    ): ListeningSessionEntity {
        val endMs = fixedNowMs - daysAgo * 24L * 3_600_000L
        val startMs = endMs - durationMinutes * 60_000L
        return ListeningSessionEntity(
            id = id,
            startTimeMs = startMs,
            endTimeMs = endMs,
            durationMinutes = durationMinutes,
            ambientMode = mode.name,
            ambientLevel = if (mode == AmbientSoundMode.AMBIENT_SOUND) 12 else 0,
            eqPreset = EqPreset.MANUAL.name,
            codec = codec.name,
            averageVolumePercent = volumePercent,
            sourceApp = "TestMusic",
            sourceDevice = "PHONE",
            multipointUsed = multipoint,
            isSample = isSample
        )
    }

    @Test
    fun `volume to dB heuristic increases monotonically and returns 0 when muted`() {
        assertEquals(0.0, SafeListeningCalculator.estimateDbFromVolume(0), 0.001)
        val db50 = SafeListeningCalculator.estimateDbFromVolume(50)
        val db67 = SafeListeningCalculator.estimateDbFromVolume(67)
        val db100 = SafeListeningCalculator.estimateDbFromVolume(100)
        assertTrue(db50 < db67 && db67 < db100)
        assertEquals(80.15, db67, 0.2)
        assertEquals(95.0, db100, 0.01)
    }

    @Test
    fun `weekly dose reflects WHO 80dB 40h guideline and can exceed 100 percent`() {
        // Zero duration or zero volume yields 0%
        assertEquals(0.0, SafeListeningCalculator.calculateSessionDosePercent(0, 80), 0.001)
        assertEquals(0.0, SafeListeningCalculator.calculateSessionDosePercent(60, 0), 0.001)

        // Moderate volume (60%) for 60 min/day over 7 days should stay well under 50%
        val safeSessions = (0..6).map { day ->
            makeSession("safe_$day", daysAgo = day, durationMinutes = 60, volumePercent = 60)
        }
        val safeDose = SafeListeningCalculator.calculateWeeklyDosePercent(safeSessions, nowMs = fixedNowMs)
        assertTrue("Expected safe dose in 1..49%, got $safeDose", safeDose in 1..49)

        // Very high volume (95%) for 120 min/day over 7 days must exceed 100%
        val loudSessions = (0..6).map { day ->
            makeSession("loud_$day", daysAgo = day, durationMinutes = 120, volumePercent = 95)
        }
        val loudDose = SafeListeningCalculator.calculateWeeklyDosePercent(loudSessions, nowMs = fixedNowMs)
        assertTrue("Expected loud dose > 100%, got $loudDose", loudDose > 100)

        // Sessions older than 7 days are excluded from weekly dose
        val oldOnly = listOf(makeSession("old", daysAgo = 10, durationMinutes = 600, volumePercent = 95))
        assertEquals(0, SafeListeningCalculator.calculateWeeklyDosePercent(oldOnly, nowMs = fixedNowMs))
    }

    @Test
    fun `daily usage aggregation returns exact 7 and 30 day buckets ending today`() {
        val sessions = listOf(
            makeSession("today_1", daysAgo = 0, durationMinutes = 25),
            makeSession("today_2", daysAgo = 0, durationMinutes = 15),
            makeSession("two_days_ago", daysAgo = 2, durationMinutes = 40),
            makeSession("twenty_days_ago", daysAgo = 20, durationMinutes = 50),
            makeSession("too_old", daysAgo = 45, durationMinutes = 90)
        )

        val last7 = SafeListeningCalculator.aggregateDailyUsage(sessions, days = 7, nowMs = fixedNowMs, zoneId = utc)
        assertEquals(7, last7.size)
        assertEquals("今日", last7.last().dateLabel)
        assertEquals(40, last7.last().minutes)
        assertEquals(40, last7[4].minutes) // 2 days ago
        assertEquals(80, last7.sumOf { it.minutes })

        val last30 = SafeListeningCalculator.aggregateDailyUsage(sessions, days = 30, nowMs = fixedNowMs, zoneId = utc)
        assertEquals(30, last30.size)
        assertEquals("今日", last30.last().dateLabel)
        assertEquals(130, last30.sumOf { it.minutes })
    }

    @Test
    fun `all 6 local badges evaluate accurately and unlock when thresholds met`() {
        val sessions = listOf(
            makeSession("d0", daysAgo = 0, durationMinutes = 60, volumePercent = 60, mode = AmbientSoundMode.NOISE_CANCELING, codec = AudioCodec.LDAC, multipoint = true),
            makeSession("d1", daysAgo = 1, durationMinutes = 60, volumePercent = 60, mode = AmbientSoundMode.NOISE_CANCELING, codec = AudioCodec.LDAC, multipoint = true),
            makeSession("d2", daysAgo = 2, durationMinutes = 60, volumePercent = 60, mode = AmbientSoundMode.NOISE_CANCELING, codec = AudioCodec.LDAC, multipoint = true),
            makeSession("d3", daysAgo = 3, durationMinutes = 60, volumePercent = 60, mode = AmbientSoundMode.NOISE_CANCELING, codec = AudioCodec.LDAC),
            makeSession("d4", daysAgo = 4, durationMinutes = 60, volumePercent = 60, mode = AmbientSoundMode.NOISE_CANCELING, codec = AudioCodec.AAC),
            makeSession("d5", daysAgo = 5, durationMinutes = 30, volumePercent = 55, mode = AmbientSoundMode.AMBIENT_SOUND, codec = AudioCodec.AAC),
            makeSession("d6", daysAgo = 6, durationMinutes = 20, volumePercent = 55, mode = AmbientSoundMode.OFF, codec = AudioCodec.SBC)
        )

        val snapshot = SafeListeningCalculator.buildSnapshot(sessions, nowMs = fixedNowMs, zoneId = utc)
        assertTrue(snapshot.isLocalEstimate)
        assertFalse(snapshot.isSampleDataPresent)
        assertEquals(350, snapshot.weeklyMinutes)
        assertEquals(50, snapshot.dailyAverageMinutes)
        assertEquals(6, snapshot.badges.size)

        val byTitle = snapshot.badges.associateBy { it.title }
        val expectedTitles = listOf("静谧行者", "护耳达人", "连续 7 天", "LDAC 发烧友", "多点大师", "降噪探索者")
        expectedTitles.forEach { title ->
            val badge = byTitle[title]
            assertTrue("Missing badge $title", badge != null)
            assertTrue("Expected badge $title to be unlocked", badge!!.unlocked)
            assertEquals(1f, badge.progress, 0.001f)
        }
    }

    @Test
    fun `empty sessions produce zero stats and locked badges`() {
        val snapshot = SafeListeningCalculator.buildSnapshot(emptyList(), nowMs = fixedNowMs, zoneId = utc)
        assertEquals(0, snapshot.weeklyDosePercent)
        assertEquals(0, snapshot.weeklyMinutes)
        assertEquals(0, snapshot.dailyAverageMinutes)
        assertEquals(7, snapshot.last7Days.size)
        assertEquals(30, snapshot.last30Days.size)
        assertEquals(6, snapshot.badges.size)
        assertTrue(snapshot.badges.none { it.unlocked })
        assertFalse(snapshot.isSampleDataPresent)
    }

    @Test
    fun `session sync json round-trip preserves key analytics fields`() {
        val sessions = listOf(
            makeSession("pc_1", daysAgo = 1, durationMinutes = 45, volumePercent = 62, mode = AmbientSoundMode.NOISE_CANCELING, codec = AudioCodec.LDAC)
        )
        val json = AnalyticsRepository.encodeSessionSyncJson(sessions, device = "PC")
        val decoded = AnalyticsRepository.decodeSessionSyncJson(json)
        assertEquals(1, decoded.size)
        assertEquals("pc_1", decoded[0].id)
        assertEquals(45, decoded[0].durationMinutes)
        assertEquals(62, decoded[0].averageVolumePercent)
        assertEquals("PC", decoded[0].sourceDevice)
    }

    @Test
    fun `exportListeningSummaryText includes 7d 30d dose estimate and unlocked badges`() {
        val fakeDao = InMemoryXm5Dao()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val repo = AnalyticsRepository(
            dao = fakeDao,
            ioScope = scope,
            clock = { fixedNowMs }
        )

        runBlocking {
            // Seed sessions across last 30 days including 7-day streak
            val seeded = listOf(
                makeSession("s0", daysAgo = 0, durationMinutes = 60, volumePercent = 60, mode = AmbientSoundMode.NOISE_CANCELING, codec = AudioCodec.LDAC, multipoint = true),
                makeSession("s1", daysAgo = 1, durationMinutes = 60, volumePercent = 60, mode = AmbientSoundMode.NOISE_CANCELING, codec = AudioCodec.LDAC, multipoint = true),
                makeSession("s2", daysAgo = 2, durationMinutes = 60, volumePercent = 60, mode = AmbientSoundMode.NOISE_CANCELING, codec = AudioCodec.LDAC, multipoint = true),
                makeSession("s3", daysAgo = 3, durationMinutes = 60, volumePercent = 60, mode = AmbientSoundMode.NOISE_CANCELING, codec = AudioCodec.LDAC),
                makeSession("s4", daysAgo = 4, durationMinutes = 60, volumePercent = 60, mode = AmbientSoundMode.NOISE_CANCELING, codec = AudioCodec.AAC),
                makeSession("s5", daysAgo = 5, durationMinutes = 30, volumePercent = 55, mode = AmbientSoundMode.AMBIENT_SOUND, codec = AudioCodec.AAC),
                makeSession("s6", daysAgo = 6, durationMinutes = 20, volumePercent = 55, mode = AmbientSoundMode.OFF, codec = AudioCodec.SBC),
                makeSession("s15", daysAgo = 15, durationMinutes = 50, volumePercent = 58, mode = AmbientSoundMode.NOISE_CANCELING, codec = AudioCodec.LDAC)
            )
            fakeDao.insertSessions(seeded)
        }

        val summary = repo.exportListeningSummaryText()
        assertTrue("Summary should mention 7d minutes (350)", summary.contains("350 分钟"))
        assertTrue("Summary should mention daily avg (50)", summary.contains("50 分钟/天"))
        assertTrue("Summary should mention 30d minutes (400)", summary.contains("400 分钟"))
        assertTrue("Summary must clearly flag 估算值", summary.contains("估算值"))
        assertTrue("Summary should list unlocked badge 静谧行者", summary.contains("静谧行者"))
        assertTrue("Summary should list unlocked badge 护耳达人", summary.contains("护耳达人"))
        assertTrue("Summary should list unlocked badge 连续 7 天", summary.contains("连续 7 天"))
        assertTrue("Summary should show 6/6 unlocked badges", summary.contains("6/6"))
    }

    private class InMemoryXm5Dao : Xm5Dao {
        override suspend fun checkpointEnds(ids: List<String>) =
            getAllSessions().filter { it.id in ids }.map { CheckpointEnd(it.id,it.endTimeMs) }
        private val sessionsFlow = MutableStateFlow<List<ListeningSessionEntity>>(emptyList())
        private val rulesFlow = MutableStateFlow<List<SceneRuleEntity>>(emptyList())

        override fun observeAllSessions(): Flow<List<ListeningSessionEntity>> =
            sessionsFlow.map { it.sortedByDescending { s -> s.startTimeMs } }

        override suspend fun getAllSessions(): List<ListeningSessionEntity> =
            sessionsFlow.value.sortedByDescending { it.startTimeMs }

        override suspend fun getSessionCount(): Int = sessionsFlow.value.size

        override suspend fun insertSession(session: ListeningSessionEntity) {
            sessionsFlow.update { existing -> existing.filterNot { it.id == session.id } + session }
        }

        override suspend fun insertSessions(sessions: List<ListeningSessionEntity>) {
            val incomingIds = sessions.map { it.id }.toSet()
            sessionsFlow.update { existing -> existing.filterNot { it.id in incomingIds } + sessions }
        }

        override suspend fun clearAllSessions() {
            sessionsFlow.value = emptyList()
        }

        override suspend fun clearSampleSessions() {
            sessionsFlow.update { it.filterNot { s -> s.isSample } }
        }

        override fun observeAllRules(): Flow<List<SceneRuleEntity>> = rulesFlow
        override suspend fun getAllRules(): List<SceneRuleEntity> = rulesFlow.value
        override suspend fun getRuleCount(): Int = rulesFlow.value.size
        override suspend fun upsertRule(rule: SceneRuleEntity) {
            rulesFlow.update { existing -> existing.filterNot { it.id == rule.id } + rule }
        }

        override suspend fun upsertRules(rules: List<SceneRuleEntity>) {
            val ids = rules.map { it.id }.toSet()
            rulesFlow.update { existing -> existing.filterNot { it.id in ids } + rules }
        }

        override suspend fun updateRuleEnabled(ruleId: String, enabled: Boolean) {
            rulesFlow.update { existing -> existing.map { if (it.id == ruleId) it.copy(enabled = enabled) else it } }
        }

        override suspend fun deleteRuleById(ruleId: String) {
            rulesFlow.update { existing -> existing.filterNot { it.id == ruleId } }
        }

        override suspend fun clearAllRules() {
            rulesFlow.value = emptyList()
        }
    }
}
