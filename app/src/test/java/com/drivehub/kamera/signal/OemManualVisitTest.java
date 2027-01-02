package com.drivehub.kamera.signal;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class OemManualVisitTest {
    @Test public void oemWindowInParkIsAVisit() {
        assertTrue(OemTakeoverManager.startsManualVisit(false, 1, true));
        assertTrue(OemTakeoverManager.startsManualVisit(false, 4, true));
    }

    @Test public void reverseStaysExclusive() {
        assertFalse(OemTakeoverManager.startsManualVisit(false, 2, true));
    }

    @Test public void unknownGearDoesNotLendTheCameras() {
        assertFalse(OemTakeoverManager.startsManualVisit(false, 0, true));
    }

    @Test public void nothingToDoWhenAllowedOrNoWindow() {
        assertFalse(OemTakeoverManager.startsManualVisit(true, 1, true));
        assertFalse(OemTakeoverManager.startsManualVisit(false, 1, false));
    }
}
