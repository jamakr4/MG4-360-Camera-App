package com.drivehub.kamera.parking;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class RearCrossTrafficTest {
    @Test public void levelsOneAndTwoWarnAnythingElseIsSilent() {
        RearCrossTraffic.set(new int[] { 2, 1 }, 1000);
        assertEquals(2, RearCrossTraffic.level(RearCrossTraffic.LEFT, 1000));
        assertEquals(1, RearCrossTraffic.level(RearCrossTraffic.RIGHT, 1000));
        RearCrossTraffic.set(new int[] { 3, -1 }, 1000);
        assertEquals(0, RearCrossTraffic.level(RearCrossTraffic.LEFT, 1000));
        assertEquals(0, RearCrossTraffic.level(RearCrossTraffic.RIGHT, 1000));
    }

    @Test public void aStaleOrMissingReadingIsNoWarning() {
        RearCrossTraffic.set(new int[] { 2, 2 }, 1000);
        assertEquals(2, RearCrossTraffic.level(RearCrossTraffic.LEFT, 1000 + PdcSnapshot.MAX_AGE_MS));
        assertEquals(0, RearCrossTraffic.level(RearCrossTraffic.LEFT, 1001 + PdcSnapshot.MAX_AGE_MS));
        RearCrossTraffic.set(null, 2000);
        assertEquals(0, RearCrossTraffic.level(RearCrossTraffic.RIGHT, 2000));
    }
}
