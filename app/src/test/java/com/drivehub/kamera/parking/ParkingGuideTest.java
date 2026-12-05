package com.drivehub.kamera.parking;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ParkingGuideTest {
    private static final double K = ParkingGuide.MAX_K;

    @Test public void parallelEnoughIsDone() {
        assertTrue(ParkingGuide.reprise(true, 2, true, 50, 50).done);
    }

    @Test public void rightSpaceStillAngledReversesAwayThenGoesForwardTowardTheKerb() {
        // Space on the right: the first arc turned the car left (positive heading).
        ParkingGuide.Move back = ParkingGuide.reprise(true, 20, true, 80, -1);
        assertEquals(-K, back.curvaturePerMm, 1e-12);
        assertFalse(back.changeGear);
        ParkingGuide.Move forward = ParkingGuide.reprise(true, 20, false, -1, 80);
        assertEquals(K, forward.curvaturePerMm, 1e-12);
    }

    @Test public void aMoveEndsWhenTheSensorsOnThatSideReachTheStop() {
        assertTrue(ParkingGuide.reprise(true, 20, true, 25, -1).changeGear);
        assertTrue(ParkingGuide.reprise(true, 20, false, -1, 30).changeGear);
        assertFalse(ParkingGuide.reprise(true, 20, false, 25, -1).changeGear);
    }

    @Test public void pastParallelTheWheelGoesTheOtherWay() {
        assertEquals(K, ParkingGuide.reprise(true, -10, true, 80, -1).curvaturePerMm, 1e-12);
    }

    @Test public void leftSpaceMirrorsRight() {
        assertEquals(K, ParkingGuide.reprise(false, -20, true, 80, -1).curvaturePerMm, 1e-12);
        assertEquals(-K, ParkingGuide.reprise(false, -20, false, -1, 80).curvaturePerMm, 1e-12);
    }

    @Test public void spaceVerdicts() {
        assertEquals(ParkingGuide.Space.UNKNOWN, ParkingGuide.space(-1, 6600));
        assertEquals(ParkingGuide.Space.TOO_SHORT, ParkingGuide.space(4800, 6600));
        assertEquals(ParkingGuide.Space.HARDER, ParkingGuide.space(5300, 6600));
        assertEquals(ParkingGuide.Space.FITS, ParkingGuide.space(6800, 6600));
    }

    @Test public void theSpaceEndsEarlyOnlyOnAnArcWithAContactBeforeItsEnd() {
        assertTrue(ParkingGuide.spaceEndsEarly(2, 2000, 800));
        assertFalse(ParkingGuide.spaceEndsEarly(2, 2000, Double.NaN));
        assertFalse(ParkingGuide.spaceEndsEarly(0, 2000, 800));
        assertFalse(ParkingGuide.spaceEndsEarly(2, 900, 850));
    }
}
