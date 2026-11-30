package com.vrec.app.experimental.adb

import android.content.Context

/** A single shell backend for both setup and every recorder command. */
enum class ConnectionBackend(val title: String) {
    ADB("ADB"), SHIZUKU("Shizuku");

    companion object {
        private const val KEY = "connection_backend"
        @Volatile var active = ADB
            private set

        internal fun fromStored(value: String?): ConnectionBackend =
            entries.firstOrNull { it.name == value } ?: ADB

        internal fun initialize(context: Context) {
            active = fromStored(preferences(context).getString(KEY, null))
        }

        // The two old variants shared preference names. A verified ADB flag is not
        // proof of the last backend: a legacy Shizuku install could retain that flag.
        internal fun requiresExplicitChoice(savedBackend: String?): Boolean =
            entries.none { it.name == savedBackend }

        internal fun needsInitialChoice(context: Context): Boolean =
            requiresExplicitChoice(preferences(context).getString(KEY, null))

        /** No transport is started for a new install until the user confirms a choice. */
        internal fun confirmInitial(context: Context, next: ConnectionBackend): Boolean {
            if (!needsInitialChoice(context)) return false
            return save(context, next)
        }

        /** Called only after the old helper and transports finished safe Quit. */
        internal fun activateAfterQuit(context: Context, next: ConnectionBackend): Boolean {
            if (!AdbLifecycle.quitting) return false
            return save(context, next)
        }

        private fun save(context: Context, next: ConnectionBackend): Boolean {
            if (!preferences(context).edit().putString(KEY, next.name).commit()) return false
            active = next
            return true
        }

        private fun preferences(context: Context) =
            context.getSharedPreferences("vrec_connection", Context.MODE_PRIVATE)
    }
}
