package com.drivehub.kamera.steering;

import com.drivehub.kamera.rivela.PdcBars;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The shared outer paths, restricted to visible ground behind the rear bumper. */
public final class RearGuidelines {
    public static final int COLOR=0xFFFFFFFF;
    public static final float LINE_WIDTH_MM=25;
    public static final double BUMPER_GAP_MM=100;
    private final WheelGuides guides=new WheelGuides();

    public List<PdcBars.Bar> lines(SteeringModel.Solution pose,double centerX,double centerY,
                                   int widthMm,WheelGuides.Geometry geometry) {
        List<PdcBars.Bar> result=new ArrayList<>(2);
        double nearY=centerY+VehicleGeometry.MG4.lengthMm/2+BUMPER_GAP_MM;
        for(PdcBars.Bar line:guides.outerLines(pose,centerX,centerY,WheelGuides.Direction.REVERSE,widthMm,geometry)) {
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
            if(clipped.length>=4)result.add(new PdcBars.Bar(COLOR,LINE_WIDTH_MM,clipped));
        }
        return result;
    }
}
