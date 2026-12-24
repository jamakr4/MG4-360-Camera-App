package com.drivehub.kamera.parking;

import com.drivehub.kamera.steering.SteeringModel;
import com.drivehub.kamera.steering.VehicleGeometry;

/**
 * Distance and heading change during a manoeuvre (#153), dead-reckoned at the rear axle
 * from the two rear (driven) wheel speeds: speed = mean, yaw rate = difference / track.
 * The rear wheels do not steer, so no steering model is needed. Wheel speeds are taken in
 * km/h as unsigned magnitudes; the gear gives the direction. Pure, testable on the JVM.
 *
 * <p>On SWI68 the wheel speeds read 0 even at 25 km/h (2026-12-03 car log): the property is
 * declared but never published. When both rear wheels read 0 while the vehicle speed does
 * not, the step falls back to vehicle speed plus the OEM steering radius model.
 */
public final class ManoeuvreOdometry {
    /** Gaps longer than this are not integrated: a lost sample is not a stop. */
    static final long MAX_STEP_MS = 500;
    static final int REVERSE_GEAR = 2;
    private final double trackM = VehicleGeometry.MG4.rearTrackMm / 1000.0;
    private final SteeringModel steering = new SteeringModel();
    private double distanceM, pathM, headingRad, xM, yM;
    private long lastMs = -1;
    /** The source of the last step that moved the car: a standing sample must not relabel the distance. */
    private String source = "none";

    public synchronized void reset() {
        distanceM = pathM = headingRad = xM = yM = 0;
        lastMs = -1;
        source = "none";
    }

    /**
     * Moves the dead-reckoned position to one measured another way (the cameras), leaving the
     * distance travelled and the time base alone: the next samples carry on from there.
     */
    public synchronized void setPosition(double xM, double yM, double headingDeg) {
        this.xM = xM;
        this.yM = yM;
        headingRad = Math.toRadians(headingDeg);
    }

    /** leftKmh/rightKmh: rear wheels; NaN skips the sample but keeps the time base. */
    public synchronized void update(long nowMs, int gear, float leftKmh, float rightKmh) {
        update(nowMs, gear, leftKmh, rightKmh, Float.NaN, Float.NaN);
    }

    /**
     * Rear wheels first; vehicle speed and steering (SAIC degrees, positive left) when the wheels
     * read 0 while the car moves, or are missing. NaN steering integrates the distance straight.
     */
    public synchronized void update(long nowMs, int gear, float leftKmh, float rightKmh,
            float speedKmh, float steerDeg) {
        long previous = lastMs;
        lastMs = nowMs;
        if (previous < 0)
            return;
        long stepMs = nowMs - previous;
        if (stepMs <= 0 || stepMs > MAX_STEP_MS)
            return;
        double sign = gear == REVERSE_GEAR ? -1 : 1, dt = stepMs / 1000.0, v, yawRate;
        boolean wheels = !Float.isNaN(leftKmh) && !Float.isNaN(rightKmh);
        if (wheels && !(leftKmh == 0 && rightKmh == 0 && speedKmh > 0)) {
            double left = Math.abs(leftKmh) / 3.6 * sign, right = Math.abs(rightKmh) / 3.6 * sign;
            v = (left + right) / 2;
            yawRate = (right - left) / trackM;
            if (v != 0)
                source = "wheels";
        } else if (!Float.isNaN(speedKmh)) {
            // shortcut: vehicle speed comes in whole km/h, so slow creeping is coarse; wheel speeds fix it if SAIC publishes them.
            v = Math.abs(speedKmh) / 3.6 * sign;
            // How the car turns, not the OEM guideline radius (which under-turned by about 10 %).
            double k = steering.motionCurvature(steerDeg);
            // Curvature is positive right per millimetre; heading is positive left.
            yawRate = Double.isNaN(k) ? 0 : -v * k * 1000;
            if (v != 0)
                source = "speed+steering";
        } else {
            return;
        }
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
        return String.format(java.util.Locale.US, "%+.2f m, heading %+.0f° from %s", distanceM, headingDeg(), source);
    }
}
