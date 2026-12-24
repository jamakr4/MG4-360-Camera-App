package com.drivehub.kamera.parking;

import com.drivehub.kamera.steering.OemSteeringCurve;
import com.drivehub.kamera.steering.SteeringModel;
import com.drivehub.kamera.steering.VehicleGeometry;
import java.util.ArrayList;
import java.util.List;

/**
 * The path the guide asks the driver to follow: from where the car stands now to the target,
 * replanned on every cycle, so it always starts at the car (the "snake" whose head stays on
 * the target). Reeds-Shepp candidates, cheapest first, the first one whose body clears every
 * known obstacle wins. Gear changes cost extra: a reprise is harder than a longer arc.
 *
 * <p>Plan frame (as {@link ReedsShepp}): origin at the current rear axle, x forward, y left,
 * heading counter-clockwise, mm and radians. Pure, testable on the JVM.
 */
final class GuidePlanner {
    static final VehicleGeometry CAR = VehicleGeometry.MG4;
    static final double AXLE_Y = CAR.rearAxleY(0);
    /**
     * Rear-axle turning radius at 95 % of full lock: the driver never quite reaches the stop. From
     * the car's motion model (3.88 m at full lock, MG's published 10.6 m circle), not the OEM
     * guideline radius: the earlier 3.27 m planned turns the car cannot make.
     */
    static final double RADIUS_MM =
            1 / Math.abs(new SteeringModel().motionCurvature(OemSteeringCurve.MAX_INPUT_DEGREES)) / 0.95;
    /** Body clearance kept from every obstacle point. */
    static final double MARGIN_MM = 100;
    static final double STEP_MM = 100, CUSP_COST_MM = 1500, MAX_CANDIDATES = 24;
    /** Reached: the rear axle within this of the target and the body within ARRIVED_DEG. */
    static final double ARRIVED_MM = 150, ARRIVED_DEG = 3;
    /** First segments shorter than this are skipped in the instruction: they read as flicker. */
    static final double MIN_SEGMENT_MM = 80;

    /** What the driver does now. */
    static final class Instruction {
        /** 'L', 'R' or 'S' (wheels straight). */
        final char wheel;
        /** +1 drive (D), -1 reverse (R). */
        final int gear;
        final double distanceMm;

        Instruction(char wheel, int gear, double distanceMm) {
            this.wheel = wheel;
            this.gear = gear;
            this.distanceMm = distanceMm;
        }
    }

    static final class Plan {
        final ReedsShepp.Path path;
        /** Poses {x, y, heading, direction} along the path, plan frame. */
        final List<double[]> poses;
        /** No body/obstacle overlap along the whole path. */
        final boolean clear;
        final boolean arrived;

        Plan(ReedsShepp.Path path, List<double[]> poses, boolean clear, boolean arrived) {
            this.path = path;
            this.poses = poses;
            this.clear = clear;
            this.arrived = arrived;
        }

        double lengthMm() {
            return path == null ? 0 : path.length * RADIUS_MM;
        }

        /** The first move worth announcing, or null when arrived / no path. */
        Instruction instruction() {
            if (arrived || path == null)
                return null;
            for (int i = 0; i < path.types.length; i++) {
                double mm = Math.abs(path.lengths[i]) * RADIUS_MM;
                if (mm < MIN_SEGMENT_MM && i < path.types.length - 1)
                    continue;
                return new Instruction(path.types[i], path.lengths[i] < 0 ? -1 : 1, mm);
            }
            return null;
        }
    }

    private GuidePlanner() {}

    /** Car frame (mm, X right, Y rear, body centre) to plan frame. */
    static double[] toPlan(double carX, double carY) {
        return new double[] { AXLE_Y - carY, -carX };
    }

    /** Plan frame to car frame. */
    static double[] toCar(double planX, double planY) {
        return new double[] { -planY, AXLE_Y - planX };
    }

    /** At most this many back-and-forth moves to get out of a tight space (reprises). */
    static final int MAX_MOVES = 9;
    /** One escape move turns at most this far before the next one starts. */
    static final double MAX_ARC_MM = Math.PI / 2 * RADIUS_MM;

    /**
     * Plans to the target rear-axle pose (plan frame). obstacles: points in the car frame.
     * Never null: with no clear path, the shortest one comes back with clear=false.
     *
     * <p>A space too short for one pass is solved backwards, as a driver leaves it: from the
     * target, forward at full lock towards the lane until the body would touch, back at the other
     * lock, again, until the car can reach that pose in one Reeds-Shepp path. The driver gets the
     * whole thing in driving order.
     */
    static Plan plan(double gx, double gy, double gh, List<double[]> obstacles) {
        double dh = Math.toDegrees(Math.abs(Math.IEEEremainder(gh, 2 * Math.PI)));
        if (Math.hypot(gx, gy) <= ARRIVED_MM && dh <= ARRIVED_DEG)
            return new Plan(null, new ArrayList<>(), true, true);
        List<double[]> local = new ArrayList<>(obstacles.size());
        for (double[] p : obstacles)
            local.add(toPlan(p[0], p[1]));
        Plan fallback = null;
        for (ReedsShepp.Path path : candidates(gx, gy, gh)) {
            List<double[]> poses = ReedsShepp.sample(path, RADIUS_MM, STEP_MM);
            if (clear(poses, local))
                return new Plan(path, poses, true, false);
            if (fallback == null)
                fallback = new Plan(path, poses, false, false);
        }
        Plan escape = escape(new double[] { gx, gy, gh }, local);
        if (escape != null)
            return escape;
        return fallback != null ? fallback : new Plan(null, new ArrayList<>(), false, false);
    }

    /** Reeds-Shepp paths from the car to the pose, cheapest first, only those ending on it. */
    private static List<ReedsShepp.Path> candidates(double gx, double gy, double gh) {
        List<ReedsShepp.Path> all = ReedsShepp.all(gx / RADIUS_MM, gy / RADIUS_MM, gh);
        all.sort((a, b) -> Double.compare(cost(a), cost(b)));
        List<ReedsShepp.Path> out = new ArrayList<>();
        for (ReedsShepp.Path path : all) {
            if (out.size() >= MAX_CANDIDATES)
                break;
            List<double[]> poses = ReedsShepp.sample(path, RADIUS_MM, STEP_MM * 10);
            double[] end = poses.get(poses.size() - 1);
            // A candidate that does not end on the pose is a formula edge case: never offer it.
            if (Math.hypot(end[0] - gx, end[1] - gy) <= 50)
                out.add(path);
        }
        return out;
    }

    private static Plan escape(double[] goal, List<double[]> local) {
        // The lane is on the side of the goal where the car stands now.
        double c = Math.cos(goal[2]), s = Math.sin(goal[2]);
        double laneSide = -(-goal[0]) * s + (-goal[1]) * c >= 0 ? 1 : -1;
        char toward = laneSide > 0 ? ReedsShepp.L : ReedsShepp.R, away = laneSide > 0 ? ReedsShepp.R : ReedsShepp.L;
        for (int first = 0; first < 2; first++) {
            double[] pose = goal.clone();
            StringBuilder types = new StringBuilder();
            List<Double> lengths = new ArrayList<>();
            for (int move = 0; move < MAX_MOVES; move++) {
                boolean forward = (move + first) % 2 == 0;
                char type = forward ? toward : away;
                double dir = forward ? 1 : -1, travelled = 0;
                while (travelled < MAX_ARC_MM) {
                    double[] next = arc(pose, type, dir * STEP_MM);
                    if (!clear(java.util.Collections.singletonList(next), local))
                        break;
                    pose = next;
                    travelled += STEP_MM;
                }
                if (travelled < STEP_MM)
                    break;
                types.append(type);
                lengths.add(dir * travelled / RADIUS_MM);
                for (ReedsShepp.Path link : candidates(pose[0], pose[1], pose[2])) {
                    List<double[]> linkPoses = ReedsShepp.sample(link, RADIUS_MM, STEP_MM);
                    if (!clear(linkPoses, local))
                        continue;
                    // Drive the link, then the escape moves backwards in time.
                    StringBuilder all = new StringBuilder(new String(link.types));
                    double[] all_lengths = new double[link.lengths.length + lengths.size()];
                    System.arraycopy(link.lengths, 0, all_lengths, 0, link.lengths.length);
                    for (int k = lengths.size() - 1, o = link.lengths.length; k >= 0; k--, o++) {
                        all.append(types.charAt(k));
                        all_lengths[o] = -lengths.get(k);
                    }
                    ReedsShepp.Path path = new ReedsShepp.Path(all.toString(), all_lengths);
                    List<double[]> poses = ReedsShepp.sample(path, RADIUS_MM, STEP_MM);
                    double[] end = poses.get(poses.size() - 1);
                    if (Math.hypot(end[0] - goal[0], end[1] - goal[1]) <= 50 && clear(poses, local))
                        return new Plan(path, poses, true, false);
                }
            }
        }
        return null;
    }

    /** The pose after driving mm (signed) on a full-lock arc of that type, plan frame. */
    static double[] arc(double[] p, char type, double mm) {
        double v = mm / RADIUS_MM, x = p[0], y = p[1], h = p[2];
        if (type == ReedsShepp.L)
            return new double[] { x + RADIUS_MM * (Math.sin(h + v) - Math.sin(h)),
                    y + RADIUS_MM * (-Math.cos(h + v) + Math.cos(h)), h + v };
        return new double[] { x + RADIUS_MM * (-Math.sin(h - v) + Math.sin(h)),
                y + RADIUS_MM * (Math.cos(h - v) - Math.cos(h)), h - v };
    }

    private static double cost(ReedsShepp.Path p) {
        return p.length * RADIUS_MM + p.cusps() * CUSP_COST_MM;
    }

    /** True when no obstacle point falls inside the body, plus the margin, at any pose. */
    static boolean clear(List<double[]> poses, List<double[]> planPoints) {
        // Plan frame: the body runs from the rear bumper (behind the axle) to the front bumper.
        double rear = AXLE_Y - CAR.lengthMm / 2 - MARGIN_MM, front = AXLE_Y + CAR.lengthMm / 2 + MARGIN_MM;
        double half = CAR.widthMm / 2 + MARGIN_MM, reach = Math.max(front, -rear) + half;
        for (double[] pose : poses) {
            double c = Math.cos(pose[2]), s = Math.sin(pose[2]);
            for (double[] p : planPoints) {
                double dx = p[0] - pose[0], dy = p[1] - pose[1];
                if (Math.abs(dx) > reach || Math.abs(dy) > reach)
                    continue;
                double lx = dx * c + dy * s, ly = -dx * s + dy * c;
                if (lx >= rear && lx <= front && Math.abs(ly) <= half)
                    return false;
            }
        }
        return true;
    }
}
