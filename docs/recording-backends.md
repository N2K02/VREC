# Choose a VREC connection backend

The same APK supports **ADB** and **Shizuku**. These are two ways of authorizing the same VREC recorder, not two recorders. Existing settings and audio stay on the device. ADB remains the default; VREC does not switch or fall back automatically.

1. On first launch of the unified APK (including upgrades from a legacy build), choose **ADB** (preselected) or **Shizuku**, then tap **Continue** before granting access. To change it later, open **Settings → Connection**.
2. To change the backend, finish any active call and select the other method in **Settings → Connection**. VREC checks that the recorder can stop safely, saves any completed recordings, and reopens into Connection automatically. If shutdown cannot be confirmed, the current choice stays active. Switching keeps your previous recording on/off preference; a normal Quit still stops recording. If you leave VREC during the switch, it reopens Connection when you return.
3. For ADB, allow Android's local-network access if prompted and complete Wireless debugging pairing or USB authorization. The helper starts once VREC verifies a live shell with UID 2000, not from the network permission alone. For Shizuku, start a compatible server, grant VREC access, and the recording helper starts automatically. Use **Start recording helper** in connection settings to retry if setup fails. Enable recording if desired.

## Before shipping to stable

- Confirm both paths on the same APK. With ADB selected, test fresh wireless pairing, a paired reconnect, and USB authorization. Verify the helper starts once ADB is authorized, without another Start tap, and complete a test call. Switch to Shizuku and confirm there is no VREC ADB pairing prompt, local-network request or automatic ADB fallback.
- Try Shizuku with no server, denied/revoked permission, and a server with a non-shell UID. Verify each fails closed. Authorize shell UID 2000 from both Home and connection settings; confirm **Allow** alone starts the recorder, including after rotation. Switch away and back via Settings → Connection with Shizuku still authorized and recording off. The helper should start automatically without arming recording. Verify a complete test call, import and playback.
- Attempt a switch during an active call and while the old helper cannot confirm shutdown. Ensure neither changes the backend. Complete a safe switch in both directions, confirm VREC reopens automatically, and verify previously paired ADB still works.
- Rotate the phone during a safe switch. Verify the old connection does not restart and the new connection applies only after successful shutdown. Navigate between Home, Recordings, Settings, and Connection repeatedly, including when connected and when the helper needs setup. Navigation must not start new ADB retries or discovery; explicit setup must still work.
- Upgrade from each prior track, including Shizuku with leftover ADB pairing flags. Verify the chooser still appears once, prior recordings and credentials are retained, and no backend starts before the user confirms. Verify compatibility before moving existing download or updater channels. This change does not retarget either channel.

## Home, Connection and library checks

- VREC uses Home and Settings, with Quit next to Settings. Recordings opens from Home. Confirm Settings subpages have one title and return to the correct parent, including Connection and Backup & restore.
- On either backend, enable recording, make one short, consensual cellular call, and check the new audio in Recordings. Also verify recording stays disabled when it was off before the switch.
- In Recordings, select an item, then change the search or filter. Delete selected must act only on the visible, explicitly confirmed items. Verify Cancel does nothing, and Recently Deleted can restore the exact item with its metadata.
- Save an encrypted backup to a local folder from **Settings → Backup & restore**. Restore into a test library; verify audio, notes and bookmarks and that existing files are not replaced. Try the wrong passphrase and a damaged file; neither should import recordings. Keep the passphrase separately; VREC cannot recover it.

## Recording import and private playback

- VREC keeps the helper's copy until it has verified the complete transfer and saved usable audio plus its metadata. If a helper from an older VREC build is still running, wait for any active call to finish and use **Start recording helper** to repair the connection if prompted. Don't clear app data to retry an import.
- **Watch health** only checks call-log entries after the latest recorder callback and reports earlier coverage as unknown. A healthy watcher is not proof that every past call was captured.
- On a test device, interrupt an import and check that the original remains recoverable, then reconnect and verify the complete audio. During playback, disconnect wired or Bluetooth headphones: VREC should pause instead of playing through the speaker, and require Play to resume.

For WhatsApp and WhatsApp Business, VREC skips saving an outgoing ringback
segment only when Android Telecom and the recorder confirm that exact call
was canceled before answer. Answered calls keep their existing behavior.
If Telecom is unavailable, the call signal is ambiguous, or recording
association cannot be confirmed, VREC keeps the audio. Existing library
entries are unchanged.

- With Advanced call detection available, cancel an outgoing WhatsApp call
  before anyone answers and verify no new recording is published **when
  Android reports explicit cancellation**. Then verify an answered call
  still saves with Outgoing direction, even if its title is “WhatsApp call”.
  Repeat without Telecom observation and confirm VREC preserves uncertain audio.
