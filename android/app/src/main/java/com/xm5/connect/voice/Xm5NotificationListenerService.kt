package com.xm5.connect.voice

import com.xm5.connect.sessionStopped
import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.flow.MutableStateFlow
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat

class Xm5NotificationListenerService : NotificationListenerService() {
    companion object {
        val connected = MutableStateFlow(false)
        @Volatile private var listener = java.lang.ref.WeakReference<Xm5NotificationListenerService>(null)

        // Some players publish artwork only in their media notification. Require
        // the same session token, and never open an arbitrary URI from an icon.
        @Suppress("DEPRECATION")
        fun mediaArt(
            packageName: String, token: android.media.session.MediaSession.Token,
            playerArt: (android.net.Uri) -> android.graphics.Bitmap?
        ): android.graphics.Bitmap? {
            val service = listener.get() ?: return null
            val item = service.activeNotifications?.firstOrNull {
                it.packageName == packageName && it.notification.extras
                    .getParcelable<android.media.session.MediaSession.Token>(Notification.EXTRA_MEDIA_SESSION) == token
            } ?: return null
            val icon = item.notification.getLargeIcon() ?: return null
            return when (icon.type) {
                android.graphics.drawable.Icon.TYPE_BITMAP ->
                    (icon.loadDrawable(service) as? android.graphics.drawable.BitmapDrawable)?.bitmap
                android.graphics.drawable.Icon.TYPE_URI,
                android.graphics.drawable.Icon.TYPE_URI_ADAPTIVE_BITMAP -> playerArt(icon.uri)
                else -> null
            }
        }

        fun restoreIfGranted(context: Context) {
            if (!connected.value && VoiceAnnouncerManager.isNotificationListenerEnabled(context)) {
                requestRebind(ComponentName(context, Xm5NotificationListenerService::class.java))
            }
        }

        // On GT6 the system can keep a stale binding after task removal. A package
        // change prompts it to re-evaluate the listener, without changing user grants.
        fun refreshStaleBinding(context: Context) {
            if (connected.value || context.sessionStopped() ||
                !VoiceAnnouncerManager.isNotificationListenerEnabled(context)) return
            val name = ComponentName(context, Xm5NotificationListenerService::class.java)
            val pm = context.packageManager
            val next = when (pm.getComponentEnabledSetting(name)) {
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                else -> return
            }
            pm.setComponentEnabledSetting(name, next, PackageManager.DONT_KILL_APP)
        }
    }

    private val history = ChatUpdates()

    override fun onListenerConnected() {
        super.onListenerConnected()
        listener = java.lang.ref.WeakReference(this)
        connected.value = true
        if (sessionStopped()) VoiceAnnouncerManager.setControl(null)
    }

    override fun onListenerDisconnected() {
        listener.clear()
        connected.value = false
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (listener.get() === this) listener.clear()
        connected.value = false
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!VoiceAnnouncerManager.accepts(sbn.postTime) || sbn.isOngoing || sbn.packageName == packageName) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val pkg = sbn.packageName
        if (pkg !in VoiceAnnouncerManager.config.value.allowedPackages) return
        val extras = n.extras
        val title = conversationName(pkg, extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty())
        val conversation = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
            ?.let { conversationName(pkg, it.toString()) }?.takeIf { it.isNotBlank() }
        val group = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)
        val chat = pkg == VoiceConfig.PKG_WECHAT || pkg == VoiceConfig.PKG_QQ
        val thread = n.shortcutId ?: (conversation ?: title)
        val messages = if (chat)
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)?.messages
        else null
        val lines = if (!messages.isNullOrEmpty()) {
            messages.mapNotNull { m ->
                val from = m.person?.name?.toString() ?: return@mapNotNull null
                val body = m.text?.toString() ?: return@mapNotNull null
                ChatLine(body, conversationName(pkg, from), m.timestamp)
            }
        } else {
            val body = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.takeIf { it.isNotBlank() }
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: return
            listOf(ChatLine(body, title, sbn.postTime))
        }
        for (line in history.fresh("$pkg/$thread", lines)) {
            if (!VoiceAnnouncerManager.accepts(line.time)) continue
            VoiceAnnouncerManager.onNotificationReceived(pkg, line.sender, line.text,
                conversation, group, line.time, n.shortcutId, title)
        }
    }
}
