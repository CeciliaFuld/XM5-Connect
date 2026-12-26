package com.xm5.connect

import android.Manifest
import android.app.*
import android.bluetooth.*
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.xm5.connect.ui.Xm5ViewModel
import com.xm5.connect.voice.VoiceAnnouncerManager

enum class ConnectMode(val label: String) {
    AUTO("全自动"), OPEN("打开 App 自动连接"), MANUAL("手动连接");

    fun shouldConnect(
        opened: Boolean, audioConnected: Boolean, paused: Boolean, recoveringQuality: Boolean = false
    ): Boolean = !paused && (audioConnected || recoveringQuality) &&
        (this == AUTO || this == OPEN && opened)
}

internal fun Context.sessionPrefs() = getSharedPreferences("xm5_session", Context.MODE_PRIVATE)
// Some realme builds kill the process before Service.onTaskRemoved is dispatched.
// Android can rebind the notification listener immediately in a brand new process.
internal fun Context.sessionStopped(): Boolean {
    val prefs = sessionPrefs()
    if (prefs.getBoolean("exited", true)) return true
    if (getSystemService(ActivityManager::class.java).appTasks.isNotEmpty()) return false
    prefs.edit().putBoolean("exited", true).apply()
    return true
}

internal fun Context.canConnect() = Build.VERSION.SDK_INT < 31 ||
    checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

// One owner for both the activity and a Bluetooth-initiated background session.
object ControlSession {
    private val store = ViewModelStore()
    private var current: Xm5ViewModel? = null

    fun open(app: Application, userOpened: Boolean): Xm5ViewModel {
        if (userOpened) app.sessionPrefs().edit().putBoolean("exited", false).apply()
        val model = current ?: ViewModelProvider(store,
            ViewModelProvider.AndroidViewModelFactory.getInstance(app))[Xm5ViewModel::class.java]
            .also { current = it }
        model.openSession(userOpened)
        return model
    }

    fun exit(context: Context) {
        context.sessionPrefs().edit().putBoolean("exited", true).apply()
        VoiceAnnouncerManager.releaseSession()
        store.clear()
        current = null
        context.stopService(Intent(context, ControlService::class.java))
    }
}

class HeadsetReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = context.sessionPrefs()
        if (!context.canConnect()) return
        val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
        if (device.address != prefs.getString("address", null)) return
        if (intent.action == BluetoothDevice.ACTION_ACL_DISCONNECTED) {
            prefs.edit().putBoolean("paused", false).apply()
            context.getSharedPreferences("xm5_lan_pair", Context.MODE_PRIVATE)
                .edit().remove("pcHeadset").apply()
            return
        }
        if (context.sessionStopped() || intent.action != BluetoothDevice.ACTION_ACL_CONNECTED ||
            prefs.getString("mode", "AUTO") != "AUTO" || prefs.getBoolean("demo", false)) return
        if (prefs.getBoolean("paused", false)) return
        try {
            context.startForegroundService(Intent(context, ControlService::class.java))
        } catch (e: IllegalStateException) {
            android.util.Log.w("XM5", "Android blocked background connection", e)
        }
    }
}

class ControlService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (sessionStopped() || !canConnect()) {
            stopSelf()
            return START_NOT_STICKY
        }
        val channel = "xm5_control"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "耳机连接", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        startForeground(5071, Notification.Builder(this, channel)
            .setContentTitle("XM5 Connect").setContentText("耳机连接服务")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(open).setOngoing(true).build())
        ControlSession.open(application, false)
        // Allow Android to recreate an active automatic session after a process kill.
        // Explicit exit still stops the service and sessionStopped() guards restarts.
        val prefs = sessionPrefs()
        return if (prefs.getString("mode", "AUTO") == "AUTO" && !prefs.getBoolean("demo", false) &&
            !prefs.getBoolean("paused", false)) START_STICKY else START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        ControlSession.exit(this)
        stopSelf()
    }
}
