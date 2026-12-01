package com.leapvideo.player;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import android.util.Log;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.concurrent.*;

// Archived experiment, outside Android source sets.
public final class AiService extends Service {
    static final String CANCEL="com.leapvideo.player.CANCEL_AI";
    static final String[] NAMES={"前方","后方","左侧","右侧"};
    static final class State {
        volatile boolean running,cancelled,success;
        volatile int percent,lens;
        volatile String message="",id="",error="";
        volatile AiTranscoder.Result result;
    }
    static volatile State state=new State();
    private final ExecutorService executor=Executors.newSingleThreadExecutor();
    private final Handler handler=new Handler(Looper.getMainLooper());
    private Future<?> task;
    private volatile Thread worker;
    private long lastNotification;

    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        if(intent!=null && CANCEL.equals(intent.getAction())) {
            state.cancelled=true;
            if(worker!=null) worker.interrupt();
            if(!state.running) stopSelf();
            return START_NOT_STICKY;
        }
        if(intent==null || state.running) return START_NOT_STICKY;
        State next=new State(); next.running=true;next.lens=intent.getIntExtra("lens",0);
        next.id=Long.toString(System.currentTimeMillis());next.message="正在初始化本机增强";state=next;
        NotificationManager manager=getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel("ai","本机视频增强",NotificationManager.IMPORTANCE_LOW));
        try {
            if(Build.VERSION.SDK_INT>=35) startForeground(7,notification(next),ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING);
            else if(Build.VERSION.SDK_INT>=29) startForeground(7,notification(next),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(7,notification(next));
        } catch(RuntimeException error) {
            next.error="无法启动本机增强服务："+error.getMessage();next.running=false;stopSelf();return START_NOT_STICKY;
        }
        long start=intent.getLongExtra("startMs",0),duration=intent.getLongExtra("durationMs",3000);
        int fps=intent.getIntExtra("fps",25);boolean compatible=intent.getBooleanExtra("compatible",false);
        float strength=intent.getFloatExtra("strength",.7f);
        task=executor.submit(() -> {
            worker=Thread.currentThread();
            File temporary=new File(AiCache.directory(this),"processing-"+next.id+".tmp.mp4");
            File source=new File(getFilesDir(),"video/current.mp4");String sourceKey=AiCache.key(source);
            try {
                if(next.cancelled) throw new InterruptedIOException("已取消");
                AiTranscoder.Result result=AiTranscoder.run(this,source,temporary,next.lens,start,duration,fps,compatible,strength,
                        (frame,frames,tile,tiles,elapsed,mode) -> {
                            if(next.cancelled || Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
                            double fraction=frame+(tiles>0 ? (double)tile/tiles : 0);
                            next.percent=(int)Math.min(99,100*fraction/Math.max(1,frames));
                            long remaining=fraction>0 ? Math.max(0,(long)(elapsed*(frames/fraction-1))) : -1;
                            next.message=NAMES[next.lens]+" · "+frame+"/"+frames+" 帧 · "+mode+
                                    (remaining>=0 ? " · 预计剩余 "+time(remaining) : " · 正在测算耗时");
                            if(SystemClock.elapsedRealtime()-lastNotification>1200) {
                                lastNotification=SystemClock.elapsedRealtime();
                                if(Build.VERSION.SDK_INT<33 || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED)
                                    manager.notify(7,notification(next));
                            }
                        });
                if(next.cancelled || Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
                if(!sourceKey.equals(AiCache.key(source))) throw new IOException("原视频已改变，请重新生成增强版");
                AiCache.save(this,source,next.lens,temporary,result.startMs(),result.endMs(),result.width(),result.height());
                next.result=result;next.success=true;next.percent=100;next.message=NAMES[next.lens]+"增强已完成";
                JSONObject report=new JSONObject().put("success",true).put("lens",next.lens).put("frames",result.frames())
                        .put("startMs",result.startMs()).put("endMs",result.endMs()).put("width",result.width())
                        .put("height",result.height()).put("elapsedMs",result.elapsedMs()).put("mode",result.mode());
                Files.write(new File(AiCache.directory(this),"last-job.json").toPath(),report.toString(2).getBytes(StandardCharsets.UTF_8));
            } catch(Exception | OutOfMemoryError error) {
                next.error=next.cancelled || error instanceof InterruptedIOException ? "已取消增强" :
                        error instanceof OutOfMemoryError ? "本机可用内存不足，请关闭其他应用后重试" : "增强失败："+error.getMessage();
                Log.w("LeapVideoAI",next.error,error);
            } finally {
                temporary.delete();next.running=false;worker=null;
                handler.post(() -> { stopForeground(STOP_FOREGROUND_REMOVE);stopSelf(startId); });
            }
        });
        return START_NOT_STICKY;
    }
    private Notification notification(State s) {
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent cancel=PendingIntent.getService(this,1,new Intent(this,AiService.class).setAction(CANCEL),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this,"ai").setSmallIcon(android.R.drawable.ic_menu_slideshow)
                .setContentTitle("四目视界 · 本机增强").setContentText(s.message).setContentIntent(open)
                .setOngoing(true).setOnlyAlertOnce(true).setProgress(100,s.percent,s.percent==0)
                .addAction(new Notification.Action.Builder(null,"取消",cancel).build()).build();
    }
    private static String time(long millis) {
        long seconds=millis/1000;
        return seconds>=3600 ? String.format(Locale.ROOT,"%d小时%02d分",seconds/3600,seconds/60%60) :
                seconds>=60 ? String.format(Locale.ROOT,"%d分%02d秒",seconds/60,seconds%60) : seconds+"秒";
    }
    @Override public void onDestroy() {
        if(task!=null && state.running) { state.cancelled=true;task.cancel(true); }
        executor.shutdownNow();super.onDestroy();
    }
}
