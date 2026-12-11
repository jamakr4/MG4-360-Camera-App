package com.drivehub.kamera.parking;

import static org.junit.Assert.*;

import java.io.File;
import java.nio.file.Files;
import org.junit.Test;

public class ManoeuvreTest {
    @Test public void straightReverseAtThreePointSixKmhCoversOneMetrePerSecondBackwards() {
        ManoeuvreOdometry o = new ManoeuvreOdometry();
        for (long t = 0; t <= 2000; t += 100)
            o.update(t, ManoeuvreOdometry.REVERSE_GEAR, 3.6f, 3.6f);
        assertEquals(-2.0, o.distanceM(), 1e-6);
        assertEquals(2.0, o.pathM(), 1e-6);
        assertEquals(0, o.headingDeg(), 1e-9);
        assertEquals(-2.0, o.yM(), 1e-6);
    }

    @Test public void fasterRightWheelForwardTurnsLeftAndAQuarterCircleEndsUpLeftAndAhead() {
        ManoeuvreOdometry o = new ManoeuvreOdometry();
        double track = 1.551, radius = 5, v = 1; // rear-axle centre on a 5 m circle at 1 m/s
        float left = (float) (v * (radius - track / 2) / radius * 3.6), right = (float) (v * (radius + track / 2) / radius * 3.6);
        long quarter = Math.round(Math.PI / 2 * radius / v * 1000);
        for (long t = 0; t <= quarter; t += 10)
            o.update(t, 4, left, right);
        assertEquals(90, o.headingDeg(), 1);
        assertEquals(-radius, o.xM(), 0.05);
        assertEquals(radius, o.yM(), 0.05);
    }

    @Test public void wheelsReadingZeroWhileMovingFallBackToVehicleSpeed() {
        ManoeuvreOdometry o = new ManoeuvreOdometry();
        for (long t = 0; t <= 2000; t += 100)
            o.update(t, ManoeuvreOdometry.REVERSE_GEAR, 0f, 0f, 3.6f, 0f);
        assertEquals(-2.0, o.distanceM(), 1e-6);
        assertEquals(0, o.headingDeg(), 1e-9);
        assertTrue(o.summary().endsWith("from speed+steering"));
    }

    @Test public void steeringLeftWhileDrivingForwardTurnsLeft() {
        ManoeuvreOdometry o = new ManoeuvreOdometry();
        for (long t = 0; t <= 3000; t += 100)
            o.update(t, 4, 0f, 0f, 7.2f, 400f);
        assertTrue(o.headingDeg() > 10);
        assertTrue(o.xM() < 0);
        assertEquals(6.0, o.pathM(), 1e-6);
    }

    @Test public void aStoppedCarWithZeroWheelsNamesNoSource() {
        ManoeuvreOdometry o = new ManoeuvreOdometry();
        for (long t = 0; t <= 1000; t += 100)
            o.update(t, 4, 0f, 0f, 0f, 0f);
        assertEquals(0, o.pathM(), 1e-9);
        assertTrue(o.summary().endsWith("from none"));
    }

    /** Car log 2026-12-03 19:04:29: 0.25 m from vehicle speed, then a stop read "from wheels". */
    @Test public void aStopAfterSpeedFallbackKeepsTheSourceThatMovedTheCar() {
        ManoeuvreOdometry o = new ManoeuvreOdometry();
        long t = 0;
        for (; t <= 900; t += 100)
            o.update(t, 4, 0f, 0f, 1f, 0f);
        for (; t <= 3000; t += 100)
            o.update(t, 4, 0f, 0f, 0f, 0f);
        assertEquals(0.25, o.distanceM(), 0.01);
        assertTrue(o.summary().endsWith("from speed+steering"));
    }

    /** Car log 2026-12-03: 235 s and 50 s files of a car standing in N pushed real manoeuvres out. */
    @Test public void aStandingCarStartsNoManoeuvreAndEndsOneAfterThirtySeconds() {
        assertFalse(ManoeuvreRecorder.moving(false, 0f));
        assertFalse(ManoeuvreRecorder.moving(false, Float.NaN));
        assertTrue(ManoeuvreRecorder.moving(false, 1f));
        assertTrue(ManoeuvreRecorder.moving(true, 0f));
        assertFalse(ManoeuvreRecorder.ends(30_000, 30_000, 0));
        assertTrue(ManoeuvreRecorder.ends(30_001, 30_001, 0));
        assertTrue(ManoeuvreRecorder.ends(10_000, 6_999, 10_000));
    }

    @Test public void gapsAndMissingWheelsAreNotIntegrated() {
        ManoeuvreOdometry o = new ManoeuvreOdometry();
        o.update(0, 4, 3.6f, 3.6f);
        o.update(5000, 4, 3.6f, 3.6f);
        o.update(5100, 4, Float.NaN, 3.6f);
        assertEquals(0, o.pathM(), 1e-9);
    }

    @Test public void aRowSurvivesTheRoundTripAndBadLinesAreSkipped() {
        PdcSnapshot pdc = new PdcSnapshot(new int[] { 1, 2, -1, 9 }, 40, 0, 100).withFront(new int[] { 0, 3, 3, 0, 55 });
        ManoeuvreLog row = new ManoeuvreLog(100, 2, 3.5f, Float.NaN,
                new float[] { 3.1f, 3.2f, 3.3f, 3.4f, 1, 1, 0, -1 }, pdc);
        ManoeuvreLog back = ManoeuvreLog.parse(row.format());
        assertNotNull(back);
        assertEquals(row.format(), back.format());
        assertEquals(55, back.pdc.frontClosestCm);
        assertTrue(Float.isNaN(back.steerDeg));
        assertNull(ManoeuvreLog.parse(ManoeuvreLog.HEADER));
        assertNull(ManoeuvreLog.parse("1,2,3"));
        assertNull(ManoeuvreLog.parse(row.format().replace("3.10", "x")));
        assertEquals(ManoeuvreLog.COLUMNS, ManoeuvreLog.HEADER.split(",").length);
    }

    @Test public void pruneKeepsTheTenNewestManoeuvres() throws Exception {
        File dir = Files.createTempDirectory("manoeuvres").toFile();
        for (int i = 0; i < 13; i++)
            assertTrue(new File(dir, String.format("manoeuvre-20261201-1000%02d.csv", i)).createNewFile());
        ManoeuvreRecorder.prune(dir);
        String[] left = dir.list();
        assertEquals(ManoeuvreRecorder.KEEP_FILES, left.length);
        assertFalse(new File(dir, "manoeuvre-20261201-100000.csv").exists());
        assertTrue(new File(dir, "manoeuvre-20261201-100012.csv").exists());
    }
}
