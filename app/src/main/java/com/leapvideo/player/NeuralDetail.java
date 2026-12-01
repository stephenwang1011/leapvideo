package com.leapvideo.player;

import android.content.res.AssetManager;
import android.opengl.GLES30;
import android.os.SystemClock;
import android.util.Log;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.*;

/** Incremental, paused-view SRVGGNetCompact inference. All resources belong to the GL thread. */
final class NeuralDetail {
    private final int head, conv, shuffle, display, weights;
    private final int[] feature = new int[2], fbos = new int[8];
    private final int[] result = new int[4];
    private final String[] keys = new String[4];
    private int input, inputFbo, outputFbo, width, height, layer, camera = -1;
    private String jobKey;
    private long started;
    private final FloatBuffer quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder())
            .asFloatBuffer().put(new float[]{-1,-1, 1,-1, -1,1, 1,1});

    NeuralDetail(AssetManager assets) throws Exception {
        head = FisheyeView.link(VERTEX, header() + HEAD);
        conv = FisheyeView.link(VERTEX, header() + CONV);
        shuffle = FisheyeView.link(VERTEX, SHUFFLE);
        display = FisheyeView.link(VERTEX, DISPLAY);
        byte[] data;
        try (InputStream in = assets.open("models/realesr-x4v3-fp16.bin");
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] block = new byte[16384]; int count;
            while ((count=in.read(block))!=-1) bytes.write(block,0,count);
            data=bytes.toByteArray();
        }
        if (data.length != 1024 * 299 * 8) throw new IllegalStateException("Invalid neural weights");
        ByteBuffer packed = ByteBuffer.allocateDirect(data.length).order(ByteOrder.LITTLE_ENDIAN);
        packed.put(data).position(0);
        weights = texture2d();
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, 1024, 299, 0,
                GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, packed);
        inputFbo = framebuffer(); outputFbo = framebuffer();
        GLES30.glGenTextures(2, feature, 0);
        GLES30.glGenFramebuffers(8, fbos, 0);
    }

    boolean ready(int lens, String key) { return key.equals(keys[lens]) && result[lens] != 0; }
    boolean busy() { return camera >= 0; }
    boolean matches(String key) { return key.equals(jobKey); }
    void cancel() { camera = -1; jobKey = null; }
    void invalidate() { cancel(); for (int i=0;i<4;i++) keys[i]=null; }

    /** Bind the low-resolution target. Caller renders the corrected view without sharpening. */
    void begin(int lens, String key, int w, int h) {
        if (width != w || height != h) {
            if (input != 0) GLES30.glDeleteTextures(1, new int[]{input}, 0);
            input = texture2d();
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
                    GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null);
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, inputFbo);
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                    GLES30.GL_TEXTURE_2D, input, 0);
            checkTarget();
            int[] attachments = {GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_COLOR_ATTACHMENT1,
                    GLES30.GL_COLOR_ATTACHMENT2, GLES30.GL_COLOR_ATTACHMENT3};
            for (int ping=0;ping<2;ping++) {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, feature[ping]);
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST);
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST);
                GLES30.glTexImage3D(GLES30.GL_TEXTURE_2D_ARRAY, 0, GLES30.GL_RGBA16F,
                        w+2, h+2, 16, 0, GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null);
                for (int group=0;group<4;group++) {
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbos[ping*4+group]);
                    for (int m=0;m<4;m++) GLES30.glFramebufferTextureLayer(GLES30.GL_FRAMEBUFFER,
                            attachments[m], feature[ping], 0, group*4+m);
                    GLES30.glDrawBuffers(4, attachments, 0);
                    checkTarget();
                    // Zero border implements Conv2d padding=1; only the interior is subsequently drawn.
                    GLES30.glClearColor(0,0,0,0); GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT);
                }
            }
            width=w; height=h;
        }
        camera=lens; jobKey=key; layer=0; started=SystemClock.elapsedRealtime();
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, inputFbo);
        GLES30.glViewport(0,0,w,h);
    }

    /** One layer per display frame keeps playback/resume/gesture cancellation responsive. */
    void step() {
        if (!busy()) return;
        if (layer <= 33) {
            int prog = layer == 0 ? head : conv;
            GLES30.glUseProgram(prog);
            bind(prog,"weights",1,GLES30.GL_TEXTURE_2D,weights);
            if (layer==0) {
                bind(prog,"image",0,GLES30.GL_TEXTURE_2D,input);
                GLES30.glUniform2i(GLES30.glGetUniformLocation(prog,"size"),width,height);
            } else bind(prog,"features",0,GLES30.GL_TEXTURE_2D_ARRAY,feature[(layer-1)&1]);
            for(int group=0;group<4;group++) {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER,fbos[(layer&1)*4+group]);
                GLES30.glViewport(1,1,width,height);
                int offset=layer==0 ? group*152 : 608+(layer-1)*9248+group*2312;
                GLES30.glUniform1i(GLES30.glGetUniformLocation(prog,"base"),offset);
                draw(prog);
            }
            layer++;
        } else {
            if (result[camera]==0) result[camera]=texture2d();
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D,result[camera]);
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D,0,GLES30.GL_RGBA8,width*4,height*4,0,
                    GLES30.GL_RGBA,GLES30.GL_UNSIGNED_BYTE,null);
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER,outputFbo);
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER,GLES30.GL_COLOR_ATTACHMENT0,
                    GLES30.GL_TEXTURE_2D,result[camera],0);
            checkTarget();
            GLES30.glViewport(0,0,width*4,height*4);
            GLES30.glUseProgram(shuffle);
            bind(shuffle,"features",0,GLES30.GL_TEXTURE_2D_ARRAY,feature[1]);
            bind(shuffle,"image",1,GLES30.GL_TEXTURE_2D,input);
            GLES30.glUniform2i(GLES30.glGetUniformLocation(shuffle,"size"),width,height);
            draw(shuffle);
            GLES30.glFinish();
            keys[camera]=jobKey;
            Log.i("LeapVideo","AI view " + camera + " " + width*4 + "x" + height*4
                    + " completed in " + (SystemClock.elapsedRealtime()-started) + "ms");
            cancel();
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER,0);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
    }

    void show(int lens,int x,int y,int w,int h) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER,0);
        GLES30.glViewport(x,y,w,h); GLES30.glUseProgram(display);
        bind(display,"image",0,GLES30.GL_TEXTURE_2D,result[lens]); draw(display);
    }

    private void draw(int prog) {
        int pos=GLES30.glGetAttribLocation(prog,"position"); quad.position(0);
        GLES30.glEnableVertexAttribArray(pos);
        GLES30.glVertexAttribPointer(pos,2,GLES30.GL_FLOAT,false,0,quad);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP,0,4);
        GLES30.glDisableVertexAttribArray(pos);
    }
    private static void bind(int prog,String name,int unit,int target,int texture) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0+unit); GLES30.glBindTexture(target,texture);
        GLES30.glUniform1i(GLES30.glGetUniformLocation(prog,name),unit);
    }
    private static int texture2d() {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        int[] id=new int[1]; GLES30.glGenTextures(1,id,0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D,id[0]);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,GLES30.GL_TEXTURE_MIN_FILTER,GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,GLES30.GL_TEXTURE_MAG_FILTER,GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,GLES30.GL_TEXTURE_WRAP_S,GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,GLES30.GL_TEXTURE_WRAP_T,GLES30.GL_CLAMP_TO_EDGE);
        return id[0];
    }
    private static int framebuffer() { int[] id=new int[1]; GLES30.glGenFramebuffers(1,id,0); return id[0]; }
    private static void checkTarget() {
        if(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)!=GLES30.GL_FRAMEBUFFER_COMPLETE)
            throw new IllegalStateException("AI render target unsupported");
    }
    private static String header() { return """
        #version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2DArray;
        uniform highp sampler2D weights;
        uniform int base;
        layout(location=0) out vec4 o0;
        layout(location=1) out vec4 o1;
        layout(location=2) out vec4 o2;
        layout(location=3) out vec4 o3;
        vec4 wt(int i) { return texelFetch(weights,ivec2(i & 1023,i >> 10),0); }
        mat4 matrixAt(int i) { return mat4(wt(i),wt(i+1),wt(i+2),wt(i+3)); }
        """; }
    private static final String VERTEX = """
        #version 300 es
        in vec2 position;
        out vec2 uv;
        void main(){ gl_Position=vec4(position,0.,1.); uv=vec2(position.x*.5+.5,.5-position.y*.5); }
        """;
    private static final String HEAD = """
        uniform highp sampler2D image;
        uniform ivec2 size;
        void main() {
            ivec2 p=ivec2(gl_FragCoord.xy)-1;
            vec4 a=wt(base),b=wt(base+1),c=wt(base+2),d=wt(base+3);
            int idx=base+8;
            for(int ky=0;ky<3;ky++) for(int kx=0;kx<3;kx++) {
                ivec2 q=p+ivec2(kx-1,ky-1);
                vec4 v=vec4(0.);
                if(all(greaterThanEqual(q,ivec2(0))) && all(lessThan(q,size)))
                    v=vec4(texelFetch(image,ivec2(q.x,size.y-1-q.y),0).rgb,0.);
                a+=matrixAt(idx)*v; b+=matrixAt(idx+4)*v;
                c+=matrixAt(idx+8)*v; d+=matrixAt(idx+12)*v; idx+=16;
            }
            o0=max(a,0.)+min(a,0.)*wt(base+4); o1=max(b,0.)+min(b,0.)*wt(base+5);
            o2=max(c,0.)+min(c,0.)*wt(base+6); o3=max(d,0.)+min(d,0.)*wt(base+7);
        }
        """;
    private static final String CONV = """
        uniform highp sampler2DArray features;
        void main() {
            ivec2 p=ivec2(gl_FragCoord.xy);
            vec4 a=wt(base),b=wt(base+1),c=wt(base+2),d=wt(base+3);
            int idx=base+8;
            for(int ky=0;ky<3;ky++) for(int kx=0;kx<3;kx++) for(int iz=0;iz<16;iz++) {
                vec4 v=texelFetch(features,ivec3(p+ivec2(kx-1,ky-1),iz),0);
                a+=matrixAt(idx)*v; b+=matrixAt(idx+4)*v;
                c+=matrixAt(idx+8)*v; d+=matrixAt(idx+12)*v; idx+=16;
            }
            o0=max(a,0.)+min(a,0.)*wt(base+4); o1=max(b,0.)+min(b,0.)*wt(base+5);
            o2=max(c,0.)+min(c,0.)*wt(base+6); o3=max(d,0.)+min(d,0.)*wt(base+7);
        }
        """;
    private static final String SHUFFLE = """
        #version 300 es
        precision highp float;
        precision highp int;
        uniform highp sampler2DArray features;
        uniform highp sampler2D image;
        uniform ivec2 size;
        out vec4 color;
        void main() {
            ivec2 p=ivec2(gl_FragCoord.xy), low=p/4;
            int z=(p.y & 3)*4+(p.x & 3);
            vec3 residual=texelFetch(features,ivec3(low+1,z),0).rgb;
            vec3 original=texelFetch(image,ivec2(low.x,size.y-1-low.y),0).rgb;
            color=vec4(clamp(original+residual,0.,1.),1.);
        }
        """;
    private static final String DISPLAY = """
        #version 300 es
        precision highp float;
        uniform sampler2D image;
        in vec2 uv;
        out vec4 color;
        void main(){color=vec4(texture(image,uv).rgb,1.);}
        """;
}
