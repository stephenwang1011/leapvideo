package com.leapvideo.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.*;
import android.os.Build;
import android.os.SystemClock;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;

/** Archived phone-only transcoder experiment; not part of the release APK. */
final class AiTranscoder {
    interface Progress {
        void update(int frame,int frames,int tile,int tiles,long elapsedMs,String mode) throws InterruptedIOException;
    }
    record Result(long startMs,long endMs,int width,int height,int frames,long elapsedMs,String mode) {}

    @android.annotation.SuppressLint("UsableSpace")
    static Result run(Context context,File source,File output,int lens,long startMs,long durationMs,
                      int fallbackFps,boolean compatible,float strength,Progress progress) throws Exception {
        if(lens<0 || lens>3 || source.equals(output)) throw new IOException("无效的增强目标");
        long started=SystemClock.elapsedRealtime();
        MediaExtractor extractor=new MediaExtractor();
        List<Long> times=new ArrayList<>(); MediaFormat format=null;
        try {
            extractor.setDataSource(source.getAbsolutePath());
            for(int i=0;i<extractor.getTrackCount();i++) {
                MediaFormat f=extractor.getTrackFormat(i);
                if(f.getString(MediaFormat.KEY_MIME).startsWith("video/")) { format=f; extractor.selectTrack(i); break; }
            }
            if(format==null) throw new IOException("视频中没有图像轨道");
            do { long t=extractor.getSampleTime(); if(t>=0) times.add(t); } while(extractor.advance());
        } finally { extractor.release(); }
        Collections.sort(times);
        if(times.isEmpty()) throw new IOException("没有可增强的视频帧");
        int w=format.getInteger(MediaFormat.KEY_WIDTH)/2,h=format.getInteger(MediaFormat.KEY_HEIGHT)/2;
        if(w<2 || h<2 || w*2!=format.getInteger(MediaFormat.KEY_WIDTH) || h*2!=format.getInteger(MediaFormat.KEY_HEIGHT))
            throw new IOException("需要 2×2 排列的四目视频");
        if(format.containsKey(MediaFormat.KEY_COLOR_TRANSFER) && format.getInteger(MediaFormat.KEY_COLOR_TRANSFER)>=6)
            throw new IOException("当前增强仅支持 SDR 视频，原片仍可正常播放");
        long interval=times.size()>1 ? Math.max(1,times.get(times.size()-1)/(times.size()-1)) : 1_000_000L/fallbackFps;
        long lastEnd=times.get(times.size()-1)+interval;
        long requestedStart=Math.max(0,startMs*1000),requestedEnd=durationMs>0 ? Math.min(lastEnd,requestedStart+durationMs*1000) : lastEnd;
        List<Integer> indices=new ArrayList<>();
        for(int i=0;i<times.size();i++) if(times.get(i)>=requestedStart && times.get(i)<requestedEnd) indices.add(i);
        if(indices.isEmpty()) throw new IOException("所选时间段没有视频帧");
        long begin=times.get(indices.get(0)),end=Math.min(lastEnd,times.get(indices.get(indices.size()-1))+interval);
        int rate=(int)Math.max(1,Math.min(120,Math.round(1_000_000.0/interval)));
        int ow=w*2,oh=h*2;
        long estimate=(end-begin)*Math.max(2_000_000L,(long)ow*oh*5)/8_000_000L+32L*1024*1024;
        if(output.getParentFile().getUsableSpace()<estimate) throw new IOException("增强缓存空间不足");
        boolean success=false;
        MediaMetadataRetriever retriever=new MediaMetadataRetriever();
        try(AiUpscaler model=new AiUpscaler(context,compatible);
            Encoder writer=new Encoder(output,ow,oh,rate,source)) {
            retriever.setDataSource(source.getAbsolutePath());
            int done=0;
            for(int index:indices) {
                final int frameNumber=done;
                progress.update(done,indices.size(),0,0,SystemClock.elapsedRealtime()-started,model.mode);
                if(output.getParentFile().getUsableSpace()<16L*1024*1024) throw new IOException("存储空间不足，已停止增强");
                Bitmap full=Build.VERSION.SDK_INT>=28 ? retriever.getFrameAtIndex(index) :
                        retriever.getFrameAtTime(times.get(index),MediaMetadataRetriever.OPTION_CLOSEST);
                if(full==null) throw new IOException("无法解码第 "+(index+1)+" 帧");
                Bitmap camera=null,enhanced=null;
                try {
                    if(full.getWidth()!=w*2 || full.getHeight()!=h*2) throw new IOException("当前增强不支持带旋转标记的四目视频");
                    camera=Bitmap.createBitmap(full,lens%2*w,lens/2*h,w,h);
                    enhanced=model.upscale(camera,strength,(tile,tiles) -> progress.update(frameNumber,indices.size(),tile,tiles,
                            SystemClock.elapsedRealtime()-started,model.mode));
                    writer.write(enhanced,times.get(index)-begin);
                } finally {
                    if(enhanced!=null) enhanced.recycle();
                    if(camera!=null && camera!=full) camera.recycle(); full.recycle();
                }
                progress.update(++done,indices.size(),0,0,SystemClock.elapsedRealtime()-started,model.mode);
            }
            writer.finish(begin,end);
            validate(output,indices.size(),ow,oh,end-begin);
            success=true;
            return new Result(begin/1000,end/1000,ow,oh,indices.size(),SystemClock.elapsedRealtime()-started,model.mode);
        } finally { retriever.release();if(!success) output.delete(); }
    }

    private static void validate(File output,int expected,int w,int h,long durationUs) throws Exception {
        MediaExtractor check=new MediaExtractor();
        try {
            check.setDataSource(output.getAbsolutePath()); int count=0; long last=-1;
            for(int i=0;i<check.getTrackCount();i++) {
                MediaFormat f=check.getTrackFormat(i);
                if(f.getString(MediaFormat.KEY_MIME).startsWith("video/")) {
                    if(f.getInteger(MediaFormat.KEY_WIDTH)!=w || f.getInteger(MediaFormat.KEY_HEIGHT)!=h) throw new IOException("增强尺寸校验失败");
                    check.selectTrack(i); break;
                }
            }
            do {
                long pts=check.getSampleTime(); if(pts<0) break;
                if(pts<last) throw new IOException("增强视频时间戳校验失败");
                last=pts; count++;
            } while(check.advance());
            if(count!=expected || last>=durationUs) throw new IOException("增强视频帧数校验失败");
        } finally { check.release(); }
    }

    private static final class Encoder implements AutoCloseable {
        final MediaCodec codec;
        final MediaMuxer muxer;
        final int w,h;
        final File source;
        final List<Integer> audioSource=new ArrayList<>(),audioOutput=new ArrayList<>();
        final MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
        boolean started,stopped,eos; int track=-1;

        Encoder(File output,int w,int h,int rate,File source) throws Exception {
            this.w=w;this.h=h;this.source=source;
            MediaFormat f=MediaFormat.createVideoFormat("video/avc",w,h);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            f.setInteger(MediaFormat.KEY_BIT_RATE,(int)Math.max(2_000_000L,Math.min(40_000_000L,(long)w*h*5)));
            f.setInteger(MediaFormat.KEY_FRAME_RATE,rate); f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1);
            f.setInteger(MediaFormat.KEY_COLOR_STANDARD,MediaFormat.COLOR_STANDARD_BT601_PAL);
            f.setInteger(MediaFormat.KEY_COLOR_RANGE,MediaFormat.COLOR_RANGE_LIMITED);
            f.setInteger(MediaFormat.KEY_COLOR_TRANSFER,MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
            String name=new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(f);
            if(name==null) throw new IOException("本机编码器不支持增强后的 "+w+"×"+h+"，原片仍可播放");
            codec=MediaCodec.createByCodecName(name);
            MediaMuxer candidate=null;
            try {
                codec.configure(f,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE); codec.start();
                candidate=new MediaMuxer(output.getAbsolutePath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                MediaExtractor audio=new MediaExtractor();
                try {
                    audio.setDataSource(source.getAbsolutePath());
                    for(int i=0;i<audio.getTrackCount();i++) {
                        MediaFormat af=audio.getTrackFormat(i);
                        if(af.getString(MediaFormat.KEY_MIME).startsWith("audio/")) {
                            audioSource.add(i); audioOutput.add(candidate.addTrack(af));
                        }
                    }
                } finally { audio.release(); }
            } catch(Exception | Error e) { codec.release(); if(candidate!=null) candidate.release(); throw e; }
            muxer=candidate;
        }

        void write(Bitmap bitmap,long pts) throws Exception {
            int index=input();
            try(Image image=codec.getInputImage(index)) {
                if(image==null) throw new IOException("本机编码器不支持 YUV 图像输入");
                int[] pixels=new int[w*h]; bitmap.getPixels(pixels,0,w,0,0,w,h);
                Image.Plane[] planes=image.getPlanes();
                for(int y=0;y<h;y++) for(int x=0;x<w;x++) {
                    int c=pixels[y*w+x],r=(c>>16)&255,g=(c>>8)&255,b=c&255;
                    put(planes[0],x,y,((66*r+129*g+25*b+128)>>8)+16);
                    if((x&1)==0 && (y&1)==0) {
                        int r4=0,g4=0,b4=0;
                        for(int dy=0;dy<2;dy++) for(int dx=0;dx<2;dx++) {
                            int rgb=pixels[(y+dy)*w+x+dx]; r4+=(rgb>>16)&255;g4+=(rgb>>8)&255;b4+=rgb&255;
                        }
                        r4=(r4+2)/4;g4=(g4+2)/4;b4=(b4+2)/4;
                        put(planes[1],x/2,y/2,((-38*r4-74*g4+112*b4+128)>>8)+128);
                        put(planes[2],x/2,y/2,((112*r4-94*g4-18*b4+128)>>8)+128);
                    }
                }
            }
            codec.queueInputBuffer(index,0,w*h*3/2,pts,0); drain(false);
        }
        private static void put(Image.Plane plane,int x,int y,int value) {
            ByteBuffer data=plane.getBuffer();
            data.put(data.position()+y*plane.getRowStride()+x*plane.getPixelStride(),(byte)Math.max(0,Math.min(255,value)));
        }
        private int input() throws Exception {
            long deadline=SystemClock.elapsedRealtime()+30_000;
            while(SystemClock.elapsedRealtime()<deadline) {
                if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                int index=codec.dequeueInputBuffer(10_000); if(index>=0) return index; drain(false);
            }
            throw new IOException("视频编码器等待超时");
        }
        private void drain(boolean wait) throws Exception {
            long deadline=SystemClock.elapsedRealtime()+30_000;
            do {
                int index=codec.dequeueOutputBuffer(info,wait ? 10_000 : 0);
                if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if(started) throw new IOException("编码格式意外改变");
                    track=muxer.addTrack(codec.getOutputFormat());muxer.start();started=true;
                } else if(index>=0) {
                    try {
                        if((info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0 && info.size>0) {
                            if(!started) throw new IOException("编码器没有输出格式");
                            ByteBuffer data=codec.getOutputBuffer(index);
                            data.position(info.offset);data.limit(info.offset+info.size);muxer.writeSampleData(track,data,info);
                        }
                        eos=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
                    } finally { codec.releaseOutputBuffer(index,false); }
                } else if(!wait) return;
                if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            } while(!eos && SystemClock.elapsedRealtime()<deadline);
            if(wait && !eos) throw new IOException("视频编码收尾超时");
        }
        void finish(long start,long end) throws Exception {
            codec.queueInputBuffer(input(),0,0,end-start,MediaCodec.BUFFER_FLAG_END_OF_STREAM);drain(true);
            for(int i=0;i<audioSource.size();i++) {
                MediaExtractor audio=new MediaExtractor();
                try {
                    audio.setDataSource(source.getAbsolutePath());audio.selectTrack(audioSource.get(i));
                    audio.seekTo(start,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                    ByteBuffer buffer=ByteBuffer.allocateDirect(2*1024*1024);MediaCodec.BufferInfo ai=new MediaCodec.BufferInfo();
                    while(audio.getSampleTime()>=0 && audio.getSampleTime()<end) {
                        long pts=audio.getSampleTime();
                        if(pts>=start) {
                            buffer.clear();int size=audio.readSampleData(buffer,0);if(size<0)break;
                            ai.set(0,size,pts-start,0);muxer.writeSampleData(audioOutput.get(i),buffer,ai);
                        }
                        if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                        if(!audio.advance()) break;
                    }
                } finally { audio.release(); }
            }
            muxer.stop();stopped=true;
        }
        @Override public void close() {
            try { codec.stop(); } catch(RuntimeException ignored) {} finally { codec.release(); }
            try { if(started && !stopped) muxer.stop(); } catch(RuntimeException ignored) {} finally { muxer.release(); }
        }
    }
}
