## Experimental

- Improved: Rust recording library derives oldest-first order from the existing timestamp ranking instead of sorting twice.
- Improved: Recording filters validate duplicate indices with a bounded bitset instead of a separate heap allocation.
- Added: Regression coverage for tied timestamps, extreme values and maximum-size recording libraries.

## Stable

- Improved: Home and grouped Settings use a consistent, easy-to-read dark design with Android system-accent controls.
- Improved: Recording library sorting, filtering and storage summaries use bounded native processing.
- Improved: Speech transcription and recording waveform processing use less managed memory allocation.
- Improved: Backup and recording integrity checks validate metadata before importing.
- Improved: App update metadata handling uses bounded processing.
- Changed: Release notes now describe only the changes in the new APK.
- Added: A diagnostic can flag near-silence across all decoded recording preview windows.
