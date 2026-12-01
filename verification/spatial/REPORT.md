# Real-time display refinement 1.1.2

Date: 2026-11-30. Package: `com.leapvideo.player`, version 1.1.2 / code 6.

## Implemented change

Four-camera single-lens corrected views retain the existing direct decoder texture and nine-read cubic reconstruction. A second GPU pass applies adapted AMD RCAS sharpening to the corrected image at actual output pixel spacing. It adds flat-region gating, epsilon guards, a 0.06/channel change bound and a 0.01/channel allowance beyond the local range. These limits constrain overshoot; they are not guarantees that every scene looks better.

The existing detail switch and strength preference are retained (default 45%). At zero strength, raw mode, or four-camera overview, the new post-processing pass is bypassed. One RGBA render target is reused until viewport size changes. If the shader or target cannot be created, the previous source-space enhancement remains available. The fallback branch was reviewed but was not forced on a physical device.

Only RCAS was adapted; the FSR EASU upscaler, neural super-resolution, frame interpolation and offline video generation are not included. The AMD MIT notice is included in `assets/licenses/AMD-FSR1.txt` inside the APK.

## Verification

- Release build succeeded; Android lint reported no issues.
- All four 00:00 single-camera comparisons passed on the dedicated API 31 emulator. Viewport sizes remained 1138x910. Mean absolute RGB changes versus 1.1.1 were approximately 0.77, 0.84, 1.09 and 0.88 levels out of 255. These differences establish an active processing change, not a quality percentage or recovered detail. See `before/`, `after/detail-check.json` and `detail-comparison.png` (left: 1.1.1; right: 1.1.2).
- Raw-mode video pixels below the separate Canvas direction badge were exactly identical with enhancement enabled/disabled. The badge is excluded because its text antialiasing can change when the settings dialog closes.
- Strength transitions 0%, 100% and 45% rendered nonblank frames and updated the control values; zero-to-max output differed. See `strength-check.json`. Final emulator strength was restored to 45%.
- All 13 existing interface checks passed, including four camera selections, seek/play/pause, viewing-direction adjustment, parameter reset and phone/tablet portrait/landscape layouts. See `ui-smoke.json`.
- Signed upgrade installation on physical phone 2410DPN6CC returned Success. Package inspection reported version 1.1.2 / code 6. Cold activity launch returned Status: ok, 98ms activity launch time (not a video first-frame measurement).
- The physical phone created a 1438x1150 screen detail target without a fallback warning. Its screenshot was visually checked. See `phone-render-log.txt` and `phone-paused-end.png`.
- A 12.562-second physical-phone sample collected 308 valid SurfaceFlinger presentation timestamps, approximately 25.16fps; the 95th-percentile presentation interval was 49.93ms. The clip time advanced to 00:13 and pause succeeded. A few UI-triggered renders may be included. This does not establish zero dropped frames or sustained thermal performance. See `phone-playback.json`.
- APK Signature Scheme v2 verification passed. ZIP inspection confirmed the AMD license and absence of native AI runtime/ONNX model entries. `release-artifact.json` records size and hash.

## Artifact and limits

`dist/LeapVideo-1.1.2-release.apk`, 359087 bytes.

SHA-256: `BBEDE71263C927255A7A9A3BF18BD13AC0D51F6394678791876A993BA2E26964`.

Each original camera remains 960x768. Equal-frame comparisons show a modest change in edge appearance; there is no higher-resolution ground truth and no claim of restored plate characters. Real vehicle-tablet performance, physical-phone landscape timing and long-duration heat/power consumption were not measured. Pinch input remains outside the automated interface test.
