package com.drivehub.kamera.parking;

import com.drivehub.kamera.steering.OemSteeringCurve;
import com.drivehub.kamera.steering.SteeringModel;
import com.drivehub.kamera.steering.VehicleGeometry;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Plans the way a driver parks: straight, full lock, straight, one action at a time. The textbook
 * moves (Han, Vehicles 2022, 4(4), 1195: ahead then back at full lock into a bay, ahead then back
 * at one lock and the other into a parallel space, opening away from the space first in a narrow
 * aisle) are all of the form straight, arc, straight, arc, straight. Every such sequence that ends
 * on the target is solved in closed form, the Reeds-Shepp paths are added for the three-point
 * turns, and the cheapest one <em>for a driver</em> that clears the obstacles wins: gear changes
 * and wheel work cost more than metres, and so does swinging the nose where nobody looked.
 *
 * <p>A space too short for one pass is solved backwards, as a driver leaves it ({@link #escape}).
 *
 * <p>Plan frame: origin at a rear axle, x forward, y left, heading counter-clockwise, mm and
 * radians. Pure, testable on the JVM.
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
    /**
     * Body clearance from every obstacle point: what a plan keeps when that costs little, a driver
     * being 10 or 20 cm off it, where a way out of a tight space stops, and the least there is.
     */
    static final double EASY_MARGIN_MM = 300, TIGHT_MARGIN_MM = 200, MARGIN_MM = 120;
    static final double STEP_MM = 100;
    /** Reached: within this of the target along the space and across it, and turned less than ARRIVED_DEG. */
    static final double ARRIVED_ALONG_MM = 250, ARRIVED_ACROSS_MM = 200, ARRIVED_DEG = 4;

    // What a move costs the driver, in millimetres of driving.
    /** A stop and a change of gear. */
    static final double CUSP_COST = 3000;
    /** Turning the wheel from straight to full lock, at a standstill. */
    static final double WHEEL_COST = 1500;
    /** Per mm the body swings past the side the car has already been on: a post may stand there. */
    static final double SWING_COST = 3;
    /**
     * Next to a parallel space the nose needs about this much; past it the car crosses the street,
     * and no plan goes as far as the last one: the other kerb may be there. Knobs.
     */
    static final double STREET_MM = 1300, STREET_COST = 20, STREET_END_MM = 2000;
    /** Per mm closer to an obstacle than the easy margin. */
    static final double NEAR_COST = 20;
    /** Per mm (and per 1/60 degree) the plan stops off the target, instead of a move too short to drive. */
    static final double MISS_COST = 5;
    /** The rest of a plan is worth keeping when it ends no further off than this (mm, 1/60 degree). */
    static final double REST_MM = 700, IN_SPACE_MM = 2000;
    /** One more action: a stop, new words to read, a move to watch. */
    static final double ACTION_COST = 1500;
    /** Asking for the other gear while the car already moves the way it is in. */
    static final double AGAINST_GEAR_COST = 6000;
    /** Asking for something else than what is on the screen. */
    static final double CHANGE_COST = 1500;
    /** Driving the move before the other way round: the start of an endless to and fro, dearer each time. */
    static final double UNDO_COST = 5000;

    /** Moves shorter than this are not worth asking for. */
    static final double SHORT_MM = 400, SHORT_DEG = 5;
    /** "Full lock, 10 cm" is no help: such a move is for a space nothing else gets into. */
    static final double MIN_LEG_MM = 300, TINY_COST = 4000;
    static final double MAX_STRAIGHT_MM = 12_000;
    /** Collision checks one search may spend: the head unit's bound, whatever the obstacles. */
    static final int MAX_CHECKS = 1000, LINK_CHECKS = 40;

    static final char L = ReedsShepp.L, R = ReedsShepp.R, S = ReedsShepp.S;
    /** The wheel stays where the driver has it. */
    static final char HOLD = 'H';

    /** One action: the wheel is set, then the car drives mm in that gear. */
    static final class Leg {
        final char wheel;
        final int gear;
        final double mm;
        /** Counter-clockwise turn per mm driven forwards. */
        final double curvature;

        Leg(char wheel, int gear, double mm, double curvature) {
            this.wheel = wheel;
            this.gear = gear;
            this.mm = mm;
            this.curvature = curvature;
        }

        /** Signed mm: backwards is negative. */
        static Leg of(char wheel, double mm, double radius) {
            return new Leg(wheel, mm < 0 ? -1 : 1, Math.abs(mm), wheel == L ? 1 / radius : wheel == R ? -1 / radius : 0);
        }

        @Override public String toString() {
            return String.format(Locale.US, "%s%c%.1f", gear < 0 ? "R" : "D", wheel, mm / 1000);
        }
    }

    static final class Plan {
        final List<Leg> legs;
        /** Poses {x, y, heading, direction} along the plan. */
        final List<double[]> poses = new ArrayList<>();
        /** Per leg, the index of its last pose. */
        final int[] ends;
        /** No body/obstacle overlap along the whole plan. */
        final boolean clear;
        final boolean arrived;
        double cost;

        Plan(double[] start, List<Leg> legs, boolean clear, boolean arrived) {
            this.legs = merge(legs);
            this.clear = clear;
            this.arrived = arrived;
            ends = new int[this.legs.size()];
            double[] p = { start[0], start[1], start[2], this.legs.isEmpty() ? 1 : this.legs.get(0).gear };
            poses.add(p);
            for (int i = 0; i < ends.length; i++) {
                Leg leg = this.legs.get(i);
                int n = Math.max(1, (int) Math.ceil(leg.mm / STEP_MM));
                double[] from = p;
                for (int k = 1; k <= n; k++) {
                    double[] q = along(from, leg.curvature, leg.gear * leg.mm * k / n);
                    p = new double[] { q[0], q[1], q[2], leg.gear };
                    poses.add(p);
                }
                ends[i] = poses.size() - 1;
            }
        }

        private static List<Leg> merge(List<Leg> legs) {
            List<Leg> out = new ArrayList<>();
            for (Leg leg : legs) {
                Leg last = out.isEmpty() ? null : out.get(out.size() - 1);
                if (last != null && last.gear == leg.gear && last.wheel == leg.wheel && last.curvature == leg.curvature)
                    out.set(out.size() - 1, new Leg(leg.wheel, leg.gear, last.mm + leg.mm, leg.curvature));
                else if (leg.mm > 1)
                    out.add(leg);
            }
            return out;
        }

        double lengthMm() {
            double sum = 0;
            for (Leg leg : legs)
                sum += leg.mm;
            return sum;
        }

        /** How many times the gear changes along the plan. */
        int cusps() {
            int n = 0;
            for (int i = 1; i < legs.size(); i++)
                if (legs.get(i).gear != legs.get(i - 1).gear)
                    n++;
            return n;
        }

        @Override public String toString() {
            StringBuilder b = new StringBuilder();
            for (Leg leg : legs)
                b.append(b.length() == 0 ? "" : " ").append(leg);
            return b.toString();
        }
    }

    /** The driver and the place as they are: what makes one plan easier than another now. */
    static final class Situation {
        /** The gear engaged, +1, -1 or 0 unknown, and whether the car already moved this way in it. */
        int gear;
        boolean rolled;
        /** The wheel now as a curvature (counter-clockwise per mm forwards), NaN when unread. */
        double curvature = Double.NaN;
        /** The radius this driver's full lock gives. */
        double radius = RADIUS_MM;
        /** What the screen asks for, null when nothing yet, and what was to be driven next. */
        Leg shown;
        List<Leg> rest;
        /** The move the driver just made, null when none, and how often the gear changed so far. */
        Leg last;
        int shifts;
        /** The aisle: heading, +1 when the space is on its left, and how far across the car already was on the other side. */
        double laneHeading;
        int spaceSide;
        double freeMm;
        boolean parallel;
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

    /** Plans from the car itself to a target in its plan frame. obstacles: points in the car frame. */
    static Plan plan(double gx, double gy, double gh, List<double[]> obstacles) {
        List<double[]> points = new ArrayList<>(obstacles.size());
        for (double[] p : obstacles)
            points.add(toPlan(p[0], p[1]));
        return plan(new double[3], new double[] { gx, gy, gh }, points, new Situation());
    }

    /**
     * Plans from the rear-axle pose car to goal, all in one plan frame, points being obstacles.
     * Never null: with no clear plan, the cheapest one comes back with clear=false.
     */
    static Plan plan(double[] car, double[] goal, List<double[]> points, Situation now) {
        if (arrived(car, goal))
            return new Plan(car, new ArrayList<>(), true, true);
        Obstacles obstacles = new Obstacles(car, points);
        Plan best = search(car, goal, obstacles, now, FINE, MAX_CHECKS);
        if (best != null && best.clear)
            return best;
        Plan escape = escape(car, goal, obstacles, TIGHT_MARGIN_MM, now);
        if (escape == null)
            escape = escape(car, goal, obstacles, MARGIN_MM, now);
        if (escape == null)
            escape = wiggle(car, goal, obstacles, now);
        for (int i = 0; escape == null && i < WAYS_OUT.length; i++) {
            // Out of a corner first, and the whole thing again from there.
            Leg out = Leg.of((char) WAYS_OUT[i][0], WAYS_OUT[i][1], now.radius);
            Plan first = new Plan(car, java.util.Collections.singletonList(out), true, false);
            if (obstacles.room(first.poses, MARGIN_MM) < 0)
                continue;
            Plan rest = escape(first.poses.get(first.poses.size() - 1), goal, obstacles, MARGIN_MM, now);
            if (rest == null)
                continue;
            List<Leg> legs = new ArrayList<>();
            legs.add(out);
            legs.addAll(rest.legs);
            escape = new Plan(car, legs, true, false);
            if (crosses(escape.poses, now))
                escape = null;
        }
        if (escape != null)
            return escape;
        return best != null ? best : new Plan(car, new ArrayList<>(), false, false);
    }

    /** The moves tried to get out of a corner: wheel, mm. */
    private static final int[][] WAYS_OUT = { { S, 1500 }, { S, 3000 }, { L, 2000 }, { R, 2000 }, { S, -1500 }, { L, -2000 }, { R, -2000 } };

    static boolean arrived(double[] car, double[] goal) {
        return arrived(car, goal, 1);
    }

    /** slack: how many times the tolerance. */
    static boolean arrived(double[] car, double[] goal, double slack) {
        double[] g = relative(car, goal);
        double c = Math.cos(g[2]), s = Math.sin(g[2]);
        return Math.abs(g[0] * c + g[1] * s) <= slack * ARRIVED_ALONG_MM && Math.abs(-g[0] * s + g[1] * c) <= slack * ARRIVED_ACROSS_MM
                && Math.abs(Math.toDegrees(g[2])) <= slack * ARRIVED_DEG;
    }

    /** Pose b seen from pose a. */
    static double[] relative(double[] a, double[] b) {
        double c = Math.cos(a[2]), s = Math.sin(a[2]), dx = b[0] - a[0], dy = b[1] - a[1];
        return new double[] { dx * c + dy * s, -dx * s + dy * c, wrap(b[2] - a[2]) };
    }

    static double wrap(double angle) {
        return Math.IEEEremainder(angle, 2 * Math.PI);
    }

    /** The pose after driving mm (signed) with that curvature. */
    static double[] along(double[] p, double curvature, double mm) {
        double h = p[2], v = curvature * mm;
        if (Math.abs(v) < 1e-9)
            return new double[] { p[0] + mm * Math.cos(h), p[1] + mm * Math.sin(h), h };
        double r = 1 / curvature;
        return new double[] { p[0] + r * (Math.sin(h + v) - Math.sin(h)), p[1] + r * (Math.cos(h) - Math.cos(h + v)), h + v };
    }

    // --- candidates -----------------------------------------------------------------------------

    /** How finely the first arc's turn and the free straight are tried. */
    private static final class Grid {
        final int stepDeg;
        final double[] straights;

        Grid(int stepDeg, double... straights) {
            this.stepDeg = stepDeg;
            this.straights = straights;
        }
    }

    private static final Grid FINE = new Grid(5, -5000, -4000, -3000, -2000, -1000, -500, 500, 1000, 2000, 3000, 4000, 5000, 6500),
            COARSE = new Grid(10, -3000, -1500, 1500, 3000);
    private static final int MAX_TURN_DEG = 120;

    private static final class Candidate {
        final List<Leg> legs;
        final double cost;

        Candidate(List<Leg> legs, double cost) {
            this.legs = legs;
            this.cost = cost;
        }
    }

    /** The cheapest clear plan; else the cheapest one, not clear; null when none ends on the goal. */
    private static Plan search(double[] car, double[] goal, Obstacles obstacles, Situation now, Grid grid, int checks) {
        List<Candidate> all = new ArrayList<>();
        double[] g = relative(car, goal);
        solve(all, null, g, now, grid);
        // What was planned before, even if it now ends a little off: a stop is never exact, and
        // another action to make up for it would not be either.
        if (now.rest != null) {
            double[] end = new double[3];
            for (Leg leg : now.rest)
                end = along(end, leg.curvature, leg.gear * leg.mm);
            double off = Math.hypot(end[0] - g[0], end[1] - g[1]) + 60 * Math.abs(Math.toDegrees(wrap(end[2] - g[2])));
            if (off <= REST_MM)
                all.add(new Candidate(now.rest, cost(now.rest, now) + MISS_COST * off));
        }
        for (ReedsShepp.Path path : ReedsShepp.all(g[0] / now.radius, g[1] / now.radius, g[2])) {
            List<Leg> legs = new ArrayList<>();
            for (int i = 0; i < path.types.length; i++)
                if (Math.abs(path.lengths[i]) * now.radius > 1)
                    legs.add(Leg.of(path.types[i], path.lengths[i] * now.radius, now.radius));
            // A formula edge case that does not end on the pose is never offered.
            double[] end = new double[3];
            for (Leg leg : legs)
                end = along(end, leg.curvature, leg.gear * leg.mm);
            if (Math.hypot(end[0] - g[0], end[1] - g[1]) <= 50)
                all.add(new Candidate(legs, cost(legs, now)));
        }
        // The wheel as the driver holds it, for a while, then a plan from there.
        if (now.gear != 0 && Math.abs(now.curvature) > 1e-4)
            for (double mm = 400; mm <= 4400; mm += 400) {
                Leg hold = new Leg(HOLD, now.gear, mm, now.curvature);
                solve(all, hold, relative(along(new double[3], hold.curvature, hold.gear * mm), g), now, COARSE);
            }
        all.sort(Comparator.comparingDouble(c -> c.cost));
        Plan best = null, fallback = null;
        for (Candidate c : all) {
            if (best != null && c.cost >= best.cost || checks-- <= 0)
                break;
            Plan plan = new Plan(car, c.legs, true, false);
            double room = obstacles.room(plan.poses, MARGIN_MM);
            if (room < 0 || crosses(plan.poses, now)) {
                if (fallback == null)
                    fallback = new Plan(car, c.legs, false, false);
                continue;
            }
            plan.cost = c.cost + swingCost(plan.poses, now) + NEAR_COST * (EASY_MARGIN_MM - room);
            if (best == null || plan.cost < best.cost)
                best = plan;
        }
        return best != null ? best : fallback;
    }

    /**
     * Every straight, arc, straight, arc, straight from (0,0,0) to g. The first arc's turn is tried
     * on a grid and the second one makes up the heading; of the three straights one is tried and
     * the other two solve the position. first: driven before, or null.
     */
    private static void solve(List<Candidate> out, Leg first, double[] g, Situation now, Grid grid) {
        double cg = Math.cos(g[2]), sg = Math.sin(g[2]);
        // In the space already, nearly there is worth offering: there may be no room to do better.
        double near = Math.hypot(g[0], g[1]) < IN_SPACE_MM ? REST_MM : SHORT_MM;
        for (int deg = -MAX_TURN_DEG; deg <= MAX_TURN_DEG; deg += grid.stepDeg) {
            double t1 = Math.toRadians(deg), t2 = wrap(g[2] - t1), c1 = Math.cos(t1), s1 = Math.sin(t1);
            if (Math.abs(Math.toDegrees(t2)) > 180.01)
                continue;
            boolean arc1 = deg != 0, arc2 = Math.abs(Math.toDegrees(t2)) >= SHORT_DEG;
            double heading = arc2 ? 0 : 60 * Math.abs(Math.toDegrees(t2));
            // A turn is driven ahead at one lock or back at the other.
            for (int w1 = 0; w1 < (arc1 ? 2 : 1); w1++) {
                Leg a1 = arc1 ? arcFor(t1, w1 == 0, now.radius) : null;
                double[] d1 = arc1 ? along(new double[3], a1.curvature, a1.gear * a1.mm) : new double[3];
                for (int w2 = 0; w2 < (arc2 ? 2 : 1); w2++) {
                    Leg a2 = arc2 ? arcFor(t2, w2 == 0, now.radius) : null;
                    double[] d2 = arc2 ? along(new double[] { 0, 0, t1 }, a2.curvature, a2.gear * a2.mm) : new double[3];
                    double dx = g[0] - d1[0] - d2[0], dy = g[1] - d1[1] - d2[1];
                    // No middle straight: s1 (1,0) + s3 (cg,sg) = d.
                    if (Math.abs(sg) > 0.05)
                        add(out, first, a1, a2, dx - dy / sg * cg, 0, dy / sg, heading, near, now);
                    for (int i = -1; i < grid.straights.length; i++) {
                        double fixed = i < 0 ? 0 : grid.straights[i];
                        // The last straight tried: s1 (1,0) + s2 (c1,s1) = d - s3 (cg,sg).
                        double ex = dx - fixed * cg, ey = dy - fixed * sg;
                        if (Math.abs(s1) > 0.05)
                            add(out, first, a1, a2, ex - ey / s1 * c1, ey / s1, fixed, heading, near, now);
                        else if (Math.abs(ey) <= SHORT_MM)
                            add(out, first, a1, a2, ex, 0, fixed, heading + Math.abs(ey), near, now);
                        // The first straight tried: s2 (c1,s1) + s3 (cg,sg) = d - s1 (1,0).
                        double det = c1 * sg - s1 * cg, fx = dx - fixed;
                        if (Math.abs(det) > 0.05)
                            add(out, first, a1, a2, fixed, (fx * sg - dy * cg) / det, (c1 * dy - s1 * fx) / det, heading, near, now);
                    }
                }
            }
        }
    }

    private static Leg arcFor(double turn, boolean ahead, double radius) {
        double mm = Math.abs(turn) * radius;
        return ahead ? Leg.of(turn > 0 ? L : R, mm, radius) : Leg.of(turn > 0 ? R : L, -mm, radius);
    }

    private static void add(List<Candidate> out, Leg first, Leg a1, Leg a2, double s1, double s2, double s3, double miss,
            double most, Situation now) {
        if (Math.abs(s1) > MAX_STRAIGHT_MM || Math.abs(s2) > MAX_STRAIGHT_MM || Math.abs(s3) > MAX_STRAIGHT_MM)
            return;
        List<Leg> legs = new ArrayList<>(6);
        if (first != null)
            legs.add(first);
        double dropped = miss;
        for (int i = 0; i < 5; i++) {
            Leg arc = i == 1 ? a1 : a2;
            double s = i == 0 ? s1 : i == 2 ? s2 : s3;
            if (i % 2 == 1) {
                if (arc != null)
                    legs.add(arc);
            } else if (Math.abs(s) >= SHORT_MM) {
                legs.add(Leg.of(S, s, now.radius));
            } else {
                dropped += Math.abs(s);
            }
        }
        if (dropped <= most && !legs.isEmpty())
            out.add(new Candidate(legs, cost(legs, now) + MISS_COST * dropped));
    }

    /** What the legs cost the driver, from the wheel and the gear as they are now. */
    private static double cost(List<Leg> legs, Situation now) {
        double sum = 0, wheel = Double.isNaN(now.curvature) ? 0 : now.curvature * RADIUS_MM;
        int gear = now.gear;
        for (int i = 0; i < legs.size(); i++) {
            Leg leg = legs.get(i);
            double lock = leg.curvature * RADIUS_MM;
            sum += leg.mm + WHEEL_COST * Math.abs(lock - wheel) + ACTION_COST + (leg.mm < MIN_LEG_MM ? TINY_COST : 0);
            if (gear != 0 && leg.gear != gear)
                sum += i == 0 && now.rolled ? AGAINST_GEAR_COST : CUSP_COST;
            Leg before = i == 0 ? now.last : legs.get(i - 1);
            if (before != null && before.gear != leg.gear && before.wheel == leg.wheel)
                sum += UNDO_COST * (1 + now.shifts);
            wheel = lock;
            gear = leg.gear;
        }
        Leg first = legs.get(0);
        if (now.shown != null && (now.shown.gear != first.gear || now.shown.wheel != first.wheel))
            sum += CHANGE_COST;
        return sum + WHEEL_COST / 2 * Math.abs(wheel);
    }

    private static boolean crosses(List<double[]> poses, Situation now) {
        return now.parallel && swing(poses, now) > STREET_END_MM;
    }

    private static double swingCost(List<double[]> poses, Situation now) {
        double swing = swing(poses, now);
        return SWING_COST * swing + (now.parallel ? STREET_COST * Math.max(0, swing - STREET_MM) : 0);
    }

    /** How far the body goes past the outer side the car was already on, mm. */
    static double swing(List<double[]> poses, Situation now) {
        if (now.spaceSide == 0)
            return 0;
        double most = 0;
        for (double[] p : poses)
            most = Math.max(most, outer(p, now.laneHeading, now.spaceSide) - now.freeMm);
        return most;
    }

    /** The body's furthest reach across the aisle, on the side away from the space. */
    static double outer(double[] pose, double laneHeading, int spaceSide) {
        double c = Math.cos(laneHeading), s = Math.sin(laneHeading), most = Double.NEGATIVE_INFINITY;
        for (double[] q : GuideTarget.corners(pose))
            most = Math.max(most, -spaceSide * (-q[0] * s + q[1] * c));
        return most;
    }

    // --- tight spaces ---------------------------------------------------------------------------

    /** Straight out of a bay by this much before the first turn, mm. */
    private static final double[] OUT_MM = { 0, 1500, 2500, 3500, 4500 };

    /**
     * From the target, as a driver leaves it: straight out, then at full lock towards the aisle
     * until the body would touch, back at the other lock, again, until the car can reach that pose
     * by itself. The driver gets the whole thing in driving order.
     */
    private static Plan escape(double[] car, double[] goal, Obstacles obstacles, double margin, Situation now) {
        Plan best = null;
        double[] seen = relative(goal, car);
        for (double out : OUT_MM) {
            // Straight out helps where the space opens ahead of the car, not beside it.
            if (out > 0 && Math.abs(Math.sin(goal[2] - car[2])) < 0.3)
                break;
            double[] exit = along(goal, 0, out);
            if (obstacles.room(java.util.Arrays.asList(along(goal, 0, out / 2), exit), margin) < 0)
                break;
            for (int variant = 0; variant < 4; variant++) {
                char toward = variant % 2 == 0 == seen[1] >= 0 ? L : R, away = toward == L ? R : L;
                double[] pose = exit;
                List<Leg> back = new ArrayList<>();
                if (out > 0)
                    back.add(Leg.of(S, -out, now.radius));
                for (int move = 0; move < MAX_MOVES; move++) {
                    boolean forward = (move + variant / 2) % 2 == 0;
                    Leg unit = Leg.of(forward ? toward : away, forward ? STEP_MM : -STEP_MM, now.radius);
                    double travelled = 0;
                    while (travelled < MAX_ARC_MM) {
                        double[] next = along(pose, unit.curvature, unit.gear * STEP_MM);
                        if (obstacles.room(java.util.Collections.singletonList(next), margin) < 0)
                            break;
                        pose = next;
                        travelled += STEP_MM;
                    }
                    if (travelled < STEP_MM)
                        break;
                    back.add(0, Leg.of(unit.wheel, -unit.gear * travelled, now.radius));
                    if (travelled >= MAX_ARC_MM)
                        break;
                    Plan link = search(car, pose, obstacles, now, COARSE, LINK_CHECKS);
                    if (link == null || !link.clear)
                        continue;
                    List<Leg> legs = new ArrayList<>(link.legs);
                    legs.addAll(back);
                    Plan plan = new Plan(car, legs, true, false);
                    double[] end = plan.poses.get(plan.poses.size() - 1);
                    if (Math.hypot(end[0] - goal[0], end[1] - goal[1]) > SHORT_MM || obstacles.room(plan.poses, MARGIN_MM) < 0
                            || crosses(plan.poses, now))
                        continue;
                    plan.cost = cost(plan.legs, now) + swingCost(plan.poses, now);
                    if (best == null || plan.cost < best.cost)
                        best = plan;
                    break;
                }
            }
        }
        return best;
    }

    /** Hemmed in where the car stands: one move out of there first, then a plan. */
    private static Plan wiggle(double[] car, double[] goal, Obstacles obstacles, Situation now) {
        Plan best = null;
        for (int gear = -1; gear <= 1; gear += 2)
            for (char wheel : new char[] { S, L, R }) {
                double[] pose = car;
                for (int k = 1; k <= 30; k++) {
                    Leg move = Leg.of(wheel, gear * k * STEP_MM, now.radius);
                    pose = along(car, move.curvature, gear * move.mm);
                    if (obstacles.room(java.util.Collections.singletonList(pose), MARGIN_MM) < 0)
                        break;
                    if (k % 6 != 0)
                        continue;
                    Plan rest = search(pose, goal, obstacles, now, COARSE, LINK_CHECKS);
                    if (rest == null || !rest.clear)
                        continue;
                    List<Leg> legs = new ArrayList<>();
                    legs.add(move);
                    legs.addAll(rest.legs);
                    Plan plan = new Plan(car, legs, true, false);
                    if (crosses(plan.poses, now))
                        continue;
                    plan.cost = cost(plan.legs, now) + swingCost(plan.poses, now);
                    if (best == null || plan.cost < best.cost)
                        best = plan;
                }
            }
        return best;
    }

    // --- obstacles ------------------------------------------------------------------------------

    /**
     * Obstacle points, each with how close the car may come: the margin, or a little under where it
     * stands when that is less already. A point under the car is not an obstacle.
     */
    static final class Obstacles {
        private static final double REAR = AXLE_Y - CAR.lengthMm / 2, FRONT = AXLE_Y + CAR.lengthMm / 2, HALF = CAR.widthMm / 2;
        private final double[] x, y, now;
        private final int count;

        Obstacles(double[] car, List<double[]> points) {
            x = new double[points.size()];
            y = new double[points.size()];
            now = new double[points.size()];
            double c = Math.cos(car[2]), s = Math.sin(car[2]);
            int n = 0;
            for (double[] p : points) {
                double off = off(p[0] - car[0], p[1] - car[1], c, s);
                if (off <= 0)
                    continue;
                x[n] = p[0];
                y[n] = p[1];
                now[n++] = 0.6 * off;
            }
            count = n;
        }

        /** From the body to a point (dx, dy) away from the rear axle, the car heading (c, s); negative under it. */
        static double off(double dx, double dy, double c, double s) {
            double lx = dx * c + dy * s, ly = -dx * s + dy * c;
            return Math.max(Math.max(REAR - lx, lx - FRONT), Math.abs(ly) - HALF);
        }

        /** The least room around the body along the poses, the easy margin at most; -1 when under the margin. */
        double room(List<double[]> poses, double margin) {
            double reach = Math.hypot(FRONT, HALF) + EASY_MARGIN_MM, least = EASY_MARGIN_MM;
            // Every other pose, from the last one back: 20 cm apart is fine enough for the margins.
            for (int k = poses.size() - 1; k >= 0; k -= 2) {
                double[] pose = poses.get(k);
                double c = Math.cos(pose[2]), s = Math.sin(pose[2]);
                for (int i = 0; i < count; i++) {
                    double dx = x[i] - pose[0], dy = y[i] - pose[1];
                    if (Math.abs(dx) > reach || Math.abs(dy) > reach)
                        continue;
                    double off = off(dx, dy, c, s);
                    if (off >= least || off >= now[i])
                        continue;
                    if (off < margin)
                        return -1;
                    least = off;
                }
            }
            return least;
        }
    }
}
