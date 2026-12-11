package com.drivehub.kamera.steering;

import com.drivehub.kamera.birdseye.BirdseyeCalibration;
import com.drivehub.kamera.birdseye.SideGroundPatch;
import java.util.Arrays;

/**
 * Where a mirror tip goes in D at the current wheel angle, on the corrected side view (#158).
 * That view is a metric ground strip beside the car (SideGroundPatch.SIDE, front at the top),
 * so a ground point maps to the tile exactly: no lens model is involved here.
 */
public final class MirrorGuides {
    /** Forward travel followed; the strip itself ends a little ahead of the front bumper. */
    static final double TRAVEL_MM=3000, STEP_MM=50;
    private MirrorGuides() {}

    /**
     * The mirror tip's forward path as tile fractions {s0, t0, s1, t1, ...}: s across the tile
     * (0 = its left edge), t down it (0 = front end). Starts at the mirror, stops where the
     * path leaves the tile. camera: 0 left, 1 right; the side cameras sit in the mirrors.
     */
    public static float[] line(BirdseyeCalibration calibration,int camera,double curvaturePerMm) {
        double[] q=SideGroundPatch.defaults(calibration,camera,SideGroundPatch.SIDE);
        // The strip is a rectangle: corner 0 front-left, 1 front-right, 3 rear-left.
        double ux=q[2]-q[0],uy=q[3]-q[1],vx=q[6]-q[0],vy=q[7]-q[1];
        double uu=ux*ux+uy*uy,vv=vx*vx+vy*vy;
        double axleY=VehicleGeometry.MG4.rearAxleY(calibration.centerY);
        double x=(camera==0?-1:1)*VehicleGeometry.MG4.widthWithMirrorsMm/2,y=calibration.cameraCenter(camera)[1]-axleY;
        int steps=(int)(TRAVEL_MM/STEP_MM);
        float[] out=new float[2*(steps+1)];
        double[] p=new double[2];
        int n=0;
        for(int i=0;i<=steps;i++) {
            VehicleSweep.point(curvaturePerMm,-i*STEP_MM,x,y,p,0);
            double dx=calibration.centerX+p[0]-q[0],dy=axleY+p[1]-q[1];
            double s=(dx*ux+dy*uy)/uu,t=(dx*vx+dy*vy)/vv;
            if(s<0||s>1||t<0||t>1)break;
            out[n++]=(float)s;
            out[n++]=(float)t;
        }
        return Arrays.copyOf(out,n);
    }
}
