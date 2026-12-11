package com.drivehub.kamera.parking;

import android.content.Context;
import android.os.Environment;
import com.drivehub.kamera.helper.vehiclesensors.SystemPropertiesHelper;
import com.drivehub.kamera.helper.vehiclesensors.VehicleSpeedReader;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Dev: plays a recorded manoeuvre in a loop in place of the PDC sources and feeds the
 * odometry, so parking features can be checked on the emulator or a parked car. It
 * runs only in P, or with no gear at all (emulator), and with the car still: a replayed
 * obstacle must never stand in for a real one. Source: Download/evsuite-replay.csv, else the newest recording, else
 * the bundled sample.
 */
public final class ManoeuvreReplay {
    static final String DOWNLOAD_NAME = "evsuite-replay.csv", ASSET = "replay/sample-manoeuvre.csv";
    static final int PARK_GEAR = 1, REVERSE_GEAR = 2;
    private static volatile List<ManoeuvreLog> rows;
    private static volatile boolean enabled;
    private static volatile String source = "off";
    private static volatile float steerDeg = Float.NaN, speedKmh = Float.NaN;
    private static volatile int gear = -1;
    private static long startMs, lastOffset = -1;

    private ManoeuvreReplay() {
    }

    /** Main thread, on the Dev switch. */
    public static synchronized void sync(Context context, boolean on) {
        if (on == enabled)
            return;
        if (!on) {
            enabled = false;
            rows = null;
            source = "off";
            return;
        }
        List<ManoeuvreLog> loaded = load(context.getApplicationContext());
        if (loaded.size() < 2) {
            source = "nothing to replay";
            return;
        }
        rows = loaded;
        startMs = android.os.SystemClock.elapsedRealtime();
        lastOffset = -1;
        enabled = true;
    }

    public static String source() {
        return source;
    }

    /** Steering angle of the row last replayed, SAIC degrees; NaN before the first row. */
    public static float steerDeg() {
        return steerDeg;
    }

    /** Gear of the row last replayed, the car's own value; -1 before the first row. */
    public static int gear() {
        return gear;
    }

    /** Speed of the row last replayed, km/h; NaN before the first row. */
    public static float speedKmh() {
        return speedKmh;
    }

    /** Replaying, and the real car is in P (or reports no gear: emulator) and not moving. */
    public static boolean active() {
        if (!enabled)
            return false;
        return carAllows(SystemPropertiesHelper.getInt("arcsoft.avm.mCurCarGear", -1),
                VehicleSpeedReader.readSpeedKmhOrNaN());
    }

    static boolean carAllows(int gear, float speedKmh) {
        return (gear == PARK_GEAR || gear <= 0) && (Float.isNaN(speedKmh) || speedKmh < 1);
    }

    /** The row for this instant; restarts the odometry when the loop wraps. */
    public static synchronized ManoeuvreLog step(long nowMs) {
        List<ManoeuvreLog> r = rows;
        if (!enabled || r == null)
            return null;
        long first = r.get(0).tMs, span = r.get(r.size() - 1).tMs - first + 100;
        long offset = (nowMs - startMs) % span;
        if (offset < lastOffset)
            ManoeuvreRecorder.odometry().reset();
        lastOffset = offset;
        ManoeuvreLog row = rowAt(r, first + offset);
        steerDeg = row.steerDeg;
        speedKmh = row.speedKmh;
        gear = row.gear;
        ManoeuvreRecorder.odometry().update(nowMs, row.gear, row.rearLeftKmh(), row.rearRightKmh(), row.speedKmh, row.steerDeg);
        return row;
    }

    /** Last row at or before t; rows are in time order. */
    static ManoeuvreLog rowAt(List<ManoeuvreLog> r, long t) {
        int low = 0, high = r.size() - 1;
        while (low < high) {
            int mid = (low + high + 1) >>> 1;
            if (r.get(mid).tMs <= t)
                low = mid;
            else
                high = mid - 1;
        }
        return r.get(low);
    }

    private static List<ManoeuvreLog> load(Context context) {
        File download = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                DOWNLOAD_NAME);
        try {
            if (download.isFile()) {
                source = download.getPath();
                return parse(new FileInputStream(download));
            }
            File[] recorded = ManoeuvreRecorder.directory(context).listFiles((d, n) -> n.endsWith(".csv"));
            if (recorded != null && recorded.length > 0) {
                Arrays.sort(recorded, (a, b) -> b.getName().compareTo(a.getName()));
                source = recorded[0].getName();
                return parse(new FileInputStream(recorded[0]));
            }
            source = "bundled sample";
            return parse(context.getAssets().open(ASSET));
        } catch (IOException failure) {
            source = "cannot read: " + failure.getMessage();
            return new ArrayList<>();
        }
    }

    static List<ManoeuvreLog> parse(InputStream input) throws IOException {
        List<ManoeuvreLog> out = new ArrayList<>();
        try (BufferedReader lines = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            String line;
            while ((line = lines.readLine()) != null) {
                ManoeuvreLog row = ManoeuvreLog.parse(line);
                if (row != null && (out.isEmpty() || row.tMs > out.get(out.size() - 1).tMs))
                    out.add(row);
            }
        }
        return out;
    }
}
