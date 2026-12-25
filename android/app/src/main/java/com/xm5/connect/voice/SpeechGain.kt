package com.xm5.connect.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign

/** PCM16 from TTS only. Leave music, notification cues and system volume alone. */
internal fun boostSpeech(pcm: ByteArray, decibels: Int) {
    if (decibels == 0) return
    val gain = 10.0.pow(decibels / 20.0)
    val samples = ByteBuffer.wrap(pcm).order(ByteOrder.nativeOrder()).asShortBuffer()
    for (i in 0 until samples.limit()) {
        val value = samples[i] * gain / 32768.0
        val level = abs(value)
        // Linear through normal speech, then smoothly approach 95% of full scale.
        val excess = level - 0.65
        val output = if (excess <= 0) value else value.sign * (0.65 + 0.30 * excess / (0.30 + excess))
        samples.put(i, (output * 32768.0).roundToInt().toShort())
    }
}
