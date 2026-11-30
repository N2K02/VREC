# Choose a VREC connection backend

The same APK supports **ADB** and **Shizuku**. These are two ways of authorizing the same VREC recorder, not two recorders. Existing settings and audio stay on the device. ADB remains the default; VREC does not switch or fall back automatically.

1. On first launch of the unified APK (including upgrades from a legacy build), choose **ADB** (preselected) or **Shizuku**, then tap **Continue** before granting access. To change it later, open **Settings → ADB connection → Connection backend**.
2. When changing the backend later, finish any active call, then use **Quit** in VREC and reopen the app. If safe shutdown cannot be confirmed, VREC does not apply the new choice. Switching keeps your previous recording on/off preference; a normal Quit still stops recording.
3. For ADB, allow Android's local-network access if prompted and complete Wireless debugging pairing or USB authorization. The helper starts once VREC verifies a live shell with UID 2000, not from the network permission alone. For Shizuku, start a compatible server, grant VREC access, and the recording helper starts automatically. Use **Start recording helper** in connection settings to retry if setup fails. Enable recording if desired.

## Before shipping to stable

- Confirm both paths on the same APK. With ADB selected, test fresh wireless pairing, a paired reconnect, and USB authorization. Verify the helper starts once ADB is authorized, without another Start tap, and complete a test call. Switch to Shizuku and confirm there is no VREC ADB pairing prompt, local-network request or automatic ADB fallback.
- Try Shizuku with no server, denied/revoked permission, and a server with a non-shell UID. Verify each fails closed. Authorize shell UID 2000 from both Home and connection settings; confirm **Allow** alone starts the recorder, including after rotation. Switch away and back using safe Quit, then reopen with Shizuku still authorized and recording off. The helper should start automatically without arming recording. Verify a complete test call, import and playback.
- Attempt a switch during an active call and while the old helper cannot confirm shutdown. Ensure neither changes the backend. Complete a safe Quit and switch back; verify previously paired ADB still works.
- Rotate the phone or recreate the activity after choosing a different backend in Settings but before Quit. Verify the pending choice remains visible and does not take effect until safe Quit and reopen.
- Upgrade from each prior track, including Shizuku with leftover ADB pairing flags. Verify the chooser still appears once, prior recordings and credentials are retained, and no backend starts before the user confirms. Verify compatibility before moving existing download or updater channels. This change does not retarget either channel.

## Home, Connection and library checks

- VREC uses Home and Settings, with Quit next to Settings. Recordings opens from Home. Confirm Settings subpages have one title and return to the correct parent, including Connection → Test recording and Settings → Backup & restore.
- On either backend, enable recording, open **Settings → Connection → Test recording**, then begin a test. Make one short, consensual cellular call and check the saved audio afterward. Open the exact result in Recordings and listen to both sides. Repeat with recording off, with no new call, and with two saved calls in the window; the guide must not select an older or ambiguous result. The guide does not dial, change recording settings, or consult call history.
- In Recordings, select an item, then change the search or filter. Delete selected must act only on the visible, explicitly confirmed items. Verify Cancel does nothing, and Recently Deleted can restore the exact item with its metadata.
- Save an encrypted backup to a local folder from **Settings → Backup & restore**. Restore into a test library; verify audio, notes and bookmarks and that existing files are not replaced. Try the wrong passphrase and a damaged file; neither should import recordings. Keep the passphrase separately; VREC cannot recover it.
