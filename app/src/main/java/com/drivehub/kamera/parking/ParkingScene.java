package com.drivehub.kamera.parking;

import com.drivehub.kamera.steering.VehicleGeometry;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * What the reverse companion knows around the car: the obstacles the PDC has seen since R was
 * engaged, kept where they were seen while the car moves (dead reckoning from speed and
 * steering), and where along the reverse path the body would first touch one of them.
 *
 * <p>Car frame everywhere: millimetres, origin at the body centre, X right, Y rear. The memory is
 * stored in the car frame at the moment R was engaged. Pure, testable on the JVM.
 */
final class ParkingScene {
    /** Grid used to drop near-duplicate obstacle points, and the memory's size limit. */
    static final double GRID_MM = 100;
    static final int MAX_POINTS = 400;
    /** Step of the contact search along the path. */
    static final double STEP_MM = 20;
    private static final VehicleGeometry CAR = VehicleGeometry.MG4;
    private static final double AXLE_Y = CAR.rearAxleY(0);
    private final ManoeuvreOdometry odometry = new ManoeuvreOdometry();
    private final List<double[]> memory = new ArrayList<>();
    private final Set<Long> cells = new HashSet<>();

    private ParallelParkPlan plan;
    private boolean reprise;
    private double[] planTrace, planGhost;
    private double planStartM;

    synchronized void reset() {
        odometry.reset();
        memory.clear();
        cells.clear();
        plan = null;
    }

    /** Starts a plan built in the current car frame; it then stays fixed on the ground. */
    synchronized void startPlan(ParallelParkPlan value) {
        plan = value;
        reprise = false;
        planTrace = toStartAll(value.trace);
        planGhost = toStartAll(value.ghost);
        planStartM = odometry.pathM();
    }

    synchronized void clearPlan() {
        plan = null;
    }

    /** The space ended before the plan: the guide now works in reprise moves. Sticky until a new plan. */
    synchronized void startReprise() {
        reprise = true;
    }

    synchronized boolean reprise() {
        return reprise;
    }

    synchronized ParallelParkPlan plan() {
        return plan;
    }

    /** Distance reversed since the plan started. */
    synchronized double planTravelledMm() {
        return (odometry.pathM() - planStartM) * 1000;
    }

    /** The plan's rear-bumper trace in the current car frame, or null. */
    synchronized double[] planTrace() {
        return plan == null ? null : toCarAll(planTrace);
    }

    /** The plan's final body corners in the current car frame, or null. */
    synchronized double[] planGhost() {
        return plan == null ? null : toCarAll(planGhost);
    }

    private double[] toStartAll(double[] xy) {
        double[] out = new double[xy.length];
        for (int i = 0; i < xy.length; i += 2) {
            double[] p = toStart(new double[] { xy[i], xy[i + 1] });
            out[i] = p[0];
            out[i + 1] = p[1];
        }
        return out;
    }

    private double[] toCarAll(double[] xy) {
        double[] out = new double[xy.length];
        for (int i = 0; i < xy.length; i += 2) {
            double[] p = toCar(new double[] { xy[i], xy[i + 1] });
            out[i] = p[0];
            out[i + 1] = p[1];
        }
        return out;
    }

    /** One motion sample in R: whole km/h from the car, SAIC steering degrees. */
    synchronized void move(long nowMs, float speedKmh, float steerDeg) {
        move(nowMs, speedKmh, steerDeg, true);
    }

    /** reverse: the car moves backwards; otherwise forwards (D during a reprise). */
    synchronized void move(long nowMs, float speedKmh, float steerDeg, boolean reverse) {
        odometry.update(nowMs, reverse ? ManoeuvreOdometry.REVERSE_GEAR : 0, Float.NaN, Float.NaN, speedKmh, steerDeg);
    }

    /** Heading turned since R was engaged, positive left. */
    synchronized double headingDeg() {
        return odometry.headingDeg();
    }

    /** Obstacle points seen now, in the current car frame. */
    synchronized void sense(List<double[]> carPoints) {
        for (double[] p : carPoints) {
            double[] start = toStart(p);
            long cell = Math.round(start[0] / GRID_MM) * 1_000_003L + Math.round(start[1] / GRID_MM);
            if (!cells.add(cell))
                continue;
            memory.add(start);
            if (memory.size() > MAX_POINTS)
                memory.remove(0);
        }
    }

    /** Every remembered obstacle, in the current car frame. */
    synchronized List<double[]> remembered() {
        List<double[]> out = new ArrayList<>(memory.size());
        for (double[] p : memory)
            out.add(toCar(p));
        return out;
    }

    synchronized double travelledMm() {
        return -odometry.distanceM() * 1000;
    }

    private double[] toStart(double[] p) {
        double h = Math.toRadians(odometry.headingDeg()), dx = p[0], dy = p[1] - AXLE_Y;
        return new double[] { odometry.xM() * 1000 + dx * Math.cos(-h) - dy * Math.sin(-h),
                AXLE_Y - odometry.yM() * 1000 + dx * Math.sin(-h) + dy * Math.cos(-h) };
    }

    private double[] toCar(double[] p) {
        double h = Math.toRadians(odometry.headingDeg());
        double dx = p[0] - odometry.xM() * 1000, dy = p[1] - (AXLE_Y - odometry.yM() * 1000);
        return new double[] { dx * Math.cos(h) - dy * Math.sin(h), AXLE_Y + dx * Math.sin(h) + dy * Math.cos(h) };
    }

    /**
     * How far the car can reverse at curvature k (per mm, positive right) before its body
     * rectangle reaches one of the points, or NaN when none is reached within maxMm. The whole
     * body is tested, so the front corner swinging out is caught as well as the rear bumper.
     */
    static double contactMm(double curvaturePerMm, List<double[]> points, double maxMm) {
        double halfW = CAR.widthMm / 2, front = -CAR.lengthMm / 2, rear = CAR.lengthMm / 2;
        for (double[] p : points)
            if (inside(p[0], p[1], halfW, front, rear))
                return 0;
        for (double t = STEP_MM; t <= maxMm; t += STEP_MM)
            for (double[] p : points) {
                double x, y;
                if (Math.abs(curvaturePerMm) < 1e-9) {
                    x = p[0];
                    y = p[1] - t;
                } else {
                    // The car turned by a = -k t about C; the point seen from the moved car turned by -a.
                    double cx = 1 / curvaturePerMm, a = curvaturePerMm * t, dx = p[0] - cx, dy = p[1] - AXLE_Y;
                    x = cx + dx * Math.cos(a) - dy * Math.sin(a);
                    y = AXLE_Y + dx * Math.sin(a) + dy * Math.cos(a);
                }
                if (inside(x, y, halfW, front, rear))
                    return t;
            }
        return Double.NaN;
    }

    private static boolean inside(double x, double y, double halfW, double front, double rear) {
        return Math.abs(x) <= halfW && y >= front && y <= rear;
    }
}
