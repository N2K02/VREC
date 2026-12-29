package com.vrec.app.recording

import java.io.File
import java.security.MessageDigest

/** Which stored preview belongs to which recording. A recording that moved or changed needs a new one. */
internal object WaveformFiles {
    fun identity(file: File): String =
        file.canonicalPath + ":" + file.length() + ":" + file.lastModified()

    fun name(file: File): String = MessageDigest.getInstance("SHA-256")
        .digest(identity(file).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) } + ".wf"

    /** Erase the previews of recordings that were deleted, moved to the trash or changed. */
    fun prune(cache: File, library: File) {
        // Look at the previews first: one made after this belongs to a recording that is still there.
        val previews = cache.listFiles(File::isFile)?.takeIf { it.isNotEmpty() } ?: return
        // An unreadable folder says nothing about which recordings exist.
        val used = (library.listFiles(File::isFile) ?: return).mapTo(HashSet(), ::name)
        previews.filter { it.name.removeSuffix(".new").removeSuffix(".bak") !in used }.forEach(File::delete)
    }
}
