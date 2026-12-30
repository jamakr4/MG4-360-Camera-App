package com.drivehub.kamera.parking;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.Test;

public class GuidedParkingTest {
    private static final double W = GuidePlanner.CAR.widthMm, L = GuidePlanner.CAR.lengthMm;

    @Test public void everyReedsSheppCandidateEndsOnTheGoal() {
        Random random = new Random(7);
        for (int n = 0; n < 500; n++) {
            double x = random.nextDouble() * 8 - 4, y = random.nextDouble() * 8 - 4,
                    h = random.nextDouble() * 2 * Math.PI - Math.PI;
            List<ReedsShepp.Path> all = ReedsShepp.all(x, y, h);
            assertFalse(all.isEmpty());
            for (ReedsShepp.Path p : all) {
                List<double[]> poses = ReedsShepp.sample(p, 1000, 20);
                double[] end = poses.get(poses.size() - 1);
                assertEquals(p.toString(), x * 1000, end[0], 1);
                assertEquals(p.toString(), y * 1000, end[1], 1);
                assertEquals(p.toString(), 0, Math.IEEEremainder(end[2] - h, 2 * Math.PI), 1e-3);
            }
        }
    }

    @Test public void straightBackIsOneReverseSegment() {
        GuidePlanner.Plan plan = GuidePlanner.plan(-3000, 0, 0, new ArrayList<>());
        assertTrue(plan.clear);
        assertEquals(3000, plan.lengthMm(), 1);
        GuidePlanner.Instruction first = plan.instruction();
        assertEquals('S', first.wheel);
        assertEquals(-1, first.gear);
    }

    @Test public void theSnakeStopsAtTheNextChangeOfGear() {
        List<double[]> dirs = new ArrayList<>();
        for (double g : new double[] { -1, 1, -1, -1, -1, 1, 1 })
            dirs.add(new double[] { g });
        // A short forward nudge the instruction skips, then the reverse move up to the cusp.
        assertEquals(4, GuidedParkingView.legEnd(dirs, -1));
        assertEquals(2, GuidedParkingView.legEnd(dirs.subList(0, 3), -1));
        assertEquals(1, GuidedParkingView.legEnd(dirs, 1));
    }

    @Test public void arrivedSaysNothingMore() {
        GuidePlanner.Plan plan = GuidePlanner.plan(80, -50, Math.toRadians(1), new ArrayList<>());
        assertTrue(plan.arrived);
        assertNull(plan.instruction());
    }

    /** A 7 m space on the right, a car parked at each end: the plan starts in R and clears both. */
    @Test public void parallelSpaceBetweenTwoCarsStartsInReverseAndClears() {
        // Plan frame of the car standing level with the front car, 0.9 m out from it.
        double laneY = -(W + 900), slotRear = -7000 - 1500, slotFront = slotRear + 7000;
        List<double[]> obstacles = new ArrayList<>();
        addBox(obstacles, slotFront + 200, slotFront + 200 + L, laneY - W / 2, laneY + W / 2);
        addBox(obstacles, slotRear - 200 - L, slotRear - 200, laneY - W / 2, laneY + W / 2);
        // Back of the parked rear bumper +0.6 m, body centred on the parked cars' line.
        double[] target = GuideTarget.fromRear(slotRear + 700, laneY, 0);
        GuidePlanner.Plan plan = GuidePlanner.plan(target[0], target[1], target[2], obstacles);
        assertTrue("no clear path: " + plan.path, plan.clear);
        assertEquals(-1, plan.instruction().gear);
    }

    /** 5.0 m for a 4.29 m car: no single pass fits, the plan backs and fills in several moves. */
    @Test public void aTightParallelSpaceIsSolvedWithReprises() {
        List<double[]> obstacles = new ArrayList<>();
        for (double y = -3400; y <= -800; y += 150)
            obstacles.add(new double[] { 1900, y });
        for (double y = 4200; y <= 6000; y += 150)
            obstacles.add(new double[] { 1900, y });
        double[] tap = GuidePlanner.toPlan(1982, 3900);
        double[] target = GuideTarget.fromTap(GuideTarget.Manoeuvre.PARALLEL, tap[0], tap[1]);
        GuidePlanner.Plan plan = GuidePlanner.plan(target[0], target[1], target[2], obstacles);
        assertTrue("no clear path: " + plan.path, plan.clear);
        assertTrue("one pass cannot fit: " + plan.path, plan.path.cusps() >= 2);
        double[] end = plan.poses.get(plan.poses.size() - 1);
        assertEquals(target[0], end[0], 50);
        assertEquals(target[1], end[1], 50);
    }

    @Test public void aWallAcrossThePathLeavesNoClearPlan() {
        List<double[]> wall = new ArrayList<>();
        // Long enough that no loop at the car's real radius (about 4 m) goes round its ends.
        for (double y = -15000; y <= 15000; y += 100)
            wall.add(GuidePlanner.toCar(-1500, y));
        GuidePlanner.Plan plan = GuidePlanner.plan(-6000, 0, 0, wall);
        assertFalse(plan.clear);
    }

    @Test public void aParallelTargetAlignsOnTheKerbAtItsGap() {
        GuideTarget.Line kerb = new GuideTarget.Line(0, -3500, 1, 0);
        double[] tapped = GuideTarget.fromRear(-6000, -2300, Math.toRadians(10));
        GuideTarget.Snapped s = GuideTarget.snap(GuideTarget.Manoeuvre.PARALLEL, tapped, kerb, new ArrayList<>());
        assertTrue(s.onKerb);
        assertEquals(0, Math.IEEEremainder(s.pose[2], 2 * Math.PI), 1e-9);
        double[] centre = GuideTarget.centre(s.pose);
        assertEquals(-3500 + GuideTarget.KERB_SIDE_GAP_MM + W / 2, centre[1], 1);
    }

    /** Owner, 2026-12-14: the locked target still moved; the line it sits on now holds it. */
    @Test public void aLockedTargetDriftsBackOntoItsLineAndIgnoresAnotherOne() {
        GuideTarget.Line kerb = new GuideTarget.Line(0, -3500, 1, 0);
        double[] onLine = GuideTarget.snap(GuideTarget.Manoeuvre.PARALLEL,
                GuideTarget.fromRear(-6000, -2300, 0), kerb, new ArrayList<>()).pose;
        // Odometry drift: 300 mm off the line, 4 degrees turned.
        double[] drifted = { onLine[0] + 150, onLine[1] + 300, Math.toRadians(4) };
        double[] p = drifted;
        for (int i = 0; i < 12; i++)
            p = GuideTarget.reanchor(GuideTarget.Manoeuvre.PARALLEL, p, kerb);
        assertEquals(GuideTarget.centre(onLine)[1], GuideTarget.centre(p)[1], 1);
        assertEquals(0, Math.IEEEremainder(p[2], 2 * Math.PI), 1e-3);
        // One sighting moves it only part of the way.
        double[] once = GuideTarget.reanchor(GuideTarget.Manoeuvre.PARALLEL, drifted, kerb);
        assertTrue(Math.abs(GuideTarget.centre(once)[1] - GuideTarget.centre(onLine)[1]) > 100);
        // A line 1.5 m away is another marking, not this target's.
        assertNull(GuideTarget.reanchor(GuideTarget.Manoeuvre.PARALLEL, onLine, new GuideTarget.Line(0, -5000, 1, 0)));
        assertNull(GuideTarget.reanchor(GuideTarget.Manoeuvre.PARALLEL, onLine, null));
    }

    /** The sensors keep the gap to the car behind the space at what it was at the lock. */
    @Test public void theSensorsHoldTheGapToTheCarBehindTheTarget() {
        double[] target = GuideTarget.fromRear(-6000, -2300, 0);
        // The car behind: its front 600 mm behind the target's rear, across the lane.
        List<double[]> behind = new ArrayList<>();
        for (double y = -3000; y <= -1600; y += 100)
            behind.add(new double[] { -6600, y });
        double[] lock = GuideTarget.endGaps(target, behind);
        assertEquals(600, lock[0], 1e-6);
        assertTrue(Double.isNaN(lock[1]));
        // Drift: the live sensors put it 160 mm further back now.
        List<double[]> live = new ArrayList<>();
        for (double[] p : behind)
            live.add(new double[] { p[0] - 160, p[1] });
        double[] p = target;
        for (int i = 0; i < 10; i++)
            p = GuideTarget.holdGaps(p, lock, live);
        assertEquals(target[0] - 160, p[0], 1);
        assertEquals(target[1], p[1], 1e-9);
        // A jump of a metre is another obstacle, not drift.
        List<double[]> far = new ArrayList<>();
        for (double[] q : behind)
            far.add(new double[] { q[0] - 1000, q[1] });
        assertNull(GuideTarget.holdGaps(target, lock, far));
        assertNull(GuideTarget.holdGaps(target, lock, new ArrayList<>()));
    }

    @Test public void theHeldEdgesAreTheKerbSideAndTheRearAgainstTheCarBehind() {
        GuideTarget.Line kerb = new GuideTarget.Line(0, -3500, 1, 0);
        double[] tapped = GuideTarget.fromRear(-6000, -2300, 0);
        List<double[]> behind = new ArrayList<>();
        for (double y = -3300; y <= -1500; y += 100)
            behind.add(new double[] { -6000 - 100, y });
        GuideTarget.Snapped s = GuideTarget.snap(GuideTarget.Manoeuvre.PARALLEL, tapped, kerb, behind);
        List<double[]> held = GuideTarget.heldEdges(s.pose, kerb, behind);
        assertEquals(2, held.size());
        assertEquals(1, held.get(0)[0], 0); // right side on the kerb
        assertEquals(GuideTarget.KERB_SIDE_GAP_MM, held.get(0)[1], 1);
        assertEquals(0, held.get(1)[0], 0); // rear against the car behind
        assertEquals(GuideTarget.OBSTACLE_GAP_MM, held.get(1)[1], 15);
    }

    @Test public void aBayTargetBacksUpToTheKerb() {
        GuideTarget.Line kerb = new GuideTarget.Line(0, -6000, 1, 0);
        double[] tapped = GuideTarget.fromTap(GuideTarget.Manoeuvre.PERPENDICULAR, -1000, -4800);
        GuideTarget.Snapped s = GuideTarget.snap(GuideTarget.Manoeuvre.PERPENDICULAR, tapped, kerb, new ArrayList<>());
        assertTrue(s.onKerb);
        double nearest = Double.POSITIVE_INFINITY;
        for (double[] c : GuideTarget.corners(s.pose))
            nearest = Math.min(nearest, c[1] + 6000);
        assertEquals(GuideTarget.KERB_REAR_GAP_MM, nearest, 1);
    }

    @Test public void theTargetSlidesOutOfAnObstacle() {
        double[] tapped = GuideTarget.fromRear(-6000, -2300, 0);
        List<double[]> obstacle = new ArrayList<>();
        obstacle.add(new double[] { -6000 + 300, -2300 });
        GuideTarget.Snapped s = GuideTarget.snap(GuideTarget.Manoeuvre.PARALLEL, tapped, null, obstacle);
        assertTrue(s.fits);
        assertFalse(s.onKerb);
        double[] c = GuideTarget.corners(s.pose)[0];
        assertTrue(Math.abs(c[0] - (-6000 + 300)) >= GuideTarget.OBSTACLE_GAP_MM - 1
                || Math.abs(s.pose[1] + 2300) > 0);
    }

    @Test public void theKerbIsTheStrongestStraightEdge() {
        GroundGrid grid = flatGrid();
        short[] luma = GroundGrid.empty();
        // Kerb 3.2 m right of the car, along it: dark road, bright pavement.
        for (int i = 0; i < GroundGrid.CELLS; i++)
            luma[i] = (short) (GroundGrid.centreX(i) > 3200 ? 190 : 70);
        KerbFinder.Edge edge = KerbFinder.find(grid, luma, 2500, 0, 1500, 90, 15);
        assertNotNull(edge);
        assertEquals(3200, edge.x, GroundGrid.CELL_MM);
        assertEquals(0, edge.dx, 0.06);
    }

    @Test public void aWallIsHeldAtItsFootNotAtItsTop() {
        for (int side : new int[] { -1, 1 }) {
            short[] luma = GroundGrid.empty();
            // Flat projection of a wall: its foot at 2.8 m, its more contrasted top at 3.6 m.
            for (int i = 0; i < GroundGrid.CELLS; i++) {
                double x = side * GroundGrid.centreX(i);
                luma[i] = (short) (x > 3600 ? 210 : x > 2800 ? 130 : 70);
            }
            KerbFinder.Edge edge = KerbFinder.find(flatGrid(), luma, side * 1700, 0, 2500, 90, 15);
            assertNotNull(edge);
            assertEquals(side * 2800, edge.x, 2 * GroundGrid.CELL_MM);
        }
    }

    @Test public void aLineOnTheNearSideOfTheSpaceIsNotTheKerb() {
        short[] luma = GroundGrid.empty();
        for (int i = 0; i < GroundGrid.CELLS; i++) {
            double x = GroundGrid.centreX(i);
            luma[i] = (short) (x > 3700 ? 210 : x > 1500 && x < 1700 ? 150 : 70);
        }
        KerbFinder.Edge edge = KerbFinder.find(flatGrid(), luma, 2600, 0, 2500, 90, 15);
        assertNotNull(edge);
        assertEquals(3700, edge.x, 2 * GroundGrid.CELL_MM);
    }

    @Test public void aSpaceDrawnOnACameraStaysWhereItWasDrawn() {
        double[] drawn = GuideTarget.fromRear(-6000, -2300, 0);
        double side = GuideTarget.centre(drawn)[1] - W / 2 - GuideTarget.KERB_SIDE_GAP_MM;
        // A kerb 400 mm off closes the gap; one 1 m off would move the space away from the drawing.
        GuideTarget.Snapped near = GuideTarget.snap(GuideTarget.Manoeuvre.PARALLEL, drawn,
                new GuideTarget.Line(0, side - 400, 1, 0), new ArrayList<>(), GuideTarget.PICKED_SNAP_MM);
        assertTrue(near.onKerb);
        assertEquals(drawn[1] - 400, near.pose[1], 1);
        GuideTarget.Line far = new GuideTarget.Line(0, side - 1000, 1, 0);
        GuideTarget.Snapped kept = GuideTarget.snap(GuideTarget.Manoeuvre.PARALLEL, drawn, far, new ArrayList<>(),
                GuideTarget.PICKED_SNAP_MM);
        assertFalse(kept.onKerb);
        assertArrayEquals(drawn, kept.pose, 1e-9);
        assertTrue(GuideTarget.snap(GuideTarget.Manoeuvre.PARALLEL, drawn, far, new ArrayList<>()).onKerb);
    }

    @Test public void plainGroundHasNoKerb() {
        GroundGrid grid = flatGrid();
        short[] luma = texture(new Random(3));
        assertNull(KerbFinder.find(grid, luma, 2500, 0, 1500, 90, 15));
    }

    @Test public void theSnakeEndsOnTheTyresInsideTheBox() {
        double[] goal = { -6000, -2500, Math.toRadians(20) };
        double[][] box = GuideTarget.corners(goal);
        // Rear edge (corners 0-1) and front edge (2-3), car frame.
        double[] rearL = GuidePlanner.toCar(box[0][0], box[0][1]), frontL = GuidePlanner.toCar(box[3][0], box[3][1]);
        double[] rearWheel = GuidedParkingView.wheelPoint(goal, GuidedParkingView.WHEELS[0][0], GuidedParkingView.WHEELS[0][1]);
        double[] frontWheel = GuidedParkingView.wheelPoint(goal, GuidedParkingView.WHEELS[2][0], GuidedParkingView.WHEELS[2][1]);
        double length = Math.hypot(frontL[0] - rearL[0], frontL[1] - rearL[1]);
        double ux = (frontL[0] - rearL[0]) / length, uy = (frontL[1] - rearL[1]) / length;
        double rearFromEdge = (rearWheel[0] - rearL[0]) * ux + (rearWheel[1] - rearL[1]) * uy;
        double frontFromEdge = length - ((frontWheel[0] - rearL[0]) * ux + (frontWheel[1] - rearL[1]) * uy);
        assertEquals(GuidePlanner.CAR.rearOverhangMm, rearFromEdge, 1);
        assertEquals(GuidePlanner.CAR.frontOverhangMm, frontFromEdge, 1);
    }

    @Test public void flatGroundRaisesNothingWhileTheCarReverses() {
        GroundGrid grid = flatGrid();
        RaisedObstacleFinder finder = new RaisedObstacleFinder(grid);
        long seed = 11;
        for (int step = 0; step < 8; step++) {
            double[] pose = { 0, step * 300.0, 0 };
            finder.add(ground(seed, pose, null), pose);
        }
        assertTrue(finder.obstacles(new double[] { 0, 2100, 0 }).isEmpty());
    }

    @Test public void aPostBehindTheCarIsRaised() {
        GroundGrid grid = flatGrid();
        RaisedObstacleFinder finder = new RaisedObstacleFinder(grid);
        double[] post = { 600, 4800 };
        double[] pose = null;
        for (int step = 0; step < 8; step++) {
            pose = new double[] { 0, step * 300.0, 0 };
            finder.add(ground(11, pose, post), pose);
        }
        List<double[]> raised = finder.obstacles(pose);
        assertFalse(raised.isEmpty());
        double best = Double.POSITIVE_INFINITY;
        for (double[] p : raised)
            best = Math.min(best, Math.hypot(p[0] - post[0], p[1] - (post[1] - pose[1])));
        assertTrue("nearest raised point " + best + " mm from the post", best < 600);
    }

    @Test public void theBudgetSlowsThenDropsStereo() {
        GuideBudget b = new GuideBudget();
        for (int i = 0; i < 20; i++)
            b.spent(1_000_000_000L); // 1 s per cycle: far too much
        assertEquals(GuideBudget.MAX_PERIOD_MS, b.periodMs());
        assertFalse(b.stereoAllowed());
        GuideBudget cheap = new GuideBudget();
        for (int i = 0; i < 20; i++)
            cheap.spent(1_000_000L);
        assertEquals(GuideBudget.MIN_PERIOD_MS, cheap.periodMs());
        assertTrue(cheap.stereoAllowed());
        assertFalse(GuideBudget.visionAllowed(5.2, Double.NaN));
        assertTrue(GuideBudget.visionAllowed(2, 98)); // a readable load average decides alone
        // Unreadable load average: the CPU use decides, and with neither the share cap holds.
        assertFalse(GuideBudget.visionAllowed(Double.NaN, 98));
        assertTrue(GuideBudget.visionAllowed(Double.NaN, 60));
        assertTrue(GuideBudget.visionAllowed(Double.NaN, Double.NaN));
    }

    @Test public void theCarsVisionCostKeepsAUsefulPaceAndStereo() {
        for (long ms : new long[] { 100, 130 }) { // per cycle, from the car log of 2026-12-30
            GuideBudget b = new GuideBudget();
            for (int i = 0; i < 40; i++)
                b.spent(ms * 1_000_000L);
            assertTrue(b.periodMs() + " ms", b.periodMs() <= 1000);
            assertTrue(b.share() <= GuideBudget.MAX_SHARE);
            assertTrue(b.stereoAllowed());
        }
    }

    @Test public void aDearStartDoesNotDropStereo() {
        GuideBudget b = new GuideBudget();
        for (int i = 0; i < 3; i++)
            b.spent(1_000_000_000L); // cold code
        for (int i = 0; i < 40; i++)
            b.spent(100_000_000L);
        assertTrue(b.stereoAllowed());
        assertTrue(b.periodMs() + " ms", b.periodMs() < 1500);
    }

    @Test public void linesAreDrawnAgainOnlyWhenTheWheelsMoved() {
        assertTrue(com.drivehub.kamera.steering.CameraGuidelines.moved(Double.NaN, 0));
        assertFalse(com.drivehub.kamera.steering.CameraGuidelines.moved(1e-5, 1e-5 + 5e-8));
        assertTrue(com.drivehub.kamera.steering.CameraGuidelines.moved(1e-5, 1.1e-5));
    }

    // --- helpers -------------------------------------------------------------------------

    private static void addBox(List<double[]> out, double x0, double x1, double y0, double y1) {
        for (double x = x0; x <= x1; x += 100) {
            out.add(GuidePlanner.toCar(x, y0));
            out.add(GuidePlanner.toCar(x, y1));
        }
        for (double y = y0; y <= y1; y += 100) {
            out.add(GuidePlanner.toCar(x0, y));
            out.add(GuidePlanner.toCar(x1, y));
        }
    }

    /** One camera seeing every cell, each at its own byte. */
    static GroundGrid flatGrid() {
        return new GroundGrid((camera, x, y) -> camera != 0 ? null : new double[] {
                (x - GroundGrid.X0) / GroundGrid.CELL_MM, (y - GroundGrid.Y0) / GroundGrid.CELL_MM / 2, 1 });
    }

    private static short[] texture(Random random) {
        short[] luma = GroundGrid.empty();
        for (int i = 0; i < GroundGrid.CELLS; i++)
            luma[i] = (short) (110 + random.nextInt(9));
        return luma;
    }

    /** Ground texture fixed in the start frame; a post smears away from the rear camera. */
    static short[] ground(long seed, double[] pose, double[] post) {
        short[] luma = GroundGrid.empty();
        double[] camera = { 0, 2150 };
        for (int i = 0; i < GroundGrid.CELLS; i++) {
            double x = GroundGrid.centreX(i), y = GroundGrid.centreY(i);
            double sx = pose[0] + x, sy = pose[1] + y;
            luma[i] = (short) (60 + hash(seed, Math.floorDiv((long) sx, 100), Math.floorDiv((long) sy, 100)) % 140);
            if (post == null)
                continue;
            // The post in the current car frame, and the ground ray from the camera through it.
            double px = post[0] - pose[0], py = post[1] - pose[1];
            double rx = px - camera[0], ry = py - camera[1], len = Math.hypot(rx, ry);
            double qx = x - camera[0], qy = y - camera[1];
            double along = (qx * rx + qy * ry) / len, across = Math.abs(qx * ry - qy * rx) / len;
            // Seen on flat ground, a striped 1 m post covers the ray from its foot to 1.6 x the distance.
            if (along >= len && along <= len * 1.6 && across < 120)
                luma[i] = (short) (((int) (8 * (along - len) / (0.6 * len))) % 2 == 0 ? 220 : 50);
        }
        return luma;
    }

    private static int hash(long seed, long a, long b) {
        long h = seed * 0x9E3779B97F4A7C15L + a * 0xC2B2AE3D27D4EB4FL + b * 0x165667B19E3779F9L;
        h ^= h >>> 29;
        h *= 0xBF58476D1CE4E5B9L;
        h ^= h >>> 32;
        return (int) (h & 0x7FFFFFFF);
    }
}
