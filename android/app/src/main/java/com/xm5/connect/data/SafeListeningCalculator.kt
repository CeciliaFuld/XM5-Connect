package com.xm5.connect.data

import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.AudioCodec
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure Kotlin local Safe Listening & Badge calculator.
 *
 * Implements a WHO / ITU-T H.870 80 dB / 40h weekly sound exposure heuristic using
 * system media volume percentage and listening duration. Always flagged as a local estimate
 * rather than a calibrated hardware sound-pressure measurement.
 */
object SafeListeningCalculator {

    const val DOSE_DISCLAIMER_ZH: String =
        "本地估算值：基于系统音量百分比与聆听时长（参考 WHO 80 dB / 每周 40 小时准则），非硬件声压计实测"

    private const val WHO_REFERENCE_DB = 80.0
    private const val WHO_WEEKLY_MINUTES_AT_80_DB = 40.0 * 60.0 // 2400 minutes
    private const val EXCHANGE_RATE_DB = 3.0
    private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L

    private const val QUIET_WALKER_TARGET_MIN = 300
    private const val EAR_GUARD_MIN_WEEKLY_MINUTES = 60
    private const val EAR_GUARD_MAX_DOSE_PERCENT = 50
    private const val STREAK_TARGET_DAYS = 7
    private const val LDAC_AUDIOPHILE_TARGET_MIN = 240
    private const val MULTIPOINT_TARGET_SESSIONS = 3

    /**
     * Maps Android media volume percentage (0..100) to an estimated over-ear SPL in dB.
     * 0% -> 0 dB (muted); 1..100% -> ~50.45 dB .. 95.0 dB (67% ≈ 80 dB).
     */
    fun estimateDbFromVolume(volumePercent: Int): Double {
        val clamped = volumePercent.coerceIn(0, 100)
        if (clamped == 0) return 0.0
        return 50.0 + clamped * 0.45
    }

    /**
     * Computes the estimated weekly WHO sound-dose contribution (%) of a single session.
     * Uses equal-energy 3 dB exchange rate anchored at 80 dB for 40 hours (2400 min) = 100%.
     */
    fun calculateSessionDosePercent(durationMinutes: Int, averageVolumePercent: Int): Double {
        if (durationMinutes <= 0 || averageVolumePercent <= 0) return 0.0
        val splDb = estimateDbFromVolume(averageVolumePercent)
        if (splDb < 50.0) return 0.0
        val allowedMinutesPerWeek =
            WHO_WEEKLY_MINUTES_AT_80_DB * 2.0.pow((WHO_REFERENCE_DB - splDb) / EXCHANGE_RATE_DB)
        if (allowedMinutesPerWeek <= 0.0) return 100.0
        return (durationMinutes.toDouble() / allowedMinutesPerWeek) * 100.0
    }

    /**
     * Sums estimated weekly sound dose (%) across all sessions within the trailing 7 days.
     * Can exceed 100% when exposure surpasses the weekly WHO reference budget.
     */
    fun calculateWeeklyDosePercent(
        sessions: List<ListeningSessionEntity>,
        nowMs: Long = System.currentTimeMillis()
    ): Int = weeklyDose(sessions, nowMs) ?: 0

    // A missing volume observation is different from a measured dose rounded to 0%.
    private fun weeklyDose(sessions: List<ListeningSessionEntity>, nowMs: Long): Int? {
        val windowStartMs = nowMs - 7L * MILLIS_PER_DAY
        var hasVolume = false
        val totalDose = sessions
            .asSequence()
            .filter { it.isListeningRecord && it.averageVolumePercent >= 0 }
            .filter { it.endTimeMs >= windowStartMs && it.startTimeMs <= nowMs }
            .sumOf {
                val minutes = if (it.headsetAddress == null) it.durationMinutes.toDouble()
                    else (minOf(nowMs, it.endTimeMs) - maxOf(windowStartMs, it.startTimeMs)) / 60_000.0
                if (minutes > 0) hasVolume = true
                calculateSessionDosePercent(1, it.averageVolumePercent) * minutes.coerceAtLeast(0.0)
            }
        return if (hasVolume) totalDose.roundToInt().coerceAtLeast(0) else null
    }

    /**
     * Aggregates total listening minutes per local calendar day for the trailing [days] days
     * (inclusive of today), ordered oldest -> newest.
     */
    fun aggregateDailyUsage(
        sessions: List<ListeningSessionEntity>,
        days: Int,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<DailyUsagePoint> {
        if (days <= 0) return emptyList()
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val startDate = today.minusDays((days - 1).toLong())

        val millisByDate = HashMap<LocalDate, Long>()
        val rangeStart = startDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
        for (session in sessions) {
            if (!session.isListeningRecord) continue
            if (session.headsetAddress == null) {
                val date = Instant.ofEpochMilli(session.startTimeMs).atZone(zoneId).toLocalDate()
                millisByDate[date] = millisByDate.getOrDefault(date, 0L) + session.durationMinutes * 60_000L
                continue
            }
            var cursor = maxOf(rangeStart, session.startTimeMs)
            val end = minOf(nowMs, session.endTimeMs)
            while (cursor < end) {
                val date = Instant.ofEpochMilli(cursor).atZone(zoneId).toLocalDate()
                val midnight = date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
                val stop = minOf(midnight, end)
                millisByDate[date] = millisByDate.getOrDefault(date, 0L) + (stop - cursor)
                cursor = stop
            }
        }

        return (0 until days).map { offset ->
            val date = startDate.plusDays(offset.toLong())
            val label = when {
                date == today -> "今日"
                days <= 7 -> dayOfWeekZh(date.dayOfWeek)
                else -> "${date.monthValue}/${date.dayOfMonth}"
            }
            DailyUsagePoint(
                dateLabel = label,
                minutes = (millisByDate.getOrDefault(date, 0L) / 60_000L).toInt()
            )
        }
    }

    /**
     * Evaluates all 6 local XM5 Connect achievement badges.
     */
    fun evaluateBadges(
        sessions: List<ListeningSessionEntity>,
        weeklyDosePercent: Int,
        weeklyMinutes: Int,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<BadgeItem> {
        val ncMinutes = sessions
            .filter { it.ambientMode.equals(AmbientSoundMode.NOISE_CANCELING.name, ignoreCase = true) }
            .sumOf { it.durationMinutes.coerceAtLeast(0) }

        val ldacMinutes = sessions
            .filter { it.codec.equals(AudioCodec.LDAC.name, ignoreCase = true) }
            .sumOf { it.durationMinutes.coerceAtLeast(0) }

        val multipointSessions = sessions.count { it.multipointUsed }

        val distinctAmbientModes = sessions
            .mapNotNull { runCatching { AmbientSoundMode.valueOf(it.ambientMode) }.getOrNull() }
            .toSet()
            .size

        val streakDays = calculateConsecutiveListeningDays(sessions, nowMs, zoneId)

        val earGuardUnlocked =
            weeklyMinutes >= EAR_GUARD_MIN_WEEKLY_MINUTES && weeklyDosePercent < EAR_GUARD_MAX_DOSE_PERCENT
        val earGuardProgress = when {
            earGuardUnlocked -> 1f
            weeklyDosePercent >= EAR_GUARD_MAX_DOSE_PERCENT ->
                ((100 - weeklyDosePercent).coerceIn(0, 50) / 50f)
            else -> (weeklyMinutes.toFloat() / EAR_GUARD_MIN_WEEKLY_MINUTES).coerceIn(0f, 1f)
        }

        return listOf(
            BadgeItem(
                id = "quiet_walker",
                title = "静谧行者",
                subtitle = if (ncMinutes >= QUIET_WALKER_TARGET_MIN) "降噪聆听累计 $ncMinutes 分钟"
                    else "降噪聆听 $ncMinutes / $QUIET_WALKER_TARGET_MIN 分钟",
                unlocked = ncMinutes >= QUIET_WALKER_TARGET_MIN,
                progress = (ncMinutes.toFloat() / QUIET_WALKER_TARGET_MIN).coerceIn(0f, 1f)
            ),
            BadgeItem(
                id = "ear_guard",
                title = "护耳达人",
                subtitle = "本周估算剂量 < $EAR_GUARD_MAX_DOSE_PERCENT% 且聆听满 $EAR_GUARD_MIN_WEEKLY_MINUTES 分钟",
                unlocked = earGuardUnlocked,
                progress = earGuardProgress
            ),
            BadgeItem(
                id = "streak_7",
                title = "连续 7 天",
                subtitle = "已连续佩戴聆听 ${streakDays.coerceAtMost(STREAK_TARGET_DAYS)} / $STREAK_TARGET_DAYS 天",
                unlocked = streakDays >= STREAK_TARGET_DAYS,
                progress = (streakDays.toFloat() / STREAK_TARGET_DAYS).coerceIn(0f, 1f)
            ),
            BadgeItem(
                id = "ldac_audiophile",
                title = "LDAC 发烧友",
                subtitle = if (ldacMinutes >= LDAC_AUDIOPHILE_TARGET_MIN) "LDAC 聆听累计 $ldacMinutes 分钟"
                    else "LDAC 聆听 $ldacMinutes / $LDAC_AUDIOPHILE_TARGET_MIN 分钟",
                unlocked = ldacMinutes >= LDAC_AUDIOPHILE_TARGET_MIN,
                progress = (ldacMinutes.toFloat() / LDAC_AUDIOPHILE_TARGET_MIN).coerceIn(0f, 1f)
            ),
            BadgeItem(
                id = "multipoint_master",
                title = "多点大师",
                subtitle = if (multipointSessions >= MULTIPOINT_TARGET_SESSIONS) "已在双设备连接时聆听"
                    else "双设备连接聆听 $multipointSessions / $MULTIPOINT_TARGET_SESSIONS 次",
                unlocked = multipointSessions >= MULTIPOINT_TARGET_SESSIONS,
                progress = (multipointSessions.toFloat() / MULTIPOINT_TARGET_SESSIONS).coerceIn(0f, 1f)
            ),
            BadgeItem(
                id = "anc_explorer",
                title = "降噪探索者",
                subtitle = "已体验 $distinctAmbientModes / 3 种环境声控制模式",
                unlocked = distinctAmbientModes >= 3,
                progress = (distinctAmbientModes.toFloat() / 3f).coerceIn(0f, 1f)
            )
        )
    }

    /**
     * Computes the active consecutive-day streak (up to today or yesterday) with >= 1 min listening.
     */
    fun calculateConsecutiveListeningDays(
        sessions: List<ListeningSessionEntity>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Int {
        val activeDates = sessions
            .asSequence()
            .filter { it.durationMinutes > 0 }
            .map { Instant.ofEpochMilli(it.startTimeMs).atZone(zoneId).toLocalDate() }
            .toHashSet()
        if (activeDates.isEmpty()) return 0

        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        var cursor = if (today in activeDates) today else today.minusDays(1)
        if (cursor !in activeDates) return 0

        var streak = 0
        while (cursor in activeDates) {
            streak++
            cursor = cursor.minusDays(1)
        }
        return streak
    }

    /**
     * Builds the full [AnalyticsSnapshot] from a list of Room session entities.
     */
    fun buildSnapshot(
        sessions: List<ListeningSessionEntity>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        liveId: String? = null
    ): AnalyticsSnapshot {
        val raw = sessions.filterNot { it.isExample }
        val live = liveId?.let { id -> raw.find { it.id == id } }
        val history = (mergedHistory(raw.filter { it.headsetAddress != null }) +
            raw.filter { it.headsetAddress == null }).sortedByDescending { it.startTimeMs }
        val observations = history.filter { it.origin != "BATTERY" }
        val sortedDesc = history.filter { it.isListeningRecord }
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        fun totals(days: Long): UsageTotals {
            val start = today.minusDays(days - 1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            return observations.usageSince(start, nowMs)
        }
        val last7Days = aggregateDailyUsage(sortedDesc, days = 7, nowMs = nowMs, zoneId = zoneId)
        val last30Days = aggregateDailyUsage(sortedDesc, days = 30, nowMs = nowMs, zoneId = zoneId)
        val weeklyMinutes = last7Days.sumOf { it.minutes }
        val dailyAverageMinutes = (weeklyMinutes / 7.0).roundToInt()
        val dose = weeklyDose(sortedDesc, nowMs)
        val badges = evaluateBadges(
            sessions = sortedDesc,
            weeklyDosePercent = dose ?: 0,
            weeklyMinutes = if (dose == null) 0 else weeklyMinutes,
            nowMs = nowMs,
            zoneId = zoneId
        )

        return AnalyticsSnapshot(
            weeklyDosePercent = dose ?: 0,
            hasVolumeData = dose != null,
            weeklyMinutes = weeklyMinutes,
            dailyAverageMinutes = dailyAverageMinutes,
            last7Days = last7Days,
            last30Days = last30Days,
            badges = badges,
            recentSessions = observations.distinctBy { it.id }.take(30),
            visits = recentVisits(observations, zoneId),
            liveSession = live,
            battery = analyzeBattery(history, live, nowMs, zoneId),
            today = totals(1),
            week = totals(7),
            month = totals(30),
            isSampleDataPresent = sessions.any { it.isSample },
            isLocalEstimate = true,
            estimateDisclaimer = DOSE_DISCLAIMER_ZH
        )
    }

    /**
     * Formats a concise Simplified Chinese plain-text listening & safe-listening report
     * suitable for one-tap copy/share from the Discover tab.
     */
    fun formatListeningSummaryText(snapshot: AnalyticsSnapshot): String {
        val last30Minutes = snapshot.last30Days.sumOf { it.minutes }
        val unlockedBadges = snapshot.badges.filter { it.unlocked }
        val badgeSummary = if (unlockedBadges.isEmpty()) {
            "暂无已解锁徽章"
        } else {
            unlockedBadges.joinToString("、") { it.title }
        }
        val doseStatus = when {
            snapshot.weeklyDosePercent < 50 -> "健康区间"
            snapshot.weeklyDosePercent < 85 -> "中等偏高，建议适度控量"
            else -> "接近或超出每周参考限额，请注意护耳"
        }
        return buildString {
            appendLine("【XM5 Connect 本地聆听统计摘要】")
            appendLine("• 过去 7 天累计：${snapshot.weeklyMinutes} 分钟（日均 ${snapshot.dailyAverageMinutes} 分钟/天）")
            appendLine("• 过去 30 天累计：$last30Minutes 分钟")
            if (snapshot.hasVolumeData) {
                appendLine("• 本周安全聆听剂量：${snapshot.weeklyDosePercent}%（估算值 · $doseStatus）")
            } else {
                appendLine("• 近 7 天暂无可用于估算的音量记录")
            }
            appendLine("• 已解锁本地徽章（${unlockedBadges.size}/${snapshot.badges.size}）：$badgeSummary")
            if (snapshot.isSampleDataPresent) {
                appendLine("• 说明：已从统计中排除示例数据")
            }
            append("注：安全聆听剂量基于系统音量与持续时长本地估算，非硬件声压计实测，所有数据仅存于本机。")
        }
    }

    private fun dayOfWeekZh(dayOfWeek: DayOfWeek): String = when (dayOfWeek) {
        DayOfWeek.MONDAY -> "周一"
        DayOfWeek.TUESDAY -> "周二"
        DayOfWeek.WEDNESDAY -> "周三"
        DayOfWeek.THURSDAY -> "周四"
        DayOfWeek.FRIDAY -> "周五"
        DayOfWeek.SATURDAY -> "周六"
        DayOfWeek.SUNDAY -> "周日"
    }
}
