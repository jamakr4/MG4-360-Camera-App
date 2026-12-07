package com.drivehub.kamera.tow;

/** Pure state machine: a missed motion interval needs an explicit aligned reset. */
public final class TrailerEstimate {
    public static final long MAX_GAP_MS=500;
    public static final class Frame {
        public final boolean active,valid,warning,resetRequired,inputsReady,resetAvailable;
        public final double phi;
        public final long atMs;
        private final double[] xy;
        Frame(boolean active,boolean valid,boolean warning,boolean resetRequired,boolean inputsReady,boolean resetAvailable,double phi,double[] xy,long atMs) {
            this.active=active;this.valid=valid;this.warning=warning;this.resetRequired=resetRequired;
            this.phi=phi;this.xy=xy;this.atMs=atMs;this.inputsReady=inputsReady;this.resetAvailable=resetAvailable;
        }
        public boolean fresh(long now){return now>=atMs&&now-atMs<=MAX_GAP_MS;}
        public double[] path(){return xy.clone();}
    }
    public static final Frame EMPTY=new Frame(false,false,false,true,false,false,0,new double[0],0);
    private TrailerModel model;
    private final double maxCurvature;
    private double phi,previousSpeed,previousK;
    private long previousMs=-1;
    private boolean aligned,previousSteering,inputReady;
    private double speed;
    public TrailerEstimate(TrailerModel model,double maxCurvature){this.model=model;this.maxCurvature=maxCurvature;}
    public void dimensions(TrailerModel next){model=next;invalidate();}
    public void invalidate(){aligned=false;previousMs=-1;}
    /** Deterministic offline stepping. Uses the identical model without inventing sensor timestamps. */
    public Frame simulateDistance(boolean active,boolean steeringValid,double curvature,int direction,double distanceM,long now) {
        inputReady=steeringValid;speed=0;
        if(!active)invalidate();
        if(aligned&&steeringValid)phi=model.advance(phi,distanceM,curvature);
        boolean valid=active&&aligned&&steeringValid;
        return frame(active,valid,valid&&direction<0&&model.unrecoverable(phi,maxCurvature),now,curvature,direction);
    }
    public boolean reset(boolean active,boolean speedValid,double speed,boolean steeringValid,double k,long now) {
        // Reset means physically aligned NOW; unavailable inputs cannot establish a new origin.
        if(!active||!speedValid||!steeringValid||!Double.isFinite(speed)||!Double.isFinite(k)||Math.abs(speed)>.05)return false;
        phi=0;aligned=true;previousMs=now;previousSpeed=speed;previousK=k;previousSteering=true;return true;
    }
    public Frame update(boolean active,boolean speedValid,double speed,boolean steeringValid,double k,int direction,long now) {
        speedValid=speedValid&&Double.isFinite(speed);steeringValid=steeringValid&&Double.isFinite(k);
        inputReady=speedValid&&steeringValid;this.speed=speed;
        if(!active||!speedValid){invalidate();return frame(active,false,false,now,k,direction);}
        if(previousMs>=0) {
            long dt=now-previousMs;
            if(dt<0||dt>MAX_GAP_MS)invalidate();
            else if(aligned&&(Math.abs(previousSpeed)>1e-5||Math.abs(speed)>1e-5)) {
                if(!previousSteering||!steeringValid)invalidate();
                else phi=model.advance(phi,(previousSpeed+speed)*.5*dt/1000,(previousK+k)*.5);
            }
        }
        previousMs=now;previousSpeed=speed;previousK=k;previousSteering=steeringValid;
        boolean valid=aligned&&steeringValid;
        return frame(active,valid,valid&&speed<-.01&&model.unrecoverable(phi,maxCurvature),now,k,direction);
    }
    private Frame frame(boolean active,boolean valid,boolean warning,long now,double k,int direction) {
        return new Frame(active,valid,warning,!aligned,inputReady,active&&inputReady&&Math.abs(speed)<=.05,phi,valid?model.predict(phi,k,direction):new double[0],now);
    }
}
