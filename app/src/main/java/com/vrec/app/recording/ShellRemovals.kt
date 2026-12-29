package com.vrec.app.recording

import java.io.File
import java.io.IOException

/**
 * Shell originals that are already in the library, but whose removal the helper hasn't confirmed.
 * Without this, deleting such a recording would only last until the next import brings it back.
 * A name stays here only until the helper confirms, so nothing of a deleted recording is kept.
 */
internal class ShellRemovals(private val file: File) {
    private fun names(): Set<String> = runCatching { file.readLines().filter(String::isNotBlank).toSet() }.getOrDefault(emptySet())

    fun imported(name: String) = change { it + name }

    /** The original is gone, so a name that couldn't be cleared does no harm and must not look like a failed import. */
    fun confirmed(name: String) { runCatching { change { it - name } } }

    /** The person deleted this recording after it was imported: only its shell original is left to remove. */
    fun deletedSince(name: String, inLibrary: Boolean): Boolean = !inLibrary && name in names()

    private fun change(edit: (Set<String>) -> Set<String>) {
        val before = names()
        val after = edit(before)
        if (after == before) return
        if (after.isEmpty()) { file.delete(); return }
        val fresh = File(file.path + ".new")
        fresh.writeText(after.joinToString("\n"))
        if (!fresh.renameTo(file)) { fresh.delete(); throw IOException("Import state could not be saved") }
    }
}
