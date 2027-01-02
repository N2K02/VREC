package com.vrec.app.recording

import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException

/**
 * One JNI call per staged recording, never per packet. An unauthenticated
 * result is never rescued by the fallback: Java is used only if native
 * linkage is unavailable. No audio bytes or identities are logged.
 */
internal object NativeOggVerifier {
    private val loaded by lazy {
        try {
            System.loadLibrary("vrec_ogg_integrity")
            true
        } catch (_: LinkageError) {
            false
        }
    }

    private external fun verifyFd(fd: Int, expectedAudio: Long): Int

    /** Return the backend only after the complete integrity check succeeds. */
    fun requireComplete(file: File, expectedAudio: Long): String {
        require(expectedAudio in 1..Long.MAX_VALUE - 2)
        val native = if (!loaded) null else try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use {
                verifyFd(it.fd, expectedAudio)
            }
        } catch (_: LinkageError) {
            null
        }
        return verifiedBackend(native) {
            file.inputStream().buffered(64 * 1024).use {
                OggIntegrity.validate(it, expectedAudio)
            }
        }
    }

    /** Null means a missing/old native library, not rejected audio or an I/O error. */
    internal fun verifiedBackend(native: Int?, fallback: () -> Boolean): String = when (native) {
        1 -> "Rust"
        0 -> throw IOException("Incomplete or damaged Ogg recording")
        null -> {
            if (!fallback()) throw IOException("Incomplete or damaged Ogg recording")
            "Java fallback"
        }
        else -> throw IOException("Cannot read Ogg recording for integrity verification")
    }
}
