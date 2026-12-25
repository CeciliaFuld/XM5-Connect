package com.xm5.connect.capsule

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings

/**
 * realme UI / ColorOS background keep-alive helper for ensuring the Dynamic Capsule,
 * NotificationListenerService, and RFCOMM headphone control link remain active on realme GT6.
 *
 * Every settings launcher safely falls back to standard Android App Details settings so it
 * never crashes across firmware versions or non-realme devices.
 */
object RealmeBackgroundHelper {

    private val REALME_AUTOSTART_COMPONENTS: List<ComponentName> = listOf(
        // realme UI 4/5/6 & ColorOS 13/14/15 Oplus SafeCenter auto-startup managers
        ComponentName(
            "com.oplus.safecenter",
            "com.oplus.safecenter.permission.startup.StartupAppListActivity"
        ),
        ComponentName(
            "com.coloros.safecenter",
            "com.coloros.safecenter.permission.startup.StartupAppListActivity"
        ),
        ComponentName(
            "com.coloros.safecenter",
            "com.coloros.safecenter.startupapp.StartupAppListActivity"
        ),
        ComponentName(
            "com.oppo.safe",
            "com.oppo.safe.permission.startup.StartupAppListActivity"
        )
    )

    /**
     * Returns `true` if the app is currently whitelisted from Android Doze / battery optimization.
     */
    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            ?: return false
        return runCatching {
            powerManager.isIgnoringBatteryOptimizations(context.packageName)
        }.getOrDefault(false)
    }

    /**
     * Opens the system battery optimization exemption dialog (or general battery optimization list),
     * falling back safely to App Details settings.
     */
    fun openBatteryOptimizationSettings(context: Context) {
        val directRequest = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, directRequest)) return

        val listSettings = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, listSettings)) return

        openAppDetailsSettings(context)
    }

    /**
     * Attempts to launch realme UI / ColorOS "Auto-launch" (自启动) settings directly,
     * falling back safely to Android App Details settings on other ROMs or firmware revisions.
     */
    fun openRealmeAutoStartSettings(context: Context) {
        for (component in REALME_AUTOSTART_COMPONENTS) {
            val intent = Intent().apply {
                this.component = component
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(context, intent)) {
                return
            }
        }
        openAppDetailsSettings(context)
    }

    private fun openAppDetailsSettings(context: Context) {
        val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        tryStartActivity(context, fallback)
    }

    private fun tryStartActivity(context: Context, intent: Intent): Boolean {
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
