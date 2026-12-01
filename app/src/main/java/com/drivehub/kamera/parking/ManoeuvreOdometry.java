package com.drivehub.kamera.parking;

import com.drivehub.kamera.steering.VehicleGeometry;

/**
 * Distance and heading change during a manoeuvre (#153), dead-reckoned at the rear axle
 * from the two rear (driven) wheel speeds: speed = mean, yaw rate = difference / track.
 * The rear wheels do not steer, so no steering model is needed. Wheel speeds are taken in
 * km/h as unsigned magnitudes; the gear gives the direction. Pure, testable on the JVM.
 */
public final class ManoeuvreOdometry {
    /** Gaps longer than this are not integrated: a lost sample is not a stop. */
    static final long MAX_STEP_MS = 500;
    static final int REVERSE_GEAR = 2;
    private final double trackM = VehicleGeometry.MG4.rearTrackMm / 1000.0;
    private double distanceM, pathM, headingRad, xM, yM;
    private long lastMs = -1;

    public synchronized void reset() {
        distanceM = pathM = headingRad = xM = yM = 0;
        lastMs = -1;
    }

    /** leftKmh/rightKmh: rear wheels; NaN skips the sample but keeps the time base. */
    public synchronized void update(long nowMs, int gear, float leftKmh, float rightKmh) {
        long previous = lastMs;
        lastMs = nowMs;
        if (previous < 0 || Float.isNaN(leftKmh) || Float.isNaN(rightKmh))
            return;
        long stepMs = nowMs - previous;
        if (stepMs <= 0 || stepMs > MAX_STEP_MS)
            return;
        double sign = gear == REVERSE_GEAR ? -1 : 1, dt = stepMs / 1000.0;
        double left = Math.abs(leftKmh) / 3.6 * sign, right = Math.abs(rightKmh) / 3.6 * sign;
        double v = (left + right) / 2, yawRate = (right - left) / trackM;
        double mid = headingRad + yawRate * dt / 2;
        xM -= v * dt * Math.sin(mid); // a left turn (positive heading) moves left, x is to the right
        yM += v * dt * Math.cos(mid);
        headingRad += yawRate * dt;
        distanceM += v * dt;
        pathM += Math.abs(v) * dt;
    }

    /** Signed: forward positive, reverse negative. */
    public synchronized double distanceM() { return distanceM; }

    public synchronized double pathM() { return pathM; }

    /** Positive = turned left (counter-clockwise seen from above). */
    public synchronized double headingDeg() { return Math.toDegrees(headingRad); }

    /** Rear-axle displacement from the start: x to the start's right, y ahead of the start. */
    public synchronized double xM() { return xM; }

    public synchronized double yM() { return yM; }

    public synchronized String summary() {
        return String.format(java.util.Locale.US, "%+.2f m, heading %+.0f°", distanceM, headingDeg());
    }
}
