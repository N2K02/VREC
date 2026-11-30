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

        /** Called only after the old helper and transports finished safe Quit. */
        internal fun activateAfterQuit(context: Context, next: ConnectionBackend): Boolean {
            if (!AdbLifecycle.quitting) return false
            if (!preferences(context).edit().putString(KEY, next.name).commit()) return false
            active = next
            return true
        }

        private fun preferences(context: Context) =
            context.getSharedPreferences("vrec_connection", Context.MODE_PRIVATE)
    }
}
