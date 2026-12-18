package com.drivehub.kamera.parking;

import static org.junit.Assert.*;

import com.drivehub.kamera.helper.vehiclesensors.CarServiceConnection;
import com.drivehub.kamera.rivela.CarFrame;
import com.drivehub.kamera.rivela.PdcBars;
import java.util.List;
import org.junit.Test;

public class FrontPdcTest {
    private static final CarFrame CAR = new CarFrame(0, 0, 4287, 1836);

    /** SAIC's manager shape: getGlobalProperty(Class, id), as vehiclesettingservice calls it. */
    public static class SaicParking {
        public Object getGlobalProperty(Class<?> type, int id) {
            assertEquals(Integer.class, type);
            switch (id) {
                case 0x2140b972: return 1; // front left
                case 0x2140b973: return 3;
                case 0x2140b974: return 0;
                case 0x2140b975: return 9; // front right
                case 0x2140b97a: return 40;
                default: throw new AssertionError("Unexpected property 0x" + Integer.toHexString(id));
            }
        }
    }

    public static class Broken {
        public Object getGlobalProperty(Class<?> type, int id) { throw new IllegalStateException("not allowed"); }
    }

    private static FrontPdcSource source(Object parking) {
        CarPdcSourceTest.Car car = new CarPdcSourceTest.Car(parking, null);
        car.connected = true;
        return new FrontPdcSource(new CarServiceConnection(() -> car, () -> 100L));
    }

    @Test public void readsTheFrontSectorsWithGetGlobalProperty() {
        assertArrayEquals(new int[] { 1, 3, 0, 9, 40 }, source(new SaicParking()).read());
    }

    @Test public void aManagerThatRefusesEveryReadGivesNoFrontRatherThanZeros() {
        assertNull(source(new Broken()).read());
    }

    @Test public void staticEmptyHasNoFrontAndOldConstructorKeepsFrontOff() {
        assertFalse(PdcSnapshot.EMPTY.hasFrontSectors());
        assertFalse(new PdcSnapshot(new int[] { 1, 2, 3, 4 }, 50, 0, 1000).hasFrontSectors());
    }

    @Test public void frontOnlyDropsTheRearAndKeepsTheFront() {
        PdcSnapshot both = new PdcSnapshot(new int[] { 1, 2, 3, 4 }, 50, 0, 1000).withFront(new int[] { 2, 0, 0, 255, 30 });
        assertArrayEquals(new int[] { 2, 0, 0, 0 }, both.frontSpatialLevels());
        assertEquals(30, both.frontClosestCm);
        PdcSnapshot front = both.frontOnly();
        assertFalse(front.hasSectors());
        assertTrue(front.hasFrontSectors());
        assertEquals(1000, front.sampledMs);
    }

    @Test public void frontBarsSitAheadOfTheFrontBumperLeftToRight() {
        PdcGeometry geometry = new PdcGeometry();
        geometry.set(new PdcSnapshot(new int[] { -1, -1, -1, -1 }, -1, 0, 1000).withFront(new int[] { 1, 3, 6, 9, 30 }));
        List<PdcBars.Bar> front = geometry.frontBars(CAR, 1000);
        assertEquals(4, front.size());
        assertTrue(geometry.bars(CAR, 1000).isEmpty());
        assertTrue(front.get(0).xy[0] < front.get(3).xy[0]);
    }

    @Test public void frontArcsMirrorTheRearArcsAcrossTheCarCentre() {
        double[] d = { 300, 500, 800, 1200 };
        int[] b = { 0, 1, 1, 2 };
        List<PdcBars.Bar> rear = PdcBars.at(CAR, d, b, 1f, false), front = PdcBars.at(CAR, d, b, 1f, true);
        assertEquals(rear.size(), front.size());
        for (int s = 0; s < rear.size(); s++)
            for (int i = 0; i < rear.get(s).xy.length; i += 2) {
                assertEquals(rear.get(s).xy[i], front.get(s).xy[i], 1e-9);              // same x, left to right
                assertEquals(-rear.get(s).xy[i + 1], front.get(s).xy[i + 1], 1e-9);    // y mirrored (centreY 0)
            }
    }

    @Test public void rearBarsAreUnchangedByTheFrontVariant() {
        double[] d = { 500, 500, 500, 500 };
        int[] b = { 1, 1, 1, 1 };
        List<PdcBars.Bar> rear = PdcBars.at(CAR, d, b, 1f);
        for (PdcBars.Bar bar : rear)
            for (int i = 1; i < bar.xy.length; i += 2)
                assertTrue(bar.xy[i] > CAR.rear());
    }
}
