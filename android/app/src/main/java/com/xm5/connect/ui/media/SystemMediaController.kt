package com.xm5.connect.ui.media

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioManager
import android.media.AudioAttributes
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

enum class SoundPressureRisk {
    SAFE,
    MODERATE,
    HIGH
}

data class SystemMediaState(
    val source: String = "PHONE",
    val activeSource: String = "UNKNOWN",
    val remoteTitle: String = "",
    val coordinated: Boolean = false,
    val volumeIndex: Int = 0,
    val maxVolumeIndex: Int = 15,
    val volumePercent: Int = 0,
    val isMusicActive: Boolean = false,
    val estimatedDb: Int = 45,
    val riskLevel: SoundPressureRisk = SoundPressureRisk.SAFE,
    val listeningHint: String = "处于安全聆听范围（本地音量估算）",
    val lastActionHint: String = "控制系统媒体播放"
)

class SystemMediaController(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager =
        appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val _mediaState = MutableStateFlow(readCurrentState())
    val mediaState: StateFlow<SystemMediaState> = _mediaState.asStateFlow()

    private var started = false
    private var optimisticPlaying: Boolean? = null

    // Unlike the play/pause button preview, only active media tracks count toward usage.
    private val _mediaPlaying = MutableStateFlow(false)
    val mediaPlaying = _mediaPlaying.asStateFlow()
    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
            _mediaPlaying.value = configs.any {
                it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA
            }
        }
    }

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refresh()
        }
    }

    private val settingsObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            refresh()
        }
    }

    fun start() {
        if (started) return
        started = true
        audioManager.registerAudioPlaybackCallback(playbackCallback, Handler(Looper.getMainLooper()))
        playbackCallback.onPlaybackConfigChanged(audioManager.activePlaybackConfigurations)
        val filter = IntentFilter().apply {
            addAction("android.media.VOLUME_CHANGED_ACTION")
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(volumeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            appContext.registerReceiver(volumeReceiver, filter)
        }
        runCatching {
            appContext.contentResolver.registerContentObserver(
                Settings.System.CONTENT_URI,
                true,
                settingsObserver
            )
        }
        refresh()
    }

    fun stop() {
        if (!started) return
        started = false
        audioManager.unregisterAudioPlaybackCallback(playbackCallback)
        runCatching { appContext.unregisterReceiver(volumeReceiver) }
        runCatching { appContext.contentResolver.unregisterContentObserver(settingsObserver) }
    }

    fun refresh(actionHint: String? = null) {
        _mediaState.value = readCurrentState(actionHint ?: _mediaState.value.lastActionHint)
    }

    fun setVolumePercent(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val targetIndex = ((clamped / 100f) * maxVol).roundToInt().coerceIn(0, maxVol)
        runCatching {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetIndex, 0)
        }
        refresh()
    }

    fun playPause() {
        dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        val currentActive = audioManager.isMusicActive
        optimisticPlaying = !currentActive
        refresh(if (!currentActive) "已发送播放指令" else "已发送暂停指令")
    }

    fun previousTrack() {
        dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        refresh("已发送上一曲指令")
    }

    fun nextTrack() {
        dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
        refresh("已发送下一曲指令")
    }

    private fun dispatchMediaKey(keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        runCatching {
            audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            audioManager.dispatchMediaKeyEvent(KeyEvent(now, now + 15L, KeyEvent.ACTION_UP, keyCode, 0))
        }
    }

    private fun readCurrentState(actionHint: String = "控制系统媒体播放"): SystemMediaState {
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val currentVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
        val percent = ((currentVol.toFloat() / maxVol.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
        val systemActive = runCatching { audioManager.isMusicActive }.getOrDefault(false)
        if (systemActive) {
            optimisticPlaying = null
        }
        val active = optimisticPlaying ?: systemActive

        // Local volume-based SPL estimate (clearly presented to user as an estimate, not a hardware meter).
        val estimatedDb = when {
            percent == 0 -> 38
            active -> (46 + (percent * 0.48f)).roundToInt().coerceIn(46, 94)
            else -> (42 + (percent * 0.44f)).roundToInt().coerceIn(42, 86)
        }

        val (risk, hint) = when {
            estimatedDb < 70 -> SoundPressureRisk.SAFE to "当前估算音压温和，适合长时间舒适聆听"
            estimatedDb < 82 -> SoundPressureRisk.MODERATE to "适中音量，连续聆听建议每隔 1 小时适当休息"
            else -> SoundPressureRisk.HIGH to "估算音压偏高，建议适当降低音量以保护听力"
        }

        return SystemMediaState(
            volumeIndex = currentVol,
            maxVolumeIndex = maxVol,
            volumePercent = percent,
            isMusicActive = active,
            estimatedDb = estimatedDb,
            riskLevel = risk,
            listeningHint = hint,
            lastActionHint = actionHint
        )
    }
}
