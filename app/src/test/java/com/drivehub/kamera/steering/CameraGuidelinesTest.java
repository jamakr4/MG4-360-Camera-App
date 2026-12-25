package com.drivehub.kamera.steering;

import com.drivehub.kamera.rivela.PdcBars;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class CameraGuidelinesTest {
    private final SteeringModel model=new SteeringModel();
    private final CameraGuidelines camera=new CameraGuidelines();

    @Test public void bothDirectionsFollowTheirSelectedVehiclePathsAndStayBeyondTheBumper() {
        WheelGuides guides=new WheelGuides();
        int[] widths={(int)(VehicleGeometry.MG4.widthMm-CameraGuidelines.BODY_BAND_WIDTH_MM),
                (int)VehicleGeometry.MG4.widthWithMirrorsMm};
        for(WheelGuides.Direction direction:WheelGuides.Direction.values())
            for(WheelGuides.Geometry type:WheelGuides.Geometry.values())
                for(float raw:new float[]{-540,-516.95f,-199.3f,-.001f,0,.001f,199.3f,516.95f,540}) {
                    SteeringModel.Solution pose=model.solve(raw);
                    List<PdcBars.Bar> actual=camera.lines(pose,125,-300,direction,type);
                    assertEquals(direction+" / "+type+" / "+raw,4,actual.size());
                    int sign=direction==WheelGuides.Direction.FORWARD?-1:1;
                    double nearY=-300+sign*(VehicleGeometry.MG4.lengthMm/2+CameraGuidelines.BUMPER_GAP_MM);
                    for(int pair=0;pair<2;pair++) {
                        List<PdcBars.Bar> source=direction==WheelGuides.Direction.FORWARD
                                ?guides.clearanceLines(pose,125,-300,direction,widths[pair],type)
                                :type==WheelGuides.Geometry.AXLES
                                        ?guides.rearLines(pose,125,-300,widths[pair],CameraGuidelines.DEFAULT_REVERSE_REACH_M*1000.0)
                                        :guides.outerLines(pose,125,-300,direction,widths[pair],type);
                        for(int side=0;side<2;side++) {
                            PdcBars.Bar line=actual.get(pair*2+side);
                            assertEquals(pair==0?0x66FFFFFF:0xFFFFFFFF,line.color);
                            assertEquals(pair==0?215:25,line.widthMm,0);
                            assertEquals(nearY,line.xy[1],1e-8);
                            for(int i=0;i<line.xy.length;i+=2) {
                                assertTrue(Double.isFinite(line.xy[i]));
                                assertTrue(sign*(line.xy[i+1]-nearY)>=-1e-8);
                                assertOnPath(line.xy[i],line.xy[i+1],source.get(side).xy);
                                if(i>0)assertTrue(Math.hypot(line.xy[i]-line.xy[i-2],line.xy[i+1]-line.xy[i-1])<=50.0001);
                            }
                            double[] original=source.get(side).xy;
                            int end=line.xy.length-2,sourceEnd=original.length-2;
                            if(sign*(original[sourceEnd+1]-nearY)>=0) {
                                assertEquals(original[sourceEnd],line.xy[end],0);
                                assertEquals(original[sourceEnd+1],line.xy[end+1],0);
                            }else assertEquals(nearY,line.xy[end+1],1e-8);
                        }
                    }
                }
    }
    private static void assertOnPath(double x,double y,double[] path) {
        for(int i=2;i<path.length;i+=2) {
            double dx=path[i]-path[i-2],dy=path[i+1]-path[i-1];
            double lengthSquared=dx*dx+dy*dy;
            if(lengthSquared==0)continue;
            double t=Math.max(0,Math.min(1,((x-path[i-2])*dx+(y-path[i-1])*dy)/lengthSquared));
            if(Math.hypot(x-path[i-2]-t*dx,y-path[i-1]-t*dy)<1e-7)return;
        }
        fail("Guide point left the vehicle-motion path: "+x+", "+y);
    }
    @Test public void straightBodyEdgesMirrorWidthAndPreviewDepthAreCorrectInBothDirections() {
        for(WheelGuides.Direction direction:WheelGuides.Direction.values())
            for(WheelGuides.Geometry type:WheelGuides.Geometry.values()) {
                List<PdcBars.Bar> straight=camera.lines(model.solve(0),125,-300,direction,type);
                assertEquals(4,straight.size());
                double farY=-300+(direction==WheelGuides.Direction.REVERSE&&type==WheelGuides.Geometry.AXLES
                        ?VehicleGeometry.MG4.lengthMm/2+CameraGuidelines.DEFAULT_REVERSE_REACH_M*1000.0
                        :(direction==WheelGuides.Direction.FORWARD?-1:1)*(type==WheelGuides.Geometry.FRONT_BUMPER?5143.5:5243.5));
                for(int side=0;side<2;side++) {
                    int sign=side==0?-1:1;
                    PdcBars.Bar body=straight.get(side),mirror=straight.get(side+2);
                    for(int i=0;i<body.xy.length;i+=2)
                        assertEquals(sign*1836/2.0,body.xy[i]-125+sign*body.widthMm/2,0);
                    for(int i=0;i<mirror.xy.length;i+=2)
                        assertEquals(sign*2060/2.0,mirror.xy[i]-125,0);
                    assertEquals(farY,body.xy[body.xy.length-1],1e-8);
                    assertEquals(farY,mirror.xy[mirror.xy.length-1],1e-8);
                    assertTrue(Math.abs(body.xy[0]-125)+body.widthMm/2
                            <Math.abs(mirror.xy[0]-125)-mirror.widthMm/2);
                }
            }
    }
    /** Body mode follows the body envelope in R too (as on main); only axle mode uses the rear-axle traces. */
    @Test public void geometrySelectionChangesBothPairsAtBothLocksAndInBothDirections() {
        for(WheelGuides.Direction direction:WheelGuides.Direction.values())
            for(float angle:new float[]{-516.95f,516.95f}) {
                SteeringModel.Solution pose=model.solve(angle);
                List<PdcBars.Bar> axles=camera.lines(pose,0,0,direction,WheelGuides.Geometry.AXLES);
                List<PdcBars.Bar> bumper=camera.lines(pose,0,0,direction,WheelGuides.Geometry.FRONT_BUMPER);
                // In R the inside trace is the rear-axle inside corner in both modes; the outside
                // body edge (front-corner swing) is what tells them apart.
                int outside=angle>0?1:0;
                for(int i=0;i<4;i++)
                    if(direction==WheelGuides.Direction.FORWARD||i%2==outside)
                        assertFalse(direction+" / "+angle+" / "+i,java.util.Arrays.equals(axles.get(i).xy,bumper.get(i).xy));
            }
    }
    /** Upstream #199: the R reach is a setting, 3 m by default, clamped to 2–8 m. */
    @Test public void reverseReachFollowsTheSettingWithinItsBounds() {
        assertEquals(3,CameraGuidelines.DEFAULT_REVERSE_REACH_M);
        for(int[] c:new int[][]{{5,5},{3,3},{0,2},{-4,2},{20,8}}) {
            double farY=-300+VehicleGeometry.MG4.lengthMm/2+c[1]*1000.0;
            for(PdcBars.Bar line:camera.lines(model.solve(0),125,-300,WheelGuides.Direction.REVERSE,
                    WheelGuides.Geometry.AXLES,c[0]))
                assertEquals(c[0]+" m",farY,line.xy[line.xy.length-1],1e-8);
        }
        // Body mode in R keeps the body envelope, so the axle-mode reach does not apply.
        List<PdcBars.Bar> body=camera.lines(model.solve(0),125,-300,WheelGuides.Direction.REVERSE,WheelGuides.Geometry.FRONT_BUMPER);
        List<PdcBars.Bar> bodyFar=camera.lines(model.solve(0),125,-300,WheelGuides.Direction.REVERSE,WheelGuides.Geometry.FRONT_BUMPER,8);
        for(int i=0;i<body.size();i++)assertArrayEquals(body.get(i).xy,bodyFar.get(i).xy,0);
        List<PdcBars.Bar> forward=camera.lines(model.solve(0),125,-300,WheelGuides.Direction.FORWARD,WheelGuides.Geometry.AXLES);
        List<PdcBars.Bar> forwardFar=camera.lines(model.solve(0),125,-300,WheelGuides.Direction.FORWARD,WheelGuides.Geometry.AXLES,8);
        for(int i=0;i<forward.size();i++)assertArrayEquals(forward.get(i).xy,forwardFar.get(i).xy,0);
    }
    /** Owner, 2026-12-14: the R band widened as soon as the wheels turned. */
    @Test public void reverseBandsKeepTheirWidthAtEveryLock() {
        for(float raw:new float[]{-540,-199.3f,0,199.3f,516.95f}) {
            double[] widths={VehicleGeometry.MG4.widthMm-CameraGuidelines.BODY_BAND_WIDTH_MM,
                    VehicleGeometry.MG4.widthWithMirrorsMm};
            for(int pair=0;pair<2;pair++) {
                // Unclipped: the bumper clip is a straight cut, the traces' ends are radial.
                List<PdcBars.Bar> lines=new WheelGuides().rearLines(model.solve(raw),125,-300,
                        (int)widths[pair],CameraGuidelines.MAX_REVERSE_REACH_M*1000.0);
                double[] left=lines.get(0).xy,right=lines.get(1).xy;
                // Each side ends on its own bumper crossing, a few percent apart in arc: skip the tail.
                for(int i=0;i<left.length/2*8/10*2;i+=2)
                    assertEquals(raw+" / "+pair,widths[pair],distance(left[i],left[i+1],right),2);
            }
        }
    }
    private static double distance(double x,double y,double[] path) {
        double best=Double.POSITIVE_INFINITY;
        for(int i=2;i<path.length;i+=2) {
            double dx=path[i]-path[i-2],dy=path[i+1]-path[i-1],l=dx*dx+dy*dy;
            double t=l==0?0:Math.max(0,Math.min(1,((x-path[i-2])*dx+(y-path[i-1])*dy)/l));
            best=Math.min(best,Math.hypot(x-path[i-2]-t*dx,y-path[i-1]-t*dy));
        }
        return best;
    }
    @Test public void oppositeLocksMirrorBothPairsAndInvalidPosesHaveNoGuides() {
        for(WheelGuides.Direction direction:WheelGuides.Direction.values())
            for(WheelGuides.Geometry type:WheelGuides.Geometry.values()) {
                for(float angle:new float[]{.001f,199.3f,516.95f,540}) {
                    List<PdcBars.Bar> left=camera.lines(model.solve(angle),0,0,direction,type);
                    List<PdcBars.Bar> right=camera.lines(model.solve(-angle),0,0,direction,type);
                    for(int pair=0;pair<2;pair++)for(int side=0;side<2;side++) {
                        double[] a=left.get(pair*2+side).xy,b=right.get(pair*2+1-side).xy;
                        assertEquals(a.length,b.length);
                        for(int i=0;i<a.length;i+=2){assertEquals(-a[i],b[i],1e-8);assertEquals(a[i+1],b[i+1],1e-8);}
                    }
                }
                assertTrue(camera.lines(SteeringModel.INVALID,0,0,direction,type).isEmpty());
                assertTrue(camera.lines(model.solve(0),Double.NaN,0,direction,type).isEmpty());
                assertTrue(camera.lines(model.solve(0),0,Double.POSITIVE_INFINITY,direction,type).isEmpty());
            }
    }
}
