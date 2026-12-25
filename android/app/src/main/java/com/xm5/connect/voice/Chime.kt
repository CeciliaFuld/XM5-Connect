package com.xm5.connect.voice

import android.content.Context
import android.media.*
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException

internal data class Chime(val bytes: ByteArray, val format: AudioFormat)

internal suspend fun readChime(ctx: Context, uri: Uri): Chime = withContext(Dispatchers.IO) {
    val source = MediaExtractor()
    try {
        source.setDataSource(ctx, uri, null)
        val index = (0 until source.trackCount).firstOrNull {
            source.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: throw IOException("Missing audio track")
        source.selectTrack(index)
        val input = source.getTrackFormat(index)
        val decoder = MediaCodec.createDecoderByType(input.getString(MediaFormat.KEY_MIME)!!)
        try {
            decoder.configure(input, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            val data = ByteArrayOutputStream()
            var eof = false
            while (true) {
                ensureActive()
                if (!eof) {
                    val slot = decoder.dequeueInputBuffer(10000)
                    if (slot >= 0) {
                        val time = source.sampleTime
                        val bytes = source.readSampleData(decoder.getInputBuffer(slot)!!, 0)
                        eof = bytes < 0 || time >= 10000000L
                        if (eof) decoder.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        else {
                            decoder.queueInputBuffer(slot, 0, bytes, time, 0)
                            source.advance()
                        }
                    }
                }
                val slot = decoder.dequeueOutputBuffer(info, 10000)
                if (slot < 0) continue
                if (info.size > 0) {
                    val chunk = ByteArray(info.size)
                    decoder.getOutputBuffer(slot)!!.get(chunk)
                    data.write(chunk)
                }
                decoder.releaseOutputBuffer(slot, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            val output = decoder.outputFormat
            val channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            if (channels !in 1..2 || data.size() == 0 ||
                output.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT) != AudioFormat.ENCODING_PCM_16BIT)
                throw IOException("Unsupported audio format")
            Chime(data.toByteArray(), AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(output.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                .setChannelMask(if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO).build())
        } finally {
            decoder.release()
        }
    } finally {
        source.release()
    }
}