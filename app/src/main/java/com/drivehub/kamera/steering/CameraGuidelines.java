package com.drivehub.kamera.steering;

import com.drivehub.kamera.rivela.PdcBars;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Fixed-width body bands and mirror-clearance lines on the visible driving-end ground. */
public final class CameraGuidelines {
    public static final int BODY_COLOR=0x66FFFFFF, MIRROR_COLOR=0xFFFFFFFF;
    /** Tyre-like visual band, inset so its outside edge marks body width at straight. */
    public static final float BODY_BAND_WIDTH_MM=215, MIRROR_LINE_WIDTH_MM=25;
    public static final double BUMPER_GAP_MM=100;
    /** Rear-axle travel the R bands preview, in metres: straight, they end that far behind the bumper. */
    public static final int DEFAULT_REVERSE_REACH_M=3,MIN_REVERSE_REACH_M=2,MAX_REVERSE_REACH_M=8;
    public static int clampReverseReachM(int metres) {
        return Math.max(MIN_REVERSE_REACH_M,Math.min(MAX_REVERSE_REACH_M,metres));
    }
    private final WheelGuides guides=new WheelGuides();

    public List<PdcBars.Bar> lines(SteeringModel.Solution pose,double centerX,double centerY,
                                   WheelGuides.Direction direction,WheelGuides.Geometry geometry) {
        return lines(pose,centerX,centerY,direction,geometry,DEFAULT_REVERSE_REACH_M);
    }
    public List<PdcBars.Bar> lines(SteeringModel.Solution pose,double centerX,double centerY,
                                   WheelGuides.Direction direction,WheelGuides.Geometry geometry,int reverseReachM) {
        List<PdcBars.Bar> result=new ArrayList<>(4);
        double reachMm=clampReverseReachM(reverseReachM)*1000.0;
        addLines(result,pose,centerX,centerY,(int)(VehicleGeometry.MG4.widthMm-BODY_BAND_WIDTH_MM),
                BODY_COLOR,BODY_BAND_WIDTH_MM,direction,geometry,reachMm);
        addLines(result,pose,centerX,centerY,(int)VehicleGeometry.MG4.widthWithMirrorsMm,
                MIRROR_COLOR,MIRROR_LINE_WIDTH_MM,direction,geometry,reachMm);
        return result;
    }

    private void addLines(List<PdcBars.Bar> result,SteeringModel.Solution pose,double centerX,double centerY,
                          int widthMm,int color,float lineWidthMm,WheelGuides.Direction direction,
                          WheelGuides.Geometry geometry,double reverseReachMm) {
        boolean forward=direction==WheelGuides.Direction.FORWARD;
        int sign=forward?-1:1;
        double nearY=centerY+sign*(VehicleGeometry.MG4.lengthMm/2+BUMPER_GAP_MM);
        // In front, follow both front axle/corner traces. The inside rear-axle
        // envelope can stay behind the front bumper even while the front wheels advance.
        // In R, body mode keeps the outer body envelope (as on main); axle mode traces the
        // body sides at the rear axle with constant width and the configurable reach.
        List<PdcBars.Bar> source=forward
                ?guides.clearanceLines(pose,centerX,centerY,direction,widthMm,geometry)
                :geometry==WheelGuides.Geometry.AXLES
                        ?guides.rearLines(pose,centerX,centerY,widthMm,reverseReachMm)
                        :guides.outerLines(pose,centerX,centerY,direction,widthMm,geometry);
        for(int side=0;side<Math.min(2,source.size());side++) {
            double[] xy=source.get(side).xy,clipped=new double[xy.length+4];
            int count=0;
            for(int i=2;i<xy.length;i+=2) {
                double ax=xy[i-2],ay=xy[i-1],bx=xy[i],by=xy[i+1];
                boolean aInside=sign*(ay-nearY)>=0,bInside=sign*(by-nearY)>=0;
                if(!aInside&&!bInside)continue;
                double crossX=aInside==bInside?0:ax+(nearY-ay)/(by-ay)*(bx-ax);
                if(count==0) {
                    clipped[count++]=aInside?ax:crossX;
                    clipped[count++]=aInside?ay:nearY;
                }
                clipped[count++]=bInside?bx:crossX;
                clipped[count++]=bInside?by:nearY;
                // Tight forward arcs can return behind the initial bumper plane.
                // End that visible segment rather than drawing over the car footprint.
                if(!bInside) {
                    result.add(new PdcBars.Bar(color,lineWidthMm,Arrays.copyOf(clipped,count)));
                    count=0;
                }
            }
            if(count>=4)result.add(new PdcBars.Bar(color,lineWidthMm,Arrays.copyOf(clipped,count)));
        }
    }
}
