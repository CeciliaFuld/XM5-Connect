package com.xm5.connect.data

/**
 * Single bar-chart point for 7-day or 30-day listening duration logs.
 */
data class DailyUsagePoint(
    val dateLabel: String,
    val minutes: Int
)

/**
 * Local achievement badge computed from Room listening sessions (no Sony cloud account required).
 */
data class BadgeItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val unlocked: Boolean,
    val progress: Float
) {
    val progressPercent: Int
        get() = (progress.coerceIn(0f, 1f) * 100f).toInt()
}

/**
 * Aggregated analytics snapshot consumed by the Discover ("兴趣探索") screen.
 * [weeklyDosePercent] is explicitly a local estimate based on volume % and duration
 * following the WHO 80 dB / 40h weekly guideline (not a hardware SPL meter measurement).
 */
data class AnalyticsSnapshot(
    val weeklyDosePercent: Int,
    val weeklyMinutes: Int,
    val dailyAverageMinutes: Int,
    val last7Days: List<DailyUsagePoint>,
    val last30Days: List<DailyUsagePoint>,
    val badges: List<BadgeItem>,
    val recentSessions: List<ListeningSessionEntity>,
    val isSampleDataPresent: Boolean,
    val today: UsageTotals = UsageTotals(0, 0, emptyList()),
    val week: UsageTotals = UsageTotals(0, 0, emptyList()),
    val month: UsageTotals = UsageTotals(0, 0, emptyList()),
    val liveSession: ListeningSessionEntity? = null,
    val battery: BatteryAnalysis? = null,
    val isLocalEstimate: Boolean = true,
    val estimateDisclaimer: String = SafeListeningCalculator.DOSE_DISCLAIMER_ZH,
    val visits: List<UsageVisit> = emptyList(),
    val hasVolumeData: Boolean = false
)
