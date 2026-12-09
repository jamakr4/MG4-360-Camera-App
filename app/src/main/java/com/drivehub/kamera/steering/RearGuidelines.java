package com.drivehub.kamera.steering;

import com.drivehub.kamera.rivela.PdcBars;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Fixed-width body bands and mirror-clearance lines behind the rear bumper. */
public final class RearGuidelines {
    public static final int BODY_COLOR=0x66FFFFFF, MIRROR_COLOR=0xFFFFFFFF;
    /** Tyre-like visual band, inset so its outside edge marks body width at straight. */
    public static final float BODY_BAND_WIDTH_MM=215, MIRROR_LINE_WIDTH_MM=25;
    public static final double BUMPER_GAP_MM=100;
    private final WheelGuides guides=new WheelGuides();

    public List<PdcBars.Bar> lines(SteeringModel.Solution pose,double centerX,double centerY,
                                   WheelGuides.Geometry geometry) {
        List<PdcBars.Bar> result=new ArrayList<>(4);
        addLines(result,pose,centerX,centerY,(int)(VehicleGeometry.MG4.widthMm-BODY_BAND_WIDTH_MM),
                BODY_COLOR,BODY_BAND_WIDTH_MM,geometry);
        addLines(result,pose,centerX,centerY,(int)VehicleGeometry.MG4.widthWithMirrorsMm,
                MIRROR_COLOR,MIRROR_LINE_WIDTH_MM,geometry);
        return result;
    }

    private void addLines(List<PdcBars.Bar> result,SteeringModel.Solution pose,double centerX,double centerY,
                          int widthMm,int color,float lineWidthMm,WheelGuides.Geometry geometry) {
        double nearY=centerY+VehicleGeometry.MG4.lengthMm/2+BUMPER_GAP_MM;
        for(PdcBars.Bar line:guides.outerLines(pose,centerX,centerY,WheelGuides.Direction.REVERSE,
                widthMm,geometry)) {
            // Reverse outer paths advance monotonically rearwards. Interpolate the first
            // crossing rather than projecting the front/body section through the bumper.
            double[] xy=line.xy;
            int first=0;
            while(first<xy.length&&xy[first+1]<nearY)first+=2;
            if(first>=xy.length)continue;
            double[] clipped;
            if(first>0&&xy[first+1]>nearY) {
                clipped=Arrays.copyOfRange(xy,first-2,xy.length);
                double t=(nearY-xy[first-1])/(xy[first+1]-xy[first-1]);
                clipped[0]=xy[first-2]+t*(xy[first]-xy[first-2]);
                clipped[1]=nearY;
            }else clipped=Arrays.copyOfRange(xy,first,xy.length);
            if(clipped.length>=4)result.add(new PdcBars.Bar(color,lineWidthMm,clipped));
        }
    }
}
