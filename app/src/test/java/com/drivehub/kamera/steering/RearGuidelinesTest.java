package com.drivehub.kamera.steering;

import com.drivehub.kamera.rivela.PdcBars;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class RearGuidelinesTest {
    private final SteeringModel model=new SteeringModel();
    private final RearGuidelines rear=new RearGuidelines();

    @Test public void bodyAndMirrorPairsRetainTheirCurvesAndClipBehindTheBumper() {
        WheelGuides guides=new WheelGuides();
        int[] widths={(int)(VehicleGeometry.MG4.widthMm-RearGuidelines.BODY_BAND_WIDTH_MM),
                (int)VehicleGeometry.MG4.widthWithMirrorsMm};
        for(WheelGuides.Geometry type:WheelGuides.Geometry.values())
        for(float raw:new float[]{-540,-516.95f,-199.3f,-.001f,0,.001f,199.3f,516.95f,540}) {
            SteeringModel.Solution pose=model.solve(raw);
            List<PdcBars.Bar> actual=rear.lines(pose,125,-300,type);
            assertEquals(4,actual.size());
            double nearY=-300+VehicleGeometry.MG4.lengthMm/2+RearGuidelines.BUMPER_GAP_MM;
            for(int pair=0;pair<2;pair++) {
                List<PdcBars.Bar> source=guides.outerLines(pose,125,-300,WheelGuides.Direction.REVERSE,
                        widths[pair],type);
                for(int side=0;side<2;side++) {
                    PdcBars.Bar line=actual.get(pair*2+side);
                    assertEquals(pair==0?0x66FFFFFF:0xFFFFFFFF,line.color);
                    assertEquals(pair==0?215:25,line.widthMm,0);
                    assertEquals(nearY,line.xy[1],1e-8);
                    double[] original=source.get(side).xy;
                    int end=line.xy.length-2,sourceEnd=original.length-2;
                    assertEquals(original[sourceEnd],line.xy[end],0);
                    assertEquals(original[sourceEnd+1],line.xy[end+1],0);
                    for(int i=0;i<line.xy.length;i+=2) {
                        assertTrue(Double.isFinite(line.xy[i]));assertTrue(line.xy[i+1]>=nearY-1e-8);
                        if(i>0)assertTrue(Math.hypot(line.xy[i]-line.xy[i-2],line.xy[i+1]-line.xy[i-1])<=50.0001);
                    }
                }
            }
        }
    }
    @Test public void straightBandsEndAtBodyEdgesAndThinLinesMarkMirrorWidth() {
        for(WheelGuides.Geometry type:WheelGuides.Geometry.values()) {
            List<PdcBars.Bar> straight=rear.lines(model.solve(0),125,-300,type);
            assertEquals(4,straight.size());
            for(int side=0;side<2;side++) {
                int sign=side==0?-1:1;
                PdcBars.Bar body=straight.get(side),mirror=straight.get(side+2);
                for(int i=0;i<body.xy.length;i+=2)
                    assertEquals(sign*1836/2.0,body.xy[i]-125+sign*body.widthMm/2,0);
                for(int i=0;i<mirror.xy.length;i+=2)
                    assertEquals(sign*2060/2.0,mirror.xy[i]-125,0);
                assertTrue(Math.abs(body.xy[0]-125)+body.widthMm/2
                        <Math.abs(mirror.xy[0]-125)-mirror.widthMm/2);
            }
        }
    }
    @Test public void geometrySelectionChangesBothPairsAtBothLocks() {
        for(float angle:new float[]{-516.95f,516.95f}) {
            SteeringModel.Solution pose=model.solve(angle);
            List<PdcBars.Bar> axles=rear.lines(pose,0,0,WheelGuides.Geometry.AXLES);
            List<PdcBars.Bar> bumper=rear.lines(pose,0,0,WheelGuides.Geometry.FRONT_BUMPER);
            for(int i=0;i<4;i++)
                assertFalse(java.util.Arrays.equals(axles.get(i).xy,bumper.get(i).xy));
        }
    }
    @Test public void oppositeLocksMirrorBothPairsAndInvalidPosesHaveNoGuides() {
        for(WheelGuides.Geometry type:WheelGuides.Geometry.values()) {
            for(float angle:new float[]{.001f,199.3f,516.95f,540}) {
                List<PdcBars.Bar> left=rear.lines(model.solve(angle),0,0,type);
                List<PdcBars.Bar> right=rear.lines(model.solve(-angle),0,0,type);
                for(int pair=0;pair<2;pair++)for(int side=0;side<2;side++) {
                    double[] a=left.get(pair*2+side).xy,b=right.get(pair*2+1-side).xy;
                    assertEquals(a.length,b.length);
                    for(int i=0;i<a.length;i+=2){assertEquals(-a[i],b[i],1e-8);assertEquals(a[i+1],b[i+1],1e-8);}
                }
            }
            assertTrue(rear.lines(SteeringModel.INVALID,0,0,type).isEmpty());
            assertTrue(rear.lines(model.solve(0),Double.NaN,0,type).isEmpty());
            assertTrue(rear.lines(model.solve(0),0,Double.POSITIVE_INFINITY,type).isEmpty());
        }
    }
}
