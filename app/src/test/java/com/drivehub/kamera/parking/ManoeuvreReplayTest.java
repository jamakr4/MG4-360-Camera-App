package com.drivehub.kamera.parking;

import static org.junit.Assert.*;

import java.io.FileInputStream;
import java.util.List;
import org.junit.Test;

public class ManoeuvreReplayTest {
    @Test public void replayNeverRunsInReverseOrWhileMoving() {
        assertFalse(ManoeuvreReplay.carAllows(ManoeuvreReplay.REVERSE_GEAR, 0));
        assertFalse(ManoeuvreReplay.carAllows(ManoeuvreReplay.PARK_GEAR, 5));
        assertFalse(ManoeuvreReplay.carAllows(3, 0)); // N
        assertFalse(ManoeuvreReplay.carAllows(4, 0)); // D, standing: could creep
        assertTrue(ManoeuvreReplay.carAllows(ManoeuvreReplay.PARK_GEAR, 0));
        assertTrue(ManoeuvreReplay.carAllows(-1, Float.NaN)); // emulator: no gear, no speed
    }

    @Test public void bundledSampleParsesAndReplaysTheReverseThenTheForwardApproach() throws Exception {
        List<ManoeuvreLog> rows = ManoeuvreReplay.parse(new FileInputStream("src/main/assets/" + ManoeuvreReplay.ASSET));
        assertEquals(160, rows.size());
        assertEquals(ManoeuvreReplay.REVERSE_GEAR, ManoeuvreReplay.rowAt(rows, 0).gear);
        assertTrue(ManoeuvreReplay.rowAt(rows, 7900).pdc.closestCm > 0);
        ManoeuvreLog forward = ManoeuvreReplay.rowAt(rows, 15950);
        assertTrue(forward.pdc.hasFrontSectors());
        assertEquals(35, forward.pdc.frontClosestCm);
        ManoeuvreOdometry o = new ManoeuvreOdometry();
        for (ManoeuvreLog row : rows)
            o.update(row.tMs, row.gear, row.rearLeftKmh(), row.rearRightKmh());
        assertEquals(-6.67 + 3.33, o.distanceM(), 0.2); // 8 s back at 3 km/h, 6 s ahead at 2 km/h
    }

    @Test public void rowAtPicksTheLastRowAtOrBeforeTheTime() throws Exception {
        List<ManoeuvreLog> rows = ManoeuvreReplay.parse(new FileInputStream("src/main/assets/" + ManoeuvreReplay.ASSET));
        assertEquals(100, ManoeuvreReplay.rowAt(rows, 150).tMs);
        assertEquals(rows.get(rows.size() - 1).tMs, ManoeuvreReplay.rowAt(rows, 999_999).tMs);
    }
}
