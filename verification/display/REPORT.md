# 1.0.2 display verification

Verified on 2026-11-30.

## Change and scope

The user reported that all corrected single-camera views looked softer than the original. The previous default used a 105-degree view and expanded corrected output to the full landscape width. This enlarged a limited area of each 960x768 camera image. Version 1.0.2 fits the source aspect ratio by default, makes landscape fill optional, and changes the default view to 120 degrees. Existing custom calibration and zoom are preserved; only the old 105-degree default is migrated once. The new Restore View control resets viewing angles without replacing lens calibration.

Raw mode now bypasses the enhancement shader regardless of the enhancement switch. Corrected single-camera mode retains the existing adjustable cubic sampling and light sharpening. These changes reduce default enlargement; they do not recover absent source detail or establish readable license plates.

## Reproducible checks

- `before.json` and `device-legacy-105-fill.png`: version 1.0.1, front camera, paused at 00:00, old reset defaults.
- `display-check.json`: version 1.0.2, same paused source frame. Fit mode leaves side margins; optional fill renders into them; restore view gives 120 degrees.
- Switching enhancement off/on in raw mode produces identical pixels inside the video viewport.
- Compared the raw front-camera viewport with the source frame cropped to 960x768 and resized to the same 1138x910 viewport. Excluded the direction label and rasterization boundary. Luma mean absolute difference: 1.2085/255. Render/source gradient ratio: 0.9987. This is a bounded playback-path check, not a measure of recovered detail or a four-camera calibration result.
- `ui-smoke.json`: all 13 interface checks passed on API 31 emulator, including four quadrant selections, return, raw/corrected switch, seek, play/pause, pan, lens reset, 1920x1200 tablet layout and 1080x2400 phone portrait/landscape layout.
- Release build completed; Android lint reports `No issues found.` APK signature verification passed with v2 signing.

The previous full-video remux integrity check remains in `../video-integrity.json`: all 4425 decoded source/remux frames match. No import or remux code changed in this release.

## Physical phone installation

ADB installation returned `Success`. Installed package `com.leapvideo.player` reports versionCode 3 / versionName 1.0.2. Launch returned `Status: ok`; the app was confirmed as the resumed activity. `device-phone-1.0.2.png` shows all four video views playing with the direction labels.

Physical tablet performance, sustained phone frame rate/temperature, and pinch gestures were not measured by these checks. Phone playback was visually checked; the numerical source comparison above was performed on the emulator.

## Artifact

- APK: `../../dist/LeapVideo-1.0.2-release.apk`
- Size: 356421 bytes
- SHA-256: `34D1F5E1BA0F2DF65BE3BC016EB6876862D77F423DA4A29273D3D2D40C5CB15C`
