package com.drivehub.kamera.parking;

/**
 * One short stroke on a side camera image, read as a parking space: the stroke's middle is the
 * space's middle and its axis the space's axis, whichever way it was drawn. The manoeuvre is read
 * from that axis against the car's: along it a parallel space, across it a bay, between the two
 * an angled one. Near a boundary, or for a tap that gives no axis, no manoeuvre is proposed and
 * the driver picks one.
 *
 * <p>Plan frame of {@link GuidePlanner} (x forward, y left, mm, radians). Pure, testable on the JVM.
 */
final class SpotGesture {
    /** Shorter than this, the stroke is a tap: a place, no axis. */
    static final double MIN_STROKE_MM = 400;
    /** Axis to car axis, degrees: up to PARALLEL_MAX parallel, ANGLED_MIN..ANGLED_MAX angled, from PERPENDICULAR_MIN a bay. */
    static final double PARALLEL_MAX_DEG = 20, ANGLED_MIN_DEG = 35, ANGLED_MAX_DEG = 65, PERPENDICULAR_MIN_DEG = 75;
    /** A space further than this from the car is a misread stroke (sky, far traffic). */
    static final double MAX_REACH_MM = 8000;

    /** Rear-axle pose of the target. */
    final double[] pose;
    /** The manoeuvre the axis says, or null when the driver has to choose. */
    final GuideTarget.Manoeuvre proposed;
    final boolean left;
    /** The stroke gave an axis (it was not a tap). */
    final boolean axis;

    private SpotGesture(double[] pose, GuideTarget.Manoeuvre proposed, boolean left, boolean axis) {
        this.pose = pose;
        this.proposed = proposed;
        this.left = left;
        this.axis = axis;
    }

    /**
     * The stroke from a to b, on the left side of the car or the right; null when it is not on that
     * side or out of reach.
     */
    static SpotGesture read(double ax, double ay, double bx, double by, boolean left) {
        double cx = (ax + bx) / 2, cy = (ay + by) / 2;
        if ((left ? cy <= 0 : cy >= 0) || Math.hypot(cx, cy) > MAX_REACH_MM)
            return null;
        double dx = bx - ax, dy = by - ay, length = Math.hypot(dx, dy);
        if (length < MIN_STROKE_MM)
            return new SpotGesture(fromCentre(cx, cy, canonical(GuideTarget.Manoeuvre.PARALLEL, left)), null, left, false);
        double deg = Math.toDegrees(Math.acos(Math.min(1, Math.abs(dx) / length)));
        GuideTarget.Manoeuvre m = deg <= PARALLEL_MAX_DEG ? GuideTarget.Manoeuvre.PARALLEL
                : deg >= PERPENDICULAR_MIN_DEG ? GuideTarget.Manoeuvre.PERPENDICULAR
                : deg >= ANGLED_MIN_DEG && deg <= ANGLED_MAX_DEG ? GuideTarget.Manoeuvre.ANGLED : null;
        // The car ends nose out: a parallel space faces the way the car does; any other faces the
        // aisle, so its front is the stroke's end nearer the car's side.
        double h;
        if (deg <= PARALLEL_MAX_DEG)
            h = dx >= 0 ? Math.atan2(dy, dx) : Math.atan2(-dy, -dx);
        else
            h = Math.abs(ay) < Math.abs(by) ? Math.atan2(ay - by, ax - bx) : Math.atan2(by - ay, bx - ax);
        return new SpotGesture(fromCentre(cx, cy, h), m, left, true);
    }

    /** The space the guide already holds, taken up again: its pose and manoeuvre stand as the driver's. */
    static SpotGesture held(double[] pose, GuideTarget.Manoeuvre m, boolean left) {
        return new SpotGesture(pose, m, left, true);
    }

    /** Within this of a manoeuvre's own axis, the axis drawn is kept when the driver picks that manoeuvre. */
    static final double KEEP_AXIS_DEG = 30;

    /**
     * The same space with the manoeuvre the driver chose, same middle: the drawn axis when it fits
     * that manoeuvre, else the manoeuvre's own heading. The proposed manoeuvre leaves it as drawn.
     */
    SpotGesture with(GuideTarget.Manoeuvre m) {
        if (m == proposed)
            return this;
        double[] c = GuideTarget.centre(pose);
        double own = canonical(m, left), off = Math.IEEEremainder(pose[2] - own, Math.PI);
        double h;
        if (axis && m == GuideTarget.Manoeuvre.ANGLED) {
            // Angled spaces lean either way: any slant between parallel and a bay is the drawn one.
            double slant = Math.toDegrees(Math.abs(Math.atan(Math.tan(pose[2]))));
            h = slant > PARALLEL_MAX_DEG && slant < PERPENDICULAR_MIN_DEG ? pose[2] : own;
        } else {
            boolean keep = axis && m != GuideTarget.Manoeuvre.U_TURN && Math.abs(off) <= Math.toRadians(KEEP_AXIS_DEG);
            // The drawn axis, turned the way the manoeuvre ends (a parallel space faces the car's way).
            h = keep ? own + off : own;
        }
        return new SpotGesture(fromCentre(c[0], c[1], h), m, left, axis);
    }

    /** Turned by `by` radians about its middle. */
    SpotGesture rotated(double by) {
        double[] c = GuideTarget.centre(pose);
        return new SpotGesture(fromCentre(c[0], c[1], pose[2] + by), proposed, left, axis);
    }

    /** The heading a tap gives the manoeuvre, on that side (GuideTarget.fromTap). */
    static double canonical(GuideTarget.Manoeuvre m, boolean left) {
        return GuideTarget.fromTap(m, 0, left ? 1 : -1)[2];
    }

    /** Rear-axle pose whose body centre is (cx, cy), heading h (inverse of GuideTarget.centre). */
    static double[] fromCentre(double cx, double cy, double h) {
        double[] offset = GuideTarget.centre(new double[] { 0, 0, h });
        return new double[] { cx - offset[0], cy - offset[1], h };
    }
}
