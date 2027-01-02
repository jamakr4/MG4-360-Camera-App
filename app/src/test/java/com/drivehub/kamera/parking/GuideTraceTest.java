package com.drivehub.kamera.parking;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class GuideTraceTest {
    private static int columns(String line) {
        return line.split(",", -1).length;
    }

    private static final int BASE = 15;

    /** gear and manoeuvre come before what the driver was told, ten values after it. */
    @Test public void whatTheDriverWasToldFillsItsColumns() {
        GuideCoach coach = new GuideCoach();
        coach.reset(GuideTarget.Manoeuvre.PERPENDICULAR);
        GuideCoach.Step step = coach.update(0, new double[3], new double[] { 1500, 7200, -Math.PI / 2 }, new java.util.ArrayList<>(), 4, 0, 0);
        int told = columns(GuideTrace.HEADER) - BASE - 2 - 9;
        assertEquals(told, columns(GuideTrace.told(step)));
        assertEquals(told, columns(GuideTrace.told(null)));
        assertEquals(told, columns(GuideTrace.told(new GuideCoach.Step())));
    }

    @Test public void theSceneKeepsPosesAndPoints() {
        assertEquals("250,car,0 0 0.0000", GuideTrace.line(250, "car", java.util.Collections.singletonList(new double[3])));
        assertEquals("0,obstacles,10 -20;30 40", GuideTrace.line(0, "obstacles",
                java.util.Arrays.asList(new double[] { 10, -20 }, new double[] { 30, 40 })));
    }

    @Test public void aRowHasOneValuePerHeaderColumn() {
        String row = GuideTrace.format(1250, true, 3.4f, -120.5f, true, new double[] { 10, -2500, Math.toRadians(5) },
                new double[] { 400, 3200, Math.toRadians(-90) }, 7, 2, 35.6, true);
        assertEquals(BASE, columns(row));
        assertEquals("1250,1,3.4,-120.5,1,10,-2500,5.0,400,3200,-90.0,7,2,36,1", row);
    }

    @Test public void unknownValuesAndNoTargetLeaveEmptyCells() {
        String row = GuideTrace.format(0, false, Float.NaN, Float.NaN, false, new double[] { 0, 0, 0 }, null, 0, 0,
                Double.NaN, false);
        assertEquals(BASE, columns(row));
        assertEquals("0,0,,,0,0,0,0.0,,,,0,0,,0", row);
    }
}
