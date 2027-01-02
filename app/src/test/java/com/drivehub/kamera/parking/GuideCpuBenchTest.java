package com.drivehub.kamera.parking;

import static org.junit.Assert.assertTrue;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.Test;

/**
 * CPU cost of each guide stage on this JVM, printed for the record and capped so a change that
 * multiplies the cost fails here before it reaches the car. Car figures come from the Dev log
 * ("Guide cpu=..."), measured on the head unit itself; these are the desk reference.
 */
public class GuideCpuBenchTest {
    @Test public void everyStageStaysCheap() {
        // A projector as dear as BirdseyeCalibration.project: rotation, atan2, polynomial, pow.
        GroundGrid.Projector projector = (camera, x, y) -> {
            double qx = 0.9 * x + 0.1 * y + camera * 400, qy = -0.1 * x + 0.9 * y - camera * 300, qz = 900 + camera;
            double radial = Math.hypot(qx, qy), theta = Math.atan2(radial, qz);
            double r = theta * (1 + 0.01 * theta * theta + 0.001 * Math.pow(theta, 4));
            double u = 360 + 120 * qx / radial * r, v = 240 + 120 * qy / radial * r;
            return new double[] { u, v, Math.pow(Math.cos(theta), 4) * (theta < 1.5 ? 1 : 0) };
        };
        GroundGrid grid = null;
        long lut = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            long t = System.nanoTime();
            grid = new GroundGrid(projector);
            lut = Math.min(lut, System.nanoTime() - t);
        }
        ByteBuffer frame = ByteBuffer.allocateDirect(720 * 480 * 2);
        Random random = new Random(1);
        for (int i = 0; i < frame.capacity(); i++)
            frame.put(i, (byte) random.nextInt(256));
        short[] luma = GroundGrid.empty();
        long sample = best(30, () -> {
        });
        GroundGrid g = grid;
        sample = best(30, () -> {
            for (int c = 0; c < 4; c++)
                g.sample(c, frame, luma);
        });
        short[] kerbLuma = GroundGrid.empty();
        for (int i = 0; i < GroundGrid.CELLS; i++)
            kerbLuma[i] = (short) (GroundGrid.centreX(i) > 3200 ? 190 : 70);
        GroundGrid flat = GuidedParkingTest.flatGrid();
        long kerb = best(30, () -> KerbFinder.find(flat, kerbLuma, 2500, 0, 1500, 90, 15));
        long stereo = best(10, () -> {
            RaisedObstacleFinder f = new RaisedObstacleFinder(flat);
            f.add(GuidedParkingTest.ground(3, new double[] { 0, 0, 0 }, new double[] { 600, 4800 }), new double[] { 0, 0, 0 });
            f.add(GuidedParkingTest.ground(3, new double[] { 0, 300, 0 }, new double[] { 600, 4800 }), new double[] { 0, 300, 0 });
        });
        long groundSynth = best(10, () -> {
            GuidedParkingTest.ground(3, new double[] { 0, 0, 0 }, new double[] { 600, 4800 });
            GuidedParkingTest.ground(3, new double[] { 0, 300, 0 }, new double[] { 600, 4800 });
        });
        stereo = Math.max(0, stereo - groundSynth);
        List<double[]> obstacles = new ArrayList<>();
        for (int i = 0; i < 400; i++)
            obstacles.add(new double[] { 2000 + random.nextDouble() * 3000, -6000 + random.nextDouble() * 12000 });
        long plan = best(30, () -> GuidePlanner.plan(-6000, -2700, 0, obstacles));
        List<double[]> tight = new ArrayList<>();
        for (double y = -3400; y <= -800; y += 150)
            tight.add(new double[] { 1900, y });
        for (double y = 4200; y <= 6000; y += 150)
            tight.add(new double[] { 1900, y });
        double[] tap = GuidePlanner.toPlan(1982, 3900);
        double[] target = GuideTarget.fromTap(GuideTarget.Manoeuvre.PARALLEL, tap[0], tap[1]);
        long reprises = best(10, () -> GuidePlanner.plan(target[0], target[1], target[2], tight));
        List<double[]> wall = new ArrayList<>(obstacles);
        for (double y = -6000; y <= 6000; y += 100)
            wall.add(GuidePlanner.toCar(-1500, y));
        long blocked = best(5, () -> GuidePlanner.plan(-6000, 0, 0, wall));
        System.out.printf(java.util.Locale.US,
                "guide cpu (desk JVM, ms): lut=%.2f sample4=%.3f kerb=%.3f stereo=%.3f plan400=%.3f reprises=%.3f blocked=%.3f%n",
                lut / 1e6, sample / 1e6, kerb / 1e6, stereo / 1e6, plan / 1e6, reprises / 1e6, blocked / 1e6);
        // Desk caps, roughly 10x below the car's budget once scaled for an A35 core.
        assertTrue(lut < 400_000_000L);
        assertTrue(sample < 2_000_000L);
        assertTrue(kerb < 5_000_000L);
        assertTrue(stereo < 20_000_000L);
        // A new plan is made when the driver leaves the old one, not at each cycle, on its own thread.
        assertTrue(plan < 40_000_000L);
        assertTrue(reprises < 60_000_000L);
        assertTrue(blocked < 100_000_000L);
    }

    private static long best(int runs, Runnable work) {
        long best = Long.MAX_VALUE;
        for (int i = 0; i < runs; i++) {
            long t = System.nanoTime();
            work.run();
            best = Math.min(best, System.nanoTime() - t);
        }
        return best;
    }
}
