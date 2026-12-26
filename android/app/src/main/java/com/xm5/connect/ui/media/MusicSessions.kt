package com.xm5.connect.ui.media

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.util.Size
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

    private fun playerArt(packageName: String, uri: Uri): android.graphics.Bitmap? {
        // A player may expose a thumbnail from its own cache. Do not open arbitrary
        // network/file URLs or use our permissions to read an unrelated provider.
        if (uri.scheme != "content") return null
        val authority = uri.authority ?: return null
        val provider = app.packageManager.resolveContentProvider(authority, 0)
        if (provider?.packageName != packageName) return null
        return app.contentResolver.loadThumbnail(uri, Size(200, 200), null)
    }

    private fun cacheImage(song: Song, metadata: Metadata): Boolean {
        if (AlbumArt.exists(app, song)) return true
        fun accept(source: () -> android.graphics.Bitmap?): Boolean = try {
            source()?.let { AlbumArt.save(app, song, it) } == true
        } catch (_: java.io.IOException) {
            false
        } catch (_: RuntimeException) {
            false // Missing grant, stale notification or malformed artwork.
        }
        val info = metadata.media
        for (key in listOf(MediaMetadata.METADATA_KEY_ALBUM_ART, MediaMetadata.METADATA_KEY_ART,
                MediaMetadata.METADATA_KEY_DISPLAY_ICON)) {
            if (accept { info.getBitmap(key) }) return true
        }
        if (accept { Xm5NotificationListenerService.mediaArt(metadata.packageName, metadata.token) {
                playerArt(metadata.packageName, it)
            } }) return true
        for (key in listOf(MediaMetadata.METADATA_KEY_ALBUM_ART_URI, MediaMetadata.METADATA_KEY_ART_URI,
                MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)) {
            if (accept { info.getString(key)?.let { playerArt(metadata.packageName, Uri.parse(it)) } }) return true
        }
        return false
    }

    private fun playerMetadata(allowPaused: Boolean = false): Metadata? = try {
        manager.getActiveSessions(listener).firstNotNullOfOrNull { controller ->
            if (isPotPlayer(controller.packageName)) return@firstNotNullOfOrNull null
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
            // A slow content provider must not block the one-second listening clock.
            val covers = kotlinx.coroutines.channels.Channel<Pair<Song, Metadata>>(
                kotlinx.coroutines.channels.Channel.CONFLATED)
            launch {
                var saved: Song? = null
                for ((song, metadata) in covers) {
                    if (saved != song && cacheImage(song, metadata)) saved = song
                }
            }
            // On upgrade the player can still provide a paused track's artwork.
            // Only enrich an exact match, without starting a listening interval.
            val target = selected.value
            if (target != null && allowed()) {
                playerMetadata(allowPaused = true)?.let { metadata ->
                    if (dao.observe(target).first().any { it.song == metadata.song }) {
                        covers.trySend(metadata.song to metadata)
                    }
                }
            }
            var attempted: Song? = null
            var retryAt = 0L
            suspend fun sample(address: String?, metadata: Metadata?) {
                recorder.sample(address, metadata?.song, System.currentTimeMillis(),
                    metadata?.duration ?: 0, metadata?.albumArtist.orEmpty())?.let { dao.saveLocal(it) }
                val song = recorder.playingSong ?: return
                if (metadata == null) return
                val now = android.os.SystemClock.elapsedRealtime()
                if (song == attempted && now < retryAt) return
                attempted = song
                retryAt = now + 5000
                covers.trySend(song to metadata)
            }
            try {
                while (isActive) {
                    val address = stream.value?.takeIf { it == selected.value && (media.value || audio.isMusicActive) && allowed() }
                    sample(address, if (address != null) playerMetadata() else null)
                    delay(1000)
                }
            } finally {
                covers.close()
                withContext(NonCancellable) { sample(null, null) }
            }
        }
    }
}
