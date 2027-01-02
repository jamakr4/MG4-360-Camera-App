package com.drivehub.kamera.parking;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class VisualOdometryTest {
    private static final double[] ZERO = { 0, 0, 0 };

    @Test public void theFirstGridMeasuresNothing() {
        VisualOdometry vo = new VisualOdometry(GuidedParkingTest.flatGrid());
        assertNull(vo.measure(ground(ZERO), ZERO, 0));
    }

    @Test public void aCreepThatTheSpeedReadsAsZeroIsSeen() {
        // 12 cm back in half a second: 0.9 km/h, which the car reports as 0.
        VisualOdometry vo = new VisualOdometry(GuidedParkingTest.flatGrid());
        vo.measure(ground(ZERO), ZERO, 0);
        double[] m = vo.measure(ground(new double[] { 0, 120, 0 }), ZERO, 500);
        assertNotNull(m);
        assertEquals(0, m[0], 20);
        assertEquals(120, m[1], 20);
        assertEquals(0, Math.toDegrees(m[2]), 0.4);
    }

    @Test public void aShiftWithATurnIsSeenAroundAWrongPrior() {
        VisualOdometry vo = new VisualOdometry(GuidedParkingTest.flatGrid());
        vo.measure(ground(ZERO), ZERO, 0);
        double[] truth = { 70, 260, Math.toRadians(1.5) };
        double[] m = vo.measure(ground(truth), new double[] { 0, 200, 0 }, 500);
        assertNotNull(m);
        assertEquals(truth[0], m[0], 30);
        assertEquals(truth[1], m[1], 30);
        assertEquals(1.5, Math.toDegrees(m[2]), 0.5);
    }

    @Test public void aTurningCreepDoesNotDriftItsHeading() {
        // 16 grids half a second apart, 11 cm and almost a degree each: a 1.8 m reverse at full speed 0.
        VisualOdometry vo = new VisualOdometry(GuidedParkingTest.flatGrid());
        double[] step = { 8, 111, Math.toRadians(-0.96) }, truth = ZERO.clone(), seen = ZERO.clone();
        vo.measure(ground(truth), ZERO, 0);
        for (int i = 0; i < 16; i++) {
            truth = VisualOdometry.compose(truth, step);
            double[] m = vo.measure(ground(truth), ZERO, 500);
            assertNotNull("grid " + i, m);
            seen = VisualOdometry.compose(seen, m);
        }
        assertEquals(Math.toDegrees(truth[2]), Math.toDegrees(seen[2]), 1);
        assertEquals(truth[0], seen[0], 100);
        assertEquals(truth[1], seen[1], 100);
    }

    /** Owner, 2026-12-14: the locked target still slid; the ground seen at the lock holds it. */
    @Test public void theAnchorRemovesTheDriftGridsAddedUp() {
        VisualOdometry vo = new VisualOdometry(GuidedParkingTest.flatGrid());
        vo.anchor(ground(ZERO), ZERO);
        double[] truth = { 150, 1200, Math.toRadians(4) };
        // Odometry after 1.2 m: 120 mm and 1.5 degrees off.
        double[] drifted = { truth[0] - 70, truth[1] + 100, truth[2] + Math.toRadians(1.5) };
        double[] fixed = vo.fromAnchor(ground(truth), drifted);
        assertNotNull(fixed);
        assertEquals(truth[0], fixed[0], 30);
        assertEquals(truth[1], fixed[1], 30);
        assertEquals(4, Math.toDegrees(fixed[2]), 0.5);
    }

    @Test public void theAnchorStaysSilentNearItselfOrFarOff() {
        VisualOdometry vo = new VisualOdometry(GuidedParkingTest.flatGrid());
        assertNull(vo.fromAnchor(ground(ZERO), ZERO));
        vo.anchor(ground(ZERO), ZERO);
        // Close to the anchor a pattern fixed to the car fits at zero: not trusted.
        assertNull(vo.fromAnchor(ground(new double[] { 0, 200, 0 }), new double[] { 0, 200, 0 }));
        // Odometry 600 mm off is not a drift to correct.
        double[] truth = { 0, 1200, 0 };
        assertNull(vo.fromAnchor(ground(truth), new double[] { 0, 1800, 0 }));
        vo.dropAnchor();
        assertNull(vo.fromAnchor(ground(truth), truth));
    }

    /** A manoeuvre comes back over the ground seen at the lock: that oldest anchor wins. */
    @Test public void backOverTheLockGroundTheOldestAnchorWipesTheDrift() {
        VisualOdometry vo = new VisualOdometry(GuidedParkingTest.flatGrid());
        vo.anchor(ground(ZERO), ZERO);
        // Second anchor 1.3 m on, taken with 100 mm of drift.
        vo.anchor(ground(new double[] { 0, 1300, 0 }), new double[] { 0, 1400, 0 });
        vo.anchor(ground(new double[] { 0, 1500, 0 }), new double[] { 0, 1600, 0 });
        assertEquals(2, vo.anchorCount());
        double[] truth = { 50, 700, 0 }, claimed = { 50, 800, 0 };
        double[] fixed = vo.fromAnchor(ground(truth), claimed);
        assertNotNull(fixed);
        assertEquals(truth[1], fixed[1], 30);
        assertTrue(fixed[3] > 0 && fixed[3] <= 1);
    }

    /** Edges, not brightness: reversing lights or a cloud brighten the ground, the lines stay. */
    @Test public void theAnchorHoldsWhenTheLightChanges() {
        VisualOdometry vo = new VisualOdometry(GuidedParkingTest.flatGrid());
        vo.anchor(ground(ZERO), ZERO);
        double[] truth = { 100, 1100, Math.toRadians(2) };
        short[] lit = ground(truth);
        for (int i = 0; i < lit.length; i++)
            if (lit[i] >= 0)
                lit[i] += 35;
        double[] fixed = vo.fromAnchor(lit, new double[] { truth[0] + 60, truth[1] - 90, truth[2] });
        assertNotNull(fixed);
        assertEquals(truth[0], fixed[0], 30);
        assertEquals(truth[1], fixed[1], 30);
    }

    @Test public void theRingAroundTheTargetFitsOnItsOwn() {
        double[][] box = { { -900, 2500 }, { 900, 2500 }, { 900, 4000 }, { -900, 4000 } };
        assertEquals(0, VisualOdometry.outside(box, 0, 3000), 1e-9);
        assertEquals(500, VisualOdometry.outside(box, 1400, 3000), 1e-9);
        VisualOdometry vo = new VisualOdometry(GuidedParkingTest.flatGrid());
        vo.anchor(ground(ZERO), ZERO, box);
        double[] truth = { -80, 900, Math.toRadians(-1) };
        double[] fixed = vo.fromAnchor(ground(truth), new double[] { truth[0] + 70, truth[1] + 80, truth[2] });
        assertNotNull(fixed);
        assertEquals(truth[1], fixed[1], 30);
    }

    @Test public void aWeakFitMovesThePoseOnlyInPart() {
        double[] a = { 0, 0, 0 }, b = { 100, -200, 0.1 };
        assertArrayEquals(new double[] { 25, -50, 0.025 }, VisualOdometry.blend(a, b, 0.25), 1e-9);
        assertArrayEquals(b, VisualOdometry.blend(a, b, 1), 1e-9);
    }

    @Test public void anAnchorFitStaysCheap() {
        VisualOdometry vo = new VisualOdometry(GuidedParkingTest.flatGrid());
        for (int i = 0; i < VisualOdometry.MAX_ANCHORS; i++)
            vo.anchor(ground(new double[] { 0, i * 1300, 0 }), new double[] { 0, i * 1300, 0 });
        // Nothing fits (flat ground): every anchor in reach would be tried without the cap.
        short[] flat = GroundGrid.empty();
        java.util.Arrays.fill(flat, (short) 100);
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            long t = System.nanoTime();
            vo.fromAnchor(flat, new double[] { 0, 2000, 0 });
            best = Math.min(best, System.nanoTime() - t);
        }
        System.out.println("anchor fit " + best / 1e6 + " ms");
        assertTrue("anchor fit " + best / 1e6 + " ms", best < 400_000_000L);
    }

    @Test public void groundWithoutTextureIsRefused() {
        VisualOdometry vo = new VisualOdometry(GuidedParkingTest.flatGrid());
        short[] plain = GroundGrid.empty();
        java.util.Arrays.fill(plain, (short) 120);
        vo.measure(plain, ZERO, 0);
        assertNull(vo.measure(plain.clone(), ZERO, 500));
    }

    @Test public void aMotionBeyondTheWindowIsRefusedNotClipped() {
        VisualOdometry vo = new VisualOdometry(GuidedParkingTest.flatGrid());
        vo.measure(ground(ZERO), ZERO, 0);
        assertNull(vo.measure(ground(new double[] { 0, 900, 0 }), ZERO, 250));
    }

    @Test public void aStillPictureIsRefusedWhileTheSpeedSaysTheCarMoves() {
        // 2026-12-07: a pattern fixed to the car fits at zero shift and cancelled the speed's motion.
        VisualOdometry vo = new VisualOdometry(GuidedParkingTest.flatGrid());
        vo.measure(ground(ZERO), ZERO, 0);
        // 2 km/h for a quarter second: 139 mm, inside the search window; the images say it stood still.
        assertNull(vo.measure(ground(ZERO), new double[] { 0, 139, 0 }, 250));
    }

    @Test public void theSpeedBandIsItsFloorToOneKmhMore() {
        double[] at2 = { 0, 278, 0 };
        assertTrue(VisualOdometry.agreesWithSpeed(0, 300, at2, 500));
        assertTrue(VisualOdometry.agreesWithSpeed(0, 400, at2, 500));
        assertTrue(!VisualOdometry.agreesWithSpeed(0, 0, at2, 500));
        assertTrue(!VisualOdometry.agreesWithSpeed(0, 500, at2, 500));
        // Speed 0: anything below 1 km/h, standing still included.
        assertTrue(VisualOdometry.agreesWithSpeed(0, 0, ZERO, 500));
        assertTrue(VisualOdometry.agreesWithSpeed(0, 130, ZERO, 500));
    }

    @Test public void theSceneTakesTheCamerasCorrection() {
        ParkingScene scene = new ParkingScene();
        double[] captured = scene.pose();
        double[] measured = VisualOdometry.compose(captured, new double[] { 0, 150, Math.toRadians(2) });
        scene.correct(captured, measured);
        assertArrayEquals(measured, scene.pose(), 1e-6);
        double[] a = { 300, -200, 0.3 }, b = { -150, 900, -0.2 };
        assertArrayEquals(b, VisualOdometry.compose(a, VisualOdometry.between(a, b)), 1e-9);
    }

    @Test public void oneMeasureStaysCheap() {
        VisualOdometry vo = new VisualOdometry(GuidedParkingTest.flatGrid());
        short[] g0 = ground(ZERO), g1 = ground(new double[] { 40, 300, Math.toRadians(1) });
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 5; i++) {
            vo.reset();
            vo.measure(g0, ZERO, 0);
            long t = System.nanoTime();
            vo.measure(g1, ZERO, 1000);
            best = Math.min(best, System.nanoTime() - t);
        }
        System.out.println("camera odometry " + best / 1e6 + " ms");
        assertTrue("camera odometry " + best / 1e6 + " ms", best < 60_000_000L);
    }

    /** Ground texture fixed in the start frame, seen from the car at pose {x, y, heading}. */
    private static short[] ground(double[] pose) {
        short[] luma = GroundGrid.empty();
        double c = Math.cos(pose[2]), s = Math.sin(pose[2]);
        for (int i = 0; i < GroundGrid.CELLS; i++) {
            double x = GroundGrid.centreX(i), y = GroundGrid.centreY(i);
            luma[i] = (short) Math.round(texture(pose[0] + x * c - y * s, pose[1] + x * s + y * c));
        }
        return luma;
    }

    /** Smooth value noise: random levels on a 150 mm lattice, blended between lattice points. */
    private static double texture(double x, double y) {
        double gx = x / 150, gy = y / 150;
        long ix = (long) Math.floor(gx), iy = (long) Math.floor(gy);
        double fx = gx - ix, fy = gy - iy;
        double a = level(ix, iy), b = level(ix + 1, iy), d = level(ix, iy + 1), e = level(ix + 1, iy + 1);
        return (a * (1 - fx) + b * fx) * (1 - fy) + (d * (1 - fx) + e * fx) * fy;
    }

    private static double level(long x, long y) {
        long h = x * 0x9E3779B97F4A7C15L ^ y * 0xC2B2AE3D27D4EB4FL;
        h ^= h >>> 31;
        h *= 0xBF58476D1CE4E5B9L;
        h ^= h >>> 29;
        return 40 + Math.floorMod(h, 160);
    }
}
