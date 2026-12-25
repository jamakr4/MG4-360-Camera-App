package com.drivehub.kamera.tow;

import org.junit.Test;
import static org.junit.Assert.*;

public class TrailerModelTest {
    private final TrailerModel model=new TrailerModel(.09,2.15);
    @Test public void dimensionsUseCorrectOverhangAndAxleCentre() {
        assertEquals(.831,model.a,1e-12);assertEquals(2.15,model.b,0);
        double[] xy=model.predict(0,0,-1);
        assertEquals(0,xy[0],0);assertEquals(2981,xy[1],1e-9);
        assertEquals(0,xy[xy.length-2],0);assertEquals(6981,xy[xy.length-1],1e-9);
    }
    @Test public void straightAlignedRemainsAlignedAndStationarySteeringDoesNotChangeAngle() {
        assertEquals(0,model.advance(0,-8,0),0);assertEquals(.2,model.advance(.2,0,.2),1e-12);
    }
    @Test public void straightTravelHasIndependentAnalyticSolution() {
        for(double distance:new double[]{-2,2}) {
            double expected=2*Math.atan(Math.tan(.15)*Math.exp(-distance/model.b));
            assertEquals(expected,model.advance(.3,distance,0),1e-10);
        }
    }
    @Test public void turnsAreSymmetricAndReverseUndoesForwardTravel() {
        for(double distance:new double[]{-3,3}) {
            double angle=model.advance(.1,distance,.18);
            assertEquals(-angle,model.advance(-.1,distance,-.18),1e-12);
            assertEquals(.1,model.advance(angle,-distance,.18),1e-9);
        }
        double[] right=model.predict(.2,.15,-1),left=model.predict(-.2,-.15,-1);
        assertEquals(right.length,left.length);
        for(int i=0;i<right.length;i+=2){assertEquals(-right[i],left[i],1e-8);assertEquals(right[i+1],left[i+1],1e-8);}
    }
    @Test public void predictedAxleMatchesIndependentVelocityIntegration() {
        // Integrate axle position and absolute trailer yaw directly, independently of predict().
        double phi=.1,k=.05,x=-model.b*Math.sin(phi),y=model.a+model.b*Math.cos(phi),theta=0,trailerYaw=phi;
        double dt=4./200000,v=-1,omega=v*k;
        for(int i=0;i<200000;i++) {
            double relative=trailerYaw-theta;
            double trailerSpeed=v*Math.cos(relative)-model.a*omega*Math.sin(relative);
            x+=dt*trailerSpeed*Math.sin(trailerYaw);y-=dt*trailerSpeed*Math.cos(trailerYaw);
            trailerYaw+=dt*(-v*Math.sin(relative)-model.a*omega*Math.cos(relative))/model.b;
            theta+=dt*omega;
        }
        double[] prediction=model.predict(phi,k,-1);
        assertEquals(x*1000,prediction[prediction.length-2],.1);
        assertEquals(y*1000,prediction[prediction.length-1],.1);
    }
    @Test public void predictionMovesTrailerInitiallyAlongItsOwnAxis() {
        double[] path=model.predict(.2,.17,-1);
        double dx=path[2]-path[0],dy=path[3]-path[1];
        assertEquals(-Math.tan(.2),dx/dy,.01);
    }
    @Test public void warningUsesGeometryAndBestCountersteerRatherThanCurrentSteering() {
        double max=.23950016;
        assertFalse(model.unrecoverable(Math.toRadians(40),max));
        assertTrue(model.unrecoverable(Math.toRadians(43),max));
        assertTrue(model.unrecoverable(Math.toRadians(-43),max));
        assertFalse(model.unrecoverable(0,max));
        assertNotEquals(model.unrecoverable(.8,max),new TrailerModel(.09,4).unrecoverable(.8,max));
    }
    @Test(expected=IllegalArgumentException.class) public void rejectsZeroDrawbar(){new TrailerModel(.09,0);}
}
