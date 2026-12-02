package com.leapvideo.player;

import android.opengl.GLES20;
import android.util.Log;
import java.nio.FloatBuffer;

/**
 * Strictly bounded screen-space edge-tightening pass for magnified views:
 * 1) 1px adapted AMD FSR 1 RCAS clamped inside the immediate local RGB range (zero overshoot),
 * 2) Magnification-matched mid-scale DoG clamped strictly inside the 1px luminance envelope
 *    [low1, high1] to tighten soft magnified ramps without white/dark halos,
 * 3) Optional monotonic S-curve tone clarity without wide-radius haloing.
 */
final class DetailPass {
    private int program, texture, framebuffer, width, height, loggedWidth, loggedHeight;
    private boolean unavailable;

    DetailPass() {
        try { program = FisheyeView.link(FisheyeView.VERTEX, FRAGMENT); }
        catch (IllegalStateException error) {
            unavailable = true;
            Log.w("LeapVideo", "Screen detail shader unavailable; retaining source-space detail", error);
        }
    }

    boolean begin(int w, int h) {
        if (unavailable) return false;
        if (width != w || height != h || framebuffer == 0) {
            releaseTarget();
            int[] limit = new int[1];
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, limit, 0);
            if (w <= 0 || h <= 0 || w > limit[0] || h > limit[0]) return disable();
            int[] id = new int[1];
            GLES20.glGenTextures(1, id, 0); texture = id[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
            GLES20.glGenFramebuffers(1, id, 0); framebuffer = id[0];
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer);
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                    GLES20.GL_TEXTURE_2D, texture, 0);
            if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE)
                return disable();
            width = w; height = h;
            if (loggedWidth != w || loggedHeight != h) {
                loggedWidth = w; loggedHeight = h;
                Log.i("LeapVideo", "Screen detail target " + w + "x" + h);
            }
        } else GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer);
        GLES20.glViewport(0, 0, w, h);
        return true;
    }

    void finish(int x, int y, int w, int h, float magnification, float strength, float clarity, FloatBuffer vertices) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(x, y, w, h);
        GLES20.glUseProgram(program);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "image"), 0);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "pixel"), 1f / width, 1f / height);
        float midRadius = FisheyeView.clamp(magnification * .72f, 1.15f, 2.75f);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "midRadius"), midRadius);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "strength"), strength);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "clarity"), clarity);
        int position = GLES20.glGetAttribLocation(program, "position");
        vertices.position(0);
        GLES20.glEnableVertexAttribArray(position);
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, vertices);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(position);
    }

    private boolean disable() {
        unavailable = true;
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        releaseTarget();
        Log.w("LeapVideo", "Screen detail target unavailable; retaining source-space detail");
        return false;
    }

    private void releaseTarget() {
        if (framebuffer != 0) GLES20.glDeleteFramebuffers(1, new int[]{framebuffer}, 0);
        if (texture != 0) GLES20.glDeleteTextures(1, new int[]{texture}, 0);
        framebuffer = texture = width = height = 0;
    }

    // RCAS adapted from AMD FidelityFX FSR 1 (MIT, assets/licenses/AMD-FSR1.txt).
    // Strict local min/max clamping prevents overshoot halos while tightening magnified edges.
    private static final String FRAGMENT = """
        precision highp float;
        uniform sampler2D image;
        uniform vec2 pixel;
        uniform float midRadius, strength, clarity;
        varying vec2 uv;
        float luma2(vec3 c) { return c.b * .5 + (c.r * .5 + c.g); }
        float bt709(vec3 c) { return dot(c, vec3(.2126, .7152, .0722)); }
        void main() {
            vec2 p = vec2(uv.x, 1. - uv.y);
            vec3 cE = texture2D(image, p).rgb;
            vec3 outColor = cE;
            if (strength > 0.) {
                vec3 cB = texture2D(image, p - vec2(0., pixel.y)).rgb;
                vec3 cD = texture2D(image, p - vec2(pixel.x, 0.)).rgb;
                vec3 cF = texture2D(image, p + vec2(pixel.x, 0.)).rgb;
                vec3 cH = texture2D(image, p + vec2(0., pixel.y)).rgb;
                float bY = bt709(cB), dY = bt709(cD), eY = bt709(cE), fY = bt709(cF), hY = bt709(cH);
                float low1 = min(eY, min(min(bY, dY), min(fY, hY)));
                float high1 = max(eY, max(max(bY, dY), max(fY, hY)));
                float range1 = high1 - low1;
                float yInner = (eY * 2. + bY + dY + fY + hY) * (1. / 6.);

                float lB = luma2(cB), lD = luma2(cD), lE = luma2(cE), lF = luma2(cF), lH = luma2(cH);
                float low2 = min(lE, min(min(lB, lD), min(lF, lH)));
                float high2 = max(lE, max(max(lB, lD), max(lF, lH)));
                float range2 = high2 - low2;
                float noise = 1. - .45 * clamp(abs((lB + lD + lF + lH) * .25 - lE) / max(range2, .0001), 0., 1.);
                vec3 mn = min(min(cB, cD), min(cF, cH));
                vec3 mx = max(max(cB, cD), max(cF, cH));
                vec3 hitMin = min(mn, cE) / max(4. * mx, vec3(.0001));
                vec3 hitMax = (vec3(1.) - max(mx, cE)) / min(4. * mn - vec3(4.), vec3(-.0001));
                vec3 lobes = max(-hitMin, hitMax);
                float lobe = max(-.1875, min(max(lobes.r, max(lobes.g, lobes.b)), 0.));
                float rcasGain = clamp(strength * 1.25, 0., 1.);
                lobe *= rcasGain * noise * smoothstep(.004, .030, range2);
                vec3 rcas = (cE + lobe * (cB + cD + cF + cH)) / (1. + 4. * lobe);
                rcas = cE + clamp(rcas - cE, vec3(-.07), vec3(.07));
                rcas = clamp(rcas, min(mn, cE), max(mx, cE));

                // Mid-scale DoG edge tightening strictly bounded by immediate 1px [low1, high1].
                vec2 mStep = pixel * midRadius;
                float q0Y = bt709(texture2D(image, p + vec2(-mStep.x, -mStep.y)).rgb);
                float q1Y = bt709(texture2D(image, p + vec2( mStep.x, -mStep.y)).rgb);
                float q2Y = bt709(texture2D(image, p + vec2(-mStep.x,  mStep.y)).rgb);
                float q3Y = bt709(texture2D(image, p + vec2( mStep.x,  mStep.y)).rgb);
                float yOuter = (q0Y + q1Y + q2Y + q3Y) * .25;
                float dogM = yInner - yOuter;
                float slopeGate = smoothstep(.005, .036, range1);
                float rcasY = bt709(rcas);
                float midTarget = clamp(rcasY + dogM * (1.35 * strength) * slopeGate, low1, high1);
                outColor = clamp(rcas + vec3(midTarget - rcasY), 0., 1.);
            }
            if (clarity > 0.) {
                float y = bt709(outColor);
                // Monotonic S-curve (slope >= 0.83 everywhere): lifts midtone haze without haloing.
                float yTone = clamp(y - .026 * clarity * sin(6.2831853 * y), 0., 1.);
                vec3 addTone = outColor + vec3(yTone - y);
                vec3 mulTone = outColor * (yTone / max(y, .04));
                outColor = clamp(mix(addTone, mulTone, smoothstep(.04, .18, y)), 0., 1.);
            }
            gl_FragColor = vec4(outColor, 1.);
        }
        """;
}
