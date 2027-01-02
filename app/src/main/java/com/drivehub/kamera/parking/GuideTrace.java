package com.drivehub.kamera.parking;

import android.util.Log;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;

/**
 * Dev: one CSV per guided-parking session, one row per guide cycle (about 4 Hz), written next to
 * the manoeuvre recordings so the OEM diagnostic export carries it. It answers the question a
 * tester cannot answer from the screen alone: did the target stay on the ground while the car
 * moved, and if not, which source of motion failed.
 *
 * <p>While the car moves, a target held on the ground changes in the car frame by the opposite of
 * the car's own motion. A target that "rides along" keeps the same car-frame position while the
 * speed or the camera odometry says the car moved.
 *
 * <p>The other columns say what the driver was told, why, and whether they were doing it. A second
 * file, "-scene.csv", holds what the plan was made from each time the words changed: poses and
 * points as x, y (mm) and heading (rad) in the plan frame of the car where the guide came on.
 * Planning thread only.
 */
final class GuideTrace {
    private static final String TAG = "GuideTrace";
    static final String PREFIX = "guide-";
    static final int KEEP_FILES = 60;
    static final String HEADER = "elapsed_ms,reverse,speed_kmh,steer_deg,locked,pose_x_mm,pose_y_mm,pose_heading_deg,"
            + "target_x_mm,target_y_mm,target_heading_deg,camera_odometry_hits,camera_odometry_misses,"
            + "camera_correction_mm,kerb,gear,manoeuvre,action,leg,leg_mm,remaining_mm,off_mm,off_deg,plans,reason,"
            + "plan_ms,plan,neighbours,sensed,raised,marks,radius_mm,reaction_s,vision_period_ms,vision_ms,cpu_percent,"
            + "target_error_mm";

    private BufferedWriter writer, scene;
    private long startMs;

    /** Starts a new file in dir; a failure only disables the trace. */
    void open(File dir, String stamp, long nowMs) {
        close();
        if (dir == null || (!dir.isDirectory() && !dir.mkdirs()))
            return;
        try {
            writer = create(new File(dir, PREFIX + stamp + ".csv"));
            scene = create(new File(dir, PREFIX + stamp + "-scene.csv"));
            writer.write(HEADER);
            writer.write('\n');
            writer.flush();
            startMs = nowMs;
            prune(dir);
        } catch (IOException failure) {
            Log.w(TAG, "Cannot open the guide trace", failure);
            writer = null;
        }
    }

    /** Names one session's files. */
    static String stamp() {
        return new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
    }

    private static BufferedWriter create(File file) throws IOException {
        return new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8));
    }

    /** pose {x, y, heading rad} in the start frame; target {x, y, heading rad} in the plan frame of the car now, or null. */
    void row(long nowMs, boolean reverse, float speedKmh, float steerDeg, boolean locked, double[] pose,
            double[] target, long hits, long misses, double correctionMm, boolean kerb, int gear, GuideCoach.Step step,
            String manoeuvre, double radiusMm, double reactionS, int sensed, int raised, int marks, long visionPeriodMs,
            double visionMs, double cpuPercent, double errorMm) {
        if (writer == null)
            return;
        try {
            writer.write(format(nowMs - startMs, reverse, speedKmh, steerDeg, locked, pose, target, hits, misses,
                    correctionMm, kerb) + "," + gear + "," + manoeuvre + "," + told(step) + "," + sensed + "," + raised + ","
                    + marks + "," + num(radiusMm, 0) + "," + num(reactionS, 2) + "," + visionPeriodMs + ","
                    + num(visionMs, 1) + "," + num(cpuPercent, 0) + "," + num(errorMm, 0));
            writer.write('\n');
            // A tester may switch the car off without stopping the guide: lose a second at most.
            writer.flush();
        } catch (IOException failure) {
            Log.w(TAG, "Guide trace write failed", failure);
            close();
        }
    }

    /** Poses or points {x, y[, heading]} in the ground plan frame. */
    void scene(long nowMs, String what, java.util.List<double[]> points) {
        if (scene == null)
            return;
        try {
            scene.write(line(nowMs - startMs, what, points));
            scene.write('\n');
            scene.flush();
        } catch (IOException failure) {
            Log.w(TAG, "Guide scene write failed", failure);
            close();
        }
    }

    static String line(long elapsedMs, String what, java.util.List<double[]> points) {
        StringBuilder b = new StringBuilder().append(elapsedMs).append(',').append(what).append(',');
        for (double[] p : points) {
            if (b.charAt(b.length() - 1) != ',')
                b.append(';');
            b.append(num(p[0], 0)).append(' ').append(num(p[1], 0));
            if (p.length > 2)
                b.append(' ').append(num(p[2], 4));
        }
        return b.toString();
    }

    void close() {
        for (BufferedWriter w : new BufferedWriter[] { writer, scene })
            try {
                if (w != null)
                    w.close();
            } catch (IOException failure) {
                Log.w(TAG, "Closing the guide trace", failure);
            }
        writer = scene = null;
    }

    /** The columns from action to neighbours. */
    static String told(GuideCoach.Step s) {
        if (s == null)
            return ",,,,,,,,,,";
        return s.action + "," + (s.leg == null ? ",," : (s.leg.gear < 0 ? "R" : "D") + s.leg.wheel + "," + num(s.legMm, 0) + ","
                + num(s.remainingMm, 0)) + "," + num(s.offMm, 0) + "," + num(s.offDeg, 1) + "," + s.plans + "," + s.reason + ","
                + num(s.planMs, 1) + "," + (s.ahead == null ? "" : s.ahead) + "," + s.beside.size();
    }

    static String format(long elapsedMs, boolean reverse, float speedKmh, float steerDeg, boolean locked,
            double[] pose, double[] target, long hits, long misses, double correctionMm, boolean kerb) {
        return elapsedMs + "," + (reverse ? 1 : 0) + "," + num(speedKmh, 1) + "," + num(steerDeg, 1) + ","
                + (locked ? 1 : 0) + "," + num(pose[0], 0) + "," + num(pose[1], 0) + ","
                + num(Math.toDegrees(pose[2]), 1) + ","
                + (target == null ? ",," : num(target[0], 0) + "," + num(target[1], 0) + ","
                        + num(Math.toDegrees(target[2]), 1)) + ","
                + hits + "," + misses + "," + num(correctionMm, 0) + "," + (kerb ? 1 : 0);
    }

    private static String num(double value, int decimals) {
        return Double.isNaN(value) || Double.isInfinite(value) ? "" : String.format(Locale.US, "%." + decimals + "f", value);
    }

    static void prune(File dir) {
        File[] files = dir.listFiles((d, name) -> name.startsWith(PREFIX) && name.endsWith(".csv"));
        if (files == null || files.length <= KEEP_FILES)
            return;
        Arrays.sort(files, Comparator.comparing(File::getName).reversed());
        for (int i = KEEP_FILES; i < files.length; i++)
            if (!files[i].delete())
                Log.w(TAG, "Cannot delete " + files[i]);
    }
}
