package com.drivehub.kamera.tow;

import com.drivehub.kamera.rivela.CarFrame;
import com.drivehub.kamera.rivela.PdcBars;
import com.drivehub.kamera.steering.VehicleGeometry;
import java.util.Collections;
import java.util.List;

/** One physical centreline shared by camera projection and both ground views. */
public final class TrailerPath {
    public static List<PdcBars.Bar> bars(TrailerEstimate.Frame frame,CarFrame car) {
        if(frame==null||!frame.active||!frame.valid)return Collections.emptyList();
        double[] xy=frame.path();double axle=VehicleGeometry.MG4.rearAxleY(car.centerY);
        for(int i=0;i<xy.length;i+=2){xy[i]+=car.centerX;xy[i+1]+=axle;}
        return Collections.singletonList(new PdcBars.Bar(frame.warning?0xFFFF5247:0xFF40D9FF,55,xy));
    }
    private TrailerPath(){}
}
