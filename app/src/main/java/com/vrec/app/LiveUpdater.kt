package com.vrec.app

import android.app.Activity
import android.content.Context
import android.os.Build
import dev.n2k02.updater.UpdateConfig
import dev.n2k02.updater.UpdateInstallGuard
import dev.n2k02.updater.UpdateStatus
import dev.n2k02.updater.UpdaterController
import kotlinx.coroutines.flow.MutableStateFlow

/** Experimental shared updater integration. */
internal object LiveUpdater {
    private lateinit var app: Context
    private var instance: UpdaterController? = null
    val experimentalEnabled = MutableStateFlow(false)
    // Manual installation only. The shell helper independently observes incoming
    // calls and can start capture while the app is suspended; a local lease
    // cannot safely reserve that admission boundary.
    // Preserve the existing manual install guard for current capture/calls.
    val installGuard = UpdateInstallGuard { !com.vrec.app.recording.AdbFallbackNotice.enhancedActive.value &&
        !com.vrec.app.recording.AdbFallbackNotice.enhancedPaused.value &&
        !com.vrec.app.calls.CallMonitor.hasLiveCall() }

    fun init(context: Context) {
        app = context.applicationContext
        if (instance != null) return
        experimentalEnabled.value = prefs().getBoolean("experimentalEnabled", false)
        instance = create()
    }

    private fun prefs() = app.getSharedPreferences("app_updater", Context.MODE_PRIVATE)

    @Suppress("DEPRECATION")
    private fun versionCode(): Long {
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    }

    private fun create() = UpdaterController(
        context = app,
        config = UpdateConfig(
            repository = "N2K02/VREC",
            packageName = app.packageName,
            installedVersionCode = versionCode(),
            experimentalEnabled = experimentalEnabled.value,
        ),
        offerPreferences = prefs(),
    )

    val controller: UpdaterController get() = requireNotNull(instance)

    fun setExperimentalEnabled(enabled: Boolean) {
        if (enabled == experimentalEnabled.value) return
        controller.cancel()
        prefs().edit().putBoolean("experimentalEnabled", enabled).apply()
        experimentalEnabled.value = enabled
        instance = create()
        controller.check(manual = true)
    }

    fun onResume(activity: Activity) {
        controller.onHostResume(activity, installGuard)
    }
}
