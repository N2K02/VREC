package com.vrec.app.recording

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class NativeOggVerifierTest {
    private fun page(seq: Int, flags: Int, data: ByteArray): ByteArray {
        require(data.size < 255)
        val p = ByteBuffer.allocate(28 + data.size).order(ByteOrder.LITTLE_ENDIAN)
        p.put("OggS".toByteArray())
        p.put(0.toByte()).put(flags.toByte()).putLong(0L)
        p.putInt(123).putInt(seq).putInt(0)
        p.put(1.toByte()).put(data.size.toByte()).put(data)
        var crc = 0
        for (b in p.array()) {
            crc = crc xor ((b.toInt() and 255) shl 24)
            repeat(8) { crc = (crc shl 1) xor (if (crc < 0) 0x04c11db7 else 0) }
        }
        p.putInt(22, crc)
        return p.array()
    }

    @Test fun exactPacketCountRejectsWholePageLossAndCorruption() {
        val head = page(0, 2, "OpusHead".toByteArray())
        val tags = page(1, 0, "OpusTags".toByteArray())
        val audio = page(2, 0, byteArrayOf(2, 3, 4))
        val tail = page(3, 4, byteArrayOf(5, 6))
        val data = head + tags + audio + tail
        assertTrue(OggIntegrity.validate(data.inputStream(), 2))
        assertFalse(OggIntegrity.validate((head + tags + audio).inputStream(), 2))
        assertFalse(OggIntegrity.validate(data.copyOf(data.size - 1).inputStream(), 2))
        assertFalse(OggIntegrity.validate(data.clone().apply { this[lastIndex] = 57 }.inputStream(), 2))
        assertTrue(OggIntegrity.validate((head + tags + audio).inputStream(), 1)) // no EOS is allowed when count matches
    }

    @Test fun stagedIntegrityPrecedesAnyPublicationOrShellDeletion() {
        val relative = "app/src/main/java/com/vrec/app/experimental/daemon/ExperimentalCaptureDaemon.kt"
        val source = listOf(File(relative), File("../" + relative)).first { it.isFile }.readText()
        val staged = source.substringAfter("val temp = File.createTempFile")
            .substringBefore("} catch (t: Throwable)")
        val check = staged.indexOf("NativeOggVerifier.requireComplete")
        assertTrue(check >= 0)
        for (later in listOf("hasReadableOpus(temp)", "RecordingStore.writeMeta(",
            "RecordingStore.publishShellImport", "delete(context, name)")) {
            assertTrue(later + " must follow complete integrity verification", staged.indexOf(later) > check)
        }
    }

    @Test fun missingNativeUsesFallbackButRejectionAndIoNeverDo() {
        assertEquals("Rust", NativeOggVerifier.verifiedBackend(1) { error("Must not scan twice") })
        assertEquals("Java fallback", NativeOggVerifier.verifiedBackend(null) { true })
        assertThrows(IOException::class.java) { NativeOggVerifier.verifiedBackend(null) { false } }
        for (code in listOf(0, -1, 42)) {
            assertThrows(IOException::class.java) {
                NativeOggVerifier.verifiedBackend(code) { error("Native rejection must not be rescued") }
            }
        }
    }
}
