package com.vrec.app.experimental.daemon

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.IOException
import java.net.Socket
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class AudioStreamTest {
    private class FakeSocket(private val bytes: ByteArray) : Socket() {
        override fun getInputStream(): InputStream = ByteArrayInputStream(bytes)
    }

    private fun framed(packetData: ByteArray = byteArrayOf(1, 2, 3)): ByteArray =
        ByteArrayOutputStream().also { buffer ->
            DataOutputStream(buffer).use { out ->
                out.writeBytes("opus")
                out.writeLong(123456L)
                out.writeInt(packetData.size)
                out.write(packetData)
            }
        }.toByteArray()

    @Test fun readsCompletePacketAndStopsOnlyAtExactBoundary() {
        AudioStream(FakeSocket(framed())).use { stream ->
            assertEquals("opus", stream.codecId)
            val packet = stream.readPacket()!!
            assertEquals(123456L, packet.pts)
            assertArrayEquals(byteArrayOf(1, 2, 3), packet.data)
            assertNull(stream.readPacket())
        }
    }

    @Test fun cleanEndImmediatelyAfterCodecIsAllowed() {
        AudioStream(FakeSocket("opus".toByteArray())).use {
            assertNull(it.readPacket())
        }
    }

    @Test fun partiallyWrittenFrameHeaderMustFailImport() {
        val truncated = framed().copyOfRange(0, 8) // codec + partial pts
        AudioStream(FakeSocket(truncated)).use {
            assertThrows(EOFException::class.java) { it.readPacket() }
        }
    }

    @Test fun partiallyWrittenPayloadMustFailImport() {
        val truncated = framed().copyOf(framed().size - 1)
        AudioStream(FakeSocket(truncated)).use {
            assertThrows(EOFException::class.java) { it.readPacket() }
        }
    }

    @Test fun implausiblePayloadIsRejectedBeforeAllocatingMemory() {
        val raw = ByteArrayOutputStream().also { buffer ->
            DataOutputStream(buffer).use { out ->
                out.writeBytes("opus")
                out.writeLong(1L)
                out.writeInt(1 shl 25)
            }
        }.toByteArray()
        AudioStream(FakeSocket(raw)).use {
            assertThrows(IllegalStateException::class.java) { it.readPacket() }
        }
    }
    private fun verified(payload: ByteArray, magic: Int = RecordingTransfer.AUDIO, declared: Long = payload.size.toLong()) =
        ByteArrayOutputStream().also { buffer ->
            DataOutputStream(buffer).use { out ->
                out.writeInt(magic)
                out.writeLong(declared)
                out.write(payload)
                out.write(MessageDigest.getInstance("SHA-256").digest(payload))
            }
        }.toByteArray()

    @Test fun confirmedCompletionCanBeReadAfterOnePacket() {
        AudioStream(FakeSocket(verified(framed())), verified = true).use {
            assertNotNull(it.readPacket())
            assertNull(it.readPacket())
            assertNull(it.readPacket())
        }
    }

    @Test fun cleanTransportEofAtPacketBoundaryWithoutDigestFails() {
        val incomplete = verified(framed()).dropLast(32).toByteArray()
        AudioStream(FakeSocket(incomplete), verified = true).use {
            assertNotNull(it.readPacket())
            assertThrows(EOFException::class.java) { it.readPacket() }
        }
    }

    @Test fun partialPayloadAndCorruptCompletionFailWithoutRetryState() {
        val exact = verified(framed())
        val partial = exact.copyOf(12 + framed().size - 1)
        AudioStream(FakeSocket(partial), verified = true).use {
            assertThrows(EOFException::class.java) { it.readPacket() }
        }
        val corrupt = exact.copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() }
        AudioStream(FakeSocket(corrupt), verified = true).use {
            assertNotNull(it.readPacket())
            assertThrows(IOException::class.java) { it.readPacket() }
        }
        AudioStream(FakeSocket(exact), verified = true).use {
            assertNotNull(it.readPacket())
            assertNull(it.readPacket())
        }
    }

    @Test fun legacyOrExtraBytesNeverCountAsVerifiedAudio() {
        assertThrows(IOException::class.java) { AudioStream(FakeSocket(framed()), verified = true) }
        AudioStream(FakeSocket(verified(framed()) + byteArrayOf(0)), verified = true).use {
            assertNotNull(it.readPacket())
            assertThrows(IOException::class.java) { it.readPacket() }
        }
    }

    @Test fun listRequiresFramedCompletionEvenWhenEmpty() {
        fun list(bytes: ByteArray) = RecordingTransfer.readList(
            DataInputStream(ByteArrayInputStream(bytes)),
        ) { it.matches(Regex("vrec_rec_[0-9]+[.]dat")) }

        assertEquals(emptyList<String>(), list(verified(byteArrayOf(), RecordingTransfer.LIST)))
        assertEquals(listOf("vrec_rec_1.dat"),
            list(verified("vrec_rec_1.dat\n".toByteArray(), RecordingTransfer.LIST)))
        assertThrows(EOFException::class.java) { list(byteArrayOf()) }
        assertThrows(EOFException::class.java) {
            list(verified("vrec_rec_1.dat\n".toByteArray(), RecordingTransfer.LIST).dropLast(32).toByteArray())
        }
        assertThrows(IOException::class.java) {
            list(verified("vrec_rec_1.dat\nbad\n".toByteArray(), RecordingTransfer.LIST))
        }
    }
}
