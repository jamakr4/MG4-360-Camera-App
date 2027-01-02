package com.drivehub.kamera.parking;

import com.drivehub.kamera.steering.SteeringModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * A driver who does what {@link GuideCoach} says, no better than a person: reacts late, stops a
 * little further, does not quite reach full lock, and reads a speedometer in whole km/h. The car
 * turns as the car's own motion model says. It stands in for test drives.
 */
final class GuideDriver {
    static final double TICK_S = 0.05;
    private static final int COACH_TICKS = 5;

    /** Habits: slowing down as the metres left run out, share of full lock reached, speed, reaction time, wheel error when straight. */
    boolean eases = true;
    double lock = 0.95, speedMmS = 600, reactionS = 0.5, straightErrorDeg = 5;
    /** Drives off after this long with the wheel where it is, whatever the screen still asks. */
    double impatientS = 1e9;
    /** Things that really stand there; the coach is told of {@link #told} only. */
    List<double[]> real = new ArrayList<>(), told = new ArrayList<>();

    // The drive.
    double[] car = new double[3];
    int gear = GuideCoach.GEAR_DRIVE, shifts;
    double wheel, speed, drivenMm, closestMm = Double.POSITIVE_INFINITY, seconds;
    boolean arrived, touched;
    int plans;
    double slowestPlanMs;
    final List<String> said = new ArrayList<>();
    GuideCoach.Step step;

    private final SteeringModel steering = new SteeringModel();

    /** Drives until the coach says it is there, or for maxSeconds. */
    GuideDriver drive(GuideTarget.Manoeuvre m, double[] goal, double maxSeconds) {
        GuideCoach coach = new GuideCoach();
        coach.reset(m);
        String last = "";
        double wantedFor = 0;
        GuideCoach.Action before = null;
        for (int tick = 0; seconds < maxSeconds; tick++, seconds += TICK_S) {
            if (tick % COACH_TICKS == 0) {
                long now = 1000 + Math.round(seconds * 1000);
                step = coach.update(now, car, goal, told, gear, (float) Math.floor(speed * 0.0036), (float) wheel);
                slowestPlanMs = Math.max(slowestPlanMs, step.planMs);
                plans = step.plans;
                String words = step.action.toString() + (step.leg == null ? "" : " " + (step.leg.gear < 0 ? "R" : "D") + step.leg.wheel);
                if (!words.equals(last)) {
                    said.add(String.format(Locale.US, "%.0fs %s %.1f (%s: %s)", seconds, words, step.remainingMm / 1000, step.reason, step.ahead));
                    wantedFor = 0;
                }
                last = words;
                if (step.action == GuideCoach.Action.ARRIVED && speed == 0) {
                    arrived = true;
                    return this;
                }
            }
            wantedFor += TICK_S;
            boolean acts = wantedFor >= reactionS;
            boolean moved = step.action == GuideCoach.Action.GO && before == GuideCoach.Action.TURN && speed > 0;
            boolean go = moved || (step.action == GuideCoach.Action.GO || step.action == GuideCoach.Action.TURN && wantedFor > impatientS) && acts || before == GuideCoach.Action.GO && !acts && speed > 0;
            // Pulls away gently, brakes firmly.
            speed = go ? Math.min(eases ? Math.min(speedMmS, 250 + 0.6 * step.remainingMm) : speedMmS, speed + 500 * TICK_S) : Math.max(0, speed - 1500 * TICK_S);
            if (acts && !go && speed == 0 && step.leg != null) {
                if (step.action == GuideCoach.Action.SHIFT && wantedFor > reactionS + 1) {
                    gear = step.leg.gear < 0 ? GuideCoach.GEAR_REVERSE : GuideCoach.GEAR_DRIVE;
                    shifts++;
                    wantedFor = 0;
                } else if (step.action == GuideCoach.Action.TURN) {
                    double full = 517 * lock, to = step.leg.wheel == 'L' ? full : step.leg.wheel == 'R' ? -full : straightErrorDeg;
                    wheel += Math.max(-300 * TICK_S, Math.min(300 * TICK_S, to - wheel));
                }
            }
            if (acts)
                before = step.action;
            if (speed > 0) {
                double mm = speed * TICK_S;
                car = GuidePlanner.along(car, -steering.motionCurvature((float) wheel), gear == GuideCoach.GEAR_REVERSE ? -mm : mm);
                drivenMm += mm;
                for (double[] p : real)
                    closestMm = Math.min(closestMm, distance(car, p));
                if (closestMm <= 0 && !touched) {
                    touched = true;
                    said.add(String.format(Locale.US, "%.0fs TOUCHES", seconds));
                }
            }
        }
        return this;
    }

    /** From a point to the body at that pose, 0 when under it. */
    static double distance(double[] car, double[] p) {
        double c = Math.cos(car[2]), s = Math.sin(car[2]), dx = p[0] - car[0], dy = p[1] - car[1];
        double lx = dx * c + dy * s, ly = Math.abs(-dx * s + dy * c);
        double ox = Math.max(0, Math.max(-GuideTarget.OVERHANG - lx, lx - (GuidePlanner.CAR.lengthMm - GuideTarget.OVERHANG))),
                oy = Math.max(0, ly - GuidePlanner.CAR.widthMm / 2);
        return Math.hypot(ox, oy);
    }

    /** Parked cars on both sides of the space, as far apart as gap says, along the aisle heading. */
    static List<double[]> parked(GuideTarget.Manoeuvre m, double[] goal, double laneHeading, double gapMm) {
        double pitch = m == GuideTarget.Manoeuvre.PARALLEL ? GuidePlanner.CAR.lengthMm + gapMm
                : (GuidePlanner.CAR.widthMm + gapMm) / Math.abs(Math.sin(goal[2] - laneHeading));
        List<double[]> out = new ArrayList<>();
        for (double by : new double[] { pitch, -pitch })
            out.addAll(GuideCoach.outline(new double[] { goal[0] + by * Math.cos(laneHeading), goal[1] + by * Math.sin(laneHeading), goal[2] }));
        return out;
    }

    static List<double[]> post(double x, double y) {
        List<double[]> out = new ArrayList<>();
        for (int i = 0; i < 8; i++)
            out.add(new double[] { x + 100 * Math.cos(i * Math.PI / 4), y + 100 * Math.sin(i * Math.PI / 4) });
        return out;
    }

    static List<double[]> wall(double x0, double y0, double x1, double y1) {
        List<double[]> out = new ArrayList<>();
        int n = (int) Math.ceil(Math.hypot(x1 - x0, y1 - y0) / 150);
        for (int i = 0; i <= n; i++)
            out.add(new double[] { x0 + (x1 - x0) * i / n, y0 + (y1 - y0) * i / n });
        return out;
    }

    /** Another way to drive, from a seed. */
    static GuideDriver any(Random r) {
        GuideDriver d = new GuideDriver();
        d.lock = 0.94 + 0.06 * r.nextDouble();
        d.speedMmS = 350 + 700 * r.nextDouble();
        d.reactionS = 0.2 + 0.7 * r.nextDouble();
        d.straightErrorDeg = 30 * r.nextDouble() - 15;
        d.eases = r.nextInt(3) != 0;
        return d;
    }

    @Override public String toString() {
        return String.format(Locale.US, "%s in %.0f s, %.1f m, %d gear changes, %d plans (slowest %.0f ms), closest %.0f mm%s, lock %.3f speed %.0f reaction %.2f straight %.1f eases %b: %s",
                arrived ? "arrived" : "NOT ARRIVED", seconds, drivenMm / 1000, shifts, plans, slowestPlanMs, closestMm,
                touched ? " TOUCHED" : "", lock, speedMmS, reactionS, straightErrorDeg, eases, said);
    }
}
