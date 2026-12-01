package com.leapvideo.player;

import org.mp4parser.Container;
import org.mp4parser.boxes.sampleentry.VisualSampleEntry;
import org.mp4parser.muxer.FileDataSourceImpl;
import org.mp4parser.muxer.Movie;
import org.mp4parser.muxer.builder.DefaultMp4Builder;
import org.mp4parser.muxer.tracks.h264.H264TrackImpl;
import java.io.*;
import java.nio.channels.FileChannel;

public final class H264Remuxer {
    private H264Remuxer() { }

    public static int wrap(File source, File output, int fps) throws IOException {
        if (fps <= 0 || fps > 120) throw new IllegalArgumentException("Invalid frame rate");
        try (FileDataSourceImpl data = new FileDataSourceImpl(source)) {
            H264TrackImpl track = new H264TrackImpl(data, "und", fps, 1);
            if (track.getSamples().isEmpty()) throw new IOException("H.264 没有可播放的帧");
            // mp4parser 1.9.56 initializes avc1 before reading SPS dimensions; Android requires them in stsd.
            VisualSampleEntry entry = (VisualSampleEntry)track.getSampleEntries().get(0);
            entry.setWidth((int)track.getTrackMetaData().getWidth());
            entry.setHeight((int)track.getTrackMetaData().getHeight());
            Movie movie = new Movie(); movie.addTrack(track);
            Container container = new DefaultMp4Builder().build(movie);
            try (FileOutputStream out = new FileOutputStream(output);
                 FileChannel channel = out.getChannel()) { container.writeContainer(channel); }
            return track.getSamples().size();
        }
    }
}
