package com.leapvideo.player;

import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.media.*;
import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/**
 * Paused-frame multi-frame sub-pixel super-resolution & H.264 deblocking fusion.
 * Decodes up to 5 consecutive YUV420 frames around the paused timestamp in one pass,
 * estimates 1/4-pixel block motion per camera tile, fuses genuine sub-pixel samples onto
 * a 2x grid (3840x3072 for 1920x1536 input) with photometric outlier rejection, and runs
 * one Iterative Back-Projection (IBP) deconvolution pass without hallucinating fake text.
 */
final class MultiFrameEnhancer {
    record Result(ByteBuffer rgba, int width, int height, int framesUsed, long elapsedMs) {}

    private static final int[][] CR_LUT = {
        {  0, 128,   0,   0},
        {-11, 114,  30,  -5},
        { -8,  72,  72,  -8},
        { -5,  30, 114, -11}
    };

    private final ExecutorService workers;
    private final int parallelism;
    private ByteBuffer reusableRgba;
    private int reusableCap;

    MultiFrameEnhancer() {
        parallelism = Math.max(2, Math.min(6, Runtime.getRuntime().availableProcessors()));
        workers = Executors.newFixedThreadPool(parallelism, r -> {
            Thread t = new Thread(r, "leap-mfsr");
            t.setPriority(Thread.NORM_PRIORITY - 1);
            t.setDaemon(true);
            return t;
        });
    }

    void shutdown() { workers.shutdownNow(); }

    private static final class YuvFrame {
        long ptsUs;
        final byte[] y, u, v;
        YuvFrame(int w, int h) {
            y = new byte[w * h];
            u = new byte[(w / 2) * (h / 2)];
            v = new byte[(w / 2) * (h / 2)];
        }
    }

    private record DecodedBatch(List<YuvFrame> frames, int refIndex, int width, int height,
                                boolean fullRange, boolean bt601) {}

    Result enhance(File source, long targetUs, int maxTexSize, BooleanSupplier cancelled) throws Exception {
        long t0 = SystemClock.elapsedRealtime();
        DecodedBatch batch = decodeWindow(source, targetUs, cancelled);
        if (batch == null || batch.frames.isEmpty() || cancelled.getAsBoolean()) return null;
        int w = batch.width, h = batch.height;
        int scale = (w * 2 <= maxTexSize && h * 2 <= maxTexSize) ? 2 : 1;
        int outW = w * scale, outH = h * scale;

        // Step 1: ITU-T H.264 style weak deblocking on 8x8 flat block seams per camera tile.
        List<Callable<Void>> deblockTasks = new ArrayList<>();
        for (YuvFrame f : batch.frames) {
            for (int tile = 0; tile < 4; tile++) {
                final int tl = tile;
                deblockTasks.add(() -> {
                    if (!cancelled.getAsBoolean()) deblockTile(f.y, w, h, tl);
                    return null;
                });
            }
        }
        runAll(deblockTasks);
        if (cancelled.getAsBoolean()) return null;

        YuvFrame ref = batch.frames.get(batch.refIndex);
        List<YuvFrame> neighbors = new ArrayList<>(4);
        for (int delta = 1; delta <= batch.frames.size() && neighbors.size() < 4; delta++) {
            int left = batch.refIndex - delta, right = batch.refIndex + delta;
            if (left >= 0) neighbors.add(batch.frames.get(left));
            if (right < batch.frames.size() && neighbors.size() < 4) neighbors.add(batch.frames.get(right));
        }

        int tw = w / 2, th = h / 2;
        int bw = Math.max(1, tw / 8), bh = Math.max(1, th / 8);
        int nCount = neighbors.size();
        short[][][] mvX = new short[4][nCount][bw * bh];
        short[][][] mvY = new short[4][nCount][bw * bh];

        // Step 2: 1/4-pixel diamond block motion estimation + 3x3 vector median regularization.
        List<Callable<Void>> meTasks = new ArrayList<>();
        for (int tile = 0; tile < 4; tile++) {
            for (int ni = 0; ni < nCount; ni++) {
                final int tl = tile, idx = ni;
                meTasks.add(() -> {
                    if (!cancelled.getAsBoolean()) {
                        estimateTileMotion(ref.y, neighbors.get(idx).y, w, tw, th, tl, bw, bh,
                                mvX[tl][idx], mvY[tl][idx], cancelled);
                    }
                    return null;
                });
            }
        }
        runAll(meTasks);
        if (cancelled.getAsBoolean()) return null;

        // Step 3: Sub-pixel multi-frame luminance & chroma fusion onto the 2x (or 1x) grid.
        byte[] fusedY = new byte[outW * outH];
        byte[] fusedU = new byte[w * h / 4 * scale * scale];
        byte[] fusedV = new byte[w * h / 4 * scale * scale];
        int outTw = tw * scale, outTh = th * scale;
        List<Callable<Void>> fuseTasks = new ArrayList<>();
        for (int tile = 0; tile < 4; tile++) {
            final int tl = tile;
            int strips = Math.max(2, parallelism);
            for (int s = 0; s < strips; s++) {
                final int yStart = s * outTh / strips;
                final int yEnd = (s + 1) * outTh / strips;
                fuseTasks.add(() -> {
                    if (!cancelled.getAsBoolean()) {
                        fuseTileStrip(ref, neighbors, mvX[tl], mvY[tl], w, h, tw, th, bw, bh,
                                scale, outW, outTw, outTh, tl, yStart, yEnd, fusedY, fusedU, fusedV, cancelled);
                    }
                    return null;
                });
            }
        }
        runAll(fuseTasks);
        if (cancelled.getAsBoolean()) return null;

        // Step 4: 1-pass Iterative Back-Projection (IBP) deconvolution + RGBA conversion.
        int neededBytes = outW * outH * 4;
        if (reusableRgba == null || reusableCap < neededBytes) {
            reusableRgba = ByteBuffer.allocateDirect(neededBytes);
            reusableCap = neededBytes;
        }
        ByteBuffer outRgba = reusableRgba;
        List<Callable<Void>> packTasks = new ArrayList<>();
        for (int tile = 0; tile < 4; tile++) {
            final int tl = tile;
            int strips = Math.max(2, parallelism);
            for (int s = 0; s < strips; s++) {
                final int yStart = s * outTh / strips;
                final int yEnd = (s + 1) * outTh / strips;
                packTasks.add(() -> {
                    if (!cancelled.getAsBoolean()) {
                        ibpAndPackStrip(fusedY, fusedU, fusedV, outW, outTw, outTh, tl,
                                yStart, yEnd, batch.fullRange, batch.bt601, outRgba, cancelled);
                    }
                    return null;
                });
            }
        }
        runAll(packTasks);
        if (cancelled.getAsBoolean()) return null;
        long elapsed = SystemClock.elapsedRealtime() - t0;
        Log.i("LeapVideo", "Multi-frame SR " + outW + "x" + outH + " (" + (1 + nCount) + " frames) in " + elapsed + "ms");
        return new Result(outRgba, outW, outH, 1 + nCount, elapsed);
    }

    private void runAll(List<Callable<Void>> tasks) throws InterruptedException, ExecutionException {
        List<Future<Void>> futures = workers.invokeAll(tasks);
        for (Future<Void> f : futures) f.get();
    }

    private static DecodedBatch decodeWindow(File source, long targetUs, BooleanSupplier cancelled) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            extractor.setDataSource(source.getAbsolutePath());
            MediaFormat format = null;
            String mime = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("video/")) {
                    if (f.containsKey(MediaFormat.KEY_ROTATION) && f.getInteger(MediaFormat.KEY_ROTATION) != 0) return null;
                    if (f.containsKey(MediaFormat.KEY_COLOR_TRANSFER) && f.getInteger(MediaFormat.KEY_COLOR_TRANSFER) >= 6) return null;
                    format = f;
                    mime = m;
                    extractor.selectTrack(i);
                    break;
                }
            }
            if (format == null || mime == null) return null;
            int w = format.getInteger(MediaFormat.KEY_WIDTH), h = format.getInteger(MediaFormat.KEY_HEIGHT);
            if (w < 64 || h < 64 || (w & 3) != 0 || (h & 3) != 0) return null;
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();

            long seekStartUs = Math.max(0L, targetUs - 130_000L);
            extractor.seekTo(seekStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);

            YuvFrame[] ring = new YuvFrame[7];
            int ringWrite = 0, ringCount = 0, afterTarget = 0;
            boolean inputDone = false, outputDone = false;
            boolean fullRange = false, bt601 = h < 720;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

            while (!outputDone && !cancelled.getAsBoolean()) {
                if (!inputDone) {
                    int inIdx = codec.dequeueInputBuffer(4000);
                    if (inIdx >= 0) {
                        ByteBuffer buf = codec.getInputBuffer(inIdx);
                        int sampleSize = buf != null ? extractor.readSampleData(buf, 0) : -1;
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            long pts = extractor.getSampleTime();
                            codec.queueInputBuffer(inIdx, 0, sampleSize, Math.max(0L, pts), 0);
                            extractor.advance();
                        }
                    }
                }
                int outIdx = codec.dequeueOutputBuffer(info, 4000);
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_COLOR_RANGE))
                        fullRange = of.getInteger(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL;
                    if (of.containsKey(MediaFormat.KEY_COLOR_STANDARD)) {
                        int std = of.getInteger(MediaFormat.KEY_COLOR_STANDARD);
                        bt601 = std == MediaFormat.COLOR_STANDARD_BT601_PAL || std == MediaFormat.COLOR_STANDARD_BT601_NTSC;
                    }
                } else if (outIdx >= 0) {
                    boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    long pts = info.presentationTimeUs;
                    boolean keep = info.size > 0 && pts >= Math.max(0L, targetUs - 220_000L);
                    if (keep) {
                        Image img = codec.getOutputImage(outIdx);
                        if (img != null) {
                            try (img) {
                                if (img.getFormat() == ImageFormat.YUV_420_888) {
                                    YuvFrame slot = ring[ringWrite];
                                    if (slot == null) slot = ring[ringWrite] = new YuvFrame(w, h);
                                    copyImageToYuv(img, slot, w, h);
                                    slot.ptsUs = pts;
                                    ringWrite = (ringWrite + 1) % ring.length;
                                    if (ringCount < ring.length) ringCount++;
                                    if (pts > targetUs + 5_000L) afterTarget++;
                                }
                            }
                        } else {
                            codec.releaseOutputBuffer(outIdx, false);
                        }
                    } else {
                        codec.releaseOutputBuffer(outIdx, false);
                    }
                    if (eos || afterTarget >= 2) outputDone = true;
                }
            }
            if (ringCount == 0 || cancelled.getAsBoolean()) return null;
            List<YuvFrame> ordered = new ArrayList<>(ringCount);
            int start = ringCount == ring.length ? ringWrite : 0;
            for (int i = 0; i < ringCount; i++) ordered.add(ring[(start + i) % ring.length]);
            ordered.sort(Comparator.comparingLong(f -> f.ptsUs));
            int bestIdx = 0;
            long bestDiff = Long.MAX_VALUE;
            for (int i = 0; i < ordered.size(); i++) {
                long d = Math.abs(ordered.get(i).ptsUs - targetUs);
                if (d < bestDiff) { bestDiff = d; bestIdx = i; }
            }
            return new DecodedBatch(ordered, bestIdx, w, h, fullRange, bt601);
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Exception ignored) { }
                try { codec.release(); } catch (Exception ignored) { }
            }
            extractor.release();
        }
    }

    private static void copyImageToYuv(Image img, YuvFrame dst, int w, int h) {
        Rect crop = img.getCropRect();
        int ox = crop != null ? crop.left : 0, oy = crop != null ? crop.top : 0;
        Image.Plane[] planes = img.getPlanes();
        copyPlane(planes[0], ox, oy, w, h, dst.y);
        copyPlane(planes[1], ox / 2, oy / 2, w / 2, h / 2, dst.u);
        copyPlane(planes[2], ox / 2, oy / 2, w / 2, h / 2, dst.v);
    }

    private static void copyPlane(Image.Plane plane, int ox, int oy, int w, int h, byte[] out) {
        ByteBuffer buf = plane.getBuffer();
        int rowStride = plane.getRowStride(), pixelStride = plane.getPixelStride();
        if (pixelStride == 1) {
            for (int y = 0; y < h; y++) {
                buf.position((oy + y) * rowStride + ox);
                buf.get(out, y * w, w);
            }
        } else {
            byte[] row = new byte[(w - 1) * pixelStride + 1];
            for (int y = 0; y < h; y++) {
                buf.position((oy + y) * rowStride + ox * pixelStride);
                buf.get(row, 0, row.length);
                int dstOff = y * w;
                for (int x = 0; x < w; x++) out[dstOff + x] = row[x * pixelStride];
            }
        }
    }

    private static void deblockTile(byte[] yPlane, int stride, int fullH, int tile) {
        int tw = stride / 2, th = fullH / 2;
        int x0 = (tile & 1) * tw, y0 = (tile >> 1) * th;
        for (int ly = 0; ly < th; ly++) {
            int row = (y0 + ly) * stride + x0;
            for (int lx = 8; lx < tw; lx += 8) {
                int i = row + lx;
                int p1 = yPlane[i - 2] & 255, p0 = yPlane[i - 1] & 255;
                int q0 = yPlane[i] & 255, q1 = yPlane[i + 1] & 255;
                if (Math.abs(p0 - q0) < 20 && Math.abs(p1 - p0) < 7 && Math.abs(q1 - q0) < 7) {
                    int delta = clamp(((q0 - p0) * 3 + (p1 - q1) + 4) >> 3, -6, 6);
                    yPlane[i - 1] = (byte) clamp(p0 + delta, 0, 255);
                    yPlane[i] = (byte) clamp(q0 - delta, 0, 255);
                }
            }
        }
        for (int ly = 8; ly < th; ly += 8) {
            int row = (y0 + ly) * stride + x0;
            for (int lx = 0; lx < tw; lx++) {
                int i = row + lx;
                int p1 = yPlane[i - 2 * stride] & 255, p0 = yPlane[i - stride] & 255;
                int q0 = yPlane[i] & 255, q1 = yPlane[i + stride] & 255;
                if (Math.abs(p0 - q0) < 20 && Math.abs(p1 - p0) < 7 && Math.abs(q1 - q0) < 7) {
                    int delta = clamp(((q0 - p0) * 3 + (p1 - q1) + 4) >> 3, -6, 6);
                    yPlane[i - stride] = (byte) clamp(p0 + delta, 0, 255);
                    yPlane[i] = (byte) clamp(q0 - delta, 0, 255);
                }
            }
        }
    }

    private static void estimateTileMotion(byte[] refY, byte[] nbY, int stride, int tw, int th, int tile,
                                           int bw, int bh, short[] outVx, short[] outVy, BooleanSupplier cancelled) {
        int tx0 = (tile & 1) * tw, ty0 = (tile >> 1) * th;
        short[] rawX = new short[bw * bh], rawY = new short[bw * bh];
        final int maxRange = 14;
        for (int by = 0; by < bh; by++) {
            if ((by & 7) == 0 && cancelled.getAsBoolean()) return;
            int py = by * 8;
            for (int bx = 0; bx < bw; bx++) {
                int px = bx * 8;
                int bestDx = 0, bestDy = 0;
                int bestSad = blockSad(refY, nbY, stride, tx0, ty0, px, py, 0, 0);
                if (bestSad > 72) {
                    for (int step = 8; step >= 1; step >>= 1) {
                        boolean improved = true;
                        while (improved) {
                            improved = false;
                            int cx = bestDx, cy = bestDy;
                            int[][] dirs = {{cx - step, cy}, {cx + step, cy}, {cx, cy - step}, {cx, cy + step}};
                            for (int[] d : dirs) {
                                int nx = d[0], ny = d[1];
                                if (nx < -maxRange || nx > maxRange || ny < -maxRange || ny > maxRange) continue;
                                if (px + nx < 0 || px + nx + 8 > tw || py + ny < 0 || py + ny + 8 > th) continue;
                                int s = blockSad(refY, nbY, stride, tx0, ty0, px, py, nx, ny);
                                if (s < bestSad) {
                                    bestSad = s; bestDx = nx; bestDy = ny; improved = step == 1 ? false : true;
                                }
                            }
                            if (step > 1) break;
                        }
                    }
                }
                int subX = 0, subY = 0;
                if (px + bestDx - 1 >= 0 && px + bestDx + 9 <= tw) {
                    int sL = blockSad(refY, nbY, stride, tx0, ty0, px, py, bestDx - 1, bestDy);
                    int sR = blockSad(refY, nbY, stride, tx0, ty0, px, py, bestDx + 1, bestDy);
                    int denom = sL + sR - 2 * bestSad;
                    if (denom > 4) subX = clamp((2 * (sL - sR) + (denom >> 1)) / denom, -2, 2);
                }
                if (py + bestDy - 1 >= 0 && py + bestDy + 9 <= th) {
                    int sU = blockSad(refY, nbY, stride, tx0, ty0, px, py, bestDx, bestDy - 1);
                    int sD = blockSad(refY, nbY, stride, tx0, ty0, px, py, bestDx, bestDy + 1);
                    int denom = sU + sD - 2 * bestSad;
                    if (denom > 4) subY = clamp((2 * (sU - sD) + (denom >> 1)) / denom, -2, 2);
                }
                int idx = by * bw + bx;
                rawX[idx] = (short) (bestDx * 4 + subX);
                rawY[idx] = (short) (bestDy * 4 + subY);
            }
        }
        int[] win = new int[9];
        for (int by = 0; by < bh; by++) {
            for (int bx = 0; bx < bw; bx++) {
                int n = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = clamp(by + dy, 0, bh - 1);
                    for (int dx = -1; dx <= 1; dx++) win[n++] = rawX[yy * bw + clamp(bx + dx, 0, bw - 1)];
                }
                Arrays.sort(win);
                outVx[by * bw + bx] = (short) win[4];
                n = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = clamp(by + dy, 0, bh - 1);
                    for (int dx = -1; dx <= 1; dx++) win[n++] = rawY[yy * bw + clamp(bx + dx, 0, bw - 1)];
                }
                Arrays.sort(win);
                outVy[by * bw + bx] = (short) win[4];
            }
        }
    }

    private static int blockSad(byte[] ref, byte[] nb, int stride, int tx0, int ty0, int px, int py, int dx, int dy) {
        int sum = 0;
        int rBase = (ty0 + py) * stride + tx0 + px;
        int nBase = (ty0 + py + dy) * stride + tx0 + px + dx;
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x += 2) {
                sum += Math.abs((ref[rBase + x] & 255) - (nb[nBase + x] & 255));
                sum += Math.abs((ref[rBase + x + 1] & 255) - (nb[nBase + x + 1] & 255));
            }
            rBase += stride;
            nBase += stride;
        }
        return sum;
    }

    private static void fuseTileStrip(YuvFrame ref, List<YuvFrame> neighbors, short[][] mvX, short[][] mvY,
                                      int w, int h, int tw, int th, int bw, int bh, int scale,
                                      int outW, int outTw, int outTh, int tile, int yStart, int yEnd,
                                      byte[] fusedY, byte[] fusedU, byte[] fusedV, BooleanSupplier cancelled) {
        int tx0 = (tile & 1) * tw, ty0 = (tile >> 1) * th;
        int outTx0 = (tile & 1) * outTw, outTy0 = (tile >> 1) * outTh;
        int cw = w / 2, ctw = tw / 2, cth = th / 2;
        int outCw = outW / 2, outCtw = outTw / 2, outCth = outTh / 2;
        int nCount = neighbors.size();
        int maxQx = (tw - 1) * 4, maxQy = (th - 1) * 4;

        for (int oy = yStart; oy < yEnd; oy++) {
            if ((oy & 15) == 0 && cancelled.getAsBoolean()) return;
            int ry4 = scale == 2 ? clamp(2 * oy - 1, 0, maxQy) : oy * 4;
            int sy0 = clamp(ry4 >> 2, 0, th - 1);
            int bfY = clamp(((ry4 >> 2) - 4), 0, (bh - 1) * 8);
            int by0 = Math.min(bfY >> 3, bh - 1), by1 = Math.min(by0 + 1, bh - 1), wy = bfY & 7;
            int outRow = (outTy0 + oy) * outW + outTx0;

            for (int ox = 0; ox < outTw; ox++) {
                int rx4 = scale == 2 ? clamp(2 * ox - 1, 0, maxQx) : ox * 4;
                int sx0 = clamp(rx4 >> 2, 0, tw - 1);
                int refVal = sampleCubicQ4(ref.y, w, tx0, ty0, tw, th, rx4, ry4);

                int cIdx = (ty0 + sy0) * w + tx0 + sx0;
                int c0 = ref.y[cIdx] & 255;
                int cL = ref.y[ty0 * w + tx0 + Math.max(0, sx0 - 1) + sy0 * w] & 255;
                int cR = ref.y[ty0 * w + tx0 + Math.min(tw - 1, sx0 + 1) + sy0 * w] & 255;
                int cU = ref.y[(ty0 + Math.max(0, sy0 - 1)) * w + tx0 + sx0] & 255;
                int cD = ref.y[(ty0 + Math.min(th - 1, sy0 + 1)) * w + tx0 + sx0] & 255;
                int minN = Math.min(c0, Math.min(Math.min(cL, cR), Math.min(cU, cD)));
                int maxN = Math.max(c0, Math.max(Math.max(cL, cR), Math.max(cU, cD)));
                int grad = maxN - minN;
                int refMean = (c0 * 4 + cL + cR + cU + cD + 4) >> 3;
                int tol = 9 + ((grad * 3) >> 3);

                int sumY = refVal * 256, sumW = 256;
                int bfX = clamp(((rx4 >> 2) - 4), 0, (bw - 1) * 8);
                int bx0 = Math.min(bfX >> 3, bw - 1), bx1 = Math.min(bx0 + 1, bw - 1), wx = bfX & 7;

                for (int ni = 0; ni < nCount; ni++) {
                    short[] vxArr = mvX[ni], vyArr = mvY[ni];
                    int mvx = bilerpBlock(vxArr, bw, bx0, bx1, by0, by1, wx, wy);
                    int mvy = bilerpBlock(vyArr, bw, bx0, bx1, by0, by1, wx, wy);
                    int mx4 = rx4 + mvx, my4 = ry4 + mvy;
                    if (mx4 < 0 || mx4 > maxQx || my4 < 0 || my4 > maxQy) continue;
                    byte[] nyPlane = neighbors.get(ni).y;
                    int nbVal = sampleCubicQ4(nyPlane, w, tx0, ty0, tw, th, mx4, my4);
                    int nsx = clamp((mx4 + 2) >> 2, 0, tw - 1), nsy = clamp((my4 + 2) >> 2, 0, th - 1);
                    int n0 = nyPlane[(ty0 + nsy) * w + tx0 + nsx] & 255;
                    int nL = nyPlane[(ty0 + nsy) * w + tx0 + Math.max(0, nsx - 1)] & 255;
                    int nR = nyPlane[(ty0 + nsy) * w + tx0 + Math.min(tw - 1, nsx + 1)] & 255;
                    int nU = nyPlane[(ty0 + Math.max(0, nsy - 1)) * w + tx0 + nsx] & 255;
                    int nD = nyPlane[(ty0 + Math.min(th - 1, nsy + 1)) * w + tx0 + nsx] & 255;
                    int nbMean = (n0 * 4 + nL + nR + nU + nD + 4) >> 3;
                    int diff = Math.abs(nbMean - refMean) + (Math.abs(nbVal - refVal) >> 1);
                    if (diff < tol) {
                        int rem = tol - diff;
                        int photW = (rem * 16 / tol);
                        photW *= photW; // 0..256
                        // Sub-pixel phase bonus when neighbor's integer texel lands near this 2x sample.
                        int pxRem = mx4 & 3, pyRem = my4 & 3;
                        int dist = Math.min(pxRem, 4 - pxRem) + Math.min(pyRem, 4 - pyRem); // 0..4
                        int phaseMul = 300 - dist * 28; // 300 when exact integer texel, 188 at half-texel
                        int wgt = (photW * phaseMul) >> 8;
                        sumY += nbVal * wgt;
                        sumW += wgt;
                    }
                }
                fusedY[outRow + ox] = (byte) clamp((sumY + (sumW >> 1)) / sumW, 0, 255);
            }

            if ((oy & 1) == 0) {
                int coy = oy >> 1;
                int cry4 = scale == 2 ? clamp(2 * coy - 1, 0, (cth - 1) * 4) : coy * 4;
                int outCRow = ((tile >> 1) * outCth + coy) * outCw + (tile & 1) * outCtw;
                int ctx0 = (tile & 1) * ctw, cty0 = (tile >> 1) * cth;
                for (int cox = 0; cox < outCtw; cox++) {
                    int crx4 = scale == 2 ? clamp(2 * cox - 1, 0, (ctw - 1) * 4) : cox * 4;
                    int uRef = sampleBilinearQ4(ref.u, cw, ctx0, cty0, ctw, cth, crx4, cry4);
                    int vRef = sampleBilinearQ4(ref.v, cw, ctx0, cty0, cth == 0 ? 1 : ctw, cth, crx4, cry4);
                    int sumU = uRef * 4, sumV = vRef * 4, cwSum = 4;
                    int bIdx = Math.min(cry4 >> 4, bh - 1) * bw + Math.min(crx4 >> 4, bw - 1);
                    for (int ni = 0; ni < nCount; ni++) {
                        int cmx4 = crx4 + (mvX[ni][bIdx] >> 1), cmy4 = cry4 + (mvY[ni][bIdx] >> 1);
                        if (cmx4 < 0 || cmx4 > (ctw - 1) * 4 || cmy4 < 0 || cmy4 > (cth - 1) * 4) continue;
                        YuvFrame nf = neighbors.get(ni);
                        int nu = sampleBilinearQ4(nf.u, cw, ctx0, cty0, ctw, cth, cmx4, cmy4);
                        int nv = sampleBilinearQ4(nf.v, cw, ctx0, cty0, ctw, cth, cmx4, cmy4);
                        if (Math.abs(nu - uRef) + Math.abs(nv - vRef) < 16) {
                            sumU += nu * 2; sumV += nv * 2; cwSum += 2;
                        }
                    }
                    fusedU[outCRow + cox] = (byte) ((sumU + (cwSum >> 1)) / cwSum);
                    fusedV[outCRow + cox] = (byte) ((sumV + (cwSum >> 1)) / cwSum);
                }
            }
        }
    }

    private static void ibpAndPackStrip(byte[] fusedY, byte[] fusedU, byte[] fusedV,
                                        int outW, int outTw, int outTh, int tile, int yStart, int yEnd,
                                        boolean fullRange, boolean bt601, ByteBuffer outRgba, BooleanSupplier cancelled) {
        int outTx0 = (tile & 1) * outTw, outTy0 = (tile >> 1) * outTh;
        int outCw = outW / 2, outCtw = outTw / 2, outCth = outTh / 2;
        int cTx0 = (tile & 1) * outCtw, cTy0 = (tile >> 1) * outCth;
        byte[] rowRgba = new byte[outTw * 4];

        for (int oy = yStart; oy < yEnd; oy++) {
            if ((oy & 15) == 0 && cancelled.getAsBoolean()) return;
            int yM2 = outTy0 + Math.max(0, oy - 2), yM1 = outTy0 + Math.max(0, oy - 1);
            int y0 = outTy0 + oy;
            int yP1 = outTy0 + Math.min(outTh - 1, oy + 1), yP2 = outTy0 + Math.min(outTh - 1, oy + 2);
            int cRow = (cTy0 + (oy >> 1)) * outCw + cTx0;

            for (int ox = 0; ox < outTw; ox++) {
                int xM2 = outTx0 + Math.max(0, ox - 2), xM1 = outTx0 + Math.max(0, ox - 1);
                int x0 = outTx0 + ox;
                int xP1 = outTx0 + Math.min(outTw - 1, ox + 1), xP2 = outTx0 + Math.min(outTw - 1, ox + 2);

                int c = fusedY[y0 * outW + x0] & 255;
                int nU = fusedY[yM1 * outW + x0] & 255, nD = fusedY[yP1 * outW + x0] & 255;
                int nL = fusedY[y0 * outW + xM1] & 255, nR = fusedY[y0 * outW + xP1] & 255;
                int fU = fusedY[yM2 * outW + x0] & 255, fD = fusedY[yP2 * outW + x0] & 255;
                int fL = fusedY[y0 * outW + xM2] & 255, fR = fusedY[y0 * outW + xP2] & 255;
                int d0 = fusedY[yM1 * outW + xM1] & 255, d1 = fusedY[yM1 * outW + xP1] & 255;
                int d2 = fusedY[yP1 * outW + xM1] & 255, d3 = fusedY[yP1 * outW + xP1] & 255;

                // Approximate 5x5 PSF blur & 1-step IBP residual back-projection with anti-halo bounds.
                int blur = (c * 12 + (nU + nD + nL + nR) * 6 + (d0 + d1 + d2 + d3) * 3 + (fU + fD + fL + fR) * 2 + 28) / 56;
                int min1 = Math.min(c, Math.min(Math.min(nU, nD), Math.min(nL, nR)));
                int max1 = Math.max(c, Math.max(Math.max(nU, nD), Math.max(nL, nR)));
                int range = max1 - min1;
                int head = range < 4 ? 0 : Math.min(10, 2 + (range < 64 ? range >> 3 : 8 - Math.min(6, (range - 64) >> 5)));
                int err = range < 3 ? 0 : ((c - blur) * 11) >> 3;
                int yVal = clamp(c + err, Math.max(0, min1 - head), Math.min(255, max1 + head));

                int uVal = (fusedU[cRow + (ox >> 1)] & 255) - 128;
                int vVal = (fusedV[cRow + (ox >> 1)] & 255) - 128;
                int r, g, b;
                if (fullRange) {
                    int yScaled = yVal * 1024;
                    if (bt601) {
                        r = (yScaled + 1436 * vVal + 512) >> 10;
                        g = (yScaled - 352 * uVal - 731 * vVal + 512) >> 10;
                        b = (yScaled + 1815 * uVal + 512) >> 10;
                    } else {
                        r = (yScaled + 1613 * vVal + 512) >> 10;
                        g = (yScaled - 192 * uVal - 479 * vVal + 512) >> 10;
                        b = (yScaled + 1900 * uVal + 512) >> 10;
                    }
                } else {
                    int yScaled = Math.max(0, yVal - 16) * 1192;
                    if (bt601) {
                        r = (yScaled + 1634 * vVal + 512) >> 10;
                        g = (yScaled - 401 * uVal - 832 * vVal + 512) >> 10;
                        b = (yScaled + 2066 * uVal + 512) >> 10;
                    } else {
                        r = (yScaled + 1836 * vVal + 512) >> 10;
                        g = (yScaled - 218 * uVal - 546 * vVal + 512) >> 10;
                        b = (yScaled + 2163 * uVal + 512) >> 10;
                    }
                }
                int pOff = ox * 4;
                rowRgba[pOff] = (byte) clamp(r, 0, 255);
                rowRgba[pOff + 1] = (byte) clamp(g, 0, 255);
                rowRgba[pOff + 2] = (byte) clamp(b, 0, 255);
                rowRgba[pOff + 3] = (byte) 255;
            }
            int dstByteOffset = (y0 * outW + outTx0) * 4;
            synchronized (outRgba) {
                outRgba.position(dstByteOffset);
                outRgba.put(rowRgba, 0, rowRgba.length);
            }
        }
    }

    private static int bilerpBlock(short[] grid, int bw, int bx0, int bx1, int by0, int by1, int wx, int wy) {
        int v00 = grid[by0 * bw + bx0], v10 = grid[by0 * bw + bx1];
        int v01 = grid[by1 * bw + bx0], v11 = grid[by1 * bw + bx1];
        int top = v00 * (8 - wx) + v10 * wx;
        int bot = v01 * (8 - wx) + v11 * wx;
        return (top * (8 - wy) + bot * wy + 32) >> 6;
    }

    private static int sampleCubicQ4(byte[] plane, int stride, int tx0, int ty0, int tw, int th, int qx, int qy) {
        int ix = qx >> 2, iy = qy >> 2;
        int fx = qx & 3, fy = qy & 3;
        if (fx == 0 && fy == 0) return plane[(ty0 + clamp(iy, 0, th - 1)) * stride + tx0 + clamp(ix, 0, tw - 1)] & 255;
        int[] wx = CR_LUT[fx], wy = CR_LUT[fy];
        int x0 = tx0 + clamp(ix - 1, 0, tw - 1), x1 = tx0 + clamp(ix, 0, tw - 1);
        int x2 = tx0 + clamp(ix + 1, 0, tw - 1), x3 = tx0 + clamp(ix + 2, 0, tw - 1);
        int sum = 0;
        for (int k = 0; k < 4; k++) {
            int wyK = wy[k];
            if (wyK == 0) continue;
            int r = (ty0 + clamp(iy - 1 + k, 0, th - 1)) * stride;
            int rowVal = (plane[r + x0] & 255) * wx[0] + (plane[r + x1] & 255) * wx[1]
                       + (plane[r + x2] & 255) * wx[2] + (plane[r + x3] & 255) * wx[3];
            sum += rowVal * wyK;
        }
        return clamp((sum + 8192) >> 14, 0, 255);
    }

    private static int sampleBilinearQ4(byte[] plane, int stride, int tx0, int ty0, int tw, int th, int qx, int qy) {
        int ix = qx >> 2, iy = qy >> 2;
        int fx = qx & 3, fy = qy & 3;
        int x0 = tx0 + clamp(ix, 0, tw - 1), x1 = tx0 + clamp(ix + 1, 0, tw - 1);
        int r0 = (ty0 + clamp(iy, 0, th - 1)) * stride;
        int r1 = (ty0 + clamp(iy + 1, 0, th - 1)) * stride;
        int top = (plane[r0 + x0] & 255) * (4 - fx) + (plane[r0 + x1] & 255) * fx;
        int bot = (plane[r1 + x0] & 255) * (4 - fx) + (plane[r1 + x1] & 255) * fx;
        return (top * (4 - fy) + bot * fy + 8) >> 4;
    }

    private static int clamp(int v, int min, int max) { return Math.max(min, Math.min(max, v)); }
}
