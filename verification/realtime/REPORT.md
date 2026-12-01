# Lightweight playback release 1.1.1

Date: 2026-11-30. Package: `com.leapvideo.player`, version 1.1.1 / code 5.

The user rejected slow on-device AI generation. This release restores direct playback from the decoder texture, retaining fisheye correction, individual camera enlargement, optional cubic sampling and bounded light sharpening. The experimental AI model, ONNX runtime, generation controls, foreground service and related permissions are excluded from the production APK. No PC video preprocessing is required.

## Verified results

- Release build completed and Android lint reported no issues.
- APK signature verification passed with APK Signature Scheme v2.
- APK content inspection found no native AI runtime or ONNX model. The manifest permission dump contained no requested permissions.
- Installation on physical phone 2410DPN6CC returned Success. The installed package reported code 5 / version 1.1.1, and activity launch returned Status: ok.
- Physical phone screenshot confirmed the corrected four-camera display with Front, Rear, Left and Right labels. See `device-physical-phone.png` (Chinese labels: 前方、后方、左侧、右侧).
- All 13 interface checks in `ui-smoke.json` passed on the API 31 emulator, covering four camera selections and returns, raw/corrected modes, seek and play/pause, view adjustment, parameter reset, phone portrait/landscape and tablet landscape layouts.
- The temporary AI instrumentation package was uninstalled. The experiment is archived outside Android source sets in `experiments/android-ai/`.

## Release artifact

- Path: `dist/LeapVideo-1.1.1-release.apk`
- Size: 356481 bytes
- SHA-256: `65E0D80FB5167F633A2021A1E7B8142C139D6191EC6934F67263D62229E9B52A`

## Evidence limits

The interface checks do not measure sustained frame timing or physical vehicle-tablet performance. No physical vehicle tablet was tested. Pinch input was not injected by the regression script.

This release removes generation delay; it does not establish a new AI clarity improvement. Each original camera region is 960x768. Resampling and sharpening cannot guarantee recovery of blurred or unrecorded license-plate characters. The rejected phone AI measurements are retained in `verification/ai/REPORT.md`.
