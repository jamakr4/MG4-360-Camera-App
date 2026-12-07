package com.drivehub.kamera.steering;

import com.drivehub.kamera.rivela.PdcBars;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class RearGuidelinesTest {
    private final SteeringModel model=new SteeringModel();
    private final RearGuidelines rear=new RearGuidelines();

    @Test public void twoWhitePathsRetainSharedOuterCurvesAndStopAtTheSameHorizon() {
        WheelGuides guides=new WheelGuides();
        for(WheelGuides.Geometry type:WheelGuides.Geometry.values())
            for(int width:new int[]{1,1836,2060,3000})
                for(float raw:new float[]{-540,-516.95f,-199.3f,-.001f,0,.001f,199.3f,516.95f,540}) {
                    SteeringModel.Solution pose=model.solve(raw);
                    List<PdcBars.Bar> source=guides.outerLines(pose,125,-300,WheelGuides.Direction.REVERSE,width,type);
                    List<PdcBars.Bar> actual=rear.lines(pose,125,-300,width,type);
                    assertEquals(2,actual.size());
                    double nearY=-300+VehicleGeometry.MG4.lengthMm/2+RearGuidelines.BUMPER_GAP_MM;
                    for(int side=0;side<2;side++) {
                        PdcBars.Bar line=actual.get(side);
                        assertEquals(0xFFFFFFFF,line.color);assertEquals(25,line.widthMm,0);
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
    @Test public void straightWidthMatchesTheSettingAndOppositeLocksMirrorEachOther() {
        for(WheelGuides.Geometry type:WheelGuides.Geometry.values())for(int width:new int[]{1836,2060,2500}) {
            List<PdcBars.Bar> straight=rear.lines(model.solve(0),0,0,width,type);
            for(int side=0;side<2;side++)for(int i=0;i<straight.get(side).xy.length;i+=2)
                assertEquals((side==0?-1:1)*width/2.0,straight.get(side).xy[i],0);
            List<PdcBars.Bar> left=rear.lines(model.solve(516.95f),0,0,width,type);
            List<PdcBars.Bar> right=rear.lines(model.solve(-516.95f),0,0,width,type);
            for(int side=0;side<2;side++) {
                double[] a=left.get(side).xy,b=right.get(1-side).xy;assertEquals(a.length,b.length);
                for(int i=0;i<a.length;i+=2){assertEquals(-a[i],b[i],1e-8);assertEquals(a[i+1],b[i+1],1e-8);}
            }
        }
        assertTrue(rear.lines(SteeringModel.INVALID,0,0,2060,WheelGuides.Geometry.FRONT_BUMPER).isEmpty());
    }
}
