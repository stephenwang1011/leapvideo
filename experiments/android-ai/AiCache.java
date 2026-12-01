package com.leapvideo.player;

import android.content.Context;
import android.util.AtomicFile;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

// Archived experiment, outside Android source sets.
final class AiCache {
    record Clip(File file,long startMs,long endMs,int width,int height) {
        boolean contains(long position) { return position>=startMs && position<endMs; }
    }
    static File directory(Context context) {
        File directory=new File(context.getFilesDir(),"ai");
        if(!directory.exists()) directory.mkdirs();
        return directory;
    }
    static String key(File source) { return source.length()+"-"+source.lastModified(); }
    static Clip load(Context context,File source,int lens) {
        if(source==null || lens<0 || lens>3) return null;
        File dir=directory(context),video=new File(dir,"lens"+lens+".mp4");
        if(!video.exists()) return null;
        try {
            JSONObject data=new JSONObject(new String(Files.readAllBytes(new File(dir,"lens"+lens+".json").toPath()),StandardCharsets.UTF_8));
            if(!key(source).equals(data.getString("source"))) return null;
            long start=data.getLong("startMs"),end=data.getLong("endMs");
            int w=data.getInt("width"),h=data.getInt("height");
            if(start<0 || end<=start || w<2 || h<2) return null;
            return new Clip(video,start,end,w,h);
        } catch(Exception ignored) { return null; }
    }
    static void save(Context context,File source,int lens,File temporary,long startMs,long endMs,int w,int h) throws Exception {
        File dir=directory(context),target=new File(dir,"lens"+lens+".mp4");
        Files.move(temporary.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING);
        JSONObject data=new JSONObject().put("source",key(source)).put("startMs",startMs).put("endMs",endMs)
                .put("width",w).put("height",h).put("model","FSRCNN x2");
        AtomicFile atomic=new AtomicFile(new File(dir,"lens"+lens+".json"));
        FileOutputStream stream=atomic.startWrite();
        try { stream.write(data.toString().getBytes(StandardCharsets.UTF_8)); atomic.finishWrite(stream); }
        catch(Exception e) { atomic.failWrite(stream); throw e; }
    }
    static void clear(Context context) {
        File dir=directory(context);
        for(int i=0;i<4;i++) { new File(dir,"lens"+i+".json").delete(); new File(dir,"lens"+i+".mp4").delete(); }
    }
}
