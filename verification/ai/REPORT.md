# Phone AI trial: performance acceptance failed

Date: 2026-11-30. Device: 2410DPN6CC, Android SDK 37.

The user needs immediate playback on a phone or Android vehicle tablet and rejected offline AI generation. The tested AI path is archived and excluded from release 1.1.1.

## Confirmed measurements

The Apache-2.0 FSRCNN x2 model was converted from Saafke/FSRCNN_Tensorflow. Conversion error against the original network was at most 0.00000555 on synthetic input; see `model-check.json`.

`device-check.json` records native phone inference on each original 960x768 camera crop, producing 1920x1536. These are individual observations, not a controlled thermal benchmark:

| Camera | CPU inference (ms/frame) | Automatic-provider path (ms/frame) |
|---|---:|---:|
| Front | 313 | 13118 |
| Rear | 266 | 5773 |
| Left | 269 | 122861 |
| Right | 226 | 5644 |

At 25fps the total per-frame budget is 40ms. Even the measured CPU inference alone exceeds this, before decoding, copying, correction and display. The automatic path requested NNAPI with graph fallback available. No provider-partition profile was captured; these timings do not establish why it was slower or generalize to all NNAPI devices.

All four three-frame encoding tests retained the 0-120ms timeline and 1920x1536 output. Their elapsed times were 113601, 17030, 23937 and 27360ms. Short runs include initialization and encoding overhead; they are not steady-state throughput measurements.

CPU and automatic output differed by less than 0.00001 mean RGB levels in these samples. Mean RGB differences from bilinear enlargement were approximately 0.99-1.23/255. There is no high-resolution ground truth, so these differences do not establish recovered details or improved plate readability.

The imported original SHA-256 remained `8e34c1940f0bf682bb7d9800636cd0141b48f12e25616d4f8ecdb26f384ba24e` before and after the tests.

## Product decision

Inference/encoding correctness passed; product performance acceptance did not. Stop the trial and remove AI generation from the shipped app. Release 1.1.1 restores direct-decoder GPU rendering with optional cubic sampling and bounded light sharpening. It contains no AI model, ONNX native runtime, foreground generation service or PC-processing dependency.

Experiment source/model remain in `experiments/android-ai/` for evidence and future investigation. No RIFE implementation was shipped, and no physical vehicle tablet was tested.
