# Choose a VREC connection backend

The same APK supports **ADB** and **Shizuku**. These are two ways of authorizing the same VREC recorder, not two recorders. Existing settings and audio stay on the device. ADB remains the default; VREC does not switch or fall back automatically.

1. On first launch of the unified APK (including upgrades from a legacy build), choose **ADB** (preselected) or **Shizuku**, then tap **Continue** before granting access. To change it later, open **Settings → ADB connection → Connection backend**.
2. When changing the backend later, finish any active call, then use **Quit** in VREC and reopen the app. If safe shutdown cannot be confirmed, VREC does not apply the new choice.
3. For ADB, use the existing authorized ADB setup. For Shizuku, start a compatible server, grant VREC access, then tap **Start recording helper** in connection settings. Enable recording if desired.

## Before shipping to stable

- Confirm both paths on the same APK. With ADB selected, test a paired reconnect and a complete test call. Switch to Shizuku and confirm there is no VREC ADB pairing prompt, local-network request or automatic ADB fallback.
- Try Shizuku with no server, denied/revoked permission, and a server with a non-shell UID. Verify each fails closed. Authorize shell UID 2000 and verify a complete test call, import and playback.
- Attempt a switch during an active call and while the old helper cannot confirm shutdown. Ensure neither changes the backend. Complete a safe Quit and switch back; verify previously paired ADB still works.
- Rotate the phone or recreate the activity after choosing a different backend in Settings but before Quit. Verify the pending choice remains visible and does not take effect until safe Quit and reopen.
- Upgrade from each prior track, including Shizuku with leftover ADB pairing flags. Verify the chooser still appears once, prior recordings and credentials are retained, and no backend starts before the user confirms. Verify compatibility before moving existing download or updater channels. This change does not retarget either channel.
