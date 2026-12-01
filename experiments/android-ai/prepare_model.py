"""Developer-only conversion: Apache-2.0 FSRCNN TensorFlow weights to ONNX.

The APK bundles the converted model; end users need no PC or model download.
Source: https://github.com/Saafke/FSRCNN_Tensorflow
"""
import hashlib
import json
from pathlib import Path
import cv2
import numpy as np
import onnx
import onnxruntime as ort
from onnx import helper, numpy_helper, TensorProto
from tensorboard.compat.proto import graph_pb2

root = Path(__file__).resolve().parents[2]
source = root / '.local/ai-tools/FSRCNN_x2.pb'
graph = graph_pb2.GraphDef()
graph.ParseFromString(source.read_bytes())
constants = {}
for node in graph.node:
    if node.op == 'Const':
        tensor = node.attr['value'].tensor
        shape = tuple(d.size for d in tensor.tensor_shape.dim)
        values = np.frombuffer(tensor.tensor_content, dtype=np.float32) if tensor.tensor_content else np.array(tensor.float_val, np.float32)
        if node.name.startswith(('f', 'b', 'alpha')):
            constants[node.name] = values.reshape(shape)

nodes, weights = [], []
previous = 'input'
for i in range(1, 9):
    kernel = constants[f'f{i}'].transpose(3, 2, 0, 1).copy()
    weights.append(numpy_helper.from_array(kernel, f'w{i}'))
    pad = kernel.shape[2] // 2
    inputs = [previous, f'w{i}']
    if i < 8:
        weights.append(numpy_helper.from_array(constants[f'b{i}'], f'b{i}'))
        inputs.append(f'b{i}')
    nodes.append(helper.make_node('Conv', inputs, [f'conv{i}'], pads=[pad]*4))
    previous = f'conv{i}'
    if i < 8:
        weights.append(numpy_helper.from_array(constants[f'alpha{i}'].reshape(-1, 1, 1), f'a{i}'))
        nodes.append(helper.make_node('PRelu', [previous, f'a{i}'], [f'act{i}']))
        previous = f'act{i}'
nodes.append(helper.make_node('DepthToSpace', [previous], ['upsampled'], blocksize=2, mode='DCR'))
weights.append(numpy_helper.from_array(constants['b8'].reshape(1, 1, 1, 1), 'lastBias'))
nodes.append(helper.make_node('Add', ['upsampled', 'lastBias'], ['output']))
model = helper.make_model(helper.make_graph(nodes, 'FSRCNN-x2',
    [helper.make_tensor_value_info('input', TensorProto.FLOAT, [1, 1, 'height', 'width'])],
    [helper.make_tensor_value_info('output', TensorProto.FLOAT, [1, 1, 'height2', 'width2'])], weights),
    producer_name='LeapVideo; converted from Saafke/FSRCNN_Tensorflow',
    opset_imports=[helper.make_opsetid('', 11)], ir_version=9)
onnx.checker.check_model(model)
destination = root / 'experiments/android-ai/fsrcnn-x2.onnx'

# Compare the converted network with OpenCV's original frozen-graph importer.
rng = np.random.default_rng(20261130)
x = rng.uniform(.05, .95, (1, 1, 37, 43)).astype(np.float32)
compatibility = cv2.dnn_superres.DnnSuperResImpl_create()
reference = cv2.dnn.readNetFromTensorflow(str(source))
reference.setInput(x)
expected = reference.forward()
session = ort.InferenceSession(model.SerializeToString(), providers=['CPUExecutionProvider'])
actual = session.run(None, {'input': x})[0]
error = float(np.abs(actual - expected).max())
assert actual.shape == (1, 1, 74, 86)
assert error < 1e-4, error
# Padding exceeds the network's six-pixel receptive-field radius.
whole = session.run(None, {'input': x})[0]
tile = session.run(None, {'input': x[:, :, :29, :31]})[0]
seam_error = float(np.abs(whole[:, :, :40, :40] - tile[:, :, :40, :40]).max())
assert seam_error < 1e-4, seam_error
# Fixed tile sizes allow mobile execution providers to compile the graph once.
for value, size in [(model.graph.input[0], 208), (model.graph.output[0], 416)]:
    for dimension in value.type.tensor_type.shape.dim[2:]:
        dimension.ClearField('dim_param')
        dimension.dim_value = size
onnx.checker.check_model(model)
onnx.save(model, destination)
result = {'passed': True, 'source': 'https://github.com/Saafke/FSRCNN_Tensorflow/blob/master/models/FSRCNN_x2.pb',
    'license': 'Apache-2.0', 'model': 'FSRCNN x2 (luminance)',
    'source_sha256': hashlib.sha256(source.read_bytes()).hexdigest(),
    'onnx_sha256': hashlib.sha256(destination.read_bytes()).hexdigest(),
    'converted_vs_opencv_max_abs_error': error, 'tile_interior_max_abs_error': seam_error,
    'note': 'Model conversion uses synthetic input only. Video enhancement runs on Android.'}
out = root / 'verification/ai'
out.mkdir(parents=True, exist_ok=True)
(out / 'model-check.json').write_text(json.dumps(result, indent=2)+'\n', encoding='utf-8')
print(json.dumps(result, indent=2))
