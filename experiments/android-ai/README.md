# Archived Android AI experiment

Excluded from Android source sets, assets and dependencies. The user rejected the waiting time; see `../../verification/ai/REPORT.md` for phone measurements and the product decision. The release is the lightweight real-time player.

This prototype used FSRCNN x2 luminance inference with ONNX Runtime Android 1.24.3, per-camera caches and a cancellable foreground service. CPU fallback worked but missed the 25fps budget. Automatic NNAPI requests were slower on the tested phone; no execution-provider partition profile was collected.

The `fsrcnn-x2.onnx` model was converted from the Apache-2.0 project https://github.com/Saafke/FSRCNN_Tensorflow, file `models/FSRCNN_x2.pb`. Conversion changes TensorFlow layout/operations to NCHW ONNX and fixes the input tile size to 208x208. Hashes and numerical checks are in `../../verification/ai/model-check.json`. License text: `../../app/src/main/assets/licenses/APACHE-2.0.txt`.

`prepare_model.py` is a developer conversion/reference check using synthetic tensors only. It needs numpy, onnx, onnxruntime, tensorboard and OpenCV contrib 4.11.0.86 in an isolated environment. It reads `.local/ai-tools/FSRCNN_x2.pb`; it is not an end-user PC-processing requirement. Archived Java sources require ONNX Runtime Android (MIT) if deliberately restored for development.

Passing source-preservation, four-camera, output-dimension and native-encoding checks must not be mistaken for real-time suitability or verified plate restoration.
