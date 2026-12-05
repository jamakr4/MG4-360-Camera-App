package com.drivehub.kamera.tow;

import org.junit.Test;
import static org.junit.Assert.*;

public class TowModeGeometryTest {
    @Test public void normalMappingRetainsExistingRearMirror() {
        assertArrayEquals(new float[]{719,0},TowModeGeometry.FULL.imageToView(0,0,720,480),.0001f);
        assertArrayEquals(new float[]{0,479},TowModeGeometry.FULL.imageToView(719,479,720,480),.0001f);
    }
    @Test public void lowerMiddleFillsSurfaceWithTwiceTheScale() {
        TowModeGeometry crop=TowModeGeometry.FOCUSED;
        assertArrayEquals(new float[]{0,0},crop.imageToView(539,240,930,640),.001f);
        assertArrayEquals(new float[]{930,640},crop.imageToView(179,480,930,640),.001f);
        float[] a=crop.imageToView(350,350,930,640),b=crop.imageToView(360,360,930,640);
        float[] normalA=TowModeGeometry.FULL.imageToView(350,350,930,640);
        float[] normalB=TowModeGeometry.FULL.imageToView(360,360,930,640);
        assertEquals(2*(normalB[0]-normalA[0]),b[0]-a[0],.001f);
        assertEquals(2*(normalB[1]-normalA[1]),b[1]-a[1],.001f);
        assertTrue(crop.imageToView(0,0,930,640)[1]<0);
    }
}
