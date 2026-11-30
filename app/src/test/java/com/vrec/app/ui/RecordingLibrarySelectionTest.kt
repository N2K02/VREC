package com.vrec.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingLibrarySelectionTest {
    @Test fun allVisibleComparesIdentitiesNotCounts() {
        val visible = setOf("a.ogg", "b.ogg")
        assertFalse(RecordingLibrarySelection.allVisible(visible, setOf("a.ogg", "hidden.ogg")))
        assertTrue(RecordingLibrarySelection.allVisible(visible, visible))
        assertFalse(RecordingLibrarySelection.allVisible(emptySet<String>(), emptySet()))
        assertEquals(visible, RecordingLibrarySelection.toggleVisible(visible, setOf("a.ogg", "hidden.ogg")))
        assertEquals(emptySet<String>(), RecordingLibrarySelection.toggleVisible(visible, visible))
    }

    @Test fun selectedDeletionExcludesEveryHiddenIdentity() {
        assertEquals(listOf("b.ogg"), RecordingLibrarySelection.snapshotVisible(
            visible = listOf("a.ogg", "b.ogg"),
            selected = setOf("b.ogg", "hidden.ogg"),
            key = { it },
        ))
        assertEquals(emptyList<String>(), RecordingLibrarySelection.snapshotVisible(
            visible = listOf("a.ogg"), selected = setOf("hidden.ogg"), key = { it },
        ))
    }

    @Test fun deleteDialogsKeepTheirOriginalTargetsThroughALibraryRefresh() {
        val library = mutableListOf("a.ogg", "b.ogg")
        val all = RecordingLibrarySelection.snapshotAll(library)
        val selected = RecordingLibrarySelection.snapshotVisible(library, setOf("b.ogg")) { it }
        library.clear()
        library += "new.ogg"
        assertEquals(listOf("a.ogg", "b.ogg"), all)
        assertEquals(listOf("b.ogg"), selected)
    }
}
