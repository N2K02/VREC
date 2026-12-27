package com.vrec.app.transcript

import java.io.File
import java.security.MessageDigest

/** A file the speech model needs. Its size and checksum are fixed here, so nothing else is ever loaded. */
internal data class ModelFile(val name: String, val url: String, val bytes: Long, val sha256: String? = null, val gitBlob: String? = null) {
    init { require((sha256 == null) != (gitBlob == null)) }

    /** The published checksum: SHA-256, or git's own file id for the small word list. */
    fun matches(file: File): Boolean {
        if (file.length() != bytes) return false
        val digest = MessageDigest.getInstance(if (sha256 != null) "SHA-256" else "SHA-1")
        if (gitBlob != null) digest.update("blob $bytes\u0000".toByteArray(Charsets.US_ASCII))
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == (sha256 ?: gitBlob)
    }
}

/**
 * Whisper by OpenAI (MIT licence), converted for sherpa-onnx (Apache-2.0), with the Silero voice
 * detector (MIT). It understands about 100 languages and runs on any 64-bit or 32-bit ARM phone.
 */
internal enum class TranscriptModel(val id: String, val label: String, private vararg val own: ModelFile) {
    BASE("whisper-base-int8", "Standard",
        ModelFile("base-encoder.int8.onnx", base("base-encoder.int8.onnx"), 29_120_534L,
            "0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11"),
        ModelFile("base-decoder.int8.onnx", base("base-decoder.int8.onnx"), 130_672_026L,
            "9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d"),
        ModelFile("base-tokens.txt", base("base-tokens.txt"), 816_730L,
            gitBlob = "a4edf0b719c10d28cd83f8c294449f99ff5d5dc0")),
    TINY("whisper-tiny-int8", "Light",
        ModelFile("tiny-encoder.int8.onnx", tiny("tiny-encoder.int8.onnx"), 12_937_772L,
            "d24fb083ae3b1041fc24e97971d60e280c9342201fbb67b0ab428a8b4a51a434"),
        ModelFile("tiny-decoder.int8.onnx", tiny("tiny-decoder.int8.onnx"), 89_855_401L,
            "d2fece8dd42771f1df975c6c0445770d0c292bf7547c2cae04a6c0cc57540925"),
        ModelFile("tiny-tokens.txt", tiny("tiny-tokens.txt"), 816_730L,
            gitBlob = "a4edf0b719c10d28cd83f8c294449f99ff5d5dc0")),
    /** Trained for VREC and imported by the person: it is not published, so it is never downloaded. */
    KREOL("kreol-ctc-int8", "Kreol Morisien");

    val encoder: ModelFile get() = own[0]
    val decoder: ModelFile get() = own[1]
    val tokens: ModelFile get() = own[2]
    /** What has to be downloaded. */
    val files: List<ModelFile> get() = own.toList() + VOICE
    val totalBytes: Long get() = files.sumOf { it.bytes }

    companion object {
        /** Finds where people speak, so silence and hold music cost nothing. */
        val VOICE = ModelFile("silero_vad.onnx",
            "https://huggingface.co/csukuangfj/vad/resolve/main/silero_vad.onnx", 1_807_522L,
            "a35ebf52fd3ce5f1469b2a36158dba761bc47b973ea3382b3186ca15b1f5af28")

        /** The larger model writes better but needs about half a gigabyte while it works. */
        fun forMemory(totalBytes: Long): TranscriptModel = if (totalBytes >= 3_500_000_000L) BASE else TINY

        /** The Kreol model takes about a gigabyte while it works, next to the recorder: 6 GB phones and up. */
        fun kreolFits(totalBytes: Long, is64Bit: Boolean): Boolean = is64Bit && totalBytes >= 5_000_000_000L

        fun byId(id: String?): TranscriptModel? = entries.firstOrNull { it.id == id }
    }
}

private fun base(name: String) =
    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/$name"

private fun tiny(name: String) =
    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/65176e2deb88badc814a94058666cadccc29b61c/$name"

/** Languages worth offering by name. Automatic handles the rest, and calls that mix languages. */
internal enum class SpokenLanguage(val code: String, val label: String) {
    AUTO("", "Automatic"), KREOL("mfe", "Kreol Morisien (beta)"), ENGLISH("en", "English"), FRENCH("fr", "French"), HINDI("hi", "Hindi"),
    TAMIL("ta", "Tamil"), URDU("ur", "Urdu"), MANDARIN("zh", "Mandarin"), SPANISH("es", "Spanish"),
    PORTUGUESE("pt", "Portuguese"), GERMAN("de", "German"), ITALIAN("it", "Italian"), ARABIC("ar", "Arabic");

    companion object {
        fun byCode(code: String?): SpokenLanguage = entries.firstOrNull { it.code == code } ?: AUTO
    }
}
