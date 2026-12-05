package com.drivehub.kamera.parking;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.drivehub.kamera.steering.VehicleGeometry;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public class ParkingSceneTest {
    private static final double REAR = VehicleGeometry.MG4.lengthMm / 2, HALF_W = VehicleGeometry.MG4.widthMm / 2;

    private static List<double[]> point(double x, double y) {
        return Collections.singletonList(new double[] { x, y });
    }

    @Test public void straightBackTouchesAWallAtItsDistance() {
        assertEquals(800, ParkingScene.contactMm(0, point(0, REAR + 800), 3000), ParkingScene.STEP_MM);
    }

    @Test public void straightBackPassesAPostBesideTheCar() {
        assertTrue(Double.isNaN(ParkingScene.contactMm(0, point(HALF_W + 150, REAR + 500), 3000)));
    }

    @Test public void steeringRightBringsThePostBehindTheRightCornerIntoContact() {
        // Wheels to the right: reversing swings the rear to the right, onto a post 150 mm outside the body line.
        assertTrue(ParkingScene.contactMm(1 / 6000.0, point(HALF_W + 150, REAR + 500), 3000) < 1500);
        // Wheels left: the rear swings away; within 1.5 m nothing touches (further on, the right flank would).
        assertTrue(Double.isNaN(ParkingScene.contactMm(-1 / 6000.0, point(HALF_W + 150, REAR + 500), 1500)));
    }

    @Test public void theFrontCornerSwingingOutIsAContactToo() {
        // Wheels to the right in reverse: the front swings left; a car parked close on the left is hit by the nose.
        double frontY = -VehicleGeometry.MG4.lengthMm / 2 + 200;
        assertTrue(ParkingScene.contactMm(1 / 5000.0, point(-HALF_W - 50, frontY), 3000) < 3000);
        assertTrue(Double.isNaN(ParkingScene.contactMm(0, point(-HALF_W - 50, frontY), 3000)));
    }

    @Test public void aRememberedObstacleStaysWhereItWasWhileTheCarReverses() {
        ParkingScene scene = new ParkingScene();
        scene.sense(point(HALF_W + 300, REAR + 400));
        long t = 1000;
        scene.move(t, 0, 0);
        for (int i = 0; i < 20; i++)
            scene.move(t += 100, 3.6f, 0); // 1 m/s straight back for 2 s
        double[] seen = scene.remembered().get(0);
        assertEquals(2000, scene.travelledMm(), 1);
        assertEquals(HALF_W + 300, seen[0], 1);
        assertEquals(REAR + 400 - 2000, seen[1], 1);
    }

    @Test public void nearDuplicatePointsAreKeptOnce() {
        ParkingScene scene = new ParkingScene();
        scene.sense(point(0, 2600));
        scene.sense(point(10, 2610));
        assertEquals(1, scene.remembered().size());
    }

    @Test public void aPlanStaysOnTheGroundWhileTheCarReverses() {
        ParkingScene scene = new ParkingScene();
        ParallelParkPlan plan = ParallelParkPlan.build(true);
        scene.startPlan(plan);
        double[] before = scene.planGhost();
        long t = 1000;
        scene.move(t, 0, 0);
        for (int i = 0; i < 10; i++)
            scene.move(t += 100, 3.6f, 0); // 1 m straight back
        double[] after = scene.planGhost();
        assertEquals(1000, scene.planTravelledMm(), 1);
        for (int i = 0; i < before.length; i += 2) {
            assertEquals(before[i], after[i], 1);
            assertEquals(before[i + 1] - 1000, after[i + 1], 1);
        }
    }
}
