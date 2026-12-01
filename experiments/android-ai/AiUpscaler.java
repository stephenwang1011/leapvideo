package com.leapvideo.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Log;
import ai.onnxruntime.*;
import ai.onnxruntime.providers.NNAPIFlags;
import java.io.*;
import java.nio.FloatBuffer;
import java.util.*;

/** Archived experiment; excluded from the release APK after phone performance testing. */
final class AiUpscaler implements AutoCloseable {
    interface Progress { void tile(int done, int total) throws InterruptedIOException; }
    private static final int TILE=192, PAD=8, INPUT=TILE+PAD*2, OUTPUT=INPUT*2;
    private final OrtEnvironment environment;
    private final OrtSession session;
    final String mode;

    AiUpscaler(Context context, boolean compatible) throws Exception {
        environment=OrtEnvironment.getEnvironment();
        byte[] model;
        try(InputStream in=context.getAssets().open("fsrcnn-x2.onnx"); ByteArrayOutputStream bytes=new ByteArrayOutputStream()) {
            byte[] buffer=new byte[8192]; int n;
            while((n=in.read(buffer))!=-1) bytes.write(buffer,0,n);
            model=bytes.toByteArray();
        }
        OrtSession candidate=null;
        String requested="CPU兼容";
        if(!compatible) {
            try(OrtSession.SessionOptions options=options()) {
                options.addNnapi(EnumSet.of(NNAPIFlags.CPU_DISABLED));
                candidate=environment.createSession(model,options);
                requested="自动加速";
            } catch(OrtException | RuntimeException error) {
                Log.w("LeapVideoAI","NNAPI initialization unavailable; using CPU",error);
            }
        }
        if(candidate==null) try(OrtSession.SessionOptions options=options()) {
            candidate=environment.createSession(model,options);
        }
        session=candidate; mode=requested;
    }

    private static OrtSession.SessionOptions options() throws OrtException {
        OrtSession.SessionOptions options=new OrtSession.SessionOptions();
        options.setIntraOpNumThreads(Math.min(2,Runtime.getRuntime().availableProcessors()));
        options.setInterOpNumThreads(1);
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        return options;
    }

    Bitmap upscale(Bitmap camera, float strength, Progress progress) throws Exception {
        int w=camera.getWidth(), h=camera.getHeight(), ow=w*2, oh=h*2;
        if(w<2 || h<2 || (long)ow*oh>20_000_000L) throw new IOException("单目尺寸超出增强范围");
        int[] source=new int[w*h]; camera.getPixels(source,0,w,0,0,w,h);
        Bitmap output=Bitmap.createScaledBitmap(camera,ow,oh,true);
        if(output==camera) output=camera.copy(Bitmap.Config.ARGB_8888,true);
        int[] pixels=new int[ow*oh]; output.getPixels(pixels,0,ow,0,0,ow,oh);
        float[] input=new float[INPUT*INPUT];
        int total=((w+TILE-1)/TILE)*((h+TILE-1)/TILE),done=0;
        try {
            for(int y=0;y<h;y+=TILE) for(int x=0;x<w;x+=TILE) {
                progress.tile(done,total);
                for(int iy=0;iy<INPUT;iy++) {
                    int row=Math.max(0,Math.min(h-1,y+iy-PAD))*w;
                    for(int ix=0;ix<INPUT;ix++) input[iy*INPUT+ix]=luma(source[row+Math.max(0,Math.min(w-1,x+ix-PAD))])/255f;
                }
                try(OnnxTensor tensor=OnnxTensor.createTensor(environment,FloatBuffer.wrap(input),new long[]{1,1,INPUT,INPUT});
                    OrtSession.Result result=session.run(Collections.singletonMap("input",tensor))) {
                    FloatBuffer prediction=((OnnxTensor)result.get(0)).getFloatBuffer();
                    int tw=Math.min(TILE,w-x)*2,th=Math.min(TILE,h-y)*2;
                    for(int iy=0;iy<th;iy++) for(int ix=0;ix<tw;ix++) {
                        int index=(y*2+iy)*ow+x*2+ix, color=pixels[index];
                        float predicted=prediction.get((iy+PAD*2)*OUTPUT+ix+PAD*2)*255f;
                        if(!Float.isFinite(predicted)) throw new IOException("增强模型返回了无效像素");
                        float delta=Math.max(-30,Math.min(30,predicted-luma(color)))*strength;
                        pixels[index]=0xff000000 | channel(((color>>16)&255)+delta)<<16 |
                                channel(((color>>8)&255)+delta)<<8 | channel((color&255)+delta);
                    }
                }
                progress.tile(++done,total);
            }
            output.setPixels(pixels,0,ow,0,0,ow,oh);
            return output;
        } catch(Exception | OutOfMemoryError error) { output.recycle(); throw error; }
    }

    private static float luma(int c) { return .299f*((c>>16)&255)+.587f*((c>>8)&255)+.114f*(c&255); }
    private static int channel(float v) { return Math.max(0,Math.min(255,Math.round(v))); }
    @Override public void close() throws OrtException { session.close(); }
}
