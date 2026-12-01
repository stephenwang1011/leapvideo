"""Export blended Real-ESRGAN x4v3 (SRVGGNetCompact, BSD-3-Clause) weights into a 1024-wide RGBA16F texture binary and verify numerical parity against PyTorch."""
from pathlib import Path
import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F

ROOT = Path(__file__).resolve().parent.parent
SHARP_PATH = ROOT / ".local/ai-tools/realesr-general-x4v3.pth"
WDN_PATH = ROOT / ".local/ai-tools/realesr-general-wdn-x4v3.pth"
OUT_PATH = ROOT / "app/src/main/assets/models/realesr-x4v3-fp16.bin"


class SRVGGNetCompact(nn.Module):
    def __init__(self, num_in_ch=3, num_out_ch=3, num_feat=64, num_conv=32, upscale=4):
        super().__init__()
        self.upscale = upscale
        layers = [nn.Conv2d(num_in_ch, num_feat, 3, 1, 1), nn.PReLU(num_feat)]
        for _ in range(num_conv):
            layers += [nn.Conv2d(num_feat, num_feat, 3, 1, 1), nn.PReLU(num_feat)]
        layers.append(nn.Conv2d(num_feat, num_out_ch * upscale * upscale, 3, 1, 1))
        self.body = nn.ModuleList(layers)

    def forward(self, x):
        out = x
        for layer in self.body:
            out = layer(out)
        out = F.pixel_shuffle(out, self.upscale)
        return torch.clamp(out + F.interpolate(x, scale_factor=self.upscale, mode="nearest"), 0, 1)


def main():
    p_sharp = torch.load(SHARP_PATH, map_location="cpu")["params"]
    p_wdn = torch.load(WDN_PATH, map_location="cpu")["params"]
    # 0.72 sharp + 0.28 wdn balances dashcam H.264 block/noise suppression with crisp edge recovery.
    state = {k: 0.72 * p_sharp[k] + 0.28 * p_wdn[k] for k in p_sharp}
    net = SRVGGNetCompact().eval()
    net.load_state_dict(state)

    vec4_list = []

    def push_vec4(arr):
        a = np.asarray(arr, dtype=np.float16).reshape(-1, 4)
        vec4_list.append(a)

    # 1. Head: body.0 (64, 3, 3, 3) + body.1 PReLU (64,)
    w0 = state["body.0.weight"].numpy()  # (64, 3, 3, 3)
    b0 = state["body.0.bias"].numpy()    # (64,)
    s0 = state["body.1.weight"].numpy()  # (64,)
    w0_pad = np.zeros((64, 4, 3, 3), dtype=np.float32)
    w0_pad[:, :3, :, :] = w0
    head_offset = 0
    for g in range(4):
        c0 = g * 16
        push_vec4(b0[c0:c0 + 16])  # 4 vec4
        push_vec4(s0[c0:c0 + 16])  # 4 vec4
        for ky in range(3):
            for kx in range(3):
                for m in range(4):
                    cm = c0 + m * 4
                    # mat4 columns: w[cm:cm+4, ic, ky, kx] for ic=0..3 -> shape (4_in, 4_out)
                    block = w0_pad[cm:cm + 4, :, ky, kx].T
                    push_vec4(block)

    # 2. 32 Trunk layers + 1 Tail layer (reordered for direct PixelShuffle(4) vec4 fetch)
    conv_offsets = []
    for layer_idx in range(33):
        cur_offset = sum(len(x) for x in vec4_list)
        conv_offsets.append(cur_offset)
        if layer_idx < 32:
            wi = state[f"body.{2 + layer_idx * 2}.weight"].numpy()  # (64, 64, 3, 3)
            bi = state[f"body.{2 + layer_idx * 2}.bias"].numpy()    # (64,)
            si = state[f"body.{3 + layer_idx * 2}.weight"].numpy()  # (64,)
        else:
            # Tail body.66: (48, 64, 3, 3) where ch = rgb*16 + sy*4 + sx -> reorder to (sy*4+sx)*4 + rgb
            wt = state["body.66.weight"].numpy()
            bt = state["body.66.bias"].numpy()
            wi = np.zeros((64, 64, 3, 3), dtype=np.float32)
            bi = np.zeros((64,), dtype=np.float32)
            si = np.ones((64,), dtype=np.float32)  # slope=1.0 -> identity PReLU!
            for sy in range(4):
                for sx in range(4):
                    s_idx = sy * 4 + sx
                    for c in range(3):
                        src_ch = c * 16 + s_idx
                        dst_ch = s_idx * 4 + c
                        wi[dst_ch] = wt[src_ch]
                        bi[dst_ch] = bt[src_ch]

        for g in range(4):
            c0 = g * 16
            push_vec4(bi[c0:c0 + 16])  # 4 vec4
            push_vec4(si[c0:c0 + 16])  # 4 vec4
            for ky in range(3):
                for kx in range(3):
                    for iz in range(16):
                        ic0 = iz * 4
                        for m in range(4):
                            cm = c0 + m * 4
                            block = wi[cm:cm + 4, ic0:ic0 + 4, ky, kx].T
                            push_vec4(block)

    packed = np.concatenate(vec4_list, axis=0)  # (N, 4) float16
    total_vec4 = len(packed)
    tex_w = 1024
    tex_h = (total_vec4 + tex_w - 1) // tex_w
    padded = np.zeros((tex_w * tex_h, 4), dtype=np.float16)
    padded[:total_vec4] = packed

    # Numerical verification on a random 8x8 patch simulating the exact GLSL shader math!
    torch.manual_seed(42)
    test_in = torch.rand(1, 3, 8, 8)
    with torch.no_grad():
        ref_out = net(test_in)[0].permute(1, 2, 0).numpy()  # (32, 32, 3)

    # Simulate Head + 1st Trunk + PixelShuffle mapping on packed FP16 data
    buf = padded.astype(np.float32)
    x_hwc = test_in[0].permute(1, 2, 0).numpy()
    feat = np.zeros((10, 10, 16, 4), dtype=np.float32)  # 1px zero border around 8x8!
    idx = head_offset
    for g in range(4):
        bias = buf[idx:idx + 4]; idx += 4
        slope = buf[idx:idx + 4]; idx += 4
        acc = np.broadcast_to(bias, (8, 8, 4, 4)).copy()
        for ky in range(3):
            for kx in range(3):
                inp_slice = np.zeros((8, 8, 4), dtype=np.float32)
                for y in range(8):
                    for x in range(8):
                        yy, xx = y + ky - 1, x + kx - 1
                        if 0 <= yy < 8 and 0 <= xx < 8:
                            inp_slice[y, x, :3] = x_hwc[yy, xx]
                for m in range(4):
                    cols = buf[idx:idx + 4]; idx += 4  # (4_in, 4_out)
                    # GLSL mat4(col0,col1,col2,col3) * inp = sum_ic cols[ic] * inp[ic] = inp @ cols
                    acc[:, :, m, :] += inp_slice @ cols
        acc = np.maximum(acc, 0.0) + np.minimum(acc, 0.0) * slope
        feat[1:9, 1:9, g * 4:(g + 1) * 4, :] = acc

    # Verify head output against PyTorch body[0..1] (head activations span ~[-56, +62])
    with torch.no_grad():
        pt_head = net.body[1](net.body[0](test_in))[0].permute(1, 2, 0).numpy().reshape(8, 8, 16, 4)
    head_err = np.max(np.abs(feat[1:9, 1:9] - pt_head))
    assert head_err < 0.05, f"Head mismatch: {head_err}"

    # Simulate all 33 subsequent layers + PixelShuffle(4) + nearest residual!
    for layer_idx in range(33):
        nxt = np.zeros_like(feat)
        idx = conv_offsets[layer_idx]
        for g in range(4):
            bias = buf[idx:idx + 4]; idx += 4
            slope = buf[idx:idx + 4]; idx += 4
            acc = np.broadcast_to(bias, (8, 8, 4, 4)).copy()
            for ky in range(3):
                for kx in range(3):
                    for iz in range(16):
                        inp_s = feat[ky:ky + 8, kx:kx + 8, iz, :]
                        for m in range(4):
                            cols = buf[idx:idx + 4]; idx += 4
                            acc[:, :, m, :] += inp_s @ cols
            acc = np.maximum(acc, 0.0) + np.minimum(acc, 0.0) * slope
            nxt[1:9, 1:9, g * 4:(g + 1) * 4, :] = acc
        feat = nxt

    sr_sim = np.zeros((32, 32, 3), dtype=np.float32)
    for oy in range(32):
        for ox in range(32):
            lx, ly = ox >> 2, oy >> 2
            s_idx = (oy & 3) * 4 + (ox & 3)
            sr_sim[oy, ox] = np.clip(feat[1 + ly, 1 + lx, s_idx, :3] + x_hwc[ly, lx], 0.0, 1.0)

    max_rgb_err = np.max(np.abs(sr_sim - ref_out)) * 255.0
    mean_rgb_err = np.mean(np.abs(sr_sim - ref_out)) * 255.0
    assert max_rgb_err < 1.5, f"End-to-end mismatch: max={max_rgb_err}, mean={mean_rgb_err}"

    OUT_PATH.parent.mkdir(parents=True, exist_ok=True)
    OUT_PATH.write_bytes(padded.tobytes())
    print(f"Exported {OUT_PATH.name}: {OUT_PATH.stat().st_size} bytes, tex={tex_w}x{tex_h}, "
          f"total_vec4={total_vec4}, mean_err={mean_rgb_err:.4f}/255, max_err={max_rgb_err:.4f}/255")


if __name__ == "__main__":
    main()
