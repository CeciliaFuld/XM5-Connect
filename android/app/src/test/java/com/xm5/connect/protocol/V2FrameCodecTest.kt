package com.xm5.connect.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class V2FrameCodecTest {

    private fun hex(s: String): ByteArray =
        s.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun encodeMatchesKnownGadgetbridgeAndXm5Vectors() {
        // GET audio codec (12 02), seq=1 -> 3E 0C 01 00 00 00 02 12 02 23 3C
        val codecFrame = V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 1, byteArrayOf(0x12, 0x02))
        assertArrayEquals(
            hex("3E 0C 01 00 00 00 02 12 02 23 3C"),
            V2FrameCodec.encode(codecFrame)
        )

        // GET quick access (F6 0D), seq=0 -> 3E 0C 00 00 00 00 02 F6 0D 11 3C (checksum wraps 0x111 -> 0x11)
        val qaFrame = V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, byteArrayOf(0xF6.toByte(), 0x0D))
        assertArrayEquals(
            hex("3E 0C 00 00 00 00 02 F6 0D 11 3C"),
            V2FrameCodec.encode(qaFrame)
        )

        // GET battery (22 00), seq=0 -> 3E 0C 00 00 00 00 02 22 00 30 3C
        val batFrame = V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, byteArrayOf(0x22, 0x00))
        assertArrayEquals(
            hex("3E 0C 00 00 00 00 02 22 00 30 3C"),
            V2FrameCodec.encode(batFrame)
        )
    }

    @Test
    fun escapeAndUnescapeSpecialMarkerBytesInPayloadAndChecksum() {
        // Payload containing 0x3C, 0x3D, 0x3E must be escaped to 3D 2C, 3D 2D, 3D 2E
        val specialPayload = byteArrayOf(0x3C, 0x3D, 0x3E)
        val frame = V2Frame(V2FrameCodec.DATA_TYPE_MDR_T2, 1, specialPayload)
        val encoded = V2FrameCodec.encode(frame)

        // Ensure no raw 0x3C or 0x3E appears in the interior of the wire frame
        for (i in 1 until encoded.size - 1) {
            assertTrue("Unescaped START in body", encoded[i] != V2FrameCodec.START_MARKER)
            assertTrue("Unescaped END in body", encoded[i] != V2FrameCodec.END_MARKER)
        }

        val decoded = V2FrameCodec.decodeSingle(encoded)
        assertTrue(decoded is DecodeResult.Success)
        assertEquals(frame, (decoded as DecodeResult.Success).frame)

        // Payload [0x3D], seq=0 -> 3E 0C 00 00 00 00 01 3D 2D 4A 3C
        val singleEsc = V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, byteArrayOf(0x3D))
        assertArrayEquals(hex("3E 0C 00 00 00 00 01 3D 2D 4A 3C"), V2FrameCodec.encode(singleEsc))

        // Checksum itself == 0x3D must be escaped: payload [0x30] -> checksum 0x0C+0+1+0x30 = 0x3D -> 3D 2D
        val escapedChecksumFrame = V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, byteArrayOf(0x30))
        assertArrayEquals(
            hex("3E 0C 00 00 00 00 01 30 3D 2D 3C"),
            V2FrameCodec.encode(escapedChecksumFrame)
        )
        val decodedEscChecksum = V2FrameCodec.decodeSingle(V2FrameCodec.encode(escapedChecksumFrame))
        assertEquals(DecodeResult.Success(escapedChecksumFrame), decodedEscChecksum)
    }

    @Test
    fun corruptedChecksumAndInvalidEscapeAreRejected() {
        // Flip checksum byte in valid battery query
        val badChecksum = hex("3E 0C 00 00 00 00 02 22 00 31 3C")
        val res1 = V2FrameCodec.decodeSingle(badChecksum)
        assertTrue("Expected checksum error", res1 is DecodeResult.Error)

        // Invalid escape sequence 0x3D 0x99
        val badEscape = hex("3E 0C 00 00 00 00 01 3D 99 4A 3C")
        val res2 = V2FrameCodec.decodeSingle(badEscape)
        assertTrue("Expected escape error", res2 is DecodeResult.Error)

        // Length mismatch
        val badLen = hex("3E 0C 00 00 00 00 05 22 00 33 3C")
        val res3 = V2FrameCodec.decodeSingle(badLen)
        assertTrue("Expected length error", res3 is DecodeResult.Error)
    }

    @Test
    fun ackFrameTogglesSequenceBitCorrectly() {
        val ackFor0 = V2FrameCodec.buildAck(0)
        assertEquals(V2FrameCodec.DATA_TYPE_ACK, ackFor0.dataType)
        assertEquals(1.toByte(), ackFor0.seqNum)
        assertEquals(0, ackFor0.payload.size)
        assertArrayEquals(hex("3E 01 01 00 00 00 00 02 3C"), V2FrameCodec.encode(ackFor0))

        val ackFor1 = V2FrameCodec.buildAck(1)
        assertEquals(0.toByte(), ackFor1.seqNum)
        assertArrayEquals(hex("3E 01 00 00 00 00 00 01 3C"), V2FrameCodec.encode(ackFor1))
    }

    @Test
    fun streamDecoderHandlesFragmentedReadsAndCoalescedFrames() {
        val f1 = V2Frame(V2FrameCodec.DATA_TYPE_ACK, 1, ByteArray(0))
        val f2 = V2Frame(V2FrameCodec.DATA_TYPE_MDR_T1, 0, byteArrayOf(0x23, 0x00, 0x56, 0x00))
        val f3 = V2Frame(V2FrameCodec.DATA_TYPE_MDR_T2, 1, byteArrayOf(0x3C, 0x01, 0x3D, 0x3E))

        val combined = byteArrayOf(0x00, 0xFF.toByte()) + // leading noise
            V2FrameCodec.encode(f1) +
            V2FrameCodec.encode(f2) +
            V2FrameCodec.encode(f3)

        val decoder = V2FrameCodec.StreamDecoder()
        val results = mutableListOf<DecodeResult>()
        // Feed 1 byte at a time to stress-test fragmentation
        for (b in combined) {
            results += decoder.feed(byteArrayOf(b))
        }

        assertEquals(3, results.size)
        assertEquals(DecodeResult.Success(f1), results[0])
        assertEquals(DecodeResult.Success(f2), results[1])
        assertEquals(DecodeResult.Success(f3), results[2])
    }
}
