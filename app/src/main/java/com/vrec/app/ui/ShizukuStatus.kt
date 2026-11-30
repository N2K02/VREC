package com.vrec.app.ui

import android.content.pm.PackageManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.vrec.app.experimental.adb.ShizukuPermissionSetup
import rikka.shizuku.Shizuku

/** The Home dashboard reports live binder permission, not cached pairing history. */
internal data class ShizukuHomeStatus(
    val serverOnline: Boolean,
    val permissionGranted: Boolean,
    val shellUid: Int?,
)

@Composable
internal fun rememberShizukuStatus(resumeSetup: Boolean = false, refresh: Int = 0): ShizukuHomeStatus {
    val context = LocalContext.current
    val resumeTick = rememberOnResumeTick()
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(context, resumeSetup) {
        val received = Shizuku.OnBinderReceivedListener {
            revision++
            if (resumeSetup) ShizukuPermissionSetup.resumeAuthorizedSetup(context)
        }
        val died = Shizuku.OnBinderDeadListener { revision++ }
        val granted = Shizuku.OnRequestPermissionResultListener { _, _ -> revision++ }
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(died)
        Shizuku.addRequestPermissionResultListener(granted)
        onDispose {
            Shizuku.removeBinderReceivedListener(received)
            Shizuku.removeBinderDeadListener(died)
            Shizuku.removeRequestPermissionResultListener(granted)
        }
    }
    return remember(revision, resumeTick, refresh) {
        val online = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val permission = online && runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        val uid = if (permission) runCatching { Shizuku.getUid() }.getOrNull() else null
        ShizukuHomeStatus(online, permission, uid)
    }
}
