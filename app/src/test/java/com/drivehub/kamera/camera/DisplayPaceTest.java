package com.drivehub.kamera.camera;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DisplayPaceTest {
    private static int feed(DisplayPace pace, double cpu, int samples) {
        int level = -1;
        for (int i = 0; i < samples; i++) level = pace.update(cpu);
        return level;
    }

    @Test public void slowsDownOneStepPerBusySampleAndNeverBelowLow() {
        DisplayPace pace = new DisplayPace();
        assertEquals(DisplayPace.FULL, pace.update(Double.NaN));
        assertEquals(DisplayPace.FULL, pace.update(80));
        assertEquals(DisplayPace.LIGHT, pace.update(98));
        assertEquals(DisplayPace.LOW, pace.update(98));
        assertEquals(DisplayPace.LOW, feed(pace, 100, 20));
    }

    @Test public void holdsBetweenTheLimitsAndWhenUnreadable() {
        DisplayPace pace = new DisplayPace();
        feed(pace, 98, 2);
        assertEquals(DisplayPace.LOW, feed(pace, 70, 100));
        assertEquals(DisplayPace.LOW, feed(pace, Double.NaN, 100));
    }

    @Test public void speedsUpOnlyAfterALastingCalm() {
        DisplayPace pace = new DisplayPace();
        feed(pace, 98, 2);
        assertEquals(DisplayPace.LOW, feed(pace, 30, DisplayPace.CALM_SAMPLES - 1));
        assertEquals(DisplayPace.LOW, pace.update(75));
        assertEquals(DisplayPace.LOW, feed(pace, 30, DisplayPace.CALM_SAMPLES - 1));
        assertEquals(DisplayPace.LIGHT, pace.update(30));
        assertEquals(DisplayPace.FULL, feed(pace, 30, DisplayPace.CALM_SAMPLES));
    }

    @Test public void aStartUpSpikeDoesNotLastAtTheUsualLoad() {
        // Car log, 2026-12-30: 90 % as the cameras opened, then 58 to 65 % for good.
        DisplayPace pace = new DisplayPace();
        assertEquals(DisplayPace.LIGHT, pace.update(90));
        assertEquals(DisplayPace.FULL, feed(pace, 65, DisplayPace.CALM_SAMPLES));
    }

    @Test public void waitsLongerEachTimeSpeedingUpBringsTheLoadBack() {
        DisplayPace pace = new DisplayPace();
        feed(pace, 98, 2);
        assertEquals(DisplayPace.LIGHT, feed(pace, 30, DisplayPace.CALM_SAMPLES));
        assertEquals(DisplayPace.LOW, pace.update(98));
        assertEquals(DisplayPace.LOW, feed(pace, 30, 2 * DisplayPace.CALM_SAMPLES - 1));
        assertEquals(DisplayPace.LIGHT, pace.update(30));
    }

    @Test public void previewsKeepEverySecondFrameAtTheLowPace() {
        assertEquals(0, DisplayPace.previewGapMs(DisplayPace.FULL));
        assertEquals(0, DisplayPace.previewGapMs(DisplayPace.LIGHT));
        int gap = DisplayPace.previewGapMs(DisplayPace.LOW);
        assertTrue(gap > 40 && gap < 66);
        assertEquals(0, DisplayPace.topViewGapMs(DisplayPace.FULL));
        for (int level : new int[]{DisplayPace.LIGHT, DisplayPace.LOW})
            assertTrue(DisplayPace.topViewGapMs(level) > 40 && DisplayPace.topViewGapMs(level) < 66);
    }
}
