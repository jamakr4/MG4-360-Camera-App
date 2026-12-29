package com.drivehub.kamera.parking;

import java.util.List;

/**
 * Where the driver wants the car to end, and the magnet that settles it there: the target
 * aligns on a kerb or a marking line the camera found next to it, then slides out of the
 * obstacles seen so far. The driver places it; the magnet only corrects within SNAP_MM.
 *
 * <p>A pose is {x, y, heading} of the rear axle in the plan frame of {@link GuidePlanner}
 * (x forward, y left, mm, radians). Pure, testable on the JVM.
 */
final class GuideTarget {
    enum Manoeuvre { PARALLEL, PERPENDICULAR, ANGLED, U_TURN }

    static final double ANGLED_DEG = 60;
    /** Kerb to the body side in a parallel space (owner: 12 cm, no step needed), and kerb to the rear bumper in a bay. */
    static final double KERB_SIDE_GAP_MM = 120, KERB_REAR_GAP_MM = 300;
    /** An edge this close to the kerb or an obstacle reads as held there by the magnet. */
    static final double HOLD_MM = 400;
    /** The magnet's reach: further, or more turned, than this, the driver's choice stands. */
    static final double SNAP_MM = 1500, SNAP_DEG = 25;
    static final double OBSTACLE_GAP_MM = 200;
    /**
     * A locked target is pulled back onto the line it was snapped to each time the camera sees that
     * line again: odometry drifts, the marking does not. Further or more turned than this, the line
     * seen is another one; half the gap per sighting so one noisy edge does not jerk the box.
     */
    static final double REANCHOR_MM = 500, REANCHOR_DEG = 8, REANCHOR_GAIN = 0.5;
    static final double OVERHANG = GuidePlanner.CAR.lengthMm / 2 - GuidePlanner.AXLE_Y;
    private static final double HALF_W = GuidePlanner.CAR.widthMm / 2, LEN = GuidePlanner.CAR.lengthMm;

    /** A straight edge on the ground, plan frame: a point and a unit direction. */
    static final class Line {
        final double x, y, dx, dy;

        Line(double x, double y, double dx, double dy) {
            double n = Math.hypot(dx, dy);
            this.x = x;
            this.y = y;
            this.dx = dx / n;
            this.dy = dy / n;
        }
    }

    static final class Snapped {
        final double[] pose;
        final boolean onKerb, fits;

        Snapped(double[] pose, boolean onKerb, boolean fits) {
            this.pose = pose;
            this.onKerb = onKerb;
            this.fits = fits;
        }
    }

    private GuideTarget() {}

    /** Rear-axle pose whose rear bumper centre is at (rx, ry), body heading h. */
    static double[] fromRear(double rx, double ry, double h) {
        return new double[] { rx + OVERHANG * Math.cos(h), ry + OVERHANG * Math.sin(h), h };
    }

    /** A tap: the rear goes there, the heading is the manoeuvre's own. */
    static double[] fromTap(Manoeuvre m, double px, double py) {
        boolean left = py > 0;
        double h;
        switch (m) {
            case PERPENDICULAR:
                h = left ? -Math.PI / 2 : Math.PI / 2;
                break;
            case ANGLED:
                h = Math.toRadians(left ? -ANGLED_DEG : ANGLED_DEG);
                break;
            case U_TURN:
                h = Math.PI;
                break;
            default:
                h = 0;
        }
        return fromRear(px, py, h);
    }

    /** A stroke drawn from the space's front (a) to its back (b): the rear goes to b. */
    static double[] fromStroke(double ax, double ay, double bx, double by) {
        return fromRear(bx, by, Math.atan2(ay - by, ax - bx));
    }

    /**
     * The furthest the magnet moves a corner of a space drawn on a side camera: the driver saw the box
     * on the live image, so the other cameras must show it at that place, give or take the last gap.
     */
    static final double PICKED_SNAP_MM = 600;

    static Snapped snap(Manoeuvre m, double[] pose, Line kerb, List<double[]> planObstacles) {
        return snap(m, pose, kerb, planObstacles, Double.POSITIVE_INFINITY);
    }

    /** reachMm: a kerb that would move a corner of the space further than this is not the space's own. */
    static Snapped snap(Manoeuvre m, double[] pose, Line kerb, List<double[]> planObstacles, double reachMm) {
        double[] p = pose.clone();
        boolean onKerb = kerb != null && m != Manoeuvre.U_TURN && snapKerb(m, p, kerb);
        if (onKerb && cornerShift(pose, p) > reachMm) {
            p = pose.clone();
            onKerb = false;
        }
        double[] before = p.clone();
        boolean fits = push(p, planObstacles, onKerb);
        if (Math.hypot(p[0] - before[0], p[1] - before[1]) > SNAP_MM || cornerShift(pose, p) > reachMm) {
            p = before;
            fits = false;
        }
        return new Snapped(p, onKerb, fits);
    }

    /**
     * The parking sensors hold a locked target to the obstacle at its end: the gap from the target's
     * rear (or front) to the nearest obstacle in its own lane is kept at what it was at the lock,
     * as the live sensors measure it. Precise close up, and only along the car's axis; a gap that
     * changed by more than PDC_MAX_FIX_MM is another obstacle, half the change per reading.
     */
    static final double PDC_REACH_MM = 1500, PDC_MAX_FIX_MM = 200, PDC_GAIN = 0.5;

    /** {rear gap, front gap} from the target's ends to the nearest point in its lane, NaN when none in reach. */
    static double[] endGaps(double[] pose, List<double[]> points) {
        double c = Math.cos(pose[2]), s = Math.sin(pose[2]), rear = -OVERHANG, front = LEN - OVERHANG;
        double[] gaps = { Double.NaN, Double.NaN };
        for (double[] q : points) {
            double dx = q[0] - pose[0], dy = q[1] - pose[1], lx = dx * c + dy * s, ly = -dx * s + dy * c;
            if (Math.abs(ly) > HALF_W)
                continue;
            if (lx < rear && rear - lx <= PDC_REACH_MM && !(gaps[0] <= rear - lx))
                gaps[0] = rear - lx;
            if (lx > front && lx - front <= PDC_REACH_MM && !(gaps[1] <= lx - front))
                gaps[1] = lx - front;
        }
        return gaps;
    }

    /** The target moved along its axis back to its lock gaps, as the live sensors see them; null when they cannot tell. */
    static double[] holdGaps(double[] pose, double[] lockGaps, List<double[]> live) {
        if (lockGaps == null || live == null || live.isEmpty())
            return null;
        double[] now = endGaps(pose, live);
        double shift = !Double.isNaN(lockGaps[0]) && !Double.isNaN(now[0]) ? -(now[0] - lockGaps[0])
                : !Double.isNaN(lockGaps[1]) && !Double.isNaN(now[1]) ? now[1] - lockGaps[1] : Double.NaN;
        if (Double.isNaN(shift) || Math.abs(shift) > PDC_MAX_FIX_MM)
            return null;
        return new double[] { pose[0] + PDC_GAIN * shift * Math.cos(pose[2]), pose[1] + PDC_GAIN * shift * Math.sin(pose[2]),
                pose[2] };
    }

    /** The locked target moved toward the line seen now, or null when that line is not its own. */
    static double[] reanchor(Manoeuvre m, double[] pose, Line kerb) {
        if (kerb == null || m == Manoeuvre.U_TURN)
            return null;
        double[] p = pose.clone();
        if (!snapKerb(m, p, kerb))
            return null;
        double turn = Math.IEEEremainder(p[2] - pose[2], 2 * Math.PI);
        if (Math.hypot(p[0] - pose[0], p[1] - pose[1]) > REANCHOR_MM || Math.abs(turn) > Math.toRadians(REANCHOR_DEG))
            return null;
        return new double[] { pose[0] + REANCHOR_GAIN * (p[0] - pose[0]), pose[1] + REANCHOR_GAIN * (p[1] - pose[1]),
                pose[2] + REANCHOR_GAIN * turn };
    }

    private static boolean snapKerb(Manoeuvre m, double[] p, Line k) {
        double a = Math.atan2(k.dy, k.dx);
        double[] wanted = m == Manoeuvre.PARALLEL ? new double[] { a, a + Math.PI }
                : m == Manoeuvre.PERPENDICULAR ? new double[] { a + Math.PI / 2, a - Math.PI / 2 }
                : new double[] { a + Math.toRadians(ANGLED_DEG), a - Math.toRadians(ANGLED_DEG),
                        a + Math.toRadians(180 - ANGLED_DEG), a - Math.toRadians(180 - ANGLED_DEG) };
        double best = Double.NaN, bestDiff = Math.toRadians(SNAP_DEG);
        for (double w : wanted) {
            double diff = Math.abs(Math.IEEEremainder(w - p[2], 2 * Math.PI));
            if (diff <= bestDiff) {
                bestDiff = diff;
                best = w;
            }
        }
        if (Double.isNaN(best))
            return false;
        double[] centre = centre(p);
        double nx = -k.dy, ny = k.dx, dc = nx * (centre[0] - k.x) + ny * (centre[1] - k.y);
        if (m == Manoeuvre.PARALLEL && Math.abs(dc) - HALF_W > SNAP_MM)
            return false;
        // Turn about the body centre, then slide across the line to the gap.
        double h = Math.IEEEremainder(best, 2 * Math.PI);
        double[] turned = fromCentre(centre[0], centre[1], h);
        double side = Math.signum(dc) == 0 ? 1 : Math.signum(dc), shift;
        if (m == Manoeuvre.PARALLEL) {
            shift = side * (HALF_W + KERB_SIDE_GAP_MM) - dc;
        } else {
            double nearest = Double.POSITIVE_INFINITY;
            for (double[] c : rearCorners(turned))
                nearest = Math.min(nearest, side * (nx * (c[0] - k.x) + ny * (c[1] - k.y)));
            // Only when the rear faces the line: a bay ends at the kerb, it does not start there.
            if (nearest > side * dc || nearest > SNAP_MM)
                return false;
            shift = side * (KERB_REAR_GAP_MM - nearest);
        }
        p[0] = turned[0] + nx * shift;
        p[1] = turned[1] + ny * shift;
        p[2] = h;
        return true;
    }

    /** Slides the body out of the obstacle points, deepest first. False if it never clears. */
    private static boolean push(double[] p, List<double[]> points, boolean alongOnly) {
        double rear = -OVERHANG - OBSTACLE_GAP_MM, front = LEN - OVERHANG + OBSTACLE_GAP_MM,
                half = HALF_W + OBSTACLE_GAP_MM;
        for (int iteration = 0; iteration < 12; iteration++) {
            double c = Math.cos(p[2]), s = Math.sin(p[2]);
            double deepest = 0, moveX = 0, moveY = 0;
            for (double[] q : points) {
                double dx = q[0] - p[0], dy = q[1] - p[1];
                double lx = dx * c + dy * s, ly = -dx * s + dy * c;
                if (lx < rear || lx > front || Math.abs(ly) > half)
                    continue;
                double toFront = front - lx, toRear = lx - rear, toSide = half - Math.abs(ly);
                // The body moves away from the point by the shortest way out.
                double depth, mx = 0, my = 0;
                if (toFront <= toRear) {
                    depth = toFront;
                    mx = -toFront;
                } else {
                    depth = toRear;
                    mx = toRear;
                }
                if (!alongOnly && toSide < depth) {
                    depth = toSide;
                    mx = 0;
                    my = -Math.signum(ly) * toSide;
                }
                if (depth > deepest) {
                    deepest = depth;
                    moveX = mx;
                    moveY = my;
                }
            }
            if (deepest == 0)
                return true;
            p[0] += (moveX + Math.signum(moveX) * 10) * c - (moveY + Math.signum(moveY) * 10) * s;
            p[1] += (moveX + Math.signum(moveX) * 10) * s + (moveY + Math.signum(moveY) * 10) * c;
        }
        return false;
    }

    /**
     * The edges the magnet holds against something, for the driver to see: {edge, gap mm} with
     * edge 0 rear, 1 right, 2 front, 3 left (corner pairs of {@link #corners}). Kerb first.
     */
    static java.util.List<double[]> heldEdges(double[] pose, Line kerb, List<double[]> planObstacles) {
        java.util.List<double[]> out = new java.util.ArrayList<>();
        double[][] c = corners(pose);
        double[] mid = centre(pose);
        int kerbEdge = -1;
        if (kerb != null) {
            double best = HOLD_MM;
            for (int e = 0; e < 4; e++) {
                double[] a = c[e], b = c[(e + 1) % 4];
                double da = Math.abs(-kerb.dy * (a[0] - kerb.x) + kerb.dx * (a[1] - kerb.y)),
                        db = Math.abs(-kerb.dy * (b[0] - kerb.x) + kerb.dx * (b[1] - kerb.y));
                if (Math.abs(da - db) < 100 && Math.max(da, db) <= best) {
                    best = Math.max(da, db);
                    kerbEdge = e;
                }
            }
            if (kerbEdge >= 0) {
                double[] a = c[kerbEdge], b = c[(kerbEdge + 1) % 4];
                out.add(new double[] { kerbEdge, (Math.abs(-kerb.dy * (a[0] - kerb.x) + kerb.dx * (a[1] - kerb.y))
                        + Math.abs(-kerb.dy * (b[0] - kerb.x) + kerb.dx * (b[1] - kerb.y))) / 2 });
            }
        }
        for (int e = 0; e < 4; e++) {
            if (e == kerbEdge)
                continue;
            double[] a = c[e], b = c[(e + 1) % 4];
            double len = Math.hypot(b[0] - a[0], b[1] - a[1]), ux = (b[0] - a[0]) / len, uy = (b[1] - a[1]) / len;
            // Outward: away from the body centre.
            double nx = -uy, ny = ux;
            if (nx * (a[0] - mid[0]) + ny * (a[1] - mid[1]) < 0) {
                nx = -nx;
                ny = -ny;
            }
            double gap = Double.POSITIVE_INFINITY;
            for (double[] q : planObstacles) {
                double t = (q[0] - a[0]) * ux + (q[1] - a[1]) * uy, o = (q[0] - a[0]) * nx + (q[1] - a[1]) * ny;
                if (t >= 0 && t <= len && o >= 0 && o <= HOLD_MM)
                    gap = Math.min(gap, o);
            }
            if (gap <= HOLD_MM)
                out.add(new double[] { e, gap });
        }
        return out;
    }

    /** How far the corner that moved most is from where it was. */
    private static double cornerShift(double[] from, double[] to) {
        double[][] a = corners(from), b = corners(to);
        double most = 0;
        for (int i = 0; i < 4; i++)
            most = Math.max(most, Math.hypot(b[i][0] - a[i][0], b[i][1] - a[i][1]));
        return most;
    }

    static double[] centre(double[] p) {
        double d = LEN / 2 - OVERHANG;
        return new double[] { p[0] + d * Math.cos(p[2]), p[1] + d * Math.sin(p[2]) };
    }

    private static double[] fromCentre(double cx, double cy, double h) {
        double d = LEN / 2 - OVERHANG;
        return new double[] { cx - d * Math.cos(h), cy - d * Math.sin(h), h };
    }

    /** The four body corners (rear-left, rear-right, front-right, front-left), plan frame. */
    static double[][] corners(double[] p) {
        double c = Math.cos(p[2]), s = Math.sin(p[2]);
        double[][] local = { { -OVERHANG, HALF_W }, { -OVERHANG, -HALF_W }, { LEN - OVERHANG, -HALF_W },
                { LEN - OVERHANG, HALF_W } };
        double[][] out = new double[4][];
        for (int i = 0; i < 4; i++)
            out[i] = new double[] { p[0] + local[i][0] * c - local[i][1] * s, p[1] + local[i][0] * s + local[i][1] * c };
        return out;
    }

    private static double[][] rearCorners(double[] p) {
        double[][] all = corners(p);
        return new double[][] { all[0], all[1] };
    }
}
