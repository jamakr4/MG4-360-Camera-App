package com.drivehub.kamera.steering;

import com.drivehub.kamera.birdseye.BirdseyeCalibration;
import com.drivehub.kamera.birdseye.BirdseyeSynthetic;
import org.junit.Test;
import static org.junit.Assert.*;

public class MirrorGuidesTest {
    private final BirdseyeCalibration calibration=new BirdseyeSynthetic().calibration;

    @Test public void straightAheadTheLineRunsUpTheTileAtTheMirrorWidth() {
        for(int camera=0;camera<2;camera++) {
            float[] line=MirrorGuides.line(calibration,camera,0);
            assertTrue("camera "+camera+" points",line.length>=8);
            // The tile's inner edge (left camera: s = 1) lies 350 mm inside the body side.
            double inner=VehicleGeometry.MG4.widthMm/2-350,expected=(VehicleGeometry.MG4.widthWithMirrorsMm/2-inner)/1700;
            double s0=camera==0?1-line[0]:line[0];
            assertEquals("camera "+camera,expected,s0,.02);
            for(int i=2;i<line.length;i+=2) {
                assertEquals(line[0],line[i],.01);
                assertTrue("moves toward the front end",line[i+1]<line[i-1]);
            }
        }
    }

    @Test public void aRightTurnBendsBothLinesToTheRight() {
        double k=new SteeringModel().solve(-300).curvaturePerMm;
        if(k<0)k=-k;
        for(int camera=0;camera<2;camera++) {
            float[] line=MirrorGuides.line(calibration,camera,k);
            assertTrue(line.length>=4);
            assertTrue("camera "+camera,line[line.length-2]>line[0]);
        }
    }
}
