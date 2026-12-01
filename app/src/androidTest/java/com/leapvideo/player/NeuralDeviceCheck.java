package com.leapvideo.player;

import android.app.Instrumentation;
import android.opengl.*;
import android.os.Bundle;
import android.util.Base64;
import java.nio.ByteBuffer;

/** Actual GPU network output for comparison with the desktop PyTorch reference. */
public final class NeuralDeviceCheck extends Instrumentation {
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    @Override public void onStart() {
        Bundle result=new Bundle();
        EGLDisplay display=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        EGLContext context=EGL14.EGL_NO_CONTEXT;
        EGLSurface surface=EGL14.EGL_NO_SURFACE;
        try {
            int[] version=new int[2];
            if(!EGL14.eglInitialize(display,version,0,version,1)) throw new IllegalStateException("EGL init");
            EGLConfig[] configs=new EGLConfig[1]; int[] count=new int[1];
            int[] attrs={EGL14.EGL_RENDERABLE_TYPE,0x40,EGL14.EGL_SURFACE_TYPE,EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_ALPHA_SIZE,8,EGL14.EGL_NONE};
            EGL14.eglChooseConfig(display,attrs,0,configs,0,1,count,0);
            context=EGL14.eglCreateContext(display,configs[0],EGL14.EGL_NO_CONTEXT,
                    new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION,3,EGL14.EGL_NONE},0);
            surface=EGL14.eglCreatePbufferSurface(display,configs[0],
                    new int[]{EGL14.EGL_WIDTH,32,EGL14.EGL_HEIGHT,32,EGL14.EGL_NONE},0);
            if(!EGL14.eglMakeCurrent(display,surface,surface,context)) throw new IllegalStateException("EGL current");
            NeuralDetail neural=new NeuralDetail(getTargetContext().getAssets());
            neural.begin(0,"parity",8,8);
            // An asymmetric RGB pattern catches weight layout, padding, flip and pixel-shuffle errors.
            GLES30.glEnable(GLES30.GL_SCISSOR_TEST);
            for(int y=0;y<8;y++) for(int x=0;x<8;x++) {
                GLES30.glScissor(x,7-y,1,1);
                GLES30.glClearColor((x*23+y*7)/255f,(x*5+y*29)/255f,(x*13+y*11)/255f,1);
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT);
            }
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST);
            for(int i=0;i<35;i++) neural.step();
            if(!neural.ready(0,"parity")) throw new IllegalStateException("Inference incomplete");
            neural.show(0,0,0,32,32);
            ByteBuffer pixels=ByteBuffer.allocateDirect(32*32*4);
            GLES30.glReadPixels(0,0,32,32,GLES30.GL_RGBA,GLES30.GL_UNSIGNED_BYTE,pixels);
            int error=GLES30.glGetError();
            if(error!=GLES30.GL_NO_ERROR) throw new IllegalStateException("GL error "+error);
            byte[] data=new byte[pixels.capacity()]; pixels.get(data);
            result.putString("rgba_bottom_up",Base64.encodeToString(data,Base64.NO_WRAP));
            result.putString("renderer",GLES30.glGetString(GLES30.GL_RENDERER));
            neural.invalidate();
            if(neural.busy() || neural.ready(0,"parity")) throw new IllegalStateException("Stale cache");
            result.putString("status","passed");
        } catch(Throwable error) { result.putString("error",android.util.Log.getStackTraceString(error)); }
        finally {
            EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT);
            if(surface!=EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display,surface);
            if(context!=EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display,context);
            EGL14.eglTerminate(display);
        }
        finish(result.containsKey("error")?0:-1,result);
    }
}
