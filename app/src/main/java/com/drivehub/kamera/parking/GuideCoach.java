package com.drivehub.kamera.parking;

import com.drivehub.kamera.steering.OemSteeringCurve;
import com.drivehub.kamera.steering.SteeringModel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Turns a {@link GuidePlanner} plan into one action at a time: stop, change gear, set the wheel,
 * drive until the next stop. The plan is kept while the driver follows it, which costs nothing and
 * keeps the words on the screen still; it is made again from where the car stands when the driver
 * leaves it, chooses the other gear, or an obstacle comes into it.
 *
 * <p>The places next to the space are taken to be occupied until the car drives through one.
 *
 * <p>Ground frame: a plan frame that stays put while the car moves. One thread. Pure, testable on
 * the JVM.
 */
final class GuideCoach {
    enum Action { STOP, SHIFT, TURN, GO, ARRIVED, BLOCKED }

    /** What the driver is told, and why: everything the trace needs to tell a wrong word from a wrong turn. */
    static final class Step {
        Action action = Action.BLOCKED;
        /** The move under way or coming next; null when arrived or without a way. */
        GuidePlanner.Leg leg;
        /** Left to drive on it, and its whole length. */
        double remainingMm, legMm;
        /** The plan from the car on, its first leg cut to what is left. */
        GuidePlanner.Plan ahead;
        /** Why the plan was last made, how many were, and the time the last one took. */
        String reason = "";
        int plans;
        double planMs;
        /** How far the car is off its plan. */
        double offMm, offDeg;
        boolean moving;
        /** Obstacles taken for the places next to the space, ground frame, and the cars they stand for. */
        List<double[]> neighbours = new ArrayList<>(), beside = new ArrayList<>();
    }

    /** Gears as the car reports them. */
    static final int GEAR_REVERSE = 2, GEAR_DRIVE = 4;
    /** Off the plan by more than this, it is made again. */
    static final double OFF_MM = 200, OFF_DEG = 5;
    /** The target moved by more than this (the magnet, a correction by the cameras). */
    private static final double GOAL_MM = 100, GOAL_DEG = 2;
    /** The driver needs this long to stop once told to: a first guess, then learnt from each stop. */
    private static final double REACTION_S = 0.8, MIN_REACTION_S = 0.2, MAX_REACTION_S = 2;
    /** Close enough to leave it there rather than change gear again, in arrival tolerances. */
    static final double GOOD_ENOUGH = 1.6;
    /** And a little less particular after each gear change past these. */
    private static final int PATIENCE = 3;
    private static final double GIVING_IN = 0.4, MAX_SLACK = 2.2;
    /** Standing this close to the end of a move, it is done. */
    static final double DONE_MM = 300;
    /** The rest of the plan is kept when it still ends this close to the target from where the car stopped. */
    private static final double KEEP_MM = 250, KEEP_DEG = 4;
    /** The path the car is on is given up when it would pass an obstacle closer than this. */
    private static final double TOUCH_MM = 40;
    /** Share of full lock that counts as full lock, and as straight; then while driving on it. */
    private static final double LOCK_READY = 0.93, LOCK_HELD = 0.72, STRAIGHT_READY_DEG = 30, STRAIGHT_HELD_DEG = 60, PART_DEG = 150;
    /** No more than one new plan in this time while the car moves. */
    private static final long REPLAN_MS = 500, BLOCKED_REPLAN_MS = 1000;
    /** Bumper to bumper in a row of parked cars, door to door in bays, and to the kerb or wall behind. */
    static final double ROW_GAP_MM = 775, BAY_GAP_MM = 550, BACK_GAP_MM = 500;

    private final SteeringModel steering = new SteeringModel();
    private GuideTarget.Manoeuvre manoeuvre = GuideTarget.Manoeuvre.PARALLEL;
    private GuidePlanner.Plan plan;
    private GuidePlanner.Leg last;
    private double[] planGoal, plannedAt, lastPose, laneStart;
    private int leg, lastGear, plannedGear, plans, shifts;
    /** What the last plan had to clear. */
    private List<double[]> plannedPoints;
    private long plannedMs, lastMs;
    private double laneHeading, laneEdge, freeMm, planMs, radius, reactionS, toldSpeed;
    private int spaceSide;
    private boolean laneKnown, chosenGear, stopping, wheelSet, done;
    private String reason = "", startReason = "start";
    /** Which neighbours, and the wall behind, the car drove through: nothing stands there. */
    private final boolean[] empty = new boolean[3];

    void reset(GuideTarget.Manoeuvre m) {
        manoeuvre = m;
        plan = null;
        last = null;
        planGoal = lastPose = null;
        leg = lastGear = plans = shifts = 0;
        plannedMs = lastMs = 0;
        planMs = 0;
        radius = GuidePlanner.RADIUS_MM;
        reactionS = REACTION_S;
        toldSpeed = 0;
        laneKnown = chosenGear = stopping = wheelSet = done = false;
        reason = "";
        startReason = "start";
        Arrays.fill(empty, false);
    }

    /** The place changed (an obstacle marked or taken away): a new plan at the next look. */
    void replan(String why) {
        plan = null;
        startReason = why;
    }

    /** What the guide learnt about this driver: turning radius at their full lock, time to react to STOP. */
    double radiusMm() {
        return radius;
    }

    double reactionS() {
        return reactionS;
    }

    /**
     * One look at the car. car, goal: rear-axle poses; points: obstacles seen or marked; gear as the
     * car reports it, 0 unread; speed and steering NaN when unread.
     */
    Step update(long now, double[] car, double[] goal, List<double[]> points, int gear, float speedKmh, float steerDeg) {
        Step step = new Step();
        double dt = lastPose == null ? 0 : (now - lastMs) / 1000.0;
        double speed = dt <= 0 ? 0 : Math.hypot(car[0] - lastPose[0], car[1] - lastPose[1]) / dt;
        if (speedKmh > 0)
            speed = Math.max(speed, speedKmh / 0.0036);
        boolean moving = step.moving = speed > 80;
        lastPose = car.clone();
        lastMs = now;

        boolean goalMoved = planGoal == null || !near(planGoal, goal, GOAL_MM, GOAL_DEG);
        if (goalMoved && (planGoal == null || !near(planGoal, goal, 1000, 15)))
            laneKnown = false;
        if (!laneKnown)
            readLane(car, goal);
        freeMm = Math.max(freeMm, GuidePlanner.outer(car, laneHeading, spaceSide == 0 ? 1 : spaceSide));
        step.neighbours = neighbours(car, goal, step.beside);
        List<double[]> all = new ArrayList<>(points);
        all.addAll(step.neighbours);

        int asked = plan == null || plan.legs.isEmpty() ? 0 : plan.legs.get(Math.min(leg, plan.legs.size() - 1)).gear;
        int engaged = gear == GEAR_DRIVE ? 1 : gear == GEAR_REVERSE ? -1 : 0;
        if (engaged != 0 && engaged != lastGear) {
            // Not the gear the guide asked for: the driver has something in mind, plan with it.
            chosenGear = lastGear != 0 && asked != 0 && engaged != asked;
            if (lastGear != 0)
                shifts++;
            lastGear = engaged;
        }

        // Judged standing: a car still rolling through the space has not stopped in it.
        if (done ? GuidePlanner.arrived(car, goal, MAX_SLACK + 0.5) : !moving && GuidePlanner.arrived(car, goal))
            return there(step, goal);
        done = false;

        String why = null;
        double[] at = null;
        if (plan == null || goalMoved)
            why = plan == null ? startReason : "target moved";
        else if (!plan.clear)
            // The dearest search: made again only once something changed.
            why = now - plannedMs >= BLOCKED_REPLAN_MS && (!near(plannedAt, car, 100, 2) || plannedGear != lastGear
                    || !same(plannedPoints, points)) ? "blocked" : null;
        else if (plan.legs.isEmpty())
            // It was there while still rolling: nothing left to drive, until it stops or rolls past.
            why = GuidePlanner.arrived(car, goal) ? null : "rolled past";
        else if (chosenGear && engaged != asked)
            why = "driver's gear";
        else {
            at = progress(car);
            step.offMm = at[1];
            step.offDeg = at[2];
            if (stopping || at[0] <= stopLead(speed)) {
                // Told to stop: what comes next is planned from where the car really stands.
                stopping = moving;
                if (!moving) {
                    learnReaction(at[0]);
                    if (at[0] <= DONE_MM)
                        why = next(car, goal, all);
                }
            } else if (!moving && at[0] <= DONE_MM && leg + 1 < plan.legs.size()) {
                why = next(car, goal, all);
            }
            if (why == null)
                at = progress(car);
            if (why == null && wheelSet && learnRadius(steerDeg))
                why = "wheel as held";
            if (why == null && (at[1] > OFF_MM || at[2] > OFF_DEG) && !stopping)
                why = "off the path";
            if (why == null && !stopping && new GuidePlanner.Obstacles(car, all).room(ahead(car, at, leg + 1).poses, TOUCH_MM) < 0)
                why = "obstacle";
            if (("off the path".equals(why) || "obstacle".equals(why)) && now - plannedMs < REPLAN_MS)
                why = null;
        }
        if (why != null) {
            GuidePlanner.Situation s = new GuidePlanner.Situation();
            s.gear = lastGear;
            s.rolled = chosenGear || moving;
            s.curvature = -steering.motionCurvature(steerDeg);
            s.radius = radius;
            s.shown = plan == null || goalMoved || chosenGear || leg >= plan.legs.size() ? null : plan.legs.get(leg);
            s.rest = "next move".equals(why) ? new ArrayList<>(plan.legs.subList(leg, plan.legs.size())) : null;
            s.last = last;
            s.shifts = shifts;
            s.laneHeading = laneHeading;
            s.spaceSide = spaceSide;
            s.freeMm = freeMm;
            s.parallel = manoeuvre == GuideTarget.Manoeuvre.PARALLEL;
            long t = System.nanoTime();
            plan = GuidePlanner.plan(car, goal, all, s);
            if (!plan.clear && radius > GuidePlanner.RADIUS_MM) {
                // No way at the lock this driver used: ask for all of it.
                s.radius = radius = GuidePlanner.RADIUS_MM;
                plan = GuidePlanner.plan(car, goal, all, s);
            }
            planMs = (System.nanoTime() - t) / 1e6;
            planGoal = goal.clone();
            plannedAt = car.clone();
            plannedPoints = points;
            plannedGear = lastGear;
            plannedMs = now;
            plans++;
            if (!moving && plan.cusps() + (plan.legs.isEmpty() || plan.legs.get(0).gear == lastGear ? 0 : 1) > 0
                    && GuidePlanner.arrived(car, goal, Math.min(MAX_SLACK, GOOD_ENOUGH + GIVING_IN * Math.max(0, shifts - PATIENCE))))
                return there(step, goal);
            leg = 0;
            stopping = wheelSet = false;
            reason = why;
            at = plan.legs.isEmpty() ? null : progress(car);
            if (plan.clear)
                chosenGear = false;
        }
        step.reason = reason;
        step.plans = plans;
        step.planMs = planMs;
        if (plan.legs.isEmpty()) {
            if (plan.clear)
                step.action = Action.STOP;
            return step;
        }
        if (at == null)
            at = progress(car);
        step.leg = plan.legs.get(leg);
        step.legMm = step.leg.mm;
        step.remainingMm = Math.max(0, at[0]);
        step.ahead = ahead(car, at, plan.legs.size());
        step.action = !plan.clear ? Action.BLOCKED : act(step, engaged, gear, moving, speed, steerDeg);
        return step;
    }

    /** The current move is done: the next one, from where the car stopped, or why a new plan is needed. */
    private String next(double[] car, double[] goal, List<double[]> obstacles) {
        last = plan.legs.get(leg++);
        stopping = wheelSet = false;
        if (leg >= plan.legs.size())
            return "not there yet";
        GuidePlanner.Plan rest = new GuidePlanner.Plan(car, plan.legs.subList(leg, plan.legs.size()), true, false);
        if (!near(rest.poses.get(rest.poses.size() - 1), goal, KEEP_MM, KEEP_DEG)
                || new GuidePlanner.Obstacles(car, obstacles).room(rest.poses, GuidePlanner.MARGIN_MM) < 0)
            return "next move";
        plan = rest;
        leg = 0;
        return null;
    }

    /** What this driver calls full lock, once the wheel is there: true when the plan has to change for it. */
    private boolean learnRadius(float steerDeg) {
        char wheel = plan.legs.get(leg).wheel;
        // Let go since the last look, the wheel says nothing about this driver's full lock.
        if (wheel != GuidePlanner.L && wheel != GuidePlanner.R || Float.isNaN(steerDeg)
                || !wheelReady(plan.legs.get(leg), steerDeg, true))
            return false;
        double now = 1 / Math.abs(steering.motionCurvature(steerDeg));
        if (Math.abs(now / radius - 1) < 0.03)
            return false;
        radius = now;
        return true;
    }

    private Step there(Step step, double[] goal) {
        done = true;
        plan = null;
        planGoal = goal.clone();
        step.action = Action.ARRIVED;
        step.reason = reason = "arrived";
        step.plans = plans;
        return step;
    }

    /** Stopped short or past the end: the next STOP comes later or sooner. */
    private void learnReaction(double leftMm) {
        if (toldSpeed > 100)
            reactionS = Math.max(MIN_REACTION_S, Math.min(MAX_REACTION_S, reactionS - 0.6 * leftMm / toldSpeed));
        toldSpeed = 0;
    }

    private Action act(Step step, int engaged, int gear, boolean moving, double speed, float steerDeg) {
        if (stopping || moving && step.remainingMm <= stopLead(speed)) {
            if (!stopping)
                toldSpeed = speed;
            stopping = true;
            return Action.STOP;
        }
        // An unread gear (0) or wheel (NaN) asks for nothing: the move itself names both.
        if (gear != 0 && engaged != step.leg.gear)
            return moving ? Action.STOP : Action.SHIFT;
        // Driving off with a little less than full lock is this driver's full lock: the plan follows.
        if (!wheelReady(step.leg, steerDeg, wheelSet || moving)) {
            wheelSet = false;
            // Rolling with the wheel part of the way there: the plan follows what the car does.
            boolean sameSide = step.leg.wheel == GuidePlanner.L && steerDeg > PART_DEG
                    || step.leg.wheel == GuidePlanner.R && steerDeg < -PART_DEG;
            return !moving ? Action.TURN : sameSide ? Action.GO : Action.STOP;
        }
        wheelSet = true;
        return Action.GO;
    }

    private double stopLead(double speedMmS) {
        return 50 + reactionS * speedMmS;
    }

    /** Is the wheel where the move needs it? held: it was, so a little less still does. */
    private boolean wheelReady(GuidePlanner.Leg leg, float deg, boolean held) {
        if (Float.isNaN(deg))
            return true;
        double lock = OemSteeringCurve.MAX_INPUT_DEGREES * (held ? LOCK_HELD : LOCK_READY);
        // SAIC steering degrees are positive left.
        switch (leg.wheel) {
            case GuidePlanner.L:
                return deg >= lock;
            case GuidePlanner.R:
                return deg <= -lock;
            case GuidePlanner.S:
                return Math.abs(deg) <= (held ? STRAIGHT_HELD_DEG : STRAIGHT_READY_DEG);
            default:
                return true; // as it is: drifting off the path plans again
        }
    }

    /** {left to drive on the current leg (negative past its end), off it in mm, in degrees}. */
    private double[] progress(double[] car) {
        int first = leg == 0 ? 0 : plan.ends[leg - 1], last = plan.ends[leg], nearest = first;
        double best = Double.POSITIVE_INFINITY;
        for (int i = first; i <= last; i++) {
            double[] p = plan.poses.get(i);
            double d = Math.hypot(p[0] - car[0], p[1] - car[1]) + 500 * Math.abs(GuidePlanner.wrap(p[2] - car[2]));
            if (d < best) {
                best = d;
                nearest = i;
            }
        }
        GuidePlanner.Leg l = plan.legs.get(leg);
        double[] p = plan.poses.get(nearest);
        double c = Math.cos(p[2]), s = Math.sin(p[2]), dx = car[0] - p[0], dy = car[1] - p[1];
        double done = (dx * c + dy * s) * l.gear, step = l.mm / (last - first);
        return new double[] { (last - nearest) * step - done, Math.abs(-dx * s + dy * c),
                Math.toDegrees(Math.abs(GuidePlanner.wrap(p[2] - car[2]))) };
    }

    /** The rest of the plan up to that leg, from the car as it stands. */
    private GuidePlanner.Plan ahead(double[] car, double[] at, int end) {
        List<GuidePlanner.Leg> legs = new ArrayList<>();
        for (int i = leg; i < end; i++) {
            GuidePlanner.Leg l = plan.legs.get(i);
            legs.add(i > leg ? l : new GuidePlanner.Leg(l.wheel, l.gear, Math.max(2, at[0]), l.curvature));
        }
        return new GuidePlanner.Plan(car, legs, plan.clear, false);
    }

    private static boolean same(List<double[]> a, List<double[]> b) {
        return Arrays.deepEquals(a.toArray(), b.toArray());
    }

    private static boolean near(double[] a, double[] b, double mm, double deg) {
        return Math.hypot(a[0] - b[0], a[1] - b[1]) <= mm
                && Math.abs(Math.toDegrees(GuidePlanner.wrap(a[2] - b[2]))) <= deg;
    }

    /** The aisle the space opens on, from the space and the way the car stands when it is chosen. */
    private void readLane(double[] car, double[] goal) {
        double[] turns = manoeuvre == GuideTarget.Manoeuvre.PARALLEL ? new double[] { 0, 180 }
                : manoeuvre == GuideTarget.Manoeuvre.PERPENDICULAR ? new double[] { 90, -90 }
                : manoeuvre == GuideTarget.Manoeuvre.ANGLED ? new double[] { GuideTarget.ANGLED_DEG, -GuideTarget.ANGLED_DEG,
                        180 - GuideTarget.ANGLED_DEG, GuideTarget.ANGLED_DEG - 180 } : null;
        laneHeading = car[2];
        if (turns != null) {
            double best = Double.POSITIVE_INFINITY;
            for (double t : turns) {
                double h = goal[2] + Math.toRadians(t), off = Math.abs(GuidePlanner.wrap(h - car[2]));
                if (off < best) {
                    best = off;
                    laneHeading = h;
                }
            }
        }
        double[] middle = GuideTarget.centre(goal);
        double across = -(middle[0] - car[0]) * Math.sin(laneHeading) + (middle[1] - car[1]) * Math.cos(laneHeading);
        // A three-point turn swings to both sides: neither is favoured.
        spaceSide = turns == null ? 0 : across >= 0 ? 1 : -1;
        freeMm = Double.NEGATIVE_INFINITY;
        laneStart = car.clone();
        laneEdge = Math.max(GuidePlanner.outer(car, laneHeading, -spaceSide),
                GuidePlanner.outer(GuidePlanner.along(car, 0, LANE_AHEAD_MM), laneHeading, -spaceSide)) + GuidePlanner.EASY_MARGIN_MM;
        Arrays.fill(empty, false);
        laneKnown = true;
    }

    /** The outlines of the cars taken to stand on either side of the space, but where this one drove. */
    private List<double[]> neighbours(double[] car, double[] goal, List<double[]> cars) {
        List<double[]> out = new ArrayList<>();
        if (manoeuvre == GuideTarget.Manoeuvre.U_TURN)
            return out;
        double pitch = manoeuvre == GuideTarget.Manoeuvre.PARALLEL ? GuidePlanner.CAR.lengthMm + ROW_GAP_MM
                : (GuidePlanner.CAR.widthMm + BAY_GAP_MM) / Math.max(0.5, Math.abs(Math.sin(goal[2] - laneHeading)));
        // Ahead, nobody is taken to stand in the lane the driver is in: the car could not go straight on, and the
        // way round led across the street (owner, 2027-01-02).
        double aside = manoeuvre != GuideTarget.Manoeuvre.PARALLEL ? 0
                : Math.max(0, laneEdge + GuidePlanner.outer(goal, laneHeading, spaceSide)) * spaceSide;
        for (int side = 0; side < 2; side++) {
            if (empty[side])
                continue;
            double by = side == 0 ? pitch : -pitch;
            double[] pose = { goal[0] + by * Math.cos(laneHeading), goal[1] + by * Math.sin(laneHeading), goal[2] };
            if ((pose[0] - laneStart[0]) * Math.cos(laneHeading) + (pose[1] - laneStart[1]) * Math.sin(laneHeading) > 0) {
                pose[0] -= aside * Math.sin(laneHeading);
                pose[1] += aside * Math.cos(laneHeading);
            }
            List<double[]> outline = outline(pose);
            if (inside(car, outline, THROUGH_MM) || inside(pose, outline(car), THROUGH_MM)) {
                empty[side] = true;
            } else {
                out.addAll(outline);
                cars.add(pose);
            }
        }
        // The kerb, wall or car behind the space.
        double c = Math.cos(laneHeading), s = Math.sin(laneHeading), far = Double.NEGATIVE_INFINITY;
        for (double[] q : GuideTarget.corners(goal))
            far = Math.max(far, spaceSide * (-(q[0] - goal[0]) * s + (q[1] - goal[1]) * c));
        far = spaceSide * (far + BACK_GAP_MM);
        double[] middle = GuideTarget.centre(goal);
        double shift = (middle[0] - goal[0]) * c + (middle[1] - goal[1]) * s;
        List<double[]> wall = new ArrayList<>();
        for (double by = shift - 1.5 * pitch; by <= shift + 1.5 * pitch; by += 2 * OUTLINE_MM)
            wall.add(new double[] { goal[0] + by * c - far * s, goal[1] + by * s + far * c });
        if (empty[2] || inside(car, wall, THROUGH_MM))
            empty[2] = true;
        else
            out.addAll(wall);
        return out;
    }

    /** This far into the next place, the car would have pushed whatever stood there. */
    private static final double THROUGH_MM = 500;
    private static final double OUTLINE_MM = 150;
    /** How far straight on the driver's lane is kept free of neighbours nobody saw. */
    private static final double LANE_AHEAD_MM = 7000;

    static List<double[]> outline(double[] pose) {
        List<double[]> out = new ArrayList<>();
        double[][] c = GuideTarget.corners(pose);
        for (int i = 0; i < 4; i++) {
            double[] a = c[i], b = c[(i + 1) % 4];
            int n = (int) Math.ceil(Math.hypot(b[0] - a[0], b[1] - a[1]) / OUTLINE_MM);
            for (int k = 0; k < n; k++)
                out.add(new double[] { a[0] + (b[0] - a[0]) * k / n, a[1] + (b[1] - a[1]) * k / n });
        }
        return out;
    }

    /** Whether any of the points lies under the body at that pose, by more than that much. */
    static boolean inside(double[] pose, List<double[]> points, double by) {
        double c = Math.cos(pose[2]), s = Math.sin(pose[2]);
        for (double[] p : points)
            if (GuidePlanner.Obstacles.off(p[0] - pose[0], p[1] - pose[1], c, s) < -by)
                return true;
        return false;
    }
}
