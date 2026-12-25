package com.xm5.connect.voice

import android.content.Context
import android.media.*
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** Keep synthesis separate from playback so the actual media route can be checked. */
internal class HeadphoneSpeech(private val context: Context) : UtteranceProgressListener() {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val handler = Handler(Looper.getMainLooper())

    private class Request {
        val id = UUID.randomUUID().toString()
        val pcm = ByteArrayOutputStream()
        val done = CompletableDeferred<Boolean>()
        var format: AudioFormat? = null
    }

    @Volatile private var request: Request? = null

    override fun onStart(utteranceId: String) = Unit
    override fun onBeginSynthesis(utteranceId: String, sampleRateInHz: Int, audioFormat: Int, channelCount: Int) {
        val current = request?.takeIf { it.id == utteranceId } ?: return
        if (channelCount !in 1..2 || audioFormat != AudioFormat.ENCODING_PCM_16BIT) return
        current.format = AudioFormat.Builder().setSampleRate(sampleRateInHz).setEncoding(audioFormat)
            .setChannelMask(if (channelCount == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO)
            .build()
    }
    override fun onAudioAvailable(utteranceId: String, audio: ByteArray) {
        request?.takeIf { it.id == utteranceId }?.pcm?.write(audio)
    }
    override fun onDone(utteranceId: String) {
        request?.takeIf { it.id == utteranceId }?.done?.complete(true)
    }
    @Deprecated("TTS callback")
    override fun onError(utteranceId: String) {
        request?.takeIf { it.id == utteranceId }?.done?.complete(false)
    }

    fun target(address: String): AudioDeviceInfo? {
        val devices = if (Build.VERSION.SDK_INT >= 33) manager.getAudioDevicesForAttributes(media)
            else manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        return devices.singleOrNull()?.takeIf {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP && it.address.equals(address, true)
        }
    }

    suspend fun speak(engine: TextToSpeech, text: String, address: String, boostDb: Int): Boolean {
        if (target(address) == null || engine.voice?.isNetworkConnectionRequired != false) return false
        val utterance = Request()
        request = utterance
        val file = File.createTempFile("speech", ".wav", context.cacheDir)
        try {
            val status = if (Build.VERSION.SDK_INT >= 30) {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE).use { fd ->
                    // Unlink before synthesis. The engine writes only to the open descriptor.
                    if (!file.delete()) return false
                    engine.synthesizeToFile(text, android.os.Bundle(), fd, utterance.id)
                }
            } else engine.synthesizeToFile(text, android.os.Bundle(), file, utterance.id)
            if (status != TextToSpeech.SUCCESS) return false
            if (withTimeoutOrNull(30000L) { utterance.done.await() } != true) return false
            val format = utterance.format ?: return false
            val pcm = utterance.pcm.toByteArray()
            withContext(Dispatchers.Default) { boostSpeech(pcm, boostDb) }
            return play(pcm, format, address)
        } finally {
            request = null
            if (!utterance.done.isCompleted) engine.stop()
            if (file.exists() && !file.delete()) android.util.Log.w("XM5", "Could not remove TTS cache")
        }
    }

    suspend fun play(pcm: ByteArray, format: AudioFormat, address: String, gain: Float = 1f): Boolean {
        val output = target(address) ?: return false
        if (pcm.isEmpty()) return false
        val buffer = AudioTrack.getMinBufferSize(format.sampleRate, format.channelMask, format.encoding)
        if (buffer <= 0) return false
        val track = AudioTrack.Builder().setAudioAttributes(media).setAudioFormat(format)
            .setBufferSizeInBytes(buffer).setTransferMode(AudioTrack.MODE_STREAM).build()
        fun routed(): Boolean = if (Build.VERSION.SDK_INT >= 36)
            track.routedDevices.singleOrNull()?.id == output.id else track.routedDevice?.id == output.id
        var lost = false
        var released = false
        val listener = AudioRouting.OnRoutingChangedListener {
            if (!released && !routed()) {
                lost = true
                track.pause()
                track.flush()
            }
        }
        try {
            if (!track.setPreferredDevice(output)) return false
            if (track.setVolume(gain) != AudioTrack.SUCCESS) return false
            track.play()
            val silence = ByteArray(track.bufferSizeInFrames * format.channelCount * 2)
            if (track.write(silence, 0, silence.size, AudioTrack.WRITE_NON_BLOCKING) != silence.size) return false
            if (withTimeoutOrNull(800L) { while (!routed()) delay(10); true } != true) return false
            track.addOnRoutingChangedListener(listener, handler)
            return withTimeoutOrNull(60000L) {
                var offset = 0
                val end = (pcm.size + silence.size) / (format.channelCount * 2)
                while (track.playbackHeadPosition < end) {
                    if (lost || !routed() || target(address)?.id != output.id) return@withTimeoutOrNull false
                    if (offset < pcm.size) {
                        val written = track.write(pcm, offset, pcm.size - offset, AudioTrack.WRITE_NON_BLOCKING)
                        if (written < 0) return@withTimeoutOrNull false
                        offset += written
                    }
                    delay(12)
                }
                !lost
            } == true
        } finally {
            released = true
            track.removeOnRoutingChangedListener(listener)
            track.pause()
            track.flush()
            track.release()
        }
    }
}
