package com.drivehub.kamera.parking;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import com.drivehub.kamera.helper.vehiclesensors.SystemPropertiesHelper;
import com.drivehub.kamera.helper.vehiclesensors.VehicleSpeedReader;
import com.drivehub.kamera.signal.SignalService;
import com.drivehub.kamera.steering.SteeringReader;
import com.drivehub.kamera.steering.SteeringSnapshot;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Dev: writes every manoeuvre (R, or a known speed above 0 and at most 10 km/h) as a 100 ms CSV of
 * gear, speed, steering, wheel speeds and both PDC rows, so one car session gives the data
 * the parking features are then developed and tested against offline (ManoeuvreReplay).
 * Read-only. The ten newest files are kept and go out with the OEM diagnostic export.
 */
public final class ManoeuvreRecorder {
    private static final String TAG = "ManoeuvreRecorder";
    static final long TICK_MS = 100, END_AFTER_MS = 3000;
    /** A car standing in P, N or D this long has finished its manoeuvre (car log 2026-12-03: 235 s in N). */
    static final long IDLE_END_MS = 30_000;
    static final int KEEP_FILES = 10;
    private static final ManoeuvreOdometry ODOMETRY = new ManoeuvreOdometry();
    private static volatile String status = "off";

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final WheelSpeedSource wheels;
    private PdcReader pdc;
    private SteeringReader steering;
    private volatile PdcSnapshot lastPdc = PdcSnapshot.EMPTY;
    private volatile SteeringSnapshot lastSteering = SteeringSnapshot.EMPTY;
    private boolean running, inManoeuvre;
    private long lastWindowMs, lastMovingMs;
    private BufferedWriter writer;
    private File file;
    private int rows;

    public ManoeuvreRecorder(Context context) {
        this.context = context.getApplicationContext();
        wheels = new WheelSpeedSource(this.context);
    }

    public static String status() {
        return status;
    }

    /** Odometry of the current or last manoeuvre (#153). */
    public static ManoeuvreOdometry odometry() {
        return ODOMETRY;
    }

    static File directory(Context context) {
        return new File(context.getFilesDir(), "manoeuvres");
    }

    /** Main thread. */
    public void update(boolean enabled) {
        if (enabled == running)
            return;
        running = enabled;
        if (enabled) {
            pdc = new PdcReader(context, value -> lastPdc = value);
            pdc.start();
            status = "waiting for R or a rolling car <= 10 km/h";
            main.post(tick);
        } else {
            main.removeCallbacks(tick);
            endManoeuvre();
            pdc.close();
            pdc = null;
            io.execute(wheels::close);
            status = "off";
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running)
                return;
            long now = SystemClock.elapsedRealtime();
            // Real signals only: a replay must never be recorded as a manoeuvre.
            if (PdcReader.realWindow() && !ManoeuvreReplay.active()) {
                lastWindowMs = now;
                if (moving(SignalService.isReverseActive(), VehicleSpeedReader.readSpeedKmhOrNaN())) {
                    lastMovingMs = now;
                    if (!inManoeuvre)
                        beginManoeuvre();
                }
            }
            if (inManoeuvre && ends(now, lastWindowMs, lastMovingMs))
                endManoeuvre();
            if (inManoeuvre)
                sample(now);
            main.postDelayed(this, TICK_MS);
        }
    };

    /** A manoeuvre starts in R or when the car rolls; standing in P, N or D at 0 km/h records nothing. */
    static boolean moving(boolean reverse, float speedKmh) {
        return reverse || speedKmh > 0;
    }

    static boolean ends(long now, long lastWindowMs, long lastMovingMs) {
        return now - lastWindowMs > END_AFTER_MS || now - lastMovingMs > IDLE_END_MS;
    }

    private void beginManoeuvre() {
        inManoeuvre = true;
        steering = new SteeringReader(context, value -> lastSteering = value);
        steering.start();
        String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                .format(new java.util.Date());
        io.execute(() -> open(new File(directory(context), "manoeuvre-" + stamp + ".csv")));
    }

    private void endManoeuvre() {
        if (!inManoeuvre)
            return;
        inManoeuvre = false;
        if (steering != null) {
            steering.close();
            steering = null;
        }
        io.execute(this::closeFile);
    }

    private void sample(long now) {
        int gear = SystemPropertiesHelper.getInt("arcsoft.avm.mCurCarGear", -1);
        float speed = VehicleSpeedReader.readSpeedKmhOrNaN();
        SteeringSnapshot s = lastSteering;
        float steer = s.available && s.fresh(now) ? s.rawDegrees : Float.NaN;
        PdcSnapshot p = lastPdc;
        io.execute(() -> {
            float[] w = wheels.read();
            if (w == null) {
                w = new float[8];
                Arrays.fill(w, 0, 4, Float.NaN);
                Arrays.fill(w, 4, 8, -1);
            }
            ManoeuvreLog row = new ManoeuvreLog(now, gear, speed, steer, w, p);
            ODOMETRY.update(now, gear, row.rearLeftKmh(), row.rearRightKmh(), speed, steer);
            write(row);
        });
    }

    // ---- io thread ----

    private void open(File target) {
        closeFile();
        File dir = target.getParentFile();
        if (dir == null || (!dir.isDirectory() && !dir.mkdirs())) {
            status = "cannot create " + dir;
            return;
        }
        try {
            writer = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(target), StandardCharsets.UTF_8));
            writer.write(ManoeuvreLog.HEADER);
            writer.newLine();
            writer.flush();
            file = target;
            rows = 0;
            ODOMETRY.reset();
            status = "recording " + target.getName();
            prune(dir);
        } catch (IOException failure) {
            writer = null;
            status = "cannot write: " + failure.getMessage();
        }
    }

    private void write(ManoeuvreLog row) {
        if (writer == null)
            return;
        try {
            writer.write(row.format());
            writer.newLine();
            // Every second: the head unit powers off seconds after P, and an unflushed buffer
            // left a 0-byte manoeuvre on 2026-12-05.
            if (++rows % 10 == 0)
                writer.flush();
            status = "recording " + file.getName() + " (" + rows + " rows; " + wheels.diagnostic() + "; "
                    + ODOMETRY.summary() + ")";
        } catch (IOException failure) {
            status = "write failed: " + failure.getMessage();
            closeFile();
        }
    }

    private void closeFile() {
        if (writer == null)
            return;
        try {
            writer.close();
        } catch (IOException failure) {
            Log.w(TAG, "Closing " + file, failure);
        }
        status = "saved " + file.getName() + " (" + rows + " rows; " + ODOMETRY.summary() + ")";
        writer = null;
    }

    static void prune(File dir) {
        File[] files = dir.listFiles((d, name) -> name.startsWith("manoeuvre-") && name.endsWith(".csv"));
        if (files == null || files.length <= KEEP_FILES)
            return;
        Arrays.sort(files, Comparator.comparing(File::getName).reversed());
        for (int i = KEEP_FILES; i < files.length; i++)
            if (!files[i].delete())
                Log.w(TAG, "Cannot delete " + files[i]);
    }

    /** Copies the recorded manoeuvres next to an exported diagnostic; returns how many. */
    public static int exportTo(Context context, File target) throws IOException {
        File[] files = directory(context).listFiles(File::isFile);
        if (files == null || files.length == 0)
            return 0;
        if (!target.isDirectory() && !target.mkdirs())
            throw new IOException("Cannot create " + target);
        for (File source : files)
            copy(source, new File(target, source.getName()));
        return files.length;
    }

    /** Down to the disk: the car switched off after an export left every file empty (owner, 2027-01-02). */
    static void copy(File source, File target) throws IOException {
        long size = source.length();
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(target)) {
            Files.copy(source.toPath(), out);
            out.getFD().sync();
        }
        // A recording under way may have grown since.
        if (target.length() < size)
            throw new IOException(target.length() + " of " + size + " bytes in " + target);
    }
}
