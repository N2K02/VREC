package com.vrec.app.experimental.adb

/** A permission result may continue only its own live, explicit request. */
internal class ShizukuPermissionAttempt {
    private var nextCode = 2902
    private var pending: Int? = null

    fun begin(): Int? {
        if (pending != null) return null
        return nextCode++.also { pending = it }
    }

    fun complete(requestCode: Int, granted: Boolean): Boolean? {
        if (pending != requestCode) return null
        cancel()
        return granted
    }

    fun cancel() { pending = null }
}
