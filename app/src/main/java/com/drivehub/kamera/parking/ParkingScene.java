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

    synchronized void reset() {
        odometry.reset();
        memory.clear();
        cells.clear();
    }

    /** One motion sample in R: whole km/h from the car, SAIC steering degrees. */
    synchronized void move(long nowMs, float speedKmh, float steerDeg) {
        move(nowMs, speedKmh, steerDeg, true);
    }

    /** reverse: the car moves backwards; otherwise forwards (D). */
    synchronized void move(long nowMs, float speedKmh, float steerDeg, boolean reverse) {
        odometry.update(nowMs, reverse ? ManoeuvreOdometry.REVERSE_GEAR : 0, Float.NaN, Float.NaN, speedKmh, steerDeg);
    }

    /** Obstacle points seen now, in the current car frame. */
    synchronized void sense(List<double[]> carPoints) {
        for (double[] p : carPoints) {
            double[] start = toStart(p);
            if (!cells.add(cell(start)))
                continue;
            memory.add(start);
            // The evicted cell must be free again, or an obstacle seen there later is never remembered.
            if (memory.size() > MAX_POINTS)
                cells.remove(cell(memory.remove(0)));
        }
    }

    private static long cell(double[] start) {
        return Math.round(start[0] / GRID_MM) * 1_000_003L + Math.round(start[1] / GRID_MM);
    }

    /** Every remembered obstacle, in the current car frame. */
    synchronized List<double[]> remembered() {
        List<double[]> out = new ArrayList<>(memory.size());
        for (double[] p : memory)
            out.add(toCar(p));
        return out;
    }

    /**
     * The car's pose in the start frame {x, y, heading}: a car-frame point p sits at
     * (x, y) + rot(heading) p there.
     */
    synchronized double[] pose() {
        double[] o = toStart(new double[] { 0, 0 }), e = toStart(new double[] { 1000, 0 });
        return new double[] { o[0], o[1], Math.atan2(e[1] - o[1], e[0] - o[0]) };
    }

    /**
     * The cameras say the car stood at measured when odometry put it at captured: the error is
     * taken as made since then, so the pose now moves by the same rigid correction. Everything
     * kept in the start frame (the target, the memory) then stays on the ground.
     */
    synchronized void correct(double[] captured, double[] measured) {
        double[] now = VisualOdometry.compose(measured, VisualOdometry.between(captured, pose()));
        setPose(now);
    }

    /** Sets the pose {x, y, heading} in the start frame (inverse of pose()). */
    synchronized void setPose(double[] pose) {
        double h = -pose[2];
        double xM = (pose[0] + AXLE_Y * Math.sin(h)) / 1000, yM = (AXLE_Y - AXLE_Y * Math.cos(h) - pose[1]) / 1000;
        odometry.setPosition(xM, yM, Math.toDegrees(h));
    }

    synchronized double[] startToCar(double[] p) {
        return toCar(p);
    }

    synchronized double[] carToStart(double[] p) {
        return toStart(p);
    }

    private static final com.drivehub.kamera.rivela.CarFrame FRAME =
            new com.drivehub.kamera.rivela.CarFrame(0, 0, CAR.lengthMm, CAR.widthMm);

    /** The PDC arcs at their exact distance (zero thickness), as obstacle points in the car frame. */
    static List<double[]> pdcPoints(int[] levels, int closestCm, boolean front) {
        double[] dmm = new double[4];
        int[] bands = new int[4];
        com.drivehub.kamera.rivela.PdcBars.targets(levels, closestCm, PdcDistanceTable::cmForLevel, dmm, bands);
        List<double[]> out = new ArrayList<>();
        // The whole arc: a sensor gives a distance, not where along its sector the obstacle is, so the
        // contact is taken at the arc's nearest point. Travel to contact can read below the PDC distance.
        for (com.drivehub.kamera.rivela.PdcBars.Bar bar : com.drivehub.kamera.rivela.PdcBars.at(FRAME, dmm, bands, 0f, front))
            for (int i = 0; i < bar.xy.length; i += 4)
                out.add(new double[] { bar.xy[i], bar.xy[i + 1] });
        return out;
    }

    synchronized double travelledMm() {
        return -odometry.distanceM() * 1000;
    }

    double[] toStart(double[] p) {
        double h = Math.toRadians(odometry.headingDeg()), dx = p[0], dy = p[1] - AXLE_Y;
        return new double[] { odometry.xM() * 1000 + dx * Math.cos(-h) - dy * Math.sin(-h),
                AXLE_Y - odometry.yM() * 1000 + dx * Math.sin(-h) + dy * Math.cos(-h) };
    }

    double[] toCar(double[] p) {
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
        double[] c = contact(curvaturePerMm, points, maxMm);
        return c == null ? Double.NaN : c[0];
    }

    /**
     * The first contact in reverse along the arc, as {travel mm, obstacle x, obstacle y, 1 if the
     * body meets it in its front half (the nose swinging out) else 0}, the obstacle in the car
     * frame now; null when the body stays clear for maxMm.
     */
    static double[] contact(double curvaturePerMm, List<double[]> points, double maxMm) {
        double halfW = CAR.widthMm / 2, front = -CAR.lengthMm / 2, rear = CAR.lengthMm / 2;
        for (double[] p : points)
            if (inside(p[0], p[1], halfW, front, rear))
                return new double[] { 0, p[0], p[1], p[1] < 0 ? 1 : 0 };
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
                    return new double[] { t, p[0], p[1], y < 0 ? 1 : 0 };
            }
        return null;
    }

    private static boolean inside(double x, double y, double halfW, double front, double rear) {
        return Math.abs(x) <= halfW && y >= front && y <= rear;
    }
}
