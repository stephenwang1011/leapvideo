# Landscape aspect correction 1.1.3

Date: 2026-11-30. Package `com.leapvideo.player`, version 1.1.3 / code 7.

## Cause and change

The physical 3200x1440 phone showed four extremely wide, shallow corrected views. The old optional `fillScreen` path changed the projection rectangle to the entire stage aspect ratio. This selected a shallow vertical field and allowed an unnatural panoramic presentation. It was not caused by insufficient screen resolution or the new sharpening pass.

Removed the fill control and rendering branch. Existing `fillScreen` preferences are ignored and removed on save. Both corrected and raw output now fit the source aspect ratio inside the available stage, centered with margins where needed. No lens calibration, custom viewing angle, imported video or detail preference is reset.

The 1.1.2 detail shader is unchanged and still uses the actual fitted output dimensions. On the physical phone, renderer logs show the old single-view target at 3029x609 and the corrected target at 762x609 (approximately 5:4). This is a viewport/aspect fix, not a source-resolution increase. See `phone-render-log.txt`, `phone-after.png` and `phone-single-after.png`.

## Validation

- Signed release build and Android lint passed; APK v2 signature verified.
- Upgrade installation on the physical phone returned Success; installed version 1.1.3 / code 7 and activity launch were verified.
- Physical phone landscape overview and single-view screenshots were inspected at 3200x1440. Side margins and the fitted video rectangle are present.
- All 13 existing interface checks passed. See `ui-smoke.json` for selection, seek, playback, panning, settings and orientation results.
- A dedicated emulator was seeded with the old fill preference enabled before upgrading. Its 3200x1440 and 2560x1600 corrected overview and all four single views respected the fitted width and centering after upgrade. The final high-resolution check record is `aspect-check.json`.
- All 15 geometry cases passed, including 1440x2400 portrait. This emulator caps portrait height at 2400 when a taller override is requested.

## Artifact and limits

`dist/LeapVideo-1.1.3-release.apk`, 358987 bytes.

SHA-256: `5A377868EDD31CAF88DB4E7AD85BC5F69B675C6A2AB1838B54CA962A62880E05`.

The available video height limits the fitted image size; black side margins are intentional. This change does not optimize landscape toolbar space. Wide-angle perspective still has residual edge stretching, and no measured camera calibration was provided. Real vehicle-tablet performance remains untested; high-resolution tablet layout is checked on an emulator.

The subsequent landscape sidebar layout in 1.1.4 addresses the toolbar height issue. See `verification/landscape/REPORT.md` for the final delivered version.
