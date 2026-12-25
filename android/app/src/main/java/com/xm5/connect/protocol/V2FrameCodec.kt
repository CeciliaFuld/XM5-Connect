package com.xm5.connect.protocol

import java.io.ByteArrayOutputStream

/**
 * Sony MDR V2 RFCOMM framing codec.
 *
 * Wire format (verified against Gadgetbridge Message.java, mos9527 libmdr Command.cpp,
 * and WH-1000XM5 fw 2.5.1 captures in sony-xm4-xm5-xm6-control & omarchy-sony-xm5):
 *
 * ```
 * 0x3E | ESCAPE( DataType[1] | SeqNum[1] | PayloadLength[4, BE] | Payload[N] | Checksum[1] ) | 0x3C
 * ```
 *
 * - Checksum is `(sum of DataType, SeqNum, PayloadLength[0..3], Payload) mod 256`,
 *   computed BEFORE escaping.
 * - Escaping applies to every byte between 0x3E and 0x3C (including the checksum):
 *   - `0x3C` -> `0x3D 0x2C`
 *   - `0x3D` -> `0x3D 0x2D`
 *   - `0x3E` -> `0x3D 0x2E`
 */
object V2FrameCodec {

    const val START_MARKER: Byte = 0x3E
    const val END_MARKER: Byte = 0x3C
    const val ESCAPE_MARKER: Byte = 0x3D
    private const val ESCAPE_XOR_MASK: Int = 0x10

    const val DATA_TYPE_ACK: Byte = 0x01
    const val DATA_TYPE_MDR_T1: Byte = 0x0C // Table 1 (DATA_MDR)
    const val DATA_TYPE_MDR_T2: Byte = 0x0E // Table 2 (DATA_MDR_NO2)

    private const val MIN_UNESCAPED_LENGTH = 7 // type(1) + seq(1) + len(4) + checksum(1)
    private const val MAX_FRAME_BUFFER_BYTES = 16 * 1024

    /**
     * Toggles the 1-bit Sony RFCOMM ARQ sequence number (0 <-> 1).
     */
    fun nextSeq(seq: Byte): Byte = (1 - (seq.toInt() and 0x01)).toByte()

    /**
     * Builds an ACK frame acknowledging an inbound frame with sequence [receivedSeq].
     * Per Sony V2 ARQ rules, the ACK carries `seq = 1 - receivedSeq` and an empty payload.
     */
    fun buildAck(receivedSeq: Byte): V2Frame = V2Frame(
        dataType = DATA_TYPE_ACK,
        seqNum = nextSeq(receivedSeq),
        payload = ByteArray(0)
    )

    /**
     * Encodes a [V2Frame] into its complete escaped wire representation (`0x3E ... 0x3C`).
     */
    fun encode(frame: V2Frame): ByteArray {
        val len = frame.payload.size
        val unescaped = ByteArray(MIN_UNESCAPED_LENGTH + len)
        unescaped[0] = frame.dataType
        unescaped[1] = (frame.seqNum.toInt() and 0x01).toByte()
        unescaped[2] = ((len ushr 24) and 0xFF).toByte()
        unescaped[3] = ((len ushr 16) and 0xFF).toByte()
        unescaped[4] = ((len ushr 8) and 0xFF).toByte()
        unescaped[5] = (len and 0xFF).toByte()
        if (len > 0) {
            System.arraycopy(frame.payload, 0, unescaped, 6, len)
        }
        unescaped[6 + len] = computeChecksum(unescaped, 0, 6 + len)

        val out = ByteArrayOutputStream(unescaped.size + 8)
        out.write(START_MARKER.toInt() and 0xFF)
        for (b in unescaped) {
            if (b == END_MARKER || b == ESCAPE_MARKER || b == START_MARKER) {
                out.write(ESCAPE_MARKER.toInt() and 0xFF)
                out.write((b.toInt() and 0xFF) xor ESCAPE_XOR_MASK)
            } else {
                out.write(b.toInt() and 0xFF)
            }
        }
        out.write(END_MARKER.toInt() and 0xFF)
        return out.toByteArray()
    }

    /**
     * Decodes a single complete wire frame (starting with `0x3E` and ending with `0x3C`).
     */
    fun decodeSingle(wireFrame: ByteArray): DecodeResult {
        if (wireFrame.size < 2 || wireFrame.first() != START_MARKER || wireFrame.last() != END_MARKER) {
            return DecodeResult.Error("Missing 0x3E start or 0x3C end marker")
        }
        return decodeEscapedBody(wireFrame, 1, wireFrame.size - 1)
    }

    internal fun decodeEscapedBody(buffer: ByteArray, startInclusive: Int, endExclusive: Int): DecodeResult {
        val unescaped = ByteArrayOutputStream(endExclusive - startInclusive)
        var i = startInclusive
        while (i < endExclusive) {
            val b = buffer[i]
            if (b == ESCAPE_MARKER) {
                if (i + 1 >= endExclusive) {
                    return DecodeResult.Error("Truncated escape sequence at end of frame")
                }
                val next = buffer[i + 1].toInt() and 0xFF
                if (next != 0x2C && next != 0x2D && next != 0x2E) {
                    return DecodeResult.Error(
                        "Invalid escaped byte 0x${next.toString(16).uppercase().padStart(2, '0')} after 0x3D"
                    )
                }
                unescaped.write(next xor ESCAPE_XOR_MASK)
                i += 2
            } else {
                unescaped.write(b.toInt() and 0xFF)
                i += 1
            }
        }

        val body = unescaped.toByteArray()
        if (body.size < MIN_UNESCAPED_LENGTH) {
            return DecodeResult.Error("Unescaped frame too short: ${body.size} bytes")
        }

        val dataType = body[0]
        val seqNum = body[1]
        val declaredLen = ((body[2].toInt() and 0xFF) shl 24) or
            ((body[3].toInt() and 0xFF) shl 16) or
            ((body[4].toInt() and 0xFF) shl 8) or
            (body[5].toInt() and 0xFF)

        val actualPayloadLen = body.size - MIN_UNESCAPED_LENGTH
        if (declaredLen < 0 || declaredLen != actualPayloadLen) {
            return DecodeResult.Error(
                "Payload length mismatch: header=$declaredLen, actual=$actualPayloadLen"
            )
        }

        val expectedChecksum = computeChecksum(body, 0, body.size - 1)
        val actualChecksum = body[body.size - 1]
        if (expectedChecksum != actualChecksum) {
            return DecodeResult.Error(
                "Checksum mismatch: expected=0x${expectedChecksum.toHexByte()}, actual=0x${actualChecksum.toHexByte()}"
            )
        }

        val payload = body.copyOfRange(6, 6 + declaredLen)
        return DecodeResult.Success(V2Frame(dataType = dataType, seqNum = seqNum, payload = payload))
    }

    internal fun computeChecksum(bytes: ByteArray, offset: Int, length: Int): Byte {
        var sum = 0
        for (idx in offset until (offset + length)) {
            sum = (sum + (bytes[idx].toInt() and 0xFF)) and 0xFF
        }
        return sum.toByte()
    }

    fun dataTypeLabel(dataType: Byte): String = when (dataType) {
        DATA_TYPE_ACK -> "ACK(0x01)"
        DATA_TYPE_MDR_T1 -> "MDR_T1(0x0C)"
        DATA_TYPE_MDR_T2 -> "MDR_T2(0x0E)"
        else -> "TYPE(0x${dataType.toHexByte()})"
    }

    /**
     * Stateful incremental stream decoder for RFCOMM socket reads where frames may
     * arrive split across multiple `read()` chunks or coalesced back-to-back.
     */
    class StreamDecoder {
        private val frameBuffer = ByteArrayOutputStream(256)
        private var inFrame = false

        fun reset() {
            frameBuffer.reset()
            inFrame = false
        }

        fun feed(chunk: ByteArray, length: Int = chunk.size): List<DecodeResult> {
            val results = mutableListOf<DecodeResult>()
            val safeLen = length.coerceIn(0, chunk.size)
            for (i in 0 until safeLen) {
                val b = chunk[i]
                when {
                    b == START_MARKER -> {
                        // Start (or restart after a corrupted partial frame)
                        frameBuffer.reset()
                        inFrame = true
                    }
                    b == END_MARKER && inFrame -> {
                        val rawBody = frameBuffer.toByteArray()
                        frameBuffer.reset()
                        inFrame = false
                        results += decodeEscapedBody(rawBody, 0, rawBody.size)
                    }
                    inFrame -> {
                        if (frameBuffer.size() >= MAX_FRAME_BUFFER_BYTES) {
                            frameBuffer.reset()
                            inFrame = false
                            results += DecodeResult.Error("Frame exceeded maximum buffer size ($MAX_FRAME_BUFFER_BYTES B)")
                        } else {
                            frameBuffer.write(b.toInt() and 0xFF)
                        }
                    }
                    else -> {
                        // Ignore leading noise bytes outside 0x3E ... 0x3C
                    }
                }
            }
            return results
        }
    }
}

/**
 * Decoded or outbound Sony MDR V2 logical frame (unescaped payload).
 */
data class V2Frame(
    val dataType: Byte,
    val seqNum: Byte,
    val payload: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is V2Frame) return false
        return dataType == other.dataType &&
            seqNum == other.seqNum &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = dataType.toInt()
        result = 31 * result + seqNum.toInt()
        result = 31 * result + payload.contentHashCode()
        return result
    }

    override fun toString(): String =
        "V2Frame(type=${V2FrameCodec.dataTypeLabel(dataType)}, seq=${seqNum.toInt() and 0xFF}, payload=${payload.toHexString()})"
}

sealed interface DecodeResult {
    data class Success(val frame: V2Frame) : DecodeResult
    data class Error(val reason: String) : DecodeResult
}

fun Byte.toHexByte(): String =
    (this.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0')

fun ByteArray.toHexString(): String =
    joinToString(separator = " ") { it.toHexByte() }
