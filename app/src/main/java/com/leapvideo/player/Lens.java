package com.leapvideo.player;

import android.content.SharedPreferences;

final class Lens {
    static final float DEFAULT_VIEW_FOV = 120f;
    float centerX = .5f, centerY = .5f, radius = .5f;
    float lensFov = 200f, viewFov = DEFAULT_VIEW_FOV, yaw, pitch, roll;
    int model;

    void reset() {
        centerX = centerY = radius = .5f;
        lensFov = 200; viewFov = DEFAULT_VIEW_FOV; yaw = pitch = roll = 0; model = 0;
    }

    void applyDrivingPreset(int index) {
        yaw = 0f;
        if (index == 1) { viewFov = 100f; pitch = 20f; }
        else if (index == 0) { viewFov = 100f; pitch = 12f; }
        else { viewFov = 105f; pitch = 12f; }
    }

    void load(SharedPreferences prefs, int index) {
        String p = "lens" + index + ".";
        centerX = prefs.getFloat(p + "cx", .5f);
        centerY = prefs.getFloat(p + "cy", .5f);
        radius = prefs.getFloat(p + "radius", .5f);
        lensFov = prefs.getFloat(p + "lensFov", 200);
        viewFov = prefs.getFloat(p + "viewFov", DEFAULT_VIEW_FOV);
        // Migrate only the old default; preserve custom zoom and camera calibration.
        if (!prefs.getBoolean("viewDefaultsV2",false) && Math.abs(viewFov-105f)<.001f)
            viewFov = DEFAULT_VIEW_FOV;
        yaw = prefs.getFloat(p + "yaw", 0);
        pitch = prefs.getFloat(p + "pitch", 0);
        roll = prefs.getFloat(p + "roll", 0);
        model = prefs.getInt(p + "model", 0);
    }

    void save(SharedPreferences.Editor editor, int index) {
        String p = "lens" + index + ".";
        editor.putFloat(p + "cx", centerX).putFloat(p + "cy", centerY)
                .putFloat(p + "radius", radius).putFloat(p + "lensFov", lensFov)
                .putFloat(p + "viewFov", viewFov).putFloat(p + "yaw", yaw)
                .putFloat(p + "pitch", pitch).putFloat(p + "roll", roll).putInt(p + "model", model);
    }
}
