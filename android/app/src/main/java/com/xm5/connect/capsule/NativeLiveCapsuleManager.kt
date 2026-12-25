package com.xm5.connect.capsule

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.xm5.connect.MainActivity
import com.xm5.connect.R
import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.HeadphoneState
import com.xm5.connect.ui.model.EqLibrary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Primary Native Live Capsule publisher for Android 16+ Live Updates (`Promoted Ongoing`)
 * and realme GT6 / ColorOS Fluid Cloud (流体云).
 *
 * Uses official Android 16 (API 36) SDK APIs directly:
 * - `extras.putBoolean("android.requestPromotedOngoing", true)`
 * - `Notification.Builder.setShortCriticalText(String)` (recommended <= 7 chars)
 * - `BigTextStyle` on realme, `ProgressStyle` elsewhere
 * - `Notification.hasPromotableCharacteristics()` & `Notification.FLAG_PROMOTED_ONGOING`
 * - `NotificationManager.canPostPromotedNotifications()`
 * - `Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS`
 */
object NativeLiveCapsuleManager {

    const val CHANNEL_ID = "xm5_native_live_capsule_v2"
    const val NOTIFICATION_ID = 3202
    const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"

    private val _isActive = MutableStateFlow(false)
    val isActive: StateFlow<Boolean> = _isActive.asStateFlow()

    private val _diagnostics = MutableStateFlow("尚未启动原生实况胶囊")
    val diagnostics: StateFlow<String> = _diagnostics.asStateFlow()

    /**
     * Returns `true` on Android 16 (API 36+) where native Live Updates / Promoted Ongoing is supported.
     */
    fun isPromotedOngoingSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA

    /**
     * Returns `true` if standard notification posting permission is granted.
     */
    fun hasPostNotificationsPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Queries `NotificationManager.canPostPromotedNotifications()` on Android 16+.
     * On Android 10–15 returns `false`.
     */
    fun canPostPromotedNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return false
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return false
        return runCatching { nm.canPostPromotedNotifications() }.getOrDefault(false)
    }

    /**
     * Opens the Android 16+ Live Updates / Promoted Notification settings screen for this app,
     * falling back safely to App Notification Settings on older Android versions or custom ROMs.
     */
    fun openPromotedNotificationSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            val withExtra = Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(context, withExtra)) return

            val withUri = Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(context, withUri)) return
        }

        val appNotifSettings = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, appNotifSettings)) return

        val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        tryStartActivity(context, appDetails)
    }

    /**
     * Refreshes diagnostic status reflecting Android API level, notification permission,
     * Android 16 Live Updates promotion permission, and promotable characteristics check.
     */
    fun refreshDiagnostics(context: Context, lastPromotableCheck: Boolean? = null): String {
        val api = Build.VERSION.SDK_INT
        val release = Build.VERSION.RELEASE ?: api.toString()
        val notifOk = hasPostNotificationsPermission(context)
        val promotedSupported = isPromotedOngoingSupported()
        val promotedGranted = canPostPromotedNotifications(context)
        val livePromoted = isCurrentlyPromotedActive(context)

        val summary = buildString {
            append("Android $release (API $api)")
            if (!notifOk) {
                append(" · 通知权限: 未开启")
            } else if (promotedSupported) {
                append(" · 实况通知/流体云权限: ")
                append(if (promotedGranted) "已开启" else "未开启（请点上方授权）")
                if (lastPromotableCheck != null) {
                    append(" · 实况特征校验: ")
                    append(if (lastPromotableCheck) "通过" else "降级为常驻通知")
                }
                if (livePromoted) {
                    append(" · 系统已提升为实时通知")
                }
            } else {
                append(" · 当前系统低于 Android 16，已使用系统常驻控制通知")
            }
            if (_isActive.value && !livePromoted) {
                append(" · 运行中")
            }
        }
        _diagnostics.value = summary
        return summary
    }

    /**
     * Publishes or updates the live native capsule notification reflecting current WH-1000XM5 state.
     */
    fun publishOrUpdate(
        context: Context,
        state: HeadphoneState,
        uiMode: CapsuleUiMode,
        voicePreview: String? = null
    ): Boolean {
        val ctx = context.applicationContext
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return false

        if (!hasPostNotificationsPermission(ctx)) {
            _isActive.value = false
            refreshDiagnostics(ctx)
            return false
        }

        ensureChannel(nm)
        if (uiMode == CapsuleUiMode.VOICE_READING || !state.canControl(0x6617) || state.batteryLevel < 0) {
            cancel(ctx)
            return false
        }
        val notification = buildNativeLiveNotification(ctx, state, uiMode, voicePreview)
        val promotableOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            runCatching { notification.hasPromotableCharacteristics() }.getOrNull()
        } else {
            null
        }

        return runCatching {
            nm.notify(NOTIFICATION_ID, notification)
            _isActive.value = true
            refreshDiagnostics(ctx, lastPromotableCheck = promotableOk)
            true
        }.getOrElse { err ->
            _isActive.value = false
            _diagnostics.value = "原生实况胶囊推送失败：${err.message ?: err.javaClass.simpleName}"
            false
        }
    }

    /**
     * Cancels the native live capsule notification.
     */
    fun cancel(context: Context) {
        val ctx = context.applicationContext
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        runCatching { nm?.cancel(NOTIFICATION_ID) }
        _isActive.value = false
        refreshDiagnostics(ctx)
    }

    /**
     * Formats the concise status-bar chip string using Android 16's recommended maximum of seven characters.
     */
    fun formatShortCriticalText(
        state: HeadphoneState,
        uiMode: CapsuleUiMode,
        hasBatteryRing: Boolean = false
    ): String {
        val bat = state.batteryLevel.coerceIn(0, 100)
        val raw = when (uiMode) {
            CapsuleUiMode.VOICE_READING -> "播报中"
            CapsuleUiMode.CONNECTION_POPUP -> "已连接"
            else -> {
                val prefix = when (state.ambientSoundMode) {
                    AmbientSoundMode.NOISE_CANCELING -> "降噪"
                    AmbientSoundMode.AMBIENT_SOUND -> "环境"
                    AmbientSoundMode.OFF -> "关闭"
                }
                when {
                    hasBatteryRing -> prefix
                    bat == 100 -> "${prefix}100%"
                    else -> "$prefix $bat%"
                }
            }
        }
        return raw.take(7)
    }

    private fun isCurrentlyPromotedActive(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return false
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return false
        return runCatching {
            nm.activeNotifications.any { sbn ->
                sbn.id == NOTIFICATION_ID &&
                    (sbn.notification.flags and Notification.FLAG_PROMOTED_ONGOING) != 0
            }
        }.getOrDefault(false)
    }

    private fun ensureChannel(nm: NotificationManager) {
        val existing = nm.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return

        // IMPORTANCE_DEFAULT (silenced) ensures Android 16 Live Updates & ColorOS Fluid Cloud
        // accept promotion (IMPORTANCE_MIN is disqualified by Android 16 rules).
        val channel = NotificationChannel(
            CHANNEL_ID,
            "XM5 原生实况胶囊",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "用于 Android 16 实时更新与 realme GT6 流体云原生胶囊状态显示"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(channel)
    }

    // Let SystemUI expand the chip. Tapping the card body resumes the existing app task.
    private fun openApp(context: Context): PendingIntent {
        val launch = Intent.makeMainActivity(ComponentName(context, MainActivity::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context, 204, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildNativeLiveNotification(
        context: Context,
        state: HeadphoneState,
        uiMode: CapsuleUiMode,
        voicePreview: String?
    ): Notification {
        val modeLabel = when (state.ambientSoundMode) {
            AmbientSoundMode.NOISE_CANCELING -> "降噪模式"
            AmbientSoundMode.AMBIENT_SOUND -> "环境声 ${state.ambientSoundLevel}级"
            AmbientSoundMode.OFF -> "环境声关闭"
        }
        val bat = state.batteryLevel.coerceIn(0, 100)

        val title = when (uiMode) {
            CapsuleUiMode.VOICE_READING -> "正在语音播报"
            CapsuleUiMode.CONNECTION_POPUP -> state.deviceName + " 已连接"
            else -> state.deviceName
        }
        val realme = CapsuleArt.useRealmePanel
        val power = when {
            !realme -> (if (state.isCharging) "充电中 " else "") + "$bat%"
            state.isCharging -> "充电中"
            else -> null
        }
        val eq = if (state.canControl(0x5600)) "EQ " + EqLibrary.get(context).selected(state).name else null
        val text = if (uiMode == CapsuleUiMode.VOICE_READING) voicePreview ?: "播报中"
        else listOfNotNull(
            modeLabel, eq, state.codec.name.takeUnless { it == "UNKNOWN" }, power
        ).joinToString(" · ")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            return buildApi36PromotedNotification(
                context = context,
                title = if (realme) "${state.deviceName}  ·  $bat%" else title,
                text = text,
                shortCriticalText = formatShortCriticalText(state, uiMode, hasBatteryRing = realme),
                battery = bat,
                state = state,
                uiMode = uiMode
            )
        }

        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_headset)
            .setContentIntent(openApp(context))
            .setLargeIcon(CapsuleArt.get(context, state.colorway).model)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setColorized(false)
            .setGroupSummary(false)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setShowWhen(false)
            .setProgress(100, bat, false)
            .apply {
                addAction(0, "切换降噪", actionPendingIntent(context, CapsuleActionReceiver.ACTION_CYCLE_MODE, 205))
                if (state.canControl(0x5600))
                    addAction(0, "切换 EQ", actionPendingIntent(context, CapsuleActionReceiver.ACTION_CYCLE_EQ, 206))
            }
            .build()
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun buildApi36PromotedNotification(
        context: Context,
        title: String,
        text: String,
        shortCriticalText: String,
        battery: Int,
        state: HeadphoneState,
        uiMode: CapsuleUiMode
    ): Notification {
        val extras = Bundle().apply {
            putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
        }

        val art = CapsuleArt.get(context, state.colorway)
        val realme = CapsuleArt.useRealmePanel
        val small = if (realme) art.batteryIcon(battery) else art.silhouette
        val style = if (realme) {
            // ProgressStyle makes realme UI draw a navigation marker and a second headset.
            Notification.BigTextStyle().bigText(text)
        } else {
            batteryProgress(art, battery, uiMode, state)
        }
        val modeIcon = Icon.createWithResource(context, android.R.drawable.stat_sys_headset)
        val eqIcon = Icon.createWithResource(context, R.drawable.ic_eq_levels)
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(Icon.createWithBitmap(small))
            .setContentIntent(openApp(context))
            .setLargeIcon(art.model)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setColorized(false)
            .setGroupSummary(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setShowWhen(false)
            .addExtras(extras)
            .setShortCriticalText(shortCriticalText)
            .setStyle(style)
            .apply {
                if (realme) setColor(Color.BLACK)
                addAction(Notification.Action.Builder(modeIcon, "切换降噪",
                    actionPendingIntent(context, CapsuleActionReceiver.ACTION_CYCLE_MODE, 205)).build())
                if (state.canControl(0x5600)) {
                    addAction(Notification.Action.Builder(eqIcon, "切换 EQ",
                        actionPendingIntent(context, CapsuleActionReceiver.ACTION_CYCLE_EQ, 206)).build())
                }
            }

        return builder.build()
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun batteryProgress(
        art: CapsuleArt,
        battery: Int,
        uiMode: CapsuleUiMode,
        state: HeadphoneState
    ): Notification.ProgressStyle {
        val accentColor = when {
            battery <= 20 -> Color.parseColor("#F3987C")
            uiMode == CapsuleUiMode.VOICE_READING -> Color.parseColor("#D9BF94")
            state.ambientSoundMode == AmbientSoundMode.NOISE_CANCELING -> Color.parseColor("#E8E2D6")
            state.ambientSoundMode == AmbientSoundMode.AMBIENT_SOUND -> Color.parseColor("#5FD38A")
            else -> Color.parseColor("#6B7280")
        }

        return Notification.ProgressStyle()
            .setProgressStartIcon(Icon.createWithBitmap(art.model))
            .setStyledByProgress(true)
            .setProgress(battery)
            .apply {
                if (battery <= 0) {
                    addProgressSegment(
                        Notification.ProgressStyle.Segment(100).setColor(Color.parseColor("#35353A"))
                    )
                } else if (battery >= 100) {
                    addProgressSegment(
                        Notification.ProgressStyle.Segment(100).setColor(accentColor)
                    )
                } else {
                    addProgressSegment(
                        Notification.ProgressStyle.Segment(battery).setColor(accentColor)
                    )
                    addProgressSegment(
                        Notification.ProgressStyle.Segment(100 - battery).setColor(Color.parseColor("#35353A"))
                    )
                }
            }
    }

    private fun actionPendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, CapsuleActionReceiver::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun tryStartActivity(context: Context, intent: Intent): Boolean {
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
