# Recording library 1.2.0 / code 9

Date: 2026-11-30. Android release package: `dist/LeapVideo-1.2.0-release.apk`.

## Implemented behavior

- Read-only storage discovery for `driverecord` (行车录像) and `sentinel` (哨兵录像). No OS mount commands, root access, network permission, file moves or renames.
- Persisted Android SAF connections for a containing USB folder or separate category folders. The library also checks directly readable storage-volume roots. Root lookup under an authorized containing folder is bounded to shallow directories; recording indexing is bounded to 12 levels / 100000 entries.
- Separate categories, date headers, date filtering and newest-first ordering. Filename dates take precedence over date directories and then modification time; absent timestamps remain unknown. Empty files, unsupported extensions and unrelated folders are excluded.
- Selecting a recording invokes the existing import/playback path. Metadata scanning does not copy or decode the recordings. Storage mount/remove broadcasts refresh an open library.
- A system car-mode or Automotive device opens the library on launch. Other Android devices use the open button. No universal vehicle detection or manufacturer filesystem access is claimed.
- Fixed lifecycle handling so a completed MediaPlayer is not paused again when opening an external directory picker.

## Verification

- Signed Release build succeeded; `lintRelease` reports `No issues found`. APK signature verified with the existing release certificate (SHA-256 `dd37281ceee84c8be9926d3ba1e353963ac025684f77e99d0b2186643c02a169`).
- `tools/RecordingCheck.java`: all 10 metadata checks passed, including compact/dashed names, parent dates, invalid dates/times, modification-time fallback, unknown dates, category matching, file extensions and ordering.
- Existing playback/UI regression: all 13 checks passed on API 31, before the narrow completed-player lifecycle fix. See `regression/ui-smoke.json`. The new library end-to-end checks cover the completed-player fix specifically.
- Real DocumentsUI folder selection and persisted read permission were exercised against `/sdcard/Download/LeapLibrary` on the dedicated emulator. Synthetic 1-second MP4 fixtures: three drive recordings (including a date subdirectory), two sentinel recordings, one unrelated music video, one zero-length H.264 and one unsupported JPG name.
- Category/date filtering, grant persistence after process restart, MP4 selection/import, nonblank decoded pixels, and controls at 2560x1600, 1440x2400 and 3200x1440 were exercised. Screenshots and UI hierarchies are alongside this report.
- All 12 end-to-end checks passed, including directory-picker cancellation after playback completion and car-mode launch priority. See `library-check.json`. Display-density override recreations reopen the library during the layout test; these are not presented as ordinary rotation continuity tests.
- Physical phone: signed upgrade installed successfully; package manager confirms version 1.2.0 / code 9. Cached original four-camera video and the empty library screen were inspected at 1440x3200. No test fixtures were copied to the phone.

## Evidence Boundaries

No physical vehicle or recording USB drive was attached. Testing an Android external-storage document provider is not evidence that a particular Leapmotor OTA exposes the same mount path or grants directory access. Some head units do not declare car mode/Automotive, or omit the Android directory picker. Folder names are based on the third-party project https://github.com/abeixiaolu/leapmotor-dashcam rather than an official cross-model guarantee. Real car filesystem permissions, hot-plug behavior and long-session indexing performance remain unverified.

The fixtures validate library behavior, not source quality. This release does not change GPU correction/sharpening or claim higher source resolution.

Final APK: 370847 bytes, SHA-256 `00D3379EBAF7EE101549714656ED7AEAE7C1976D09229581232CCFE232C6B564`.

## Reproduction

Compile production `Recording.java` plus `tools/RecordingCheck.java` with JDK 17 and run `com.leapvideo.player.RecordingCheck`. On the dedicated `emulator-5580`, run `tools/library_device.py setup`, open the library and grant `Download/LeapLibrary` through the system directory picker. Run `tools/verify_library.py` with bundled Python/Pillow. The latter changes emulator display overrides and car mode, so it must not be run against a personal phone.

`tools/smoke_device.py` requires the original 177-second cached clip and must run before selecting a 1-second fixture.
