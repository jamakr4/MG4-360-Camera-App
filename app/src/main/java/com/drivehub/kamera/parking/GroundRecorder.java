package com.drivehub.kamera.parking;

import android.util.Log;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.zip.GZIPOutputStream;

/**
 * Dev: the ground pictures the guide's camera odometry works on, with the pose they were taken at,
 * so that why it lost the ground can be found at a desk instead of on the car. Grey, 5 cm a cell:
 * a number plate cannot be read on them.
 *
 * <p>Gzip of records: elapsed ms (long), pose x, y (mm) and heading (rad) in the start frame
 * (3 doubles), then GroundGrid.CELLS bytes of luma, row by row; a cell never seen is 0. Camera
 * thread only.
 */
final class GroundRecorder {
    private static final String TAG = "GroundRecorder";
    static final String SUFFIX = "-ground.gz";
    static final int KEEP_FILES = 10;
    /** A new picture after this much driving or turning, or this long standing; and no more than that many. */
    private static final double MOVED_MM = 150, TURNED_RAD = Math.toRadians(2);
    private static final long STANDING_MS = 10_000;
    private static final int MAX_PICTURES = 400;

    private final byte[] bytes = new byte[GroundGrid.CELLS];
    private DataOutputStream out;
    private double[] last;
    private long startMs, lastMs;
    private int pictures;

    void open(File dir, String stamp, long nowMs) {
        close();
        if (!dir.isDirectory() && !dir.mkdirs())
            return;
        try {
            // Flushed after each picture: the car may be switched off without stopping the guide.
            out = new DataOutputStream(new GZIPOutputStream(
                    new FileOutputStream(new File(dir, GuideTrace.PREFIX + stamp + SUFFIX)), 8192, true));
        } catch (IOException failure) {
            Log.w(TAG, "Cannot open the ground recording", failure);
        }
        startMs = nowMs;
        last = null;
        pictures = 0;
        File[] files = dir.listFiles((d, name) -> name.endsWith(SUFFIX));
        if (files == null)
            return;
        Arrays.sort(files, Comparator.comparing(File::getName).reversed());
        for (int i = KEEP_FILES; i < files.length; i++)
            if (!files[i].delete())
                Log.w(TAG, "Cannot delete " + files[i]);
    }

    void add(long nowMs, double[] pose, short[] luma) {
        if (out == null || pictures >= MAX_PICTURES || last != null && nowMs - lastMs < STANDING_MS
                && Math.hypot(pose[0] - last[0], pose[1] - last[1]) < MOVED_MM && Math.abs(pose[2] - last[2]) < TURNED_RAD)
            return;
        for (int i = 0; i < bytes.length; i++)
            bytes[i] = (byte) Math.max(0, luma[i]);
        try {
            out.writeLong(nowMs - startMs);
            for (int i = 0; i < 3; i++)
                out.writeDouble(pose[i]);
            out.write(bytes);
            out.flush();
            last = pose.clone();
            lastMs = nowMs;
            pictures++;
        } catch (IOException failure) {
            Log.w(TAG, "Ground recording failed", failure);
            close();
        }
    }

    void close() {
        DataOutputStream o = out;
        out = null;
        try {
            if (o != null)
                o.close();
        } catch (IOException failure) {
            Log.w(TAG, "Closing the ground recording", failure);
        }
    }
}
