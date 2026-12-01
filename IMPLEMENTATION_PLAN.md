# Implementation and device acceptance

## Current: paused AI enhancement 1.5.0

The user reported no meaningful clarity gain from 1.4.0 multi-frame fusion and
requested continuing the neural enhancement work. Version 1.5.0 implements
optional paused-view Real-ESRGAN on the phone GPU. Release installed, lint and
signature passed, four-view rendering and same-frame off/on comparisons verified.
See `verification/neural/REPORT.md` for measured timings, image tradeoffs and the
separate instrumentation test blocked by a cancelled debug-app installation.
Earlier guarantees about detail recovery, no ghosting and real-time AI performance
are superseded by these measured, limited results.

The required product runs independently on phones and Android vehicle tablets. PC video preprocessing is not part of the user workflow. The user rejected slow on-device AI generation after the phone trial.

1. Inspect the renderer and device, then test a lightweight neural model on the phone. COMPLETE. FSRCNN x2 conversion matched its original network; real phone inference/encoding worked, but performance failed the real-time requirement. See `verification/ai/device-check.json` and `REPORT.md`.
2. Stop the AI route and archive it outside Android source sets. COMPLETE. Removed the model, ONNX dependency, AI controls, foreground service and related permissions from the production APK. Preserve the original and camera parameters.
3. Build and install the lightweight real-time version. COMPLETE. Version 1.1.1 / code 5 built, lint passed and phone installation returned Success.
4. Recheck camera selection, playback and phone/tablet layouts; verify release contents and signing. COMPLETE. All 13 emulator interface regression checks passed. Physical phone installation, launch and four-camera display were verified. Release signature and contents passed inspection; see `verification/realtime/REPORT.md`.

## Acceptance boundaries

- No mandatory PC processing, model loading or offline-generation wait in ordinary playback.
- Four original camera regions are sampled directly from the decoder texture. No thumbnail-to-fullscreen path or playback re-encoding.
- Optional cubic sampling and bounded light sharpening improve display characteristics only. They do not establish new details or reliable unreadable plates.
- RIFE was researched but not integrated. No 50fps interpolation claim.
- Physical vehicle tablet performance remains unmeasured.

## Follow-up: real-time display refinement 1.1.2

The user requested an immediate display improvement while retaining independent phone/vehicle-tablet playback.

1. Compare the existing renderer with a bounded screen-space detail pass. COMPLETE. Retained direct decoder sampling and cubic reconstruction, then added an adapted RCAS pass after projection. Retained the existing detail control and original fallback path.
2. Verify equal-frame output and controls. COMPLETE. All four camera comparisons passed, raw video pixels below the direction badge remained identical with enhancement on/off, and 0/100/45 percent strength transitions passed. All 13 interface regression checks passed.
3. Package, install and measure on the phone. COMPLETE. Signed 1.1.2 / code 6 installed successfully; package version and the active 1438x1150 detail target were verified. A 12.562-second sample collected 308 SurfaceFlinger presentation timestamps, approximately 25.16fps. This is a short phone observation, not sustained or vehicle-tablet acceptance.

Evidence and remaining limits: `verification/spatial/REPORT.md`. This update improves display processing only; it does not establish new source resolution or reliable recovery of unreadable plates.

## Follow-up: landscape aspect 1.1.3

1. Inspect physical 2K+ landscape behavior. COMPLETE. The phone showed shallow panoramic strips; logs confirmed a 3029x609 single-view target.
2. Remove optional panoramic filling and stale preferences; retain sharpening and calibration. COMPLETE. All views now fit the original aspect ratio; phone target is 762x609 on the same landscape screen.
3. Build, sign and install. COMPLETE. Version 1.1.3 / code 7 installed on the phone, signature verified and lint passed. All 13 interface regression checks passed.
4. Complete high-resolution geometry acceptance. COMPLETE. All 15 geometry cases passed at 3200x1440, 2560x1600 and 1440x2400 on the emulator. The emulator caps portrait height at 2400; the physical phone is 3200x1440 in landscape.

Evidence and boundaries: `verification/aspect/REPORT.md`.

## Follow-up: vehicle recording library 1.2.0

1. Add read-only discovery of `driverecord` and `sentinel`, persisted SAF connections, category/date browsing and playback selection. COMPLETE. Car-mode/Automotive launches prioritize the library; other devices enter through the open button.
2. Verify date parsing, signed build and lint. COMPLETE. Ten metadata checks passed, release built, lint reported no issues.
3. Verify real folder authorization, both categories, dates, persistence, playback and layout on the dedicated emulator. COMPLETE. All 12 library checks passed, including car-mode startup and picker cancellation after playback completion. Existing 13 playback checks also passed; see `verification/library/REPORT.md` for exact build/test boundaries.
4. Install the signed upgrade on the connected phone and record delivery evidence. COMPLETE. Final signed 1.2.0 / code 9 installed successfully; phone playback/library inspected. Physical vehicle storage remains outside available test coverage.

## Follow-up: dedicated landscape layout 1.1.4

The user found that fitted video still occupied too little space with the portrait-style toolbar/transport rows.

1. Move landscape controls to a right sidebar and give video full available height. COMPLETE. Portrait retains the original arrangement; orientation changes reparent controls while keeping the video surface attached.
2. Build, sign and install. COMPLETE. Signed version 1.1.4 / code 8 installed on the phone; lint and all 13 interface checks passed. Physical phone overview/single-view screenshots inspected, single-view target increased from 762x609 to 1587x1269 without changing aspect or detail strength.
3. Finish high-resolution sidebar/geometry checks and a short phone playback sample. COMPLETE. All 15 cases passed at 3200x1440, 2560x1600 and 1440x2400. Landscape stage exceeds 80% of screen height; sidebar controls fit inside the screen. Physical phone single-view sampled at approximately 24.97fps for 12.5 seconds. See `verification/landscape/REPORT.md`.
