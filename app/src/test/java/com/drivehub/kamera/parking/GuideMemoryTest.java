package com.drivehub.kamera.parking;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.drivehub.kamera.birdseye.BirdseyeCalibration;
import com.drivehub.kamera.birdseye.BirdseyeSynthetic;
import com.drivehub.kamera.birdseye.RivelaScene;
import com.drivehub.kamera.rivela.GroundProjector;
import com.drivehub.kamera.rivela.PdcBars;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/** Owner, 2026-12-26: R, N then D keeps the manoeuvre, and its green path shows on the front and rear cameras. */
public class GuideMemoryTest {
    private static final double[] STILL = { 0, 0, 0 };

    @Test public void inNeutralTheCarRollsTheWayOfTheLastGear() {
        boolean b = GuidedParkingView.backwards(false, 2, true);
        assertTrue(b);
        b = GuidedParkingView.backwards(b, 3, false);
        assertTrue("N after R still rolls back", b);
        assertTrue("an unread gear changes nothing", GuidedParkingView.backwards(b, 0, false));
        b = GuidedParkingView.backwards(b, 4, false);
        assertFalse(b);
        assertFalse("N after D still rolls ahead", GuidedParkingView.backwards(b, 3, false));
    }

    @Test public void changingGearIsNotTheEndOfTheManoeuvre() {
        assertFalse(GuidedParkingView.finished(2, 3, 0));
        assertFalse(GuidedParkingView.finished(3, 4, 0));
        assertFalse(GuidedParkingView.finished(4, 2, 0));
    }

    @Test public void theHeldSpaceComesBackAsTheDriverLeftIt() {
        double[] pose = GuideTarget.fromTap(GuideTarget.Manoeuvre.ANGLED, -2000, -3000);
        SpotGesture s = SpotGesture.held(pose, GuideTarget.Manoeuvre.ANGLED, false);
        assertSame(pose, s.pose);
        assertEquals(GuideTarget.Manoeuvre.ANGLED, s.proposed);
        assertSame(s, s.with(GuideTarget.Manoeuvre.ANGLED));
    }

    @Test public void theReversePathShowsOnTheRearCameraAndTheForwardOneOnTheFront() {
        RivelaScene scene = scene();
        GuidedParkingView.Result back = result(-4000, 1500, Math.toRadians(-20)), ahead = result(5000, 500, 0);
        assertEquals(-1, back.instruction.gear);
        assertEquals(1, ahead.instruction.gear);
        assertTrue(seen(scene, 3, back) > 0);
        assertEquals(0, seen(scene, 2, back));
        assertTrue(seen(scene, 2, ahead) > 0);
        assertEquals(0, seen(scene, 3, ahead));
    }

    @Test public void nothingIsDrawnUnderTheCarNorForALostTarget() {
        GuidedParkingView.Result r = result(-4000, 1500, Math.toRadians(-20));
        List<PdcBars.Bar> lines = GuidedParkingView.groundLines(r, STILL, 0, 0);
        assertFalse(lines.isEmpty());
        for (PdcBars.Bar line : lines)
            for (int i = 0; i < line.xy.length; i += 2)
                assertTrue(Math.abs(line.xy[i]) > GuidePlanner.CAR.widthMm / 2
                        || Math.abs(line.xy[i + 1]) > GuidePlanner.CAR.lengthMm / 2);
        r.lost = true;
        assertTrue(GuidedParkingView.groundLines(r, STILL, 0, 0).isEmpty());
    }

    /** Between two plans the lines stay on the ground: 500 mm further back, they come 500 mm nearer. */
    @Test public void theLinesFollowTheGroundBetweenPlans() {
        GuidedParkingView.Result r = result(-8000, 0, 0);
        PdcBars.Bar then = path(GuidedParkingView.groundLines(r, STILL, 10, 20)),
                now = path(GuidedParkingView.groundLines(r, new double[] { 0, -500, 0 }, 10, 20));
        int a = then.xy.length, b = now.xy.length;
        assertEquals(then.xy[a - 1] - 500, now.xy[b - 1], 1);
        assertEquals(then.xy[a - 2], now.xy[b - 2], 1);
    }

    /** The synthetic cameras, the front and rear ones tilted 35 degrees down from level as on a car. */
    private static RivelaScene scene() {
        ByteBuffer b = ByteBuffer.wrap(BirdseyeSynthetic.calibrationBytes()).order(ByteOrder.LITTLE_ENDIAN);
        for (int camera = 2; camera < 4; camera++) {
            double side = camera == 2 ? -1 : 1, tilt = side * Math.toRadians(125), c = Math.cos(tilt), s = Math.sin(tilt);
            double y = side * 2100, z = 900;
            b.position((1 + camera * 16 + 10) * 8);
            b.putDouble(tilt).putDouble(0).putDouble(0).putDouble(0).putDouble(-(c * y - s * z)).putDouble(-(s * y + c * z));
        }
        return new RivelaScene(BirdseyeCalibration.parse(b.array()));
    }

    private static PdcBars.Bar path(List<PdcBars.Bar> lines) {
        for (PdcBars.Bar line : lines)
            if (line.color == GuidedParkingView.PATH_COLOUR)
                return line;
        throw new AssertionError("no path");
    }

    /** How many pieces of the green path that camera sees. */
    private static int seen(RivelaScene scene, int camera, GuidedParkingView.Result r) {
        int n = 0;
        for (PdcBars.Bar line : GuidedParkingView.groundLines(r, STILL, scene.car.centerX, scene.car.centerY))
            if (line.color == GuidedParkingView.PATH_COLOUR)
                n += GroundProjector.band(scene.camera(camera), line.xy, line.widthMm).size();
        return n;
    }

    /** What a worker cycle publishes for a target at that rear-axle pose, nothing around. */
    private static GuidedParkingView.Result result(double x, double y, double heading) {
        GuidePlanner.Plan plan = GuidePlanner.plan(x, y, heading, new ArrayList<>());
        GuidedParkingView.Result r = new GuidedParkingView.Result();
        r.hasTarget = r.fits = true;
        r.clear = plan.clear;
        r.instruction = plan.instruction();
        r.corners = new double[4][];
        double[][] corners = GuideTarget.corners(new double[] { x, y, heading });
        for (int i = 0; i < 4; i++)
            r.corners[i] = GuidePlanner.toCar(corners[i][0], corners[i][1]);
        for (double[] wheel : GuidedParkingView.WHEELS) {
            List<double[]> trace = new ArrayList<>();
            for (double[] p : plan.poses)
                trace.add(GuidedParkingView.wheelPoint(p, wheel[0], wheel[1]));
            r.wheels.add(trace);
        }
        for (double[] p : plan.poses) {
            r.axle.add(GuidePlanner.toCar(p[0], p[1]));
            r.dirs.add(new double[] { p[3] });
        }
        return r;
    }
}
