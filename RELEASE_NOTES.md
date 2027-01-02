## Experimental

- Improved: Updated verified Rust networking and manual-only updater, removing obsolete update metadata native code.
- Improved: Rust PCM16 waveform peak measurement reduces integer magnitudes and normalizes only once, preserving exact preview values.
- Changed: Update status cards use neutral backgrounds instead of colored fills.
- Improved: Compact status icons identify available, completed and failed updates.
- Improved: Update error details and current-version messages use readable neutral surfaces.

## Stable

- Improved: Home and grouped Settings use a consistent, easy-to-read dark design with Android system-accent controls.
- Improved: Recording library sorting, filtering and storage summaries use bounded native processing.
- Improved: Speech transcription and recording waveform processing use less managed memory allocation.
- Improved: Backup and recording integrity checks validate metadata before importing.
- Improved: App update metadata handling uses bounded processing.
- Changed: Release notes now describe only the changes in the new APK.
- Added: A diagnostic can flag near-silence across all decoded recording preview windows.
