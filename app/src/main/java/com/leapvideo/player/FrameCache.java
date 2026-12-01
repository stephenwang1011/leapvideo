package com.leapvideo.player;

import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.util.Log;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

/**
 * Decoded video frame cache with motion-adaptive ping-pong temporal denoising for live playback
 * and an optional 2x multi-frame super-resolved texture slot while paused.
 */
final class FrameCache {
    private int copyProgram, temporalProgram;
    private final int[] textures = new int[2];
    private final int[] framebuffers = new int[2];
    private int activeIndex, width, height, maxTextureSize = 4096;
    private int srTexture, srWidth, srHeight;
    private boolean ready, hasHistory, srReady, shaderUnavailable;

    FrameCache() {
        int[] limit = new int[1];
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, limit, 0);
        if (limit[0] > 0) maxTextureSize = limit[0];
        try {
            copyProgram = FisheyeView.link(FisheyeView.VERTEX, COPY_FRAGMENT);
            temporalProgram = FisheyeView.link(FisheyeView.VERTEX, TEMPORAL_FRAGMENT);
        } catch (IllegalStateException error) {
            shaderUnavailable = true;
            Log.w("LeapVideo", "Frame cache shader unavailable; sampling OES directly", error);
        }
    }

    int maxTextureSize() { return maxTextureSize; }
    boolean ready(int w, int h) { return ready && textures[activeIndex] != 0 && width == w && height == h; }
    int rawTexture() { return ready ? textures[activeIndex] : 0; }
    int enhancedTexture() { return srReady && srTexture != 0 ? srTexture : rawTexture(); }
    int enhancedWidth(int fallback) { return srReady && srTexture != 0 ? srWidth : (ready ? width : fallback); }
    int enhancedHeight(int fallback) { return srReady && srTexture != 0 ? srHeight : (ready ? height : fallback); }
    boolean isSuperResolved() { return srReady && srTexture != 0; }

    void resetTemporal() {
        hasHistory = false;
        srReady = false;
    }

    void invalidate() {
        ready = false;
        hasHistory = false;
        srReady = false;
        releaseSr();
    }

    void clearSuperRes() { srReady = false; }

    boolean update(int oesTexture, float[] textureMatrix, int w, int h, boolean temporalDenoise, FloatBuffer vertices) {
        if (shaderUnavailable || oesTexture == 0) return false;
        srReady = false;
        if (width != w || height != h || framebuffers[0] == 0 || framebuffers[1] == 0) {
            releaseTargets();
            if (w <= 0 || h <= 0 || w > maxTextureSize || h > maxTextureSize) return false;
            GLES20.glGenTextures(2, textures, 0);
            GLES20.glGenFramebuffers(2, framebuffers, 0);
            for (int i = 0; i < 2; i++) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[i]);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffers[i]);
                GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                        GLES20.GL_TEXTURE_2D, textures[i], 0);
                if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
                    releaseTargets();
                    return false;
                }
            }
            width = w;
            height = h;
            activeIndex = 0;
            hasHistory = false;
            Log.i("LeapVideo", "Decoded frame cache " + w + "x" + h + " (temporal ping-pong)");
        }
        boolean useTemporal = temporalDenoise && hasHistory && temporalProgram != 0;
        int targetIndex = useTemporal ? (1 - activeIndex) : activeIndex;
        int prog = useTemporal ? temporalProgram : copyProgram;
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffers[targetIndex]);
        GLES20.glViewport(0, 0, w, h);
        GLES20.glUseProgram(prog);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "video"), 0);
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "textureMatrix"), 1, false, textureMatrix, 0);
        if (useTemporal) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[activeIndex]);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "history"), 1);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        }
        int position = GLES20.glGetAttribLocation(prog, "position");
        vertices.position(0);
        GLES20.glEnableVertexAttribArray(position);
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, vertices);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(position);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        activeIndex = targetIndex;
        ready = true;
        hasHistory = true;
        return true;
    }

    boolean uploadSuperRes(ByteBuffer rgba, int w, int h) {
        if (rgba == null || w <= 0 || h <= 0 || w > maxTextureSize || h > maxTextureSize) return false;
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        if (srTexture == 0) {
            int[] id = new int[1];
            GLES20.glGenTextures(1, id, 0);
            srTexture = id[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srTexture);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            srWidth = srHeight = 0;
        } else {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srTexture);
        }
        synchronized (rgba) {
            rgba.position(0);
            if (srWidth != w || srHeight != h) {
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, rgba);
                srWidth = w;
                srHeight = h;
            } else {
                GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, w, h,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, rgba);
            }
        }
        srReady = true;
        Log.i("LeapVideo", "Uploaded multi-frame super-res texture " + w + "x" + h);
        return true;
    }

    private void releaseSr() {
        if (srTexture != 0) GLES20.glDeleteTextures(1, new int[]{srTexture}, 0);
        srTexture = srWidth = srHeight = 0;
        srReady = false;
    }

    private void releaseTargets() {
        if (framebuffers[0] != 0 || framebuffers[1] != 0) GLES20.glDeleteFramebuffers(2, framebuffers, 0);
        if (textures[0] != 0 || textures[1] != 0) GLES20.glDeleteTextures(2, textures, 0);
        framebuffers[0] = framebuffers[1] = textures[0] = textures[1] = width = height = 0;
        ready = false;
        hasHistory = false;
    }

    private static final String COPY_FRAGMENT = """
        #extension GL_OES_EGL_image_external : require
        precision highp float;
        uniform samplerExternalOES video;
        uniform mat4 textureMatrix;
        varying vec2 uv;
        void main() {
            vec2 st = (textureMatrix * vec4(uv.x, uv.y, 0., 1.)).xy;
            gl_FragColor = vec4(texture2D(video, st).rgb, 1.);
        }
        """;

    // Motion-gated temporal filter: suppresses H.264 mosquito/quantization flicker in static
    // regions (diff < ~9/255) while dropping history weight to 0 on moving edges to avoid ghosting.
    private static final String TEMPORAL_FRAGMENT = """
        #extension GL_OES_EGL_image_external : require
        precision highp float;
        uniform samplerExternalOES video;
        uniform sampler2D history;
        uniform mat4 textureMatrix;
        varying vec2 uv;
        void main() {
            vec2 st = (textureMatrix * vec4(uv.x, uv.y, 0., 1.)).xy;
            vec3 curr = texture2D(video, st).rgb;
            vec3 prev = texture2D(history, vec2(uv.x, 1. - uv.y)).rgb;
            vec3 delta = abs(curr - prev);
            float diff = max(delta.r, max(delta.g, delta.b));
            float weight = .38 * (1. - smoothstep(.010, .036, diff));
            gl_FragColor = vec4(mix(curr, prev, weight), 1.);
        }
        """;
}
