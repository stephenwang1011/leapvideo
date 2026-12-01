# Paused AI enhancement 1.5.0

Date: 2026-12-01. Release versionCode 12. Physical phone: 2410DPN6CC.

## Implementation

Replaces automatic paused multi-frame processing with optional Real-ESRGAN
SRVGGNetCompact x4 inference on the current corrected view. The two upstream
general/weak-denoise weight sets are blended 0.72/0.28 and stored as FP16.
OpenGL ES 3 executes 34 convolution layers with four render targets per group,
zero-padded half-float feature textures, PReLU, pixel shuffle and nearest residual.
One network layer is scheduled per draw; visible tiles are processed sequentially.
Playback continues to use the existing lightweight path. Changing camera, view,
dimensions or frame cancels an obsolete task and invalidates the relevant cache.
AI output bypasses the normal sharpening/contrast pass. Raw mode now directly
samples the decoded OES texture, also bypassing temporal filtering.

Input width is bounded to 240–480 pixels per view, preserving viewport aspect.
Output is four times the input dimensions. This size is not a recovered-resolution claim.
Model assets are 2,449,408 bytes. BSD-3-Clause notice is included in the APK.

## Verified

- Signed release built and installed on the physical phone; shaders compiled and
  all four AI views rendered. No emulator used.
- Final Android lint passed with no issues. APK v2 signature verified.
- Same-pause AI off/on captures for overview and right single-camera view were
  taken using `tools/check_ai_phone.py`. See `checks.json` and comparison images.
  Nonzero pixel changes confirm activation, not a quality percentage.
- Visual inspection of the right-camera comparison: smoother window/door/mirror
  contours, less ringing, but also smoothed/reinterpreted fine texture.
- Resume and pause completed; inference ran again after playback.
- Device logs recorded ~0.56–0.61 s per overview view (960×768 output), and
  ~0.66–0.67 s for the right single view (1440×1152 output). These include scheduled
  frame gaps and are short observations; no real-time neural 25fps claim.
- Desktop packed-weight simulation versus PyTorch on an 8×8 random patch:
  mean RGB error 0.0725/255, maximum 0.4562/255. This verifies packing on the CPU,
  not the phone GPU's numerical precision or all scenes.

## Incomplete validation and limits

An Android instrumentation test for actual GPU-to-PyTorch parity was compiled.
Installing its separate debug application returned INSTALL_FAILED_USER_RESTRICTED
(install cancelled by user), so that test was not run. No retry or permission
change was attempted. The production app remained installed.

Long-duration thermals, vehicle hardware, unsupported-GPU fallback and frame-by-frame
neural video stability are not measured. Panini framing can bend horizontal lines;
AI can change real textures and text. Existing 1.4.0 claims of guaranteed no ghosting,
true detail recovery and complete compression-artifact removal were not supported
by the evidence. Its fusion output size alone did not demonstrate improved clarity.

The earlier desktop car/road example compares an intentionally 480×384 rectified
input's bicubic enlargement to neural processing; it is not a comparison against
the Android 1.4.0 renderer. Use the phone screenshots in this directory for the
actual application comparison.
