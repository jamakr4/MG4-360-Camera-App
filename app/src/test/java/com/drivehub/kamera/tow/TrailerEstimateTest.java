package com.drivehub.kamera.tow;

import org.junit.Test;
import static org.junit.Assert.*;

public class TrailerEstimateTest {
    private final TrailerEstimate estimate=new TrailerEstimate(new TrailerModel(.09,2.15),.23950016);
    private TrailerEstimate.Frame update(double speed,double k,long time){return estimate.update(true,true,speed,true,k,-1,time);}
    @Test public void startsInvalidAndOnlyAlignedStationaryResetMakesItValid() {
        assertFalse(update(0,0,1000).valid);
        assertFalse(estimate.reset(true,true,-1,true,0,1000));
        assertFalse(estimate.reset(true,false,0,true,0,1000));
        assertTrue(estimate.reset(true,true,0,true,0,1000));
        assertTrue(update(0,.1,1100).valid);assertEquals(0,update(0,.1,1200).phi,0);
    }
    @Test public void missedIntervalsNeverIntegrateTheLatestSpeedOverTheGap() {
        estimate.reset(true,true,0,true,.2,1000);update(-1,.2,1100);
        TrailerEstimate.Frame gap=update(-1,.2,2000);
        assertFalse(gap.valid);assertTrue(gap.resetRequired);assertEquals(0,gap.path().length);
        assertFalse(update(0,.2,2100).valid);
        assertTrue(estimate.reset(true,true,0,true,.2,2100));assertEquals(0,update(0,.2,2200).phi,0);
    }
    @Test public void directionChangePreservesAngleAndForwardMotionReducesStraightReverseDrift() {
        estimate.reset(true,true,0,true,.2,1000);
        for(int i=1;i<=20;i++)update(-1,.2,1000+i*100);
        double phi=update(0,0,3100).phi;assertTrue(phi>0);
        assertEquals(phi,update(0,0,3200).phi,0);
        assertTrue(update(1,0,3300).phi<phi);
    }
    @Test public void stoppedMissingSteeringHoldsAngleButMovementInvalidatesIt() {
        estimate.reset(true,true,0,true,0,1000);
        TrailerEstimate.Frame f=estimate.update(true,true,0,false,Double.NaN,-1,1100);
        assertFalse(f.valid);assertFalse(f.resetRequired);
        assertTrue(update(0,0,1200).valid);
        assertFalse(estimate.update(true,true,-1,false,0,-1,1300).valid);
        assertTrue(update(0,0,1400).resetRequired);
    }
    @Test public void speedLossAndModeOffAndDimensionChangesNeedNewReset() {
        estimate.reset(true,true,0,true,0,1000);
        assertFalse(estimate.update(true,false,0,true,0,-1,1100).valid);
        estimate.reset(true,true,0,true,0,1200);
        estimate.update(false,true,0,true,0,-1,1300);assertFalse(update(0,0,1400).valid);
        estimate.reset(true,true,0,true,0,1500);estimate.dimensions(new TrailerModel(.12,3));
        assertFalse(update(0,0,1600).valid);
    }
    @Test public void nonFiniteSpeedCannotEstablishAlignment(){assertFalse(estimate.reset(true,true,Double.NaN,true,0,1000));}
    @Test public void snapshotsDoNotExposeMutablePathAndExpire() {
        estimate.reset(true,true,0,true,0,1000);TrailerEstimate.Frame f=update(0,0,1100);
        double[] p=f.path();p[0]=100;assertEquals(0,f.path()[0],0);
        assertTrue(f.fresh(1600));assertFalse(f.fresh(1601));
    }
}
