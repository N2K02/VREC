package com.vrec.app.backup

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * One versioned format; never extract a user-supplied path. V1 uses a fresh
 * per-archive salt/key and a nonce prefix + monotonic chunk number. All chunk
 * indexes, lengths, version/header bytes and the final marker are authenticated.
 */
internal object RecordingBackupArchive {
    private val magic = "VRECBK01".toByteArray(Charsets.US_ASCII)
    private const val SALT = 16
    private const val PREFIX = 8
    private const val CHUNK = 64 * 1024
    private const val TAG = 16
    private const val MAX_RECORDS = 10_000
    private const val MAX_AUDIO = 1_073_741_824L
    private const val MAX_METADATA = 256 * 1024
    private const val MAX_CONTENT = 16L * 1024 * 1024 * 1024
    const val MAX_FILE = MAX_CONTENT + 16L * 1024 * 1024
    const val MIN_NEW_PASSWORD = 12
    const val MAX_PASSWORD = 512
    private val random = SecureRandom()
    private val audioName = Regex("[A-Za-z0-9+_-][A-Za-z0-9+._-]{0,155}\\.(m4a|ogg)", RegexOption.IGNORE_CASE)

    data class Source(
        val name: String,
        val timestamp: Long,
        val bytes: Long,
        val readMetadata: () -> ByteArray?,
        val open: () -> InputStream,
    )

    data class Entry(val name: String, val timestamp: Long, val bytes: Long, val metadata: ByteArray?)

    fun isSupportedName(name: String): Boolean = audioName.matches(name)

    fun write(output: OutputStream, password: CharArray, entries: List<Source>, checkActive: () -> Unit = {}) {
        require(password.size in MIN_NEW_PASSWORD..MAX_PASSWORD)
        require(entries.size in 1..MAX_RECORDS)
        val header = magic + ByteArray(SALT + PREFIX).also(random::nextBytes)
        val outputData = DataOutputStream(output)
        val crypt = ChunkCipher(password, header)
        outputData.write(header)
        val chunks = ChunkWriter(outputData, crypt)
        val data = DataOutputStream(chunks)
        val names = hashSetOf<String>()
        var total = 0L
        try {
            data.writeInt(entries.size)
            for (entry in entries) {
                checkActive()
                val name = entry.name.toByteArray(Charsets.US_ASCII)
                require(isSupportedName(entry.name) && names.add(entry.name.lowercase()))
                require(entry.bytes in 1..MAX_AUDIO)
                val metadata = entry.readMetadata()
                try {
                    val metaLength = metadata?.size ?: 0
                    require(metaLength <= MAX_METADATA)
                    total += entry.bytes + metaLength
                    require(total <= MAX_CONTENT)
                    data.writeInt(name.size)
                    data.write(name)
                    data.writeLong(entry.timestamp)
                    data.writeLong(entry.bytes)
                    data.writeInt(metaLength)
                    metadata?.let { data.write(it) }
                } finally { metadata?.fill(0) }
                entry.open().use { input ->
                    copyExactly(input, data, entry.bytes, checkActive)
                    if (input.read() != -1) throw IOException("A recording changed during backup")
                }
            }
            chunks.finish()
        } finally {
            chunks.clear()
        }
    }

    /**
     * Callback may read only this entry's payload, not the next entry/terminator.
     * Validate through to EOF before any externally visible import.
     */
    fun read(
        input: InputStream,
        password: CharArray,
        checkActive: () -> Unit = {},
        consume: (Entry, InputStream) -> Unit,
    ): Int {
        require(password.size in 1..MAX_PASSWORD)
        val encrypted = DataInputStream(input)
        val header = ByteArray(magic.size + SALT + PREFIX)
        encrypted.readFully(header)
        if (!header.copyOfRange(0, magic.size).contentEquals(magic)) throw IOException("Unsupported backup format")
        val chunks = ChunkReader(encrypted, ChunkCipher(password, header))
        val data = DataInputStream(chunks)
        val names = hashSetOf<String>()
        var total = 0L
        try {
            val count = data.readInt()
            if (count !in 1..MAX_RECORDS) throw IOException("Invalid recording count")
            repeat(count) {
                checkActive()
                val nameLength = data.readInt()
                if (nameLength !in 1..160) throw IOException("Invalid recording name")
                val name = ByteArray(nameLength).also(data::readFully).toString(Charsets.US_ASCII)
                if (!isSupportedName(name) || !names.add(name.lowercase())) throw IOException("Invalid recording name")
                val timestamp = data.readLong()
                val length = data.readLong()
                val metaLength = data.readInt()
                if (length !in 1..MAX_AUDIO || metaLength !in 0..MAX_METADATA) throw IOException("Invalid entry length")
                total += length + metaLength
                if (total > MAX_CONTENT) throw IOException("Backup exceeds size limit")
                val metadata = if (metaLength == 0) null else ByteArray(metaLength).also(data::readFully)
                val payload = EntryInput(data, length)
                try {
                    consume(Entry(name, timestamp, length, metadata), payload)
                    copyExactly(payload, null, payload.remaining, checkActive)
                } finally { metadata?.fill(0) }
            }
            if (data.read() != -1) throw IOException("Unexpected backup payload")
            return count
        } finally {
            chunks.clear()
        }
    }

    fun copyExactly(input: InputStream, output: OutputStream?, bytes: Long, checkActive: () -> Unit) {
        var remaining = bytes
        val buffer = ByteArray(CHUNK)
        try {
            while (remaining > 0) {
                checkActive()
                val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (n <= 0) throw EOFException("Incomplete recording")
                output?.write(buffer, 0, n)
                remaining -= n
            }
        } finally { buffer.fill(0) }
    }

    private class EntryInput(private val input: InputStream, var remaining: Long) : InputStream() {
        override fun read(): Int {
            if (remaining == 0L) return -1
            val value = input.read()
            if (value == -1) throw EOFException("Incomplete recording")
            remaining--
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (remaining == 0L) return -1
            val n = input.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (n < 0) throw EOFException("Incomplete recording")
            remaining -= n
            return n
        }
    }

    private class ChunkCipher(password: CharArray, private val header: ByteArray) {
        private var counter = 0
        private val key = PBEKeySpec(password, header.copyOfRange(magic.size, magic.size + SALT), 600_000, 256)
            .let { spec ->
                try {
                    val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
                    try { SecretKeySpec(bytes, "AES") } finally { bytes.fill(0) }
                } finally { spec.clearPassword() }
            }
        private val cipher = Cipher.getInstance("AES/GCM/NoPadding")

        fun run(mode: Int, length: Int, buffer: ByteArray, size: Int): ByteArray {
            if (counter == Int.MAX_VALUE) throw IOException("Too many backup chunks")
            val nonce = ByteBuffer.allocate(PREFIX + 4)
                .put(header, magic.size + SALT, PREFIX).putInt(counter).array()
            cipher.init(mode, key, GCMParameterSpec(TAG * 8, nonce))
            cipher.updateAAD(header)
            cipher.updateAAD(ByteBuffer.allocate(8).putInt(counter++).putInt(length).array())
            return cipher.doFinal(buffer, 0, size)
        }
    }

    private class ChunkWriter(private val output: DataOutputStream, private val crypt: ChunkCipher) : OutputStream() {
        private val buffer = ByteArray(CHUNK)
        private var used = 0
        override fun write(b: Int) {
            buffer[used++] = b.toByte()
            if (used == buffer.size) writeChunk()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var start = off
            val end = off + len
            while (start < end) {
                val n = minOf(end - start, buffer.size - used)
                b.copyInto(buffer, used, start, start + n)
                used += n
                start += n
                if (used == buffer.size) writeChunk()
            }
        }

        fun finish() {
            if (used != 0) writeChunk()
            writeChunk() // authenticated terminator
            output.flush()
        }

        private fun writeChunk() {
            output.writeInt(used)
            output.write(crypt.run(Cipher.ENCRYPT_MODE, used, buffer, used))
            used = 0
        }

        fun clear() = buffer.fill(0)
    }

    private class ChunkReader(private val input: DataInputStream, private val crypt: ChunkCipher) : InputStream() {
        private var buffer = ByteArray(0)
        private var next = 0
        private var ended = false

        private fun availableChunk(): Boolean {
            if (next < buffer.size) return true
            if (ended) return false
            val length = input.readInt()
            if (length !in 0..CHUNK) throw IOException("Invalid backup chunk")
            val encrypted = ByteArray(length + TAG).also(input::readFully)
            buffer.fill(0)
            buffer = crypt.run(Cipher.DECRYPT_MODE, length, encrypted, encrypted.size)
            next = 0
            if (length == 0) {
                if (input.read() != -1) throw IOException("Unexpected data after backup")
                ended = true
                return false
            }
            return true
        }

        override fun read(): Int = if (availableChunk()) buffer[next++].toInt() and 0xff else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!availableChunk()) return -1
            val n = minOf(len, buffer.size - next)
            buffer.copyInto(b, off, next, next + n)
            next += n
            return n
        }

        fun clear() = buffer.fill(0)
    }
}
