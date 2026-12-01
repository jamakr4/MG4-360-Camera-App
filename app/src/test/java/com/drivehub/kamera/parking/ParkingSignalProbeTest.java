package com.drivehub.kamera.parking;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class ParkingSignalProbeTest {
    /** Stand-in for android.car.hardware.CarPropertyValue, read by reflection. */
    public static final class FakeValue {
        private final Object value;
        FakeValue(Object value) { this.value = value; }
        public int getStatus() { return 0; }
        public long getTimestamp() { return 42L; }
        public Object getValue() { return value; }
    }

    @Test public void formatsBareValuesArraysAndPropertyValues() {
        assertEquals("null", ParkingSignalProbe.format(null));
        assertEquals("3", ParkingSignalProbe.format(3));
        assertEquals("[1,2,3]", ParkingSignalProbe.format(new Long[] { 1L, 2L, 3L }));
        assertEquals("status=0 t=42 value=7", ParkingSignalProbe.format(new FakeValue(7)));
        assertEquals("status=0 t=42 value=[5,6]", ParkingSignalProbe.format(new FakeValue(new long[] { 5, 6 })));
    }

    @Test public void everyProbedIdHasAName() {
        assertEquals(ParkingSignalProbe.IDS.length, ParkingSignalProbe.NAMES.length);
    }
}
