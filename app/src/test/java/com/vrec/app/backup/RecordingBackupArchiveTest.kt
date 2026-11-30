package com.vrec.app.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Test

class RecordingBackupArchiveTest {
    private val password = "snow maple 14 ☃ hometown".toCharArray()
    private val longAudio = ByteArray(140_000) { (it % 251).toByte() }

    private fun source(
        name: String = "20261130_100000_IN_+123.m4a",
        audio: ByteArray = longAudio,
        metadata: String? = """{"notes":"sensitive peer details","favorite":true,"bookmarksMs":[100]}""",
    ) = RecordingBackupArchive.Source(
        name, 1_766_000_000_000L, audio.size.toLong(),
        readMetadata = { metadata?.toByteArray() },
        open = { ByteArrayInputStream(audio) },
    )

    private fun backup(vararg items: RecordingBackupArchive.Source): ByteArray =
        ByteArrayOutputStream().also { RecordingBackupArchive.write(it, password, items.toList()) }.toByteArray()

    private fun read(bytes: ByteArray, secret: CharArray = password) =
        RecordingBackupArchive.read(bytes.inputStream(), secret) { _, _ -> }

    @Test fun roundTripAcrossChunksKeepsAudioSidecarAndTimestamp() {
        val first = source()
        val second = source(name = "vrec_rec_1766000000001_out.ogg", audio = byteArrayOf(5, 6, 7), metadata = null)
        val bytes = backup(first, second)
        val names = mutableListOf<String>()
        val metadata = mutableListOf<String?>()
        val recovered = mutableListOf<ByteArray>()
        val count = RecordingBackupArchive.read(bytes.inputStream(), password) { entry, stream ->
            names += entry.name
            assertEquals(1_766_000_000_000L, entry.timestamp)
            metadata += entry.metadata?.toString(Charsets.UTF_8)
            recovered += stream.readBytes()
            assertEquals(entry.bytes, recovered.last().size.toLong())
        }
        assertEquals(2, count)
        assertEquals(listOf(first.name, second.name), names)
        assertTrue(metadata[0]!!.contains("sensitive peer details"))
        assertNull(metadata[1])
        assertArrayEquals(longAudio, recovered[0])
        assertArrayEquals(byteArrayOf(5, 6, 7), recovered[1])
        assertFalse(bytes.toString(Charsets.ISO_8859_1).contains(first.name))
        assertFalse(bytes.toString(Charsets.ISO_8859_1).contains("sensitive peer details"))
    }

    @Test fun wrongPasswordAndModifiedCiphertextFailAuthentication() {
        val bytes = backup(source())
        assertThrows(AEADBadTagException::class.java) { read(bytes, "wrong passphrase".toCharArray()) }
        val changed = bytes.clone()
        changed[50] = (changed[50].toInt() xor 1).toByte()
        assertThrows(AEADBadTagException::class.java) { read(changed) }
        val headerChanged = bytes.clone()
        headerChanged[10] = (headerChanged[10].toInt() xor 1).toByte()
        assertThrows(AEADBadTagException::class.java) { read(headerChanged) }
    }

    @Test fun missingOrForgedTerminatorAndTrailingBytesAreRejected() {
        val bytes = backup(source())
        assertThrows(IOException::class.java) { read(bytes.copyOf(bytes.size - 20)) }
        assertThrows(IOException::class.java) { read(bytes + byteArrayOf(1, 2, 3)) }
        val changed = bytes.clone()
        changed[changed.lastIndex] = (changed.last().toInt() xor 1).toByte()
        assertThrows(AEADBadTagException::class.java) { read(changed) }
    }

    @Test fun freshArchivesUseFreshKeysAndNonces() {
        val first = backup(source())
        val second = backup(source())
        assertFalse(first.contentEquals(second))
        assertEquals(1, read(first))
        assertEquals(1, read(second))
    }

    @Test fun pathsAndAliasesAreRejectedEvenWhenArchiveIsProperlyAuthenticated() {
        for (name in listOf("../escape.ogg", "/etc/escape.ogg", "directory/escape.ogg",
            "directory\\escape.ogg", ".hidden.m4a", "file.exe", "bad\u0000.m4a")) {
            assertFalse(RecordingBackupArchive.isSupportedName(name))
            assertThrows(IOException::class.java) { read(forge(name)) }
        }
        assertThrows(IOException::class.java) { read(forge("track.ogg", "TRACK.OGG")) }
        assertThrows(IllegalArgumentException::class.java) {
            backup(source("one.ogg"), source("ONE.OGG"))
        }
    }

    @Test fun rejectsAuthenticatedOutOfBoundsAudioLength() {
        assertThrows(IOException::class.java) { read(forge("valid.ogg", length = Long.MAX_VALUE)) }
    }

    /** Independent v1 writer to exercise semantic checks even with a valid key/tag. */
    private fun forge(vararg names: String, length: Long = 1): ByteArray {
        val payload = ByteArrayOutputStream().also { buffer ->
            DataOutputStream(buffer).use { out ->
                out.writeInt(names.size)
                for (name in names) {
                    val bytes = name.toByteArray(Charsets.US_ASCII)
                    out.writeInt(bytes.size); out.write(bytes); out.writeLong(123)
                    out.writeLong(length); out.writeInt(0); out.writeByte(42)
                }
            }
        }.toByteArray()
        val salt = ByteArray(16) { it.toByte() }
        val prefix = ByteArray(8) { (it + 9).toByte() }
        val header = "VRECBK01".toByteArray(Charsets.US_ASCII) + salt + prefix
        val spec = PBEKeySpec(password, salt, 600_000, 256)
        val key = SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            output.write(header)
            listOf(payload, byteArrayOf()).forEachIndexed { counter, chunk ->
                val nonce = ByteBuffer.allocate(12).put(prefix).putInt(counter).array()
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce))
                cipher.updateAAD(header)
                cipher.updateAAD(ByteBuffer.allocate(8).putInt(counter).putInt(chunk.size).array())
                output.writeInt(chunk.size)
                output.write(cipher.doFinal(chunk))
            }
        }
        return bytes.toByteArray()
    }
}
