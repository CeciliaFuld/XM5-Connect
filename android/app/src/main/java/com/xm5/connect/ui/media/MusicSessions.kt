package com.xm5.connect.ui.media

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import com.xm5.connect.data.*
import com.xm5.connect.voice.Xm5NotificationListenerService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Read only public player metadata, using the existing notification listener grant. */
internal class MusicSessions(context: Context, scope: CoroutineScope, address: String?) {
    private val app = context.applicationContext
    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private val audio = context.getSystemService(android.media.AudioManager::class.java)
    private val listener = ComponentName(context, Xm5NotificationListenerService::class.java)
    private val dao = Xm5Database.getInstance(context).musicDao()
    val selected = MutableStateFlow(address)
    @OptIn(ExperimentalCoroutinesApi::class)
    val plays = selected.flatMapLatest { dao.observe(it.orEmpty()) }
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    private data class Metadata(
        val song: Song, val duration: Long, val albumArtist: String, val media: MediaMetadata,
        val packageName: String, val token: android.media.session.MediaSession.Token
    )

    private fun cacheImage(song: Song, metadata: Metadata): Boolean {
        return try {
            if (AlbumArt.exists(app, song)) return true
            val image = metadata.media.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: metadata.media.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: metadata.media.description.iconBitmap
                ?: Xm5NotificationListenerService.mediaArt(metadata.packageName, metadata.token)
                ?: return false
            AlbumArt.save(app, song, image)
            AlbumArt.exists(app, song)
        } catch (_: java.io.IOException) {
            false
        } catch (_: RuntimeException) {
            // Revoked listener grant, stale notification or malformed artwork.
            false
        }
    }

    private fun playerMetadata(allowPaused: Boolean = false): Metadata? = try {
        manager.getActiveSessions(listener).firstNotNullOfOrNull { controller ->
            val state = controller.playbackState?.state
            if (state != PlaybackState.STATE_PLAYING && !(allowPaused && state == PlaybackState.STATE_PAUSED) ||
                controller.playbackInfo?.playbackType != android.media.session.MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL)
                return@firstNotNullOfOrNull null
            val info = controller.metadata ?: return@firstNotNullOfOrNull null
            fun field(key: String) = info.getText(key)?.toString().orEmpty().trim()
            val title = field(MediaMetadata.METADATA_KEY_TITLE).ifBlank { field(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) }
            val artist = field(MediaMetadata.METADATA_KEY_ARTIST).ifBlank { field(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) }
            val player = when (controller.packageName) {
                "com.tencent.qqmusic" -> "QQ 音乐"
                "com.netease.cloudmusic" -> "网易云音乐"
                "com.kugou.android" -> "酷狗音乐"
                "com.spotify.music" -> "Spotify"
                "com.google.android.apps.youtube.music" -> "YouTube Music"
                else -> if (artist.isNotEmpty()) controller.packageName else return@firstNotNullOfOrNull null
            }
            if (title.isBlank()) return@firstNotNullOfOrNull null
            Metadata(Song(title.take(120), artist.take(100),
                field(MediaMetadata.METADATA_KEY_ALBUM).take(100), player.take(64)),
                info.getLong(MediaMetadata.METADATA_KEY_DURATION), field(MediaMetadata.METADATA_KEY_ALBUM_ARTIST), info,
                controller.packageName, controller.sessionToken)
        }
    } catch (_: SecurityException) {
        null // Listener access was not granted or was revoked.
    }

    fun start(scope: CoroutineScope, stream: StateFlow<String?>, media: StateFlow<Boolean>,
              allowed: () -> Boolean) {
        scope.launch(Dispatchers.IO) {
            dao.repairLyrics()
            val recorder = MusicRecorder()
            var saved: Song? = null
            // On upgrade the player can still provide a paused track's artwork.
            // Only enrich an exact match, without starting a listening interval.
            val target = selected.value
            if (target != null && allowed()) {
                playerMetadata(allowPaused = true)?.let { metadata ->
                    if (dao.observe(target).first().any { it.song == metadata.song } &&
                        cacheImage(metadata.song, metadata)) saved = metadata.song
                }
            }
            var attempted: Song? = null
            var retryAt = 0L
            suspend fun sample(address: String?, metadata: Metadata?) {
                recorder.sample(address, metadata?.song, System.currentTimeMillis(),
                    metadata?.duration ?: 0, metadata?.albumArtist.orEmpty())?.let { dao.saveLocal(it) }
                val song = recorder.playingSong ?: return
                if (song == saved || metadata == null) return
                val now = android.os.SystemClock.elapsedRealtime()
                if (song == attempted && now < retryAt) return
                attempted = song
                retryAt = now + 10000
                if (cacheImage(song, metadata)) saved = song
            }
            try {
                while (isActive) {
                    val address = stream.value?.takeIf { it == selected.value && (media.value || audio.isMusicActive) && allowed() }
                    sample(address, if (address != null) playerMetadata() else null)
                    delay(1000)
                }
            } finally {
                withContext(NonCancellable) { sample(null, null) }
            }
        }
    }
}
