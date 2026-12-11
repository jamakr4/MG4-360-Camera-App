package com.drivehub.kamera.parking;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class GuideTraceTest {
    private static int columns(String line) {
        return line.split(",", -1).length;
    }

    @Test public void aRowHasOneValuePerHeaderColumn() {
        String row = GuideTrace.format(1250, true, 3.4f, -120.5f, true, new double[] { 10, -2500, Math.toRadians(5) },
                new double[] { 400, 3200, Math.toRadians(-90) }, 7, 2, 35.6, true);
        assertEquals(columns(GuideTrace.HEADER), columns(row));
        assertEquals("1250,1,3.4,-120.5,1,10,-2500,5.0,400,3200,-90.0,7,2,36,1", row);
    }

    @Test public void unknownValuesAndNoTargetLeaveEmptyCells() {
        String row = GuideTrace.format(0, false, Float.NaN, Float.NaN, false, new double[] { 0, 0, 0 }, null, 0, 0,
                Double.NaN, false);
        assertEquals(columns(GuideTrace.HEADER), columns(row));
        assertEquals("0,0,,,0,0,0,0.0,,,,0,0,,0", row);
    }
}
