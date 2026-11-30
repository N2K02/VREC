package com.vrec.app.ui

/** Selection applies only to identities in the currently displayed results. */
internal object RecordingLibrarySelection {
    fun <T> allVisible(visible: Set<T>, selected: Set<T>): Boolean =
        visible.isNotEmpty() && selected.containsAll(visible)

    fun <T> toggleVisible(visible: Set<T>, selected: Set<T>): Set<T> =
        if (allVisible(visible, selected)) emptySet() else visible.toSet()

    fun <T, K> snapshotVisible(visible: List<T>, selected: Set<K>, key: (T) -> K): List<T> =
        visible.filter { key(it) in selected }

    /** Copy the targets displayed by the confirmation, not a future library revision. */
    fun <T> snapshotAll(all: List<T>): List<T> = all.toList()
}
