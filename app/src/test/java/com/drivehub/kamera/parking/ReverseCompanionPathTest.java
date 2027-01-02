package com.drivehub.kamera.parking;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ReverseCompanionPathTest {
    private static final double AXLE = 1400, REAR = 2143;

    @Test public void straightWheelsReverseStraightBack() {
        double[] p = ReverseCompanionOverlay.CompanionView.reverseSweep(0, -918, REAR, AXLE, 3000, 3);
        assertEquals(-918, p[6], 1e-9);
        assertEquals(REAR + 3000, p[7], 1e-9);
    }

    @Test public void theRearAxleCentreRunsOnItsCircle() {
        double k = 1 / 6000.0;
        double[] p = ReverseCompanionOverlay.CompanionView.reverseSweep(k, 0, AXLE, AXLE, 3000, 10);
        for (int i = 0; i <= 10; i++)
            assertEquals(6000, Math.hypot(p[2 * i] - 6000, p[2 * i + 1] - AXLE), 1e-6);
        // Wheels turned right (k > 0): reversing moves the rear back and to the right, like driving forward.
        assertTrue(p[20] > 0);
        assertTrue(p[21] > AXLE + 2500);
    }

    @Test public void leftLockMirrorsRightLock() {
        double[] right = ReverseCompanionOverlay.CompanionView.reverseSweep(1 / 5000.0, 900, REAR, AXLE, 2000, 4);
        double[] left = ReverseCompanionOverlay.CompanionView.reverseSweep(-1 / 5000.0, -900, REAR, AXLE, 2000, 4);
        for (int i = 0; i <= 4; i++) {
            assertEquals(right[2 * i], -left[2 * i], 1e-9);
            assertEquals(right[2 * i + 1], left[2 * i + 1], 1e-9);
        }
    }
}
