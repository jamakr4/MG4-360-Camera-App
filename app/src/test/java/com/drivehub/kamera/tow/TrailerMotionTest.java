package com.drivehub.kamera.tow;

import com.drivehub.kamera.steering.VehicleMotionSnapshot;
import org.junit.Test;
import static org.junit.Assert.*;

public class TrailerMotionTest {
    private double speed(float kmh,int gear){return TrailerMotion.signedSpeedMps(VehicleMotionSnapshot.value(kmh,gear,1000),1000);}
    @Test public void existingKmhMagnitudeGetsDirectionFromDriveOrReverse() {
        assertEquals(1,speed(3.6f,4),1e-7);assertEquals(-1,speed(3.6f,2),1e-7);
        assertEquals(.25,speed(.9f,4),1e-7);assertEquals(-.25,speed(.9f,2),1e-7);
    }
    @Test public void zeroIsUsableInKnownGearsButUnknownMotionNeverBecomesZero() {
        for(int gear=1;gear<=4;gear++)assertEquals(0,speed(0,gear),0);
        assertTrue(Double.isNaN(speed(0,0)));
        assertTrue(Double.isNaN(speed(Float.NaN,2)));
        assertTrue(Double.isNaN(speed(-1,4)));
        assertTrue(Double.isNaN(speed(301,4)));
        assertTrue(Double.isNaN(TrailerMotion.signedSpeedMps(VehicleMotionSnapshot.EMPTY,1000)));
    }
    @Test public void neutralOrParkRollingHasNoKnownDirection() {
        assertTrue(Double.isNaN(speed(1,1)));assertTrue(Double.isNaN(speed(1,3)));
    }
    @Test public void staleAndFutureWorkerSamplesAreUnusable() {
        VehicleMotionSnapshot sample=VehicleMotionSnapshot.value(3.6f,2,1000);
        assertEquals(-1,TrailerMotion.signedSpeedMps(sample,1500),1e-7);
        assertTrue(Double.isNaN(TrailerMotion.signedSpeedMps(sample,1501)));
        assertTrue(Double.isNaN(TrailerMotion.signedSpeedMps(sample,999)));
    }
}
