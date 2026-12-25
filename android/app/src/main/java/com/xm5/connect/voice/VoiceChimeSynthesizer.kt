package com.xm5.connect.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure-PCM chime synthesizer tuned for Bluetooth A2DP (LDAC / AAC / SBC) headphones.
 *
 * Includes a 140 ms silent pre-roll to wake the Bluetooth audio pipeline cleanly before
 * tone onset, a warm 350–450 ms harmonic chime normalized to ~0.80 peak amplitude, and
 * a 180 ms silent post-roll so the full tone drains out of the headset buffer before
 * [AudioTrack.stop] / [AudioTrack.release].
 */
object VoiceChimeSynthesizer {

    const val SAMPLE_RATE = 44_100
    const val PRE_ROLL_MS = 140
    const val POST_ROLL_MS = 180

    private data class ToneSegment(
        val frequencyHz: Double,
        val durationMs: Int,
        val amplitude: Double = 0.80,
        val harmonic2Ratio: Double = 0.24,
        val harmonic3Ratio: Double = 0.08,
        val decayRate: Double = 2.6,
        val attackMs: Int = 12
    )

    /**
     * Generates the full 16-bit mono PCM waveform (including pre-roll and post-roll)
     * for a [SoundCueStyle]. Returns an empty array for [SoundCueStyle.NONE].
     */
    fun generateNotificationChimePcm(style: SoundCueStyle): ShortArray {
        val segments = segmentsForStyle(style)
        if (segments.isEmpty()) return ShortArray(0)
        return synthesizeWithRolls(segments)
    }

    /**
     * Generates the full 16-bit mono PCM waveform (including pre-roll and post-roll)
     * for an optional headphone mode-switch cue.
     */
    fun generateModeSwitchChimePcm(modeLabel: String): ShortArray {
        val lower = modeLabel.lowercase()
        val segments = when {
            lower.contains("降噪") || lower.contains("noise") || lower.contains("nc") -> listOf(
                // Calm descending fifth (E5 -> A4)
                ToneSegment(frequencyHz = 659.25, durationMs = 155, amplitude = 0.78, harmonic2Ratio = 0.20, harmonic3Ratio = 0.06, decayRate = 2.4),
                ToneSegment(frequencyHz = 0.0, durationMs = 25, amplitude = 0.0),
                ToneSegment(frequencyHz = 440.0, durationMs = 210, amplitude = 0.80, harmonic2Ratio = 0.18, harmonic3Ratio = 0.05, decayRate = 2.8)
            )
            lower.contains("环境") || lower.contains("ambient") || lower.contains("amb") -> listOf(
                // Open ascending fifth (C5 -> G5)
                ToneSegment(frequencyHz = 523.25, durationMs = 150, amplitude = 0.78, harmonic2Ratio = 0.22, harmonic3Ratio = 0.08, decayRate = 2.4),
                ToneSegment(frequencyHz = 0.0, durationMs = 25, amplitude = 0.0),
                ToneSegment(frequencyHz = 783.99, durationMs = 215, amplitude = 0.80, harmonic2Ratio = 0.22, harmonic3Ratio = 0.08, decayRate = 2.8)
            )
            else -> listOf(
                // Clean neutral resonant tone (D5)
                ToneSegment(frequencyHz = 587.33, durationMs = 360, amplitude = 0.78, harmonic2Ratio = 0.20, harmonic3Ratio = 0.06, decayRate = 3.2)
            )
        }
        return synthesizeWithRolls(segments)
    }

    /**
     * Plays a synthesized notification cue matching the selected [SoundCueStyle].
     */
    suspend fun playNotificationChime(style: SoundCueStyle = SoundCueStyle.SOFT_CHIME) {
        val pcm = generateNotificationChimePcm(style)
        if (pcm.isEmpty()) return
        playPcm(pcm)
    }

    /**
     * Distinct clean earcon replacing built-in headphone mode switch prompts.
     */
    suspend fun playModeSwitchChime(modeLabel: String) {
        val pcm = generateModeSwitchChimePcm(modeLabel)
        if (pcm.isEmpty()) return
        playPcm(pcm)
    }

    private fun segmentsForStyle(style: SoundCueStyle): List<ToneSegment> = when (style) {
        SoundCueStyle.SOFT_CHIME -> listOf(
            // A single soft C5, with a gradual attack instead of two bright bells.
            ToneSegment(frequencyHz = 523.25, durationMs = 210, amplitude = 0.55,
                harmonic2Ratio = 0.035, harmonic3Ratio = 0.0, decayRate = 9.0, attackMs = 40)
        )
        SoundCueStyle.DOUBLE_PING -> listOf(
            // Crisp double bell ping E6 -> gap -> G6 (410 ms)
            ToneSegment(frequencyHz = 1318.51, durationMs = 130, amplitude = 0.80, harmonic2Ratio = 0.28, harmonic3Ratio = 0.10, decayRate = 4.2),
            ToneSegment(frequencyHz = 0.0, durationMs = 90, amplitude = 0.0),
            ToneSegment(frequencyHz = 1567.98, durationMs = 190, amplitude = 0.84, harmonic2Ratio = 0.26, harmonic3Ratio = 0.09, decayRate = 3.8)
        )
        SoundCueStyle.SONY_BEEP -> listOf(
            // Clean Sony-style warm dual chime B5 -> gap -> F#6 (400 ms)
            ToneSegment(frequencyHz = 987.77, durationMs = 145, amplitude = 0.78, harmonic2Ratio = 0.10, harmonic3Ratio = 0.03, decayRate = 2.0),
            ToneSegment(frequencyHz = 0.0, durationMs = 55, amplitude = 0.0),
            ToneSegment(frequencyHz = 1479.98, durationMs = 200, amplitude = 0.82, harmonic2Ratio = 0.10, harmonic3Ratio = 0.03, decayRate = 2.4)
        )
        SoundCueStyle.NONE -> emptyList()
    }

    private fun synthesizeWithRolls(segments: List<ToneSegment>): ShortArray {
        val preRollSamples = (SAMPLE_RATE * PRE_ROLL_MS) / 1000
        val postRollSamples = (SAMPLE_RATE * POST_ROLL_MS) / 1000
        val toneSamples = segments.sumOf { (SAMPLE_RATE * it.durationMs) / 1000 }
        val totalSamples = preRollSamples + toneSamples + postRollSamples
        val buffer = ShortArray(totalSamples)

        var offset = preRollSamples
        for (segment in segments) {
            val count = (SAMPLE_RATE * segment.durationMs) / 1000
            if (segment.frequencyHz <= 0.0 || segment.amplitude <= 0.0 || count <= 0) {
                offset += count
                continue
            }

            val attackSamples = min(count / 5, (SAMPLE_RATE * segment.attackMs) / 1000).coerceAtLeast(1)
            val releaseSamples = min(count / 3, (SAMPLE_RATE * 32) / 1000).coerceAtLeast(1)
            val raw = DoubleArray(count)
            var peak = 0.0

            for (i in 0 until count) {
                val t = i.toDouble() / SAMPLE_RATE
                val fundamental = sin(2.0 * PI * segment.frequencyHz * t)
                val h2 = segment.harmonic2Ratio * sin(2.0 * PI * segment.frequencyHz * 2.0 * t)
                val h3 = segment.harmonic3Ratio * sin(2.0 * PI * segment.frequencyHz * 3.0 * t)

                val attack = if (i < attackSamples) i.toDouble() / attackSamples else 1.0
                val release = if (i > count - releaseSamples) {
                    (count - i).toDouble() / releaseSamples
                } else {
                    1.0
                }
                val naturalDecay = exp(-segment.decayRate * t)
                val value = (fundamental + h2 + h3) * attack * release * naturalDecay
                raw[i] = value
                peak = max(peak, abs(value))
            }

            val scale = if (peak > 1e-6) (segment.amplitude / peak) * Short.MAX_VALUE else 0.0
            for (i in 0 until count) {
                val sample = (raw[i] * scale)
                    .toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                buffer[offset + i] = sample.toShort()
            }
            offset += count
        }

        return buffer
    }

    private suspend fun playPcm(pcm: ShortArray) {
        if (pcm.isEmpty()) return
        val byteSize = pcm.size * 2
        val durationMs = (pcm.size * 1000L) / SAMPLE_RATE
        val minBuf = runCatching {
            AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
        }.getOrDefault(0).coerceAtLeast(0)
        val bufferSize = max(byteSize, minBuf)

        withTimeoutOrNull(durationMs + 500L) {
            var track: AudioTrack? = null
            try {
                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferSize)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()

                if (track.state == AudioTrack.STATE_INITIALIZED) {
                    track.setVolume(AudioTrack.getMaxVolume())
                    val written = track.write(pcm, 0, pcm.size)
                    if (written > 0) {
                        track.play()
                        // Wait the full clip duration (pre-roll + chime + post-roll) plus a small
                        // safety margin so Bluetooth LDAC/AAC finishes draining before release.
                        delay(durationMs + 80L)
                    }
                }
            } catch (_: Throwable) {
                // AudioTrack may be unavailable in JVM unit tests or headless environments.
            } finally {
                try {
                    track?.stop()
                } catch (_: Throwable) {
                }
                try {
                    track?.release()
                } catch (_: Throwable) {
                }
            }
        }
    }
}
