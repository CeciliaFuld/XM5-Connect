package com.xm5.connect.capsule

/**
 * Rendering mode for the XM5 Connect Live Capsule:
 * - [NATIVE_LIVE_UPDATE]: Default. Uses Android 16+ Native Live Updates (`Promoted Ongoing`)
 *   which integrates natively with realme GT6 Fluid Cloud (流体云) / system status bar chips
 *   without ever clashing with other native capsules.
 * - [LEGACY_OVERLAY]: Opt-in fallback using a self-drawn `WindowManager` overlay for older
 *   Android versions that do not support native Live Updates.
 */
enum class CapsuleMode {
    NATIVE_LIVE_UPDATE,
    LEGACY_OVERLAY
}

/**
 * Persistent configuration for the Live Capsule feature.
 */
data class CapsuleConfig(
    val enabled: Boolean = false,
    val capsuleMode: CapsuleMode = CapsuleMode.NATIVE_LIVE_UPDATE,
    val useAccessibilityOverlay: Boolean = false,
    val offsetXdp: Int = 0,
    val offsetYdp: Int = 6,
    val pillWidthDp: Int = 156
) {
    fun clamped(): CapsuleConfig = copy(
        offsetXdp = offsetXdp.coerceIn(MIN_OFFSET_X_DP, MAX_OFFSET_X_DP),
        offsetYdp = offsetYdp.coerceIn(MIN_OFFSET_Y_DP, MAX_OFFSET_Y_DP),
        pillWidthDp = pillWidthDp.coerceIn(MIN_PILL_WIDTH_DP, MAX_PILL_WIDTH_DP)
    )

    companion object {
        const val MIN_OFFSET_X_DP = -40
        const val MAX_OFFSET_X_DP = 40
        const val MIN_OFFSET_Y_DP = 0
        const val MAX_OFFSET_Y_DP = 40
        const val MIN_PILL_WIDTH_DP = 120
        const val MAX_PILL_WIDTH_DP = 220
    }
}

/**
 * Visual state machine for the Live Capsule.
 */
enum class CapsuleUiMode {
    HIDDEN,
    COMPACT_STATUS,
    CONNECTION_POPUP,
    VOICE_READING
}
