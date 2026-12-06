package com.drivehub.kamera.tow;
import org.junit.Test;
import static org.junit.Assert.*;
public class SpeedSampleTest {
    public static class Event {public int sensorType=0x11600207;public float[] floatValues={-.13f};public long timestamp=1_000_000_000;}
    @Test public void keepsFractionalReverseSpeedAndRequiresFreshSensorTimestamp()throws Exception {
        SpeedSample sample=SpeedSample.decodeSensor(new Event(),1100);
        assertEquals(-.13f,sample.metresPerSecond,0);assertTrue(sample.fresh(1200));
        assertFalse(sample.fresh(1501));
        assertFalse(SpeedSample.value(0,0,2000,1_000_000_000).fresh(2000));
        assertFalse(SpeedSample.value(0,0,2000,0).fresh(2000));
    }
    @Test public void rejectsBadStatusWrongSensorAndInvalidValues()throws Exception {
        Event e=new Event();e.sensorType=1;assertFalse(SpeedSample.decodeSensor(e,1100).available);
        assertFalse(SpeedSample.value(Float.NaN,0,1000,1_000_000_000).available);
        assertFalse(SpeedSample.value(0,1,1000,1_000_000_000).available);
    }
}
