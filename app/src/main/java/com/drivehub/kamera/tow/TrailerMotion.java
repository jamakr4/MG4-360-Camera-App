package com.drivehub.kamera.tow;

import com.drivehub.kamera.steering.VehicleMotionSnapshot;

/** Use the existing Dashcam AVM speed and paired gear sample; no extra sensor subscription. */
public final class TrailerMotion {
    /** AVM publishes a nonnegative km/h magnitude. Unknown direction while moving is unusable. */
    public static double signedSpeedMps(VehicleMotionSnapshot motion,long now) {
        if(!motion.fresh(now)||motion.gear<1||motion.gear>4)return Double.NaN;
        if(motion.speedKmh==0)return 0;
        if(motion.gear==4)return motion.speedKmh/3.6;
        if(motion.gear==2)return -motion.speedKmh/3.6;
        // P/N cannot establish the sign of a nonzero magnitude.
        return Double.NaN;
    }
    private TrailerMotion(){}
}
