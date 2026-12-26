package com.vrec.app.experimental.daemon

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.security.MessageDigest

/** A clean socket close is not completion: the declared payload and digest must both arrive. */
internal class RecordingTransfer(private val input: DataInputStream, magic: Int, limit: Long) {
    private val digest = MessageDigest.getInstance("SHA-256")
    var remaining: Long
        private set
    private var complete = false

    init {
        if (input.readInt() != magic) throw IOException("Recording helper did not confirm verified transfer")
        remaining = input.readLong()
        if (remaining !in 0..limit) throw IOException("Invalid recording transfer length")
    }

    fun readBytes(size: Int): ByteArray {
        if (size < 0 || size.toLong() > remaining) throw EOFException("Recording payload ended mid-packet")
        return ByteArray(size).also {
            input.readFully(it)
            digest.update(it)
            remaining -= size
        }
    }

    fun finish() {
        if (complete) return
        check(remaining == 0L)
        val expected = ByteArray(32).also(input::readFully)
        if (!MessageDigest.isEqual(expected, digest.digest()) || input.read() != -1)
            throw IOException("Invalid recording transfer completion")
        complete = true
    }

    companion object {
        const val AUDIO = 0x56524131
        const val LIST = 0x56524c31
        const val AUDIO_LIMIT = 16L * 1024 * 1024 * 1024
        const val LIST_LIMIT = 1024L * 1024

        fun readList(input: DataInputStream, validName: (String) -> Boolean): List<String> {
            val transfer = RecordingTransfer(input, LIST, LIST_LIMIT)
            val text = transfer.readBytes(transfer.remaining.toInt()).toString(Charsets.UTF_8)
            transfer.finish()
            if (text.isEmpty()) return emptyList()
            if (!text.endsWith("\n")) throw IOException("Incomplete recording list")
            return text.dropLast(1).split('\n').also { names ->
                if (!names.all(validName) || names.size != names.toSet().size)
                    throw IOException("Malformed recording list")
            }
        }
    }
}
