package com.xm5.connect.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class SpeechGainTest {
    @Test fun zeroIsBitExactAndSixDbBoostsQuietSpeechWithoutClipping() {
        val values = shortArrayOf(0, 1000, -1000, 16000, 25000, Short.MAX_VALUE, Short.MIN_VALUE)
        val pcm = ByteBuffer.allocate(values.size * 2).order(ByteOrder.nativeOrder())
        val samples = pcm.asShortBuffer()
        samples.put(values)
        boostSpeech(pcm.array(), 0)
        assertTrue(values.indices.all { values[it] == samples[it] })
        boostSpeech(pcm.array(), 6)
        assertEquals(0, samples[0].toInt())
        assertEquals(1995, samples[1].toInt())
        assertEquals(-1995, samples[2].toInt())
        assertTrue(samples[3] < samples[4] && samples[4] < samples[5])
        assertTrue(samples[5].toInt() in 25000..31130)
        assertTrue(samples[6].toInt() in -31130..-25000)
    }
}
