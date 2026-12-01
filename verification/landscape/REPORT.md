# Landscape sidebar layout 1.1.4

Date: 2026-11-30. Package `com.leapvideo.player`, version 1.1.4 / code 8.

The user found that correcting the panoramic aspect alone left too little video area on a landscape phone. The portrait toolbar, metadata, lens selector and transport rows were consuming much of the available height.

## Change

Landscape now gives the video stage the full height inside system insets, with a 176dp right sidebar for tools, a two-by-two camera selector, play/pause, time and seek. The sidebar scrolls when window height is insufficient. Portrait retains the original top toolbar and bottom controls. Configuration changes move existing controls between containers; the video Surface remains attached and the MediaPlayer is retained.

The fitted source aspect from 1.1.3 and the detail reconstruction/sharpening from 1.1.2 remain. Camera calibration, detail preferences and the imported original are preserved.

## Verified results

- Release build, Android lint and APK Signature Scheme v2 verification passed.
- The signed upgrade installed on the physical phone; installed version 1.1.4 / code 8 was confirmed.
- Phone screenshots were inspected at physical 3200x1440 in both overview and single-view modes. Controls occupy the right sidebar; the video uses the available height without panoramic stretching. See `phone-after.png` and `phone-single-after.png`.
- The physical phone's corrected single-view detail target increased from 762x609 with the prior row-based layout to 1587x1269 with the sidebar. The source remains 960x768 per camera. The change increases display area, not recorded detail. See `phone-render-log.txt`.
- All 13 interface regression checks passed, covering all four camera selections, return, corrected/raw, seeking, play/pause, panning, parameter reset and portrait/landscape transitions. See `ui-smoke.json`.
- All 15 high-resolution geometry cases passed on the API 31 emulator at 3200x1440, 2560x1600 and 1440x2400, across overview and four single views. In landscape, the stage exceeded 80% of screen height; video stayed centered at the fitted aspect and all sidebar tools, selectors and playback controls were inside the screen. See `aspect-check.json`. The emulator caps portrait height at 2400, so 3200-high portrait is not claimed. The side-margin pixel check excludes system status icons that can overlap the upper surface edge after emulator density overrides.
- A 12.5-second phone landscape single-view sample collected 304 valid SurfaceFlinger presentation timestamps, approximately 24.97fps. The 95th-percentile presentation interval was 49.91ms; time advanced to 00:12 and pause worked. See `phone-playback.json`.

## Artifact and limits

`dist/LeapVideo-1.1.4-release.apk`, 360107 bytes.

SHA-256: `8EC388B305518E8182D890DB0265CE5C370C4243EFCE2F524DBA30CB3D15C5CF`.

The phone timing is a short observation, not a sustained thermal/power benchmark or a guarantee of zero dropped frames. No physical vehicle tablet was connected. Fitted 5:4 video still has side margins on wide screens; changing the control layout does not make 5:4 fill a panoramic panel without cropping or distortion.
