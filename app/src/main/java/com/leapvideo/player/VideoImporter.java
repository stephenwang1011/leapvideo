package com.leapvideo.player;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.Locale;

final class VideoImporter {
    interface Progress { void update(String message); }
    record Result(File file, String name, boolean raw) {}

    @android.annotation.SuppressLint("UsableSpace") // Intentionally conservative; importing never requires reclaiming other apps' cache.
    static Result prepare(Context context, Uri uri, int fps, Progress progress) throws Exception {
        String name = uri.getLastPathSegment();
        if ("content".equals(uri.getScheme())) {
            try (Cursor cursor = context.getContentResolver().query(uri,
                    new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
            }
        }
        if (name == null) name = "video";
        File dir = new File(context.getFilesDir(), "video");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建视频缓存");
        File source = new File(dir, "source.tmp");
        File output = new File(dir, "playback.tmp.mp4");
        boolean completed = false;
        try {
            progress.update("正在读取视频");
            try (InputStream input = context.getContentResolver().openInputStream(uri);
                 OutputStream stream = new BufferedOutputStream(new FileOutputStream(source))) {
                if (input == null) throw new IOException("无法打开视频");
                byte[] buffer = new byte[1024 * 1024];
                long total = 0;
                int n;
                while ((n = input.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                    if (dir.getUsableSpace() < n + 8L * 1024 * 1024) throw new IOException("存储空间不足");
                    stream.write(buffer, 0, n);
                    total += n;
                    progress.update("正在读取视频 · " + total / (1024 * 1024) + " MB");
                }
            }
            boolean raw = isAnnexB(source, name);
            File ready;
            if (raw) {
                if (dir.getUsableSpace() < source.length() + 16L * 1024 * 1024)
                    throw new IOException("存储空间不足，裸码流需要额外的无损封装空间");
                progress.update("正在无损封装 H.264 · " + fps + " fps");
                H264Remuxer.wrap(source, output, fps);
                ready = output;
            } else ready = source;
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            File target = new File(dir, "current.mp4");
            if (target.exists() && !target.delete()) throw new IOException("无法替换视频缓存");
            if (!ready.renameTo(target)) throw new IOException("无法保存视频缓存");
            completed = true;
            return new Result(target, name, raw);
        } finally {
            source.delete();
            output.delete();
            if (!completed) progress.update("视频导入未完成");
        }
    }

    private static boolean isAnnexB(File source, String name) throws IOException {
        byte[] header = new byte[16];
        int n;
        try (InputStream stream = new FileInputStream(source)) { n = stream.read(header); }
        for (int i = 0; i < Math.min(n - 3, 12); i++) {
            if (header[i] == 0 && header[i + 1] == 0 &&
                    (header[i + 2] == 1 || (header[i + 2] == 0 && header[i + 3] == 1))) return true;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".h264") || lower.endsWith(".264") || lower.endsWith(".avc");
    }
}
