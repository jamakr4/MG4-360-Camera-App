package com.drivehub.kamera.parking;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.Test;

/** Test drives at the desk: {@link GuideDriver} does what the coach says, as well as a person does. */
public class GuideCoachTest {
    private static final GuideTarget.Manoeuvre PARALLEL = GuideTarget.Manoeuvre.PARALLEL, BAY = GuideTarget.Manoeuvre.PERPENDICULAR,
            ANGLED = GuideTarget.Manoeuvre.ANGLED, U_TURN = GuideTarget.Manoeuvre.U_TURN;
    private static final int DRIVERS = 12;
    /** Where the space was when the guide came on, on the two drives of 2026-12-31. */
    private static final double[] BAY_LEFT = { 1535, 7230, Math.toRadians(-91.9) }, PARALLEL_RIGHT = { 192, -3041, Math.toRadians(2.9) };

    private interface Place { void set(GuideDriver driver, Random random); }

    /** Every driver gets there without touching anything, in no more gear changes than that (half of them, all of them). */
    private static void drives(GuideTarget.Manoeuvre m, double[] goal, int usual, int most, Place place) {
        List<Integer> shifts = new ArrayList<>();
        for (int seed = 0; seed < DRIVERS; seed++) {
            Random random = new Random(100 + seed);
            GuideDriver driver = GuideDriver.any(random);
            place.set(driver, random);
            driver.drive(m, goal, 100);
            assertTrue(seed + ": " + driver, driver.arrived);
            assertTrue(seed + ": " + driver, !driver.touched);
            shifts.add(driver.shifts);
        }
        Collections.sort(shifts);
        assertTrue("usual " + shifts, shifts.get(DRIVERS / 2) <= usual);
        assertTrue("most " + shifts, shifts.get(DRIVERS - 1) <= most);
    }

    private static Place cars(GuideTarget.Manoeuvre m, double[] goal, double lane, double gap) {
        return (d, r) -> d.real = GuideDriver.parked(m, goal, lane, gap);
    }

    @Test public void aBayOnEitherSide() {
        for (int side : new int[] { 1, -1 }) {
            double[] goal = { 1500, side * 6800, -side * Math.PI / 2 };
            drives(BAY, goal, 1, 5, cars(BAY, goal, 0, 600));
        }
    }

    @Test public void aParallelSpaceOnEitherSide() {
        for (int side : new int[] { 1, -1 }) {
            double[] goal = { -1000, side * 3000, 0 };
            drives(PARALLEL, goal, 4, 8, cars(PARALLEL, goal, 0, 1000));
        }
    }

    @Test public void anAngledBay() {
        double[] goal = { 0, 6200, Math.toRadians(-60) };
        drives(ANGLED, goal, 1, 5, cars(ANGLED, goal, 0, 700));
    }

    @Test public void aUTurn() {
        drives(U_TURN, new double[] { 0, 5000, Math.PI }, 2, 5, (d, r) -> { });
    }

    /** 2026-12-31, 16:52: a post 0.9 m to the right of the car, where the old plan swung the nose. */
    @Test public void theBayWithThePostLeavesItAlone() {
        List<double[]> post = GuideDriver.post(1200, -GuidePlanner.CAR.widthMm / 2 - 900);
        drives(BAY, BAY_LEFT, 1, 3, (d, r) -> d.real = post);
        for (int seed = 0; seed < DRIVERS; seed++) {
            GuideDriver d = GuideDriver.any(new Random(seed));
            d.real = post;
            assertTrue(d.drive(BAY, BAY_LEFT, 100).toString(), d.closestMm > 500);
        }
    }

    /** 2026-12-31, 17:04: the old plan said full lock right at once, into the parked car. */
    @Test public void theParallelSpaceStartsStraightPastTheParkedCar() {
        GuideDriver d = new GuideDriver();
        d.real = GuideDriver.parked(PARALLEL, PARALLEL_RIGHT, PARALLEL_RIGHT[2], 900);
        d.drive(PARALLEL, PARALLEL_RIGHT, 100);
        assertTrue(d.toString(), d.arrived && !d.touched);
        assertTrue(d.toString(), d.said.get(0).contains("GO DS"));
    }

    /** 2026-12-31, 20:05: the space chosen from beside it. The old plan reversed at full lock from there. */
    @Test public void aParallelSpaceChosenFromBesideItIsDrivenPastFirst() {
        double[] goal = { -718, -1671, Math.toRadians(-6) };
        drives(PARALLEL, goal, 3, 5, cars(PARALLEL, goal, goal[2], 900));
        GuideDriver d = new GuideDriver().drive(PARALLEL, goal, 100);
        assertTrue(d.toString(), d.said.get(0).contains("GO DS"));
    }

    /**
     * Owner, 2027-01-02: the guide sent the car across the street, full lock away from the space. It
     * took the place ahead for occupied in the car's own lane, so straight on was "not possible".
     */
    @Test public void aParallelSpaceNeverSendsTheCarAcrossTheStreet() {
        for (int side = -1; side <= 1; side += 2)
            for (double x = -3000; x <= 1000; x += 1000)
                for (double y = 1600; y <= 3400; y += 300) {
                    GuideCoach coach = new GuideCoach();
                    coach.reset(PARALLEL);
                    GuideCoach.Step step = coach.update(1000, new double[3], new double[] { x, side * y, 0 }, new ArrayList<>(),
                            GuideCoach.GEAR_DRIVE, 0, 0);
                    String what = x + ", " + side * y + ": " + step.ahead;
                    assertTrue(what, step.ahead.clear);
                    double start = GuidePlanner.outer(new double[3], 0, side), most = start;
                    for (double[] p : step.ahead.poses)
                        most = Math.max(most, GuidePlanner.outer(p, 0, side));
                    assertTrue(what + " swings " + (most - start), most - start <= 1500);
                }
    }

    /** Rolling through the space left an empty plan, and the next look at it ended the app. */
    @Test public void rollingThroughTheSpaceSaysStop() {
        GuideCoach coach = new GuideCoach();
        coach.reset(PARALLEL);
        boolean stopped = false;
        for (int i = 0; i < 40; i++) {
            double[] car = { -3000 + 150 * i, 0, 0 };
            // The cameras correct the space a little as the car is on it: planned again, nothing to drive.
            double[] goal = { car[0] >= 0 ? 110 : 0, 0, 0 };
            GuideCoach.Step step = coach.update(1000 + 250 * i, car, goal, new ArrayList<>(), GuideCoach.GEAR_DRIVE, 2, 0);
            stopped |= step.action == GuideCoach.Action.STOP;
        }
        assertTrue(stopped);
    }

    @Test public void aMarkedPostIsGoneAround() {
        // Where the nose passes when the car reverses into the bay without knowing.
        List<double[]> post = GuideDriver.post(6500, -1700);
        drives(BAY, BAY_LEFT, 3, 5, (d, r) -> d.real = d.told = post);
    }

    @Test public void aNarrowAisle() {
        List<double[]> wall = GuideDriver.wall(-6000, -2600, 14000, -2600);
        drives(BAY, new double[] { 1000, 5600, -Math.PI / 2 }, 4, 8, (d, r) -> d.real = d.told = wall);
    }

    /** A driver who never turns the wheel all the way still gets there: the plan learns their lock. */
    @Test public void aDriverWhoStopsShortOfFullLock() {
        drives(BAY, BAY_LEFT, 3, 6, (d, r) -> {
            d.lock = 0.82;
            d.impatientS = 4;
        });
    }

    @Test public void thePlanIsKeptWhileItIsFollowed() {
        GuideDriver d = new GuideDriver().drive(BAY, BAY_LEFT, 100);
        assertTrue(d.toString(), d.plans <= 4);
    }

    /** R engaged before the car is far enough: back to D while the space cannot be reached, else R it is. */
    @Test public void theDriversGearIsKeptWhenTheSpaceCanBeReachedInIt() {
        GuideCoach coach = new GuideCoach();
        coach.reset(BAY);
        double[] goal = { -1000, 6500, -Math.PI / 2 };
        assertEquals(1, look(coach, 0, new double[3], goal, 4, 0).leg.gear);
        GuideCoach.Step step = look(coach, 250, new double[3], goal, 2, 0);
        assertEquals("driver's gear", step.reason);
        assertEquals(GuideCoach.Action.SHIFT, step.action);
        assertEquals(1, step.leg.gear);
        coach.reset(BAY);
        assertEquals(1, look(coach, 0, new double[3], goal, 4, 0).leg.gear);
        // Half a metre short of where the coach wanted it.
        step = look(coach, 5000, new double[] { 2700, 0, 0 }, goal, 2, 0);
        assertEquals(step.ahead.toString(), -1, step.leg.gear);
    }

    @Test public void oneActionAtATime() {
        GuideCoach coach = new GuideCoach();
        coach.reset(BAY);
        double[] car = new double[3], goal = { -4000, 6500, -Math.PI / 2 };
        assertEquals(GuideCoach.Action.SHIFT, look(coach, 0, car, goal, 4, 0).action);
        GuideCoach.Step step = look(coach, 250, car, goal, 2, 0);
        assertEquals(GuideCoach.Action.TURN, step.action);
        assertEquals(GuidePlanner.L, step.leg.wheel);
        step = look(coach, 500, car, goal, 2, 510);
        assertEquals(GuideCoach.Action.GO, step.action);
        // The end of the arc: STOP while it rolls there, then the next wheel once it stands.
        GuidePlanner.Plan plan = step.ahead;
        double[] end = plan.poses.get(plan.ends[0]), before = plan.poses.get(plan.ends[0] - 3);
        assertEquals(GuideCoach.Action.STOP, coach.update(6500, before, goal, new ArrayList<>(), 2, 2, 510).action);
        step = look(coach, 7000, end, goal, 2, 510);
        step = look(coach, 7250, end, goal, 2, 510);
        assertEquals(GuideCoach.Action.TURN, step.action);
        assertEquals(GuidePlanner.S, step.leg.wheel);
    }

    /** An unread gear or wheel does not stop the guide: it names the move and lets the driver do it. */
    @Test public void nothingReadStillNamesTheMove() {
        GuideCoach coach = new GuideCoach();
        coach.reset(BAY);
        GuideCoach.Step step = coach.update(0, new double[3], BAY_LEFT, new ArrayList<>(), 0, Float.NaN, Float.NaN);
        assertEquals(GuideCoach.Action.GO, step.action);
        assertNotEquals(0, step.legMm, 1);
    }

    /** The wheel let go between two looks is not a new full lock: no plan with a radius of tens of metres. */
    @Test public void aWheelLetGoIsNotThisDriversFullLock() {
        GuideCoach coach = new GuideCoach();
        coach.reset(BAY);
        double[] car = new double[3], goal = { -4000, 6500, -Math.PI / 2 };
        look(coach, 0, car, goal, 2, 0);
        assertEquals(GuideCoach.Action.GO, look(coach, 250, car, goal, 2, 510).action);
        double learnt = coach.radiusMm();
        for (float steer : new float[] { 100, 0, -200 }) {
            assertEquals(GuideCoach.Action.TURN, look(coach, 500, car, goal, 2, steer).action);
            assertEquals(learnt, coach.radiusMm(), 1);
            look(coach, 750, car, goal, 2, 510);
        }
    }

    @Test public void whatIsSeenAgainIsNotForgotten() {
        List<double[]> sensed = new ArrayList<>();
        GuidedParkingView.sense(sensed, new double[] { 1000, 0 }, 0);
        GuidedParkingView.sense(sensed, new double[] { 1050, 0 }, 9000);
        GuidedParkingView.sense(sensed, new double[] { 2000, 0 }, 9000);
        assertEquals(2, sensed.size());
        assertEquals(1000, sensed.get(0)[0], 0);
        assertEquals(9000, sensed.get(0)[2], 0);
    }

    private static final double[] HEMMED = { -4000, 6500, -Math.PI / 2 };

    /** Obstacles all around the car, 15 cm away. */
    private static List<double[]> hemmedIn() {
        double front = GuidePlanner.CAR.lengthMm - GuideTarget.OVERHANG + 150, back = -GuideTarget.OVERHANG - 150,
                side = GuidePlanner.CAR.widthMm / 2 + 150;
        List<double[]> out = GuideDriver.wall(back, side, front, side);
        out.addAll(GuideDriver.wall(back, -side, front, -side));
        out.addAll(GuideDriver.wall(back, -side, back, side));
        out.addAll(GuideDriver.wall(front, -side, front, side));
        return out;
    }

    /** Someone walked past behind the car: once gone, the way is open again without moving the car. */
    @Test public void aWayThatOpensUpIsFoundStanding() {
        GuideCoach coach = new GuideCoach();
        coach.reset(BAY);
        assertEquals(GuideCoach.Action.BLOCKED, coach.update(0, new double[3], HEMMED, hemmedIn(), 2, 0, 0).action);
        assertNotEquals(GuideCoach.Action.BLOCKED, look(coach, 1250, new double[3], HEMMED, 2, 0).action);
    }

    /** No way costs the most to find out: not again at every look, whatever the gear. */
    @Test public void noWayIsNotSearchedAgainForNothing() {
        for (int gear : new int[] { 2, 4 }) {
            GuideCoach coach = new GuideCoach();
            coach.reset(BAY);
            coach.update(0, new double[3], HEMMED, hemmedIn(), 6 - gear, 0, 0);
            GuideCoach.Step step = null;
            for (int t = 250; t <= 5000; t += 250)
                step = coach.update(t, new double[3], HEMMED, hemmedIn(), gear, 0, 0);
            assertEquals(GuideCoach.Action.BLOCKED, step.action);
            assertTrue("gear " + gear + ": " + step.plans + " plans", step.plans <= 2);
        }
    }

    private static GuideCoach.Step look(GuideCoach coach, long now, double[] car, double[] goal, int gear, float steer) {
        return coach.update(now, car, goal, new ArrayList<>(), gear, 0, steer);
    }

    /** The view's ground frame is the scene's: a point of the car goes to the same place through both. */
    @Test public void theGroundFrameFollowsTheScene() {
        ParkingScene scene = new ParkingScene();
        for (int t = 0; t <= 5000; t += 100)
            scene.move(t, 3, 300, true);
        double[] pose = scene.pose(), p = { 700, -1900 }, start = scene.carToStart(p), ground = GuidedParkingView.groundPoint(pose, p);
        double[] expected = GuidePlanner.toPlan(start[0], start[1]);
        assertEquals(expected[0], ground[0], 0.1);
        assertEquals(expected[1], ground[1], 0.1);
        // The rear axle: reversing at left lock takes the rear to the left and turns the car clockwise.
        double[] car = GuidedParkingView.ground(pose, new double[3]);
        assertTrue(car[0] < -2000 && car[1] > 300 && car[2] < -0.3);
        double[] target = { -3000, 2000, 1 }, back = GuidePlanner.relative(car, GuidedParkingView.ground(pose, target));
        for (int i = 0; i < 3; i++)
            assertEquals(target[i], back[i], 0.1);
    }

    @Test public void theBarStandsWhereTheMoveEnds() {
        GuideCoach coach = new GuideCoach();
        coach.reset(BAY);
        double[] car = new double[3];
        GuideCoach.Step step = look(coach, 0, car, BAY_LEFT, 4, 0);
        GuidedParkingView.Result r = new GuidedParkingView.Result();
        GuidedParkingView.follow(r, car, step);
        assertEquals(step.ahead.ends[0], r.leg);
        // Straight ahead: the front bumper, that much further.
        assertEquals(GuidePlanner.S, step.leg.wheel);
        for (double[] end : r.stop)
            assertEquals(-GuidePlanner.CAR.lengthMm / 2 - step.remainingMm, end[1], 1);
    }
}
