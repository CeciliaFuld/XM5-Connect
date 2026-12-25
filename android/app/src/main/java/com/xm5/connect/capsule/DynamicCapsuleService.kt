package com.xm5.connect.capsule

import com.xm5.connect.sessionStopped

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.HeadphoneState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Legacy opt-in Foreground Service hosting the self-drawn `WindowManager` overlay
 * (`CapsuleMode.LEGACY_OVERLAY`) for older Android devices without native Live Updates.
 */
class DynamicCapsuleService : Service() {

    private var renderer: DynamicCapsuleOverlayRenderer? = null
    private var serviceScope: CoroutineScope? = null
    private var stateSyncJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        DynamicCapsuleController.init(applicationContext)
        ensureNotificationChannel()
        serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (sessionStopped()) {
            stopSelf()
            return START_NOT_STICKY
        }
        startQuietForeground(DynamicCapsuleController.headphoneState.value)

        if (DynamicCapsuleController.config.value.capsuleMode != CapsuleMode.LEGACY_OVERLAY ||
            !DynamicCapsuleController.canDrawOverlays(this)
        ) {
            DynamicCapsuleController.setOverlayRunning(false)
            stopSelf()
            return START_NOT_STICKY
        }

        if (renderer == null) {
            renderer = DynamicCapsuleOverlayRenderer(
                context = applicationContext,
                windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            )
        }

        val attached = renderer?.attach() == true
        DynamicCapsuleController.setOverlayRunning(attached)
        if (!attached) {
            stopSelf()
            return START_NOT_STICKY
        }

        observeHeadphoneStateForNotification()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stateSyncJob?.cancel()
        stateSyncJob = null
        serviceScope?.cancel()
        serviceScope = null
        renderer?.detach()
        renderer = null
        if (DynamicCapsuleController.config.value.capsuleMode == CapsuleMode.LEGACY_OVERLAY) {
            DynamicCapsuleController.setOverlayRunning(false)
        }
        super.onDestroy()
    }

    private fun observeHeadphoneStateForNotification() {
        if (stateSyncJob?.isActive == true) return
        var lastSignature = ""
        stateSyncJob = serviceScope?.launch {
            DynamicCapsuleController.headphoneState.collect { hp ->
                val sig = "${hp.batteryLevel}|${hp.ambientSoundMode}|${hp.codec}"
                if (sig != lastSignature) {
                    lastSignature = sig
                    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    runCatching {
                        manager?.notify(NOTIFICATION_ID, buildForegroundNotification(hp))
                    }
                }
            }
        }
    }

    private fun startQuietForeground(state: HeadphoneState) {
        val notification = buildForegroundNotification(state)
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } catch (_: SecurityException) {
            runCatching { startForeground(NOTIFICATION_ID, notification) }
        } catch (_: Throwable) {
            runCatching { startForeground(NOTIFICATION_ID, notification) }
        }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "XM5 兼容悬浮胶囊",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "保持 WH-1000XM5 兼容模式自绘悬浮胶囊在后台运行"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildForegroundNotification(state: HeadphoneState): Notification {
        val shortMode = when (state.ambientSoundMode) {
            AmbientSoundMode.NOISE_CANCELING -> "降噪"
            AmbientSoundMode.AMBIENT_SOUND -> "环境"
            AmbientSoundMode.OFF -> "关闭"
        }
        val title = "${state.deviceName} · $shortMode · ${if (state.batteryLevel < 0) "—" else "${state.batteryLevel}%"}"
        val content = "${state.codec.name} · 兼容悬浮胶囊运行中"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            val extras = Bundle().apply {
                putBoolean(NativeLiveCapsuleManager.EXTRA_REQUEST_PROMOTED_ONGOING, true)
            }
            return Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_headset)
                .setContentTitle(title)
                .setContentText(content)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .addExtras(extras)
                .setShortCriticalText(
                    NativeLiveCapsuleManager.formatShortCriticalText(state, CapsuleUiMode.COMPACT_STATUS)
                )
                .build()
        }

        // Only the ordinary non-promoted service notification opens the app.
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val pendingIntent = launchIntent?.let {
            PendingIntent.getActivity(
                this, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_headset)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .apply {
                if (pendingIntent != null) setContentIntent(pendingIntent)
            }
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "xm5_dynamic_capsule_channel"
        private const val NOTIFICATION_ID = 3201
    }
}
