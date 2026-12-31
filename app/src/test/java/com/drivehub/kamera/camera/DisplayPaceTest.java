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

    private static DisplayPace lowPace() {
        DisplayPace pace = new DisplayPace();
        assertEquals(DisplayPace.LOW, feed(pace, 98, DisplayPace.BUSY_SAMPLES + DisplayPace.LOW_SAMPLES));
        return pace;
    }

    @Test public void slowsDownOnlyUnderALastingLoadAndNeverBelowLow() {
        DisplayPace pace = new DisplayPace();
        assertEquals(DisplayPace.FULL, pace.update(Double.NaN));
        assertEquals(DisplayPace.FULL, feed(pace, 98, DisplayPace.BUSY_SAMPLES - 1));
        assertEquals(DisplayPace.LIGHT, pace.update(98));
        assertEquals(DisplayPace.LIGHT, feed(pace, 98, DisplayPace.LOW_SAMPLES - 1));
        assertEquals(DisplayPace.LOW, pace.update(98));
        assertEquals(DisplayPace.LOW, feed(pace, 100, 50));
    }

    @Test public void spikesAtTheUsualLoadKeepEveryFrame() {
        // Car logs of 2026-12-30 and 31: 54 to 81 % with cameras open, and short peaks above 90.
        DisplayPace pace = new DisplayPace();
        for (int i = 0; i < 50; i++) {
            assertEquals(DisplayPace.FULL, feed(pace, 98, DisplayPace.BUSY_SAMPLES - 1));
            assertEquals(DisplayPace.FULL, pace.update(54 + i % 28));
        }
    }

    @Test public void holdsBetweenTheLimitsAndWhenUnreadable() {
        DisplayPace pace = lowPace();
        assertEquals(DisplayPace.LOW, feed(pace, 85, 100));
        assertEquals(DisplayPace.LOW, feed(pace, Double.NaN, 100));
    }

    @Test public void speedsUpAfterALastingCalmAtTheUsualLoad() {
        DisplayPace pace = lowPace();
        assertEquals(DisplayPace.LOW, feed(pace, 79, DisplayPace.CALM_SAMPLES - 1));
        assertEquals(DisplayPace.LOW, pace.update(85));
        assertEquals(DisplayPace.LOW, feed(pace, 79, DisplayPace.CALM_SAMPLES - 1));
        assertEquals(DisplayPace.LIGHT, pace.update(79));
        assertEquals(DisplayPace.FULL, feed(pace, 79, DisplayPace.CALM_SAMPLES));
    }

    @Test public void waitsLongerEachTimeSpeedingUpBringsTheLoadBack() {
        DisplayPace pace = lowPace();
        assertEquals(DisplayPace.LIGHT, feed(pace, 30, DisplayPace.CALM_SAMPLES));
        assertEquals(DisplayPace.LOW, feed(pace, 98, DisplayPace.LOW_SAMPLES));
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
