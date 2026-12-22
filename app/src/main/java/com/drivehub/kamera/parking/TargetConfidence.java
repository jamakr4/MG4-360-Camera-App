package com.drivehub.kamera.parking;

/**
 * How far off the locked target may be, in millimetres: it grows with every metre and every degree
 * the car moves on dead reckoning, and while the speed cannot be trusted; a sighting that pins the
 * pose to the ground (an anchor, the target's own line, the parking sensors) brings it back down.
 * Past {@link #LOST_MM} the guide stops drawing a target it can no longer place, and draws it
 * again only once a sighting brings it under {@link #FOUND_MM}.
 *
 * <p>Every rate here is a starting value to tune on the car (guide trace). Pure, JVM-tested.
 */
final class TargetConfidence {
    /** At the lock: what the driver placed, as the cameras saw it. */
    static final double START_MM = 150;
    /** Dead reckoning error per millimetre travelled and per degree turned (a 1 m lever). */
    static final double PER_MM = 0.06, PER_DEG_MM = 15;
    /** Whole km/h speed: 0 means anywhere below 1 km/h, up to 280 mm/s nobody counted. */
    static final double CREEP_MM_PER_S = 60;
    /** No speed reading at all: the pose does not move while the car may. */
    static final double NO_SPEED_MM_PER_S = 400;
    static final double LOST_MM = 700, FOUND_MM = 500;
    /** Sightings: an anchor fit, the target's own kerb or line, the parking sensors along its axis. */
    static final double ANCHOR_MM = 150, LINE_MM = 200, SENSORS_MM = 250;

    private double mm = START_MM;
    private double[] last;
    private boolean lost;

    void reset() {
        mm = START_MM;
        last = null;
        lost = false;
    }

    /**
     * One worker cycle. pose: the car in the start frame {x, y, heading}; speedKmh as read (NaN when
     * unknown); seen: a camera measured the motion this cycle, so a 0 km/h reading was checked.
     */
    void move(double[] pose, float speedKmh, boolean seen, long dtMs) {
        if (last != null) {
            double dx = pose[0] - last[0], dy = pose[1] - last[1];
            double turned = Math.abs(Math.toDegrees(Math.IEEEremainder(pose[2] - last[2], 2 * Math.PI)));
            mm += PER_MM * Math.hypot(dx, dy) + PER_DEG_MM * turned;
        }
        double s = Math.max(0, dtMs) / 1000.0;
        if (Float.isNaN(speedKmh))
            mm += NO_SPEED_MM_PER_S * s;
        else if (speedKmh < 1 && !seen)
            mm += CREEP_MM_PER_S * s;
        last = pose.clone();
        update();
    }

    /** A sighting held the pose to within mm. */
    void fix(double sightingMm) {
        mm = Math.min(mm, sightingMm);
        update();
    }

    private void update() {
        lost = lost ? mm > FOUND_MM : mm > LOST_MM;
    }

    double mm() {
        return mm;
    }

    boolean lost() {
        return lost;
    }
}
