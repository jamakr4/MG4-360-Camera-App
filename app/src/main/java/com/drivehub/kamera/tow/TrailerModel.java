package com.drivehub.kamera.tow;

/** Single axle trailer. Metres, signed forward travel, curvature/heading positive right.
 * Output coordinates: X right, Y rear, relative to the car's current rear axle. */
public final class TrailerModel {
    public static final double REAR_OVERHANG_M=.741, DEFAULT_HITCH_OVERHANG_M=.09, DEFAULT_DRAWBAR_M=2.15;
    public final double a,b;
    public TrailerModel(double hitchOverhangM,double drawbarM) {
        if(!Double.isFinite(hitchOverhangM)||hitchOverhangM<0||hitchOverhangM>1
                ||!Double.isFinite(drawbarM)||drawbarM<.5||drawbarM>12)throw new IllegalArgumentException("Trailer dimensions");
        a=REAR_OVERHANG_M+hitchOverhangM;b=drawbarM;
    }
    public double derivative(double phi,double curvature) {
        return -Math.sin(phi)/b-curvature*(1+a/b*Math.cos(phi));
    }
    /** RK4 in at most 2 cm steps; works in both directions and never changes angle at rest. */
    public double advance(double phi,double distanceM,double curvature) {
        if(!Double.isFinite(phi)||!Double.isFinite(distanceM)||!Double.isFinite(curvature))throw new IllegalArgumentException("Non-finite motion");
        int n=Math.max(1,(int)Math.ceil(Math.abs(distanceM)/.02));double h=distanceM/n;
        for(int i=0;i<n;i++) {
            double k1=derivative(phi,curvature),k2=derivative(phi+h*k1/2,curvature);
            double k3=derivative(phi+h*k2/2,curvature),k4=derivative(phi+h*k3,curvature);
            phi+=h*(k1+2*k2+2*k3+k4)/6;
        }
        return Math.atan2(Math.sin(phi),Math.cos(phi));
    }
    /** Axle-centre path for the next four metres of car travel, sampled every 5 cm. */
    public double[] predict(double phi,double curvature,int direction) {
        double[] xy=new double[162];int count=0;
        for(int i=0;i<=80;i++) {
            double s=direction*i*.05,theta=curvature*s;
            double x=Math.abs(curvature)<1e-10?0:(1-Math.cos(theta))/curvature;
            double y=Math.abs(curvature)<1e-10?-s:-Math.sin(theta)/curvature;
            xy[count++]=1000*(x-a*Math.sin(theta)-b*Math.sin(theta+phi));
            xy[count++]=1000*(y+a*Math.cos(theta)+b*Math.cos(theta+phi));
            if(Math.abs(phi)>=Math.PI/2)break; // Do not predict a folded-through trailer.
            phi=advance(phi,direction*.05,curvature);
        }
        return java.util.Arrays.copyOf(xy,count);
    }
    /** Reverse growth remains positive even for the best allowed corrective steering. */
    public boolean unrecoverable(double phi,double maxCurvature) {
        if(Math.abs(phi)<1e-6)return false;
        double sign=Math.signum(phi);
        return Math.min(-sign*derivative(phi,-maxCurvature),-sign*derivative(phi,maxCurvature))>1e-6;
    }
}
