package com.leapvideo.player;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.*;

final class Recording {
    static final String[] FOLDERS={"driverecord","sentinel"};
    static final String[] LABELS={"行车录像","哨兵录像"};
    private static final Pattern STAMP=Pattern.compile("(?<![0-9])(20[0-9]{2})[-_]?([01][0-9])[-_]?([0-3][0-9])(?:[T_ -]?([0-2][0-9])[:_-]?([0-5][0-9])[:_-]?([0-5][0-9]))?(?![0-9])");
    final String uri, name, date, time;
    final int kind;
    final long size, order;

    Recording(String uri,String name,String parent,int kind,long size,long modified) {
        this.uri=uri; this.name=name; this.kind=kind; this.size=size;
        LocalDateTime stamp=parseStamp(name);
        boolean namedTime=stamp!=null && hasTime(name);
        if(stamp==null) stamp=parseStamp(parent);
        if(stamp!=null) {
            date=stamp.toLocalDate().toString();
            time=namedTime ? stamp.toLocalTime().format(DateTimeFormatter.ofPattern("HH:mm:ss")) : "时间未知";
            order=stamp.toEpochSecond(ZoneOffset.UTC);
        } else if(modified>0) {
            LocalDateTime value=Instant.ofEpochMilli(modified).atZone(ZoneId.systemDefault()).toLocalDateTime();
            date=value.toLocalDate().toString(); time=value.toLocalTime().format(DateTimeFormatter.ofPattern("HH:mm:ss"));
            order=value.toEpochSecond(ZoneOffset.UTC);
        } else { date="日期未知"; time="时间未知"; order=Long.MIN_VALUE; }
    }

    static LocalDateTime parseStamp(String text) {
        Matcher m=STAMP.matcher(text);
        while(m.find()) try {
            return LocalDateTime.of(Integer.parseInt(m.group(1)),Integer.parseInt(m.group(2)),Integer.parseInt(m.group(3)),
                    m.group(4)==null ? 0 : Integer.parseInt(m.group(4)),
                    m.group(5)==null ? 0 : Integer.parseInt(m.group(5)),m.group(6)==null ? 0 : Integer.parseInt(m.group(6)));
        } catch(DateTimeException ignored) { }
        return null;
    }
    private static boolean hasTime(String name) {
        Matcher m=STAMP.matcher(name); return m.find() && m.group(4)!=null;
    }
    static int kind(String folder) {
        for(int i=0;i<FOLDERS.length;i++) if(FOLDERS[i].equalsIgnoreCase(folder)) return i;
        return -1;
    }
    static boolean supported(String name) {
        String s=name.toLowerCase(Locale.ROOT);
        return s.endsWith(".h264") || s.endsWith(".264") || s.endsWith(".avc") || s.endsWith(".mp4");
    }
    static final Comparator<Recording> NEWEST=Comparator.comparingLong((Recording r)->r.order).reversed()
            .thenComparing(r->r.name,Comparator.reverseOrder()).thenComparing(r->r.uri);
}
