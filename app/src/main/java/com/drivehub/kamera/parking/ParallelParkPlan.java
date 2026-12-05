package com.drivehub.kamera.parking;

import com.drivehub.kamera.steering.OemSteeringCurve;
import com.drivehub.kamera.steering.SteeringModel;
import com.drivehub.kamera.steering.VehicleGeometry;
import java.util.ArrayList;
import java.util.List;

/**
 * Reverse parallel parking (créneau) from the textbook start: stopped beside the car in front of
 * the space, rear bumpers level, a side gap between the two bodies. One pass, no correction move:
 * the space needed is set by the front corner clearing the car in front on the second arc. The plan is a straight
 * reverse, then two equal arcs at near-full lock (towards the kerb, then away from it), ending
 * parallel and in line with the car in front.
 *
 * <p>The straight part is the shortest that keeps the front corner clear of the car in front
 * when it swings in on the second arc; the space needed follows from where the rear ends up.
 * Car frame at the start: millimetres, origin at the body centre, X right, Y rear. Pure, JVM-tested.
 */
final class ParallelParkPlan {
    /** The usual gap between the two bodies at the start, which the driver is asked to keep. */
    static final double DEFAULT_GAP_MM = 800;
    /** Kept between the body and the car in front while turning in, and to the car behind at the end. */
    static final double MARGIN_MM = 200;
    /** Below full lock, so the plan stays reachable by a driver at the wheel. */
    static final double LOCK_SHARE = 0.95;
    static final double STEP_MM = 50;
    private static final VehicleGeometry CAR = VehicleGeometry.MG4;
    static final double AXLE_Y = CAR.rearAxleY(0), HALF_W = CAR.widthMm / 2, HALF_L = CAR.lengthMm / 2;

    /** One leg: curvature (per mm, positive right as in SteeringModel) and length along the rear axle. */
    static final class Leg {
        final double curvaturePerMm, lengthMm;

        Leg(double curvaturePerMm, double lengthMm) {
            this.curvaturePerMm = curvaturePerMm;
            this.lengthMm = lengthMm;
        }
    }

    final boolean right;
    final List<Leg> legs = new ArrayList<>();
    /** Rear bumper centre along the plan, x0,y0,x1,y1... */
    final double[] trace;
    /** Body corners at the end (front-left, front-right, rear-right, rear-left), x0,y0... */
    final double[] ghost;
    /** From the rear bumper of the car in front to the front of the car behind. */
    final double spaceNeededMm;

    private ParallelParkPlan(boolean right, List<Leg> legs, double[] trace, double[] ghost, double spaceNeededMm) {
        this.right = right;
        this.legs.addAll(legs);
        this.trace = trace;
        this.ghost = ghost;
        this.spaceNeededMm = spaceNeededMm;
    }

    static ParallelParkPlan build(boolean right) {
        return build(right, DEFAULT_GAP_MM, HALF_L);
    }

    static ParallelParkPlan build(boolean right, double gapMm) {
        return build(right, gapMm, HALF_L);
    }

    /**
     * right: the space is on the right. gapMm: between the two bodies at the start. frontRearY: the
     * rear bumper of the car in front, in this car's frame at the start.
     */
    static ParallelParkPlan build(boolean right, double gapMm, double frontRearY) {
        double maxK = new SteeringModel().solve(OemSteeringCurve.MAX_INPUT_DEGREES).curvaturePerMm;
        double k = Math.abs(maxK) * LOCK_SHARE, radius = 1 / k;
        // Lateral shift into line with the car in front (same width assumed): 2R(1 - cos θ).
        double shift = CAR.widthMm + gapMm, theta = Math.acos(1 - shift / (2 * radius));
        double sign = right ? 1 : -1;
        for (double straight = 0; straight <= 4000; straight += STEP_MM) {
            List<Leg> legs = new ArrayList<>();
            legs.add(new Leg(0, straight));
            legs.add(new Leg(sign * k, radius * theta));
            legs.add(new Leg(-sign * k, radius * theta));
            if (!clearOfFrontCar(legs, sign, gapMm, frontRearY))
                continue;
            double[] end = walk(legs, Double.MAX_VALUE);
            double[] ghost = new double[8];
            double[][] corners = { { -HALF_W, -HALF_L }, { HALF_W, -HALF_L }, { HALF_W, HALF_L }, { -HALF_W, HALF_L } };
            for (int i = 0; i < 4; i++) {
                double[] p = bodyPoint(end, corners[i][0], corners[i][1]);
                ghost[2 * i] = p[0];
                ghost[2 * i + 1] = p[1];
            }
            double rearEnd = bodyPoint(end, 0, HALF_L)[1];
            return new ParallelParkPlan(right, legs, trace(legs), ghost, rearEnd - frontRearY + MARGIN_MM);
        }
        throw new IllegalStateException("no clear plan within 4 m of straight reverse");
    }

    double totalMm() {
        double sum = 0;
        for (Leg leg : legs)
            sum += leg.lengthMm;
        return sum;
    }

    /** The leg being driven after travelledMm, or -1 once the plan is done. */
    int legAt(double travelledMm) {
        double start = 0;
        for (int i = 0; i < legs.size(); i++) {
            start += legs.get(i).lengthMm;
            if (travelledMm < start)
                return i;
        }
        return -1;
    }

    /** What is left of the leg being driven after travelledMm. */
    double leftInLeg(double travelledMm) {
        double end = 0;
        for (Leg leg : legs) {
            end += leg.lengthMm;
            if (travelledMm < end)
                return end - travelledMm;
        }
        return 0;
    }

    /** The car in front: its rear bumper and the side facing the space, sampled every 100 mm. */
    private static boolean clearOfFrontCar(List<Leg> legs, double sign, double gapMm, double frontRearY) {
        List<double[]> car = new ArrayList<>();
        double near = sign * (HALF_W + gapMm), far = sign * (HALF_W + gapMm + CAR.widthMm);
        for (double t = 0; t <= 1.0001; t += 0.05)
            car.add(new double[] { near + (far - near) * t, frontRearY });
        for (double y = frontRearY - 100; y >= frontRearY - 1500; y -= 100)
            car.add(new double[] { near, y });
        double total = 0;
        for (Leg leg : legs)
            total += leg.lengthMm;
        for (double s = 0; s <= total; s += STEP_MM / 2) {
            double[] pose = walk(legs, s);
            for (double[] p : car)
                if (insideExpanded(pose, p, MARGIN_MM))
                    return false;
        }
        return true;
    }

    private static boolean insideExpanded(double[] pose, double[] p, double margin) {
        // World point into the car's own frame: undo the heading about the rear axle.
        double dx = p[0] - pose[0], dy = p[1] - pose[1], c = Math.cos(-pose[2]), s = Math.sin(-pose[2]);
        double x = dx * c - dy * s, y = AXLE_Y + dx * s + dy * c;
        return Math.abs(x) <= HALF_W + margin && y >= -HALF_L - margin && y <= HALF_L + margin;
    }

    private static double[] trace(List<Leg> legs) {
        double total = 0;
        for (Leg leg : legs)
            total += leg.lengthMm;
        int n = (int) Math.ceil(total / STEP_MM);
        double[] out = new double[2 * (n + 1)];
        for (int i = 0; i <= n; i++) {
            double[] p = bodyPoint(walk(legs, Math.min(total, i * STEP_MM)), 0, HALF_L);
            out[2 * i] = p[0];
            out[2 * i + 1] = p[1];
        }
        return out;
    }

    /** Rear-axle pose {x, y, heading} after reversing s along the legs; heading as in reverseSweep. */
    static double[] walk(List<Leg> legs, double s) {
        double x = 0, y = AXLE_Y, h = 0;
        for (Leg leg : legs) {
            if (s <= 0)
                break;
            double ds = Math.min(s, leg.lengthMm);
            if (ds <= 0)
                continue;
            double lx, ly, a;
            if (leg.curvaturePerMm == 0) {
                lx = 0;
                ly = ds;
                a = 0;
            } else {
                double cx = 1 / leg.curvaturePerMm;
                a = -leg.curvaturePerMm * ds;
                lx = cx - cx * Math.cos(a);
                ly = -cx * Math.sin(a);
            }
            x += lx * Math.cos(h) - ly * Math.sin(h);
            y += lx * Math.sin(h) + ly * Math.cos(h);
            h += a;
            s -= ds;
        }
        return new double[] { x, y, h };
    }

    /** A point of the body (car frame at rest) placed at the given rear-axle pose. */
    static double[] bodyPoint(double[] pose, double bx, double by) {
        double dy = by - AXLE_Y, c = Math.cos(pose[2]), s = Math.sin(pose[2]);
        return new double[] { pose[0] + bx * c - dy * s, pose[1] + bx * s + dy * c };
    }
}
