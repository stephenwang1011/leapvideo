package com.leapvideo.player;

import android.content.Context;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.opengl.*;
import android.view.*;
import java.nio.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntSupplier;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

@android.annotation.SuppressLint("ViewConstructor") // Created with a required surface listener, never inflated from XML.
final class FisheyeView extends GLSurfaceView implements GLSurfaceView.Renderer {
    interface Listener {
        void surfaceReady(Surface surface);
        void selected(int lens);
        void adjusted();
        void renderError(String message);
    }

    final Lens[] lenses = {new Lens(), new Lens(), new Lens(), new Lens()};
    volatile int selected = -1;
    volatile boolean corrected = true;
    volatile boolean detailEnabled = true;
    volatile boolean clarityEnabled = true;
    volatile boolean multiFrameEnabled = true;
    volatile boolean superResActive = false;
    volatile boolean paused, aiEnabled = true;
    volatile boolean preserveDetail = true;
    volatile String aiStatus = "";
    private NeuralDetail neural;
    private boolean neuralFailed;
    private long frameRevision;
    volatile float detailStrength = .65f;
    volatile int projectionMode = 0;
    volatile int sourceWidth = 1920, sourceHeight = 1536;
    volatile int maxTextureSize = 4096;
    private final Listener listener;
    private final AtomicBoolean framePending = new AtomicBoolean();
    private SurfaceTexture texture;
    private Surface surface;
    private int program2d, programOes, textureId, width, height;
    private FrameCache frameCache;
    private DetailPass detailPass;
    private boolean hasFrame, frameDirty;
    private final float[] textureMatrix = new float[16];
    private final FloatBuffer vertices = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer().put(new float[]{-1,-1, 1,-1, -1,1, 1,1});
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestures;

    FisheyeView(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        android.app.ActivityManager manager = (android.app.ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        setEGLContextClientVersion(manager.getDeviceConfigurationInfo().reqGlEsVersion >= 0x30000 ? 3 : 2);
        setEGLConfigChooser(8, 8, 8, 0, 0, 0);
        setPreserveEGLContextOnPause(true);
        setRenderer(this);
        setRenderMode(RENDERMODE_WHEN_DIRTY);
        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                if (selected >= 0) {
                    Lens lens = lenses[selected];
                    lens.viewFov = clamp(lens.viewFov / detector.getScaleFactor(), 35, 140);
                    requestRender(); listener.adjusted();
                }
                return true;
            }
        });
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }
            @Override public boolean onSingleTapConfirmed(MotionEvent event) {
                if (selected < 0) {
                    for (int i = 0; i < 4; i++) if (viewport(i).contains(event.getX(), event.getY())) {
                        listener.selected(i); break;
                    }
                }
                performClick(); return true;
            }
            @Override public boolean onDoubleTap(MotionEvent event) {
                if (selected >= 0) listener.selected(-1);
                return true;
            }
            @Override public boolean onScroll(MotionEvent start, MotionEvent end, float dx, float dy) {
                if (selected >= 0 && corrected && !scaleDetector.isInProgress() && end.getPointerCount() == 1) {
                    Lens lens = lenses[selected];
                    RectF rect = viewport(selected);
                    lens.yaw = clamp(lens.yaw + dx * lens.viewFov / Math.max(1, rect.width()), -80, 80);
                    lens.pitch = clamp(lens.pitch - dy * lens.viewFov / Math.max(1, rect.width()), -70, 70);
                    requestRender(); listener.adjusted();
                }
                return true;
            }
        });
        setContentDescription("四目视频画面");
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility") // GestureDetector dispatches taps to performClick; four accessible lens buttons are also present.
    @Override public boolean onTouchEvent(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        gestures.onTouchEvent(event);
        return true;
    }
    @Override public boolean performClick() { super.performClick(); return true; }
    static float clamp(float v, float min, float max) { return Math.max(min, Math.min(max, v)); }

    RectF viewport(int lens) {
        float availableW = getWidth(), availableH = getHeight();
        boolean grid = selected < 0;
        float aspect = sourceWidth / (float) sourceHeight;
        // Keep a stable projection on wide phones/head units; display resolution must not change framing.
        float w = Math.min(availableW, availableH * aspect);
        float h = w / aspect;
        float left = (availableW - w) / 2;
        float top = (availableH - h) / 2;
        if (grid) { w /= 2; h /= 2; left += lens % 2 * w; top += lens / 2 * h; }
        return new RectF(left + 1, top + 1, left + w - 1, top + h - 1);
    }

    @Override public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        neural=null; neuralFailed=false; aiStatus="";
        try {
            program2d = link(VERTEX, FRAGMENT_2D);
            programOes = link(VERTEX, FRAGMENT_OES);
            frameCache = new FrameCache();
            maxTextureSize = frameCache.maxTextureSize();
            detailPass = new DetailPass();
            int[] id = new int[1];
            GLES20.glGenTextures(1, id, 0); textureId = id[0];
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            if (surface != null) surface.release();
            if (texture != null) texture.release();
            texture = new SurfaceTexture(textureId);
            texture.setOnFrameAvailableListener(t -> { framePending.set(true); requestRender(); });
            surface = new Surface(texture);
            hasFrame = false; frameDirty = false; superResActive = false;
            post(() -> listener.surfaceReady(surface));
        } catch (RuntimeException error) { post(() -> listener.renderError(error.getMessage())); }
    }

    @Override public void onSurfaceChanged(GL10 gl, int w, int h) { width = w; height = h; }

    @Override public void onDrawFrame(GL10 gl) {
        if (texture == null || program2d == 0) {
            clearScreen();
            return;
        }
        if (framePending.getAndSet(false)) {
            frameRevision++;
            if(neural!=null) neural.invalidate();
            texture.updateTexImage();
            texture.getTransformMatrix(textureMatrix);
            hasFrame = true;
            frameDirty = true;
            if (superResActive) {
                superResActive = false;
                post(listener::adjusted);
            }
        }
        if (!hasFrame) {
            clearScreen();
            return;
        }
        int sw = Math.max(2, sourceWidth), sh = Math.max(2, sourceHeight);
        // Preserve the decoded frame for the default path. Extra temporal/resampling stages
        // belong only to the explicitly selected enhancement mode.
        if (!preserveDetail && corrected && frameCache != null && (frameDirty || !frameCache.ready(sw, sh))) {
            frameCache.update(textureId, textureMatrix, sw, sh, detailEnabled, vertices);
            frameDirty = false;
        }
        boolean enhanced = corrected && detailEnabled;
        boolean useSr = enhanced && multiFrameEnabled && frameCache != null && frameCache.isSuperResolved();
        int cachedTex = frameCache != null ? (useSr ? frameCache.enhancedTexture() : frameCache.rawTexture()) : 0;
        int texW = useSr ? frameCache.enhancedWidth(sw) : sw;
        int texH = useSr ? frameCache.enhancedHeight(sh) : sh;
        // Raw comparison samples the decoder directly, bypassing temporal processing as well.
        boolean useCache = cachedTex != 0 && corrected && !preserveDetail;
        int activeProgram = useCache ? program2d : programOes;
        clearScreen();
        float panini = paniniFactor(projectionMode);
        // In preserveDetail mode, keep overview pure 1:1 direct sampling and apply strictly bounded
        // zero-halo edge tightening only when a single camera is enlarged.
        boolean postAllowed = enhanced && (!preserveDetail || selected >= 0);
        float gain = postAllowed ? clamp(detailStrength, 0, 1) : 0f;
        float clarity = postAllowed && clarityEnabled ? 1f : 0f;
        boolean ai = paused && aiEnabled && enhanced && useCache && !neuralFailed;
        if(ai && neural==null) {
            try {
                if(!GLES20.glGetString(GLES20.GL_VERSION).contains("OpenGL ES 3"))
                    throw new IllegalStateException("Requires OpenGL ES 3");
                neural=new NeuralDetail(getContext().getAssets());
            } catch(Exception error) { failNeural(error); ai=false; }
        }
        String[] viewKeys=new String[4];
        StringBuilder allKeys=new StringBuilder();
        for(int i=0;i<4;i++) {
            Lens l=lenses[i];
            viewKeys[i]=frameRevision+":"+selected+":"+width+":"+height+":"+projectionMode+":"+l.model+":"
                    +l.centerX+":"+l.centerY+":"+l.radius+":"+l.lensFov+":"+l.viewFov+":"+l.yaw+":"+l.pitch+":"+l.roll;
            if(selected<0 || selected==i) allKeys.append(viewKeys[i]);
        }
        String scene=allKeys.toString();
        if(neural!=null && (!ai || !scene.equals(neuralScene))) neural.cancel();
        neuralScene=scene;
        boolean captured=false;
        int completed=0;
        for (int i = 0; i < 4; i++) {
            if (selected >= 0 && selected != i) continue;
            RectF rect = viewport(i);
            int x = Math.round(rect.left), y = height - Math.round(rect.bottom);
            int w = Math.max(1, Math.round(rect.width())), h = Math.max(1, Math.round(rect.height()));
            if(ai && neural.ready(i,viewKeys[i])) {
                neural.show(i,x,y,w,h); completed++; continue;
            }
            boolean capture=ai && !neural.busy() && !captured;
            if(capture) {
                int lowW=Math.max(240,Math.min(480,(w+3)/4));
                int lowH=Math.max(64,Math.round(lowW/(w/(float)h)));
                try {
                    neural.begin(i,viewKeys[i],lowW,lowH);
                    drawProjection(activeProgram,useCache,cachedTex,i,sw,sh,texW,texH,rect,panini,false,0);
                    captured=true;
                } catch(RuntimeException error) { failNeural(error); ai=false; }
            }
            boolean post = enhanced && (gain > 0f || clarity > 0f) && detailPass != null && detailPass.begin(w, h);
            if (!post) {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
                GLES20.glViewport(x, y, w, h);
            }
            drawProjection(activeProgram,useCache,cachedTex,i,sw,sh,texW,texH,rect,panini,enhanced,post ? 0 : gain);
            if (post) {
                Lens lens = lenses[i];
                float sourceSpan = Math.max(1f, (lens.viewFov / Math.max(1f, lens.lensFov)) * (sw * .5f));
                float mag = w / sourceSpan;
                detailPass.finish(x, y, w, h, mag, gain, clarity, vertices);
            }
        }
        if(ai && neural.busy()) {
            try { neural.step(); postDelayed(this::requestRender,16); }
            catch(RuntimeException error) { failNeural(error); ai=false; }
        }
        if(!neuralFailed) setAiStatus(ai ? (completed==(selected<0?4:1) ? "AI 增强" : "AI 处理中…") : "");
    }

    private String neuralScene="";
    private void setAiStatus(String status) {
        if(!status.equals(aiStatus)) { aiStatus=status; post(listener::adjusted); }
    }
    private void failNeural(Exception error) {
        neuralFailed=true;
        if(neural!=null) neural.cancel();
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,0);
        android.util.Log.e("LeapVideo","AI enhancement unavailable",error);
        setAiStatus("AI 暂不可用");
    }
    private void drawProjection(int activeProgram,boolean useCache,int cachedTex,int i,int sw,int sh,
            int texW,int texH,RectF rect,float panini,boolean enhanced,float gain) {
            GLES20.glUseProgram(activeProgram);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            if (useCache) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, cachedTex);
            } else {
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
                GLES20.glUniformMatrix4fv(location(activeProgram, "textureMatrix"), 1, false, textureMatrix, 0);
            }
            GLES20.glUniform1i(location(activeProgram, "video"), 0);
            int position = GLES20.glGetAttribLocation(activeProgram, "position");
            vertices.position(0);
            GLES20.glEnableVertexAttribArray(position);
            GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, vertices);
            Lens lens = lenses[i];
            float halfViewRad = radians(lens.viewFov / 2);
            GLES20.glUniform2f(location(activeProgram, "tile"), i % 2, i / 2);
            GLES20.glUniform2f(location(activeProgram, "center"), lens.centerX, lens.centerY);
            GLES20.glUniform2f(location(activeProgram, "radius"), lens.radius, lens.radius * sw / sh);
            GLES20.glUniform2f(location(activeProgram, "pixel"), 2f / texW, 2f / texH);
            GLES20.glUniform1f(location(activeProgram, "lensHalfFov"), radians(lens.lensFov / 2));
            GLES20.glUniform1f(location(activeProgram, "viewScale"), viewScale(halfViewRad, panini));
            GLES20.glUniform1f(location(activeProgram, "panini"), panini);
            GLES20.glUniform1f(location(activeProgram, "aspect"), rect.width() / rect.height());
            GLES20.glUniform3f(location(activeProgram, "angles"), radians(lens.yaw), radians(lens.pitch), radians(lens.roll));
            GLES20.glUniform1i(location(activeProgram, "corrected"), corrected ? 1 : 0);
            GLES20.glUniform1i(location(activeProgram, "model"), lens.model);
            GLES20.glUniform1i(location(activeProgram, "enhance"), enhanced ? 1 : 0);
            GLES20.glUniform1f(location(activeProgram, "strength"), gain);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisableVertexAttribArray(position);
    }

    private void clearScreen() {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(0, 0, Math.max(1, width), Math.max(1, height));
        GLES20.glClearColor(.025f, .03f, .035f, 1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
    }

    private static float paniniFactor(int mode) {
        return mode == 1 ? .80f : mode == 2 ? 0f : .45f;
    }

    private static float viewScale(float halfViewRad, float panini) {
        if (panini <= .0001f) return (float) Math.tan(halfViewRad);
        return (float) ((panini + 1.0) * Math.sin(halfViewRad) / (panini + Math.cos(halfViewRad)));
    }

    void notifySeek() {
        paused=false;
        queueEvent(() -> { frameRevision++; if(neural!=null) neural.invalidate(); });
        superResActive = false;
        queueEvent(() -> { if (frameCache != null) frameCache.resetTemporal(); });
        requestRender();
    }

    void clearSuperRes() {
        superResActive = false;
        queueEvent(() -> { if (frameCache != null) frameCache.clearSuperRes(); });
        requestRender();
    }

    void applySuperRes(int generation, IntSupplier activeGen, ByteBuffer rgba, int w, int h, Runnable onApplied) {
        queueEvent(() -> {
            if (generation != activeGen.getAsInt() || frameCache == null) return;
            if (frameCache.uploadSuperRes(rgba, w, h)) {
                superResActive = true;
                post(onApplied);
                requestRender();
            }
        });
    }

    void clearVideo() {
        superResActive = false;
        queueEvent(() -> {
            frameRevision++; if(neural!=null) neural.invalidate();
            hasFrame = false;
            frameDirty = false;
            framePending.set(false);
            if (frameCache != null) frameCache.invalidate();
        });
        requestRender();
    }

    private static int location(int prog, String name) { return GLES20.glGetUniformLocation(prog, name); }
    private static float radians(float degrees) { return degrees * (float)Math.PI / 180; }
    private static int compile(int kind, String source) {
        int shader = GLES20.glCreateShader(kind);
        GLES20.glShaderSource(shader, source); GLES20.glCompileShader(shader);
        int[] ok = new int[1]; GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException(GLES20.glGetShaderInfoLog(shader));
        return shader;
    }
    static int link(String vertex, String fragment) {
        int program = GLES20.glCreateProgram();
        int vs = compile(GLES20.GL_VERTEX_SHADER, vertex), fs = compile(GLES20.GL_FRAGMENT_SHADER, fragment);
        GLES20.glAttachShader(program, vs); GLES20.glAttachShader(program, fs); GLES20.glLinkProgram(program);
        int[] ok = new int[1]; GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0);
        GLES20.glDeleteShader(vs); GLES20.glDeleteShader(fs);
        if (ok[0] == 0) throw new IllegalStateException(GLES20.glGetProgramInfoLog(program));
        return program;
    }

    static final String VERTEX = "attribute vec2 position; varying vec2 uv; void main(){ gl_Position=vec4(position,0.,1.); uv=vec2(position.x*.5+.5,.5-position.y*.5); }";

    private static final String PROJECTION_MAIN = """
        float luma(vec3 c) { return dot(c, vec3(.2126, .7152, .0722)); }
        vec3 detailColor(vec2 p) {
            vec3 centerColor = reconstruct(p);
            if (strength <= 0.) return centerColor;
            float y = luma(centerColor);
            float left = luma(sampleLinear(p - vec2(pixel.x, 0.)));
            float right = luma(sampleLinear(p + vec2(pixel.x, 0.)));
            float top = luma(sampleLinear(p - vec2(0., pixel.y)));
            float bottom = luma(sampleLinear(p + vec2(0., pixel.y)));
            float low = min(y, min(min(left, right), min(top, bottom)));
            float high = max(y, max(max(left, right), max(top, bottom)));
            float edge = smoothstep(.015, .12, high - low);
            float detail = clamp((y - (left + right + top + bottom) * .25) * strength * edge, -.035, .035);
            float target = clamp(y + detail, low, high);
            return clamp(centerColor + vec3(target - y), 0., 1.);
        }
        void main() {
            vec2 p = uv;
            if (corrected == 1) {
                vec2 ndc = vec2(uv.x * 2. - 1., (1. - uv.y * 2.) / aspect);
                vec2 plane = ndc * viewScale;
                vec3 d;
                if (panini > .001) {
                    float k1 = panini + 1.;
                    float denom = plane.x * plane.x + k1 * k1;
                    float t = (panini * k1 + sqrt(k1 * k1 + plane.x * plane.x * (1. - panini * panini))) / denom;
                    d = normalize(vec3(t * plane.x, t * plane.y, t * k1 - panini));
                } else {
                    d = normalize(vec3(plane.x, plane.y, 1.));
                }
                float cp = cos(angles.y), sp = sin(angles.y);
                d = vec3(d.x, cp * d.y + sp * d.z, -sp * d.y + cp * d.z);
                float cy = cos(angles.x), sy = sin(angles.x);
                d = vec3(cy * d.x + sy * d.z, d.y, -sy * d.x + cy * d.z);
                float cr = cos(angles.z), sr = sin(angles.z);
                d.xy = vec2(cr * d.x - sr * d.y, sr * d.x + cr * d.y);
                float rho = length(d.xy);
                float theta = rho <= 1e-5 ? (d.z >= 0. ? rho : 3.14159265) : atan(rho, d.z);
                if (theta > lensHalfFov) { gl_FragColor = vec4(.018, .023, .027, 1.); return; }
                float halfSin = sin(lensHalfFov * .5);
                float scale;
                if (rho > 1e-4) {
                    float r = model == 0 ? theta / lensHalfFov : sin(theta * .5) / halfSin;
                    scale = r / rho;
                } else {
                    scale = model == 0 ? 1. / lensHalfFov : .5 / halfSin;
                }
                p = center + radius * (scale * vec2(d.x, -d.y));
            }
            if (any(lessThan(p, pixel * .5)) || any(greaterThan(p, vec2(1.) - pixel * .5))) {
                gl_FragColor = vec4(.018, .023, .027, 1.); return;
            }
            gl_FragColor = vec4(enhance == 1 ? detailColor(p) : sampleLinear(p), 1.);
        }
        """;

    // 12-tap Edge-Adaptive Spatial Upsampling (EASU) adapted from AMD FidelityFX FSR 1 (MIT,
    // assets/licenses/AMD-FSR1.txt).
    private static final String FRAGMENT_2D = """
        precision highp float;
        uniform sampler2D video;
        uniform vec2 tile, center, radius, pixel;
        uniform float lensHalfFov, viewScale, panini, aspect, strength;
        uniform vec3 angles;
        uniform int corrected, model, enhance;
        varying vec2 uv;
        vec3 sampleLinear(vec2 p) {
            p = clamp(p, pixel * .5, vec2(1.) - pixel * .5);
            return texture2D(video, (tile + p) * .5).rgb;
        }
        float luma2(vec3 c) { return c.b * .5 + (c.r * .5 + c.g); }
        void easuSet(inout vec2 dir, inout float len, float w, float lA, float lB, float lC, float lD, float lE) {
            float lenX = 1. / max(max(abs(lD - lC), abs(lC - lB)), 1e-4);
            float dirX = lD - lB;
            dir.x += dirX * w;
            lenX = clamp(abs(dirX) * lenX, 0., 1.);
            len += lenX * lenX * w;
            float lenY = 1. / max(max(abs(lE - lC), abs(lC - lA)), 1e-4);
            float dirY = lE - lA;
            dir.y += dirY * w;
            lenY = clamp(abs(dirY) * lenY, 0., 1.);
            len += lenY * lenY * w;
        }
        void easuTap(inout vec3 aC, inout float aW, vec2 off, vec2 dir, vec2 len2, float lob, float clp, vec3 c) {
            vec2 v = vec2(off.x * dir.x + off.y * dir.y, -off.x * dir.y + off.y * dir.x) * len2;
            float d2 = min(dot(v, v), clp);
            float wB = .4 * d2 - 1.;
            float wA = lob * d2 - 1.;
            wB *= wB;
            wA *= wA;
            wB = 1.5625 * wB - .5625;
            float w = wB * wA;
            aC += c * w;
            aW += w;
        }
        vec3 reconstruct(vec2 p) {
            vec2 pp = p / pixel - .5;
            vec2 fp = floor(pp);
            pp -= fp;
            vec3 tB = sampleLinear((fp + vec2(.5, -.5)) * pixel);
            vec3 tC = sampleLinear((fp + vec2(1.5, -.5)) * pixel);
            vec3 tE = sampleLinear((fp + vec2(-.5, .5)) * pixel);
            vec3 tF = sampleLinear((fp + vec2(.5, .5)) * pixel);
            vec3 tG = sampleLinear((fp + vec2(1.5, .5)) * pixel);
            vec3 tH = sampleLinear((fp + vec2(2.5, .5)) * pixel);
            vec3 tI = sampleLinear((fp + vec2(-.5, 1.5)) * pixel);
            vec3 tJ = sampleLinear((fp + vec2(.5, 1.5)) * pixel);
            vec3 tK = sampleLinear((fp + vec2(1.5, 1.5)) * pixel);
            vec3 tL = sampleLinear((fp + vec2(2.5, 1.5)) * pixel);
            vec3 tN = sampleLinear((fp + vec2(.5, 2.5)) * pixel);
            vec3 tO = sampleLinear((fp + vec2(1.5, 2.5)) * pixel);
            float lB = luma2(tB), lC = luma2(tC), lE = luma2(tE), lF = luma2(tF);
            float lG = luma2(tG), lH = luma2(tH), lI = luma2(tI), lJ = luma2(tJ);
            float lK = luma2(tK), lL = luma2(tL), lN = luma2(tN), lO = luma2(tO);
            vec2 dir = vec2(0.);
            float len = 0.;
            easuSet(dir, len, (1. - pp.x) * (1. - pp.y), lB, lE, lF, lG, lJ);
            easuSet(dir, len, pp.x * (1. - pp.y),        lC, lF, lG, lH, lK);
            easuSet(dir, len, (1. - pp.x) * pp.y,        lF, lI, lJ, lK, lN);
            easuSet(dir, len, pp.x * pp.y,               lG, lJ, lK, lL, lO);
            float dirR = dot(dir, dir);
            if (dirR < 1. / 32768.) dir = vec2(1., 0.);
            else dir *= inversesqrt(dirR);
            len *= .5;
            len *= len;
            float stretch = 1. / max(abs(dir.x), abs(dir.y));
            vec2 len2 = vec2(1. + (stretch - 1.) * len, 1. - .5 * len);
            float lob = .5 - .29 * len;
            float clp = 1. / lob;
            vec3 min4 = min(min(tF, tG), min(tJ, tK));
            vec3 max4 = max(max(tF, tG), max(tJ, tK));
            vec3 aC = vec3(0.);
            float aW = 0.;
            easuTap(aC, aW, vec2( 0., -1.) - pp, dir, len2, lob, clp, tB);
            easuTap(aC, aW, vec2( 1., -1.) - pp, dir, len2, lob, clp, tC);
            easuTap(aC, aW, vec2(-1.,  0.) - pp, dir, len2, lob, clp, tE);
            easuTap(aC, aW, vec2( 0.,  0.) - pp, dir, len2, lob, clp, tF);
            easuTap(aC, aW, vec2( 1.,  0.) - pp, dir, len2, lob, clp, tG);
            easuTap(aC, aW, vec2( 2.,  0.) - pp, dir, len2, lob, clp, tH);
            easuTap(aC, aW, vec2(-1.,  1.) - pp, dir, len2, lob, clp, tI);
            easuTap(aC, aW, vec2( 0.,  1.) - pp, dir, len2, lob, clp, tJ);
            easuTap(aC, aW, vec2( 1.,  1.) - pp, dir, len2, lob, clp, tK);
            easuTap(aC, aW, vec2( 2.,  1.) - pp, dir, len2, lob, clp, tL);
            easuTap(aC, aW, vec2( 0.,  2.) - pp, dir, len2, lob, clp, tN);
            easuTap(aC, aW, vec2( 1.,  2.) - pp, dir, len2, lob, clp, tO);
            return clamp(aC / max(aW, 1e-5), min4, max4);
        }
        """ + PROJECTION_MAIN;

    private static final String FRAGMENT_OES = """
        #extension GL_OES_EGL_image_external : require
        precision highp float;
        uniform samplerExternalOES video;
        uniform mat4 textureMatrix;
        uniform vec2 tile, center, radius, pixel;
        uniform float lensHalfFov, viewScale, panini, aspect, strength;
        uniform vec3 angles;
        uniform int corrected, model, enhance;
        varying vec2 uv;
        vec3 sampleLinear(vec2 p) {
            p = clamp(p, pixel * .5, vec2(1.) - pixel * .5);
            vec2 source = (tile + p) * .5;
            vec2 st = (textureMatrix * vec4(source.x, 1. - source.y, 0., 1.)).xy;
            return texture2D(video, st).rgb;
        }
        vec3 reconstruct(vec2 p) {
            vec2 position = p / pixel - .5;
            vec2 base = floor(position), f = fract(position);
            vec2 w0 = f * (-.5 + f * (1. - .5 * f));
            vec2 w1 = vec2(1.) + f * f * (-2.5 + 1.5 * f);
            vec2 w2 = f * (.5 + f * (2. - 1.5 * f));
            vec2 w3 = f * f * (-.5 + .5 * f);
            vec2 w12 = w1 + w2;
            vec2 a = (base - .5) * pixel;
            vec2 b = (base + .5 + w2 / w12) * pixel;
            vec2 c = (base + 2.5) * pixel;
            vec3 color =
                sampleLinear(vec2(a.x, a.y)) * w0.x * w0.y +
                sampleLinear(vec2(b.x, a.y)) * w12.x * w0.y +
                sampleLinear(vec2(c.x, a.y)) * w3.x * w0.y +
                sampleLinear(vec2(a.x, b.y)) * w0.x * w12.y +
                sampleLinear(vec2(b.x, b.y)) * w12.x * w12.y +
                sampleLinear(vec2(c.x, b.y)) * w3.x * w12.y +
                sampleLinear(vec2(a.x, c.y)) * w0.x * w3.y +
                sampleLinear(vec2(b.x, c.y)) * w12.x * w3.y +
                sampleLinear(vec2(c.x, c.y)) * w3.x * w3.y;
            return clamp(color, 0., 1.);
        }
        """ + PROJECTION_MAIN;
}
