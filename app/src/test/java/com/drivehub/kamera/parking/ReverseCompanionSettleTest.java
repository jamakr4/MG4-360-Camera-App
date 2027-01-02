package com.drivehub.kamera.parking;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The rear PDC reads 0 for about a second after R: the companion must not paint that as clear. */
public class ReverseCompanionSettleTest {
    private static final int[] NOTHING = { 0, 0, 0, 0 };

    @Test public void justAfterEnteringRNothingReadIsNotYetClear() {
        assertTrue(ReverseCompanionOverlay.pdcSettling(1000, 1500, NOTHING));
    }

    @Test public void aSectorThatAnswersEndsTheWaitAtOnce() {
        assertFalse(ReverseCompanionOverlay.pdcSettling(1000, 1100, new int[] { 0, 4, 0, 0 }));
    }

    @Test public void afterTheSettleTimeZeroMeansClear() {
        assertFalse(ReverseCompanionOverlay.pdcSettling(1000, 1000 + ReverseCompanionOverlay.PDC_SETTLE_MS, NOTHING));
    }

    @Test public void outsideRThereIsNothingToWaitFor() {
        assertFalse(ReverseCompanionOverlay.pdcSettling(-1, 1500, NOTHING));
    }
}
