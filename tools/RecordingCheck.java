package com.leapvideo.player;

import java.time.*;
import java.util.*;

public final class RecordingCheck {
    private static int checks;
    private static void check(boolean condition,String message) {
        if(!condition) throw new AssertionError(message);
        checks++; System.out.println("PASS: "+message);
    }
    public static void main(String[] args) {
        Recording a=new Recording("a","2026-11-07_163334Z+0800_0027.h264","",0,100,0);
        check(a.date.equals("2026-11-07") && a.time.equals("16:33:34"),"Raw recorder filename timestamp");
        Recording b=new Recording("b","20261108_120000.MP4","",1,100,0);
        check(b.date.equals("2026-11-08") && b.time.equals("12:00:00"),"Compact filename date/time");
        Recording c=new Recording("c","clip.mp4","driverecord/2026-11-09",0,100,0);
        check(c.date.equals("2026-11-09") && c.time.equals("时间未知"),"Parent date without invented time");
        long fallback=ZonedDateTime.of(2026,11,10,4,5,6,0,ZoneId.systemDefault()).toInstant().toEpochMilli();
        Recording d=new Recording("d","2026-02-30_bad.mp4","",0,100,fallback);
        check(d.date.equals("2026-11-10") && d.time.equals("04:05:06"),"Invalid date falls back to file timestamp");
        Recording e=new Recording("e","clip.h264","",0,100,0);
        check(e.date.equals("日期未知"),"Unknown timestamps stay unknown");
        check(Recording.kind("DRIVERECORD")==0 && Recording.kind("sentinel")==1 && Recording.kind("DCIM")==-1,"Folder classification and unrelated folder rejection");
        check(Recording.supported("clip.H264") && Recording.supported("clip.mp4") && !Recording.supported("clip.h264.tmp") && !Recording.supported("thumbnail.jpg"),"Supported recordings only");
        List<Recording> values=new ArrayList<>(Arrays.asList(e,a,d,b,c)); values.sort(Recording.NEWEST);
        check(values.get(0)==d && values.get(4)==e,"Newest first, unknown last");
        Recording first=new Recording("f","2026-11-10_150000.h264","",0,10,0);
        Recording last=new Recording("g","2026-11-10_160000.h264","",0,10,0);
        check(Recording.NEWEST.compare(last,first)<0,"Same-date time ordering");
        check(Recording.parseStamp("2026-13-01")==null && Recording.parseStamp("2026-11-10_250000")==null,"Reject impossible date/time values");
        System.out.println("PASSED "+checks+" checks");
    }
}
