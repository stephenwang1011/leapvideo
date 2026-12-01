package com.leapvideo.player;

import android.app.Instrumentation;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.os.*;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;

/** Archived device benchmark; results are retained in verification/ai/device-check.json. */
public final class AiDeviceCheck extends Instrumentation {
    @Override public void onCreate(Bundle arguments) { super.onCreate(arguments);start(); }
    @Override public void onStart() {
        Bundle result=new Bundle();
        try {
            Context context=getTargetContext();File source=new File(context.getFilesDir(),"video/current.mp4");
            if(!source.exists()) throw new IOException("Import the sample video before running this check.");
            File out=context.getExternalFilesDir("verification");if(out==null)throw new IOException("No output directory");out.mkdirs();
            String before=hash(source);JSONObject report=new JSONObject();JSONArray cameras=new JSONArray();
            MediaMetadataRetriever retriever=new MediaMetadataRetriever();retriever.setDataSource(source.getAbsolutePath());
            Bitmap frame=retriever.getFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST);retriever.release();
            if(frame==null) throw new IOException("Missing first source frame");
            try(AiUpscaler cpu=new AiUpscaler(context,true); AiUpscaler automatic=new AiUpscaler(context,false)) {
                for(int lens=0;lens<4;lens++) {
                    int w=frame.getWidth()/2,h=frame.getHeight()/2;
                    Bitmap crop=Bitmap.createBitmap(frame,lens%2*w,lens/2*h,w,h);
                    long start=SystemClock.elapsedRealtime();Bitmap enhanced=cpu.upscale(crop,.7f,(d,t) -> {});
                    long elapsed=SystemClock.elapsedRealtime()-start;
                    require(enhanced.getWidth()==w*2 && enhanced.getHeight()==h*2,"Invalid x2 output shape");
                    Bitmap baseline=Bitmap.createScaledBitmap(crop,w*2,h*2,true);
                    double difference=difference(baseline,enhanced);
                    require(difference>.01 && difference<15,"Unexpected enhancement difference: "+difference);
                    save(crop,new File(out,"lens"+lens+"-original.png"));
                    save(enhanced,new File(out,"lens"+lens+"-ai.png"));
                    long acceleratedStart=SystemClock.elapsedRealtime();Bitmap auto=automatic.upscale(crop,.7f,(d,t) -> {});
                    long acceleratedMs=SystemClock.elapsedRealtime()-acceleratedStart;
                    double acceleratorError=difference(enhanced,auto);
                    require(acceleratorError<2,"Execution-provider difference too large: "+acceleratorError);
                    cameras.put(new JSONObject().put("lens",lens).put("cpuMs",elapsed).put("automaticMs",acceleratedMs)
                            .put("automaticMode",automatic.mode).put("meanRgbChangeFromBilinear",difference).put("cpuAutomaticMeanError",acceleratorError));
                    crop.recycle();baseline.recycle();enhanced.recycle();auto.recycle();
                    sendStatus(1,bundle("progress","camera "+lens+" inference passed"));
                }
            } finally { frame.recycle(); }
            JSONArray videoChecks=new JSONArray();
            for(int lens=0;lens<4;lens++) {
                AiTranscoder.Result clip=AiTranscoder.run(context,source,new File(out,"lens"+lens+"-preview.mp4"),lens,0,120,25,false,.7f,(a,b,c,d,e,f)->{});
                require(clip.frames()==3,"Missing/repeated source frames: "+clip.frames());
                require(clip.startMs()==0 && clip.endMs()==120,"Timeline changed");
                videoChecks.put(new JSONObject().put("lens",lens).put("frames",clip.frames()).put("startMs",clip.startMs())
                        .put("endMs",clip.endMs()).put("width",clip.width()).put("height",clip.height()).put("elapsedMs",clip.elapsedMs()));
                sendStatus(1,bundle("progress","camera "+lens+" video encoding passed"));
            }
            require(before.equals(hash(source)),"Original source changed");
            report.put("passed",true).put("androidSdk",Build.VERSION.SDK_INT).put("device",Build.MODEL)
                    .put("sourceSha256",before).put("sourceUnchanged",true).put("cameras",cameras).put("videoChecks",videoChecks)
                    .put("limits","No real-time AI or plate-recognition claim. No physical vehicle tablet tested.");
            Files.write(new File(out,"device-check.json").toPath(),report.toString(2).getBytes(StandardCharsets.UTF_8));
            result.putString("report",report.toString());finish(-1,result);
        } catch(Throwable error) {
            result.putString("error",android.util.Log.getStackTraceString(error));finish(0,result);
        }
    }
    private static Bundle bundle(String key,String value) { Bundle bundle=new Bundle();bundle.putString(key,value);return bundle; }
    private static void require(boolean value,String message) throws IOException { if(!value)throw new IOException(message); }
    private static void save(Bitmap bitmap,File file) throws Exception {
        try(OutputStream stream=new FileOutputStream(file)) { if(!bitmap.compress(Bitmap.CompressFormat.PNG,100,stream)) throw new IOException("PNG failed"); }
    }
    private static double difference(Bitmap a,Bitmap b) {
        int[] x=new int[a.getWidth()*a.getHeight()],y=x.clone();
        a.getPixels(x,0,a.getWidth(),0,0,a.getWidth(),a.getHeight());b.getPixels(y,0,b.getWidth(),0,0,b.getWidth(),b.getHeight());
        long sum=0;
        for(int i=0;i<x.length;i++) for(int shift=0;shift<=16;shift+=8) sum+=Math.abs(((x[i]>>shift)&255)-((y[i]>>shift)&255));
        return sum/(double)(x.length*3L);
    }
    private static String hash(File file) throws Exception {
        MessageDigest digest=MessageDigest.getInstance("SHA-256");byte[] buffer=new byte[1024*1024];int n;
        try(InputStream stream=new FileInputStream(file)) { while((n=stream.read(buffer))!=-1) digest.update(buffer,0,n); }
        StringBuilder result=new StringBuilder();for(byte b:digest.digest())result.append(String.format(java.util.Locale.ROOT,"%02x",b&255));return result.toString();
    }
}
