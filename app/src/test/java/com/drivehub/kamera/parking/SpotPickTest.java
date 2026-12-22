package com.drivehub.kamera.parking;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The side-camera spot gesture, the target's confidence and the wheel-pad shortcut. */
public class SpotPickTest {
    private static void assertHeading(double expected, double actual) {
        assertEquals(0, Math.IEEEremainder(actual - expected, 2 * Math.PI), Math.toRadians(1));
    }

    private static void assertCentre(SpotGesture s, double x, double y) {
        double[] c = GuideTarget.centre(s.pose);
        assertEquals(x, c[0], 1);
        assertEquals(y, c[1], 1);
    }

    @Test public void aStrokeAlongTheCarIsAParallelSpaceFacingTheCarsWay() {
        for (boolean forward : new boolean[] { true, false }) {
            SpotGesture s = forward ? SpotGesture.read(-1000, 2500, 1500, 2600, true)
                    : SpotGesture.read(1500, 2600, -1000, 2500, true);
            assertNotNull(s);
            assertEquals(GuideTarget.Manoeuvre.PARALLEL, s.proposed);
            assertHeading(Math.atan2(100, 2500), s.pose[2]);
            assertCentre(s, 250, 2550);
        }
    }

    @Test public void aStrokeAcrossIsABayEndingNoseToTheAisleWhicheverWayItWasDrawn() {
        SpotGesture in = SpotGesture.read(0, -2000, 200, -5000, false), out = SpotGesture.read(200, -5000, 0, -2000, false);
        for (SpotGesture s : new SpotGesture[] { in, out }) {
            assertNotNull(s);
            assertEquals(GuideTarget.Manoeuvre.PERPENDICULAR, s.proposed);
            // Right side: the front points left, back to the car's side, as a tap places it.
            assertHeading(Math.atan2(3000, -200), s.pose[2]);
            assertEquals(SpotGesture.canonical(GuideTarget.Manoeuvre.PERPENDICULAR, false), s.pose[2], Math.toRadians(5));
            assertCentre(s, 100, -3500);
        }
    }

    @Test public void aSlantedStrokeIsAnAngledSpace() {
        double a = Math.toRadians(50);
        SpotGesture s = SpotGesture.read(0, 2000, 2000 * Math.cos(a), 2000 + 2000 * Math.sin(a), true);
        assertNotNull(s);
        assertEquals(GuideTarget.Manoeuvre.ANGLED, s.proposed);
        // Picking the proposal again changes nothing, whichever way the space leans.
        assertHeading(s.pose[2], s.with(GuideTarget.Manoeuvre.ANGLED).pose[2]);
        assertHeading(Math.atan2(-Math.sin(a), -Math.cos(a)), s.pose[2]);
    }

    @Test public void nearABoundaryNothingIsProposed() {
        for (double deg : new double[] { 28, 70 }) {
            double a = Math.toRadians(deg);
            SpotGesture s = SpotGesture.read(0, 2000, 2000 * Math.cos(a), 2000 + 2000 * Math.sin(a), true);
            assertNotNull(s);
            assertNull("at " + deg + "°", s.proposed);
        }
    }

    @Test public void aStrokeOnTheOtherSideOrOutOfReachIsRefused() {
        assertNull(SpotGesture.read(-1000, -2500, 1500, -2600, true));
        assertNull(SpotGesture.read(-1000, 2500, 1500, 2600, false));
        assertNull(SpotGesture.read(-1000, 9000, 1500, 9000, true));
    }

    @Test public void aTapGivesAPlaceButLeavesTheManoeuvreToTheDriver() {
        SpotGesture s = SpotGesture.read(500, 3000, 600, 3100, true);
        assertNotNull(s);
        assertNull(s.proposed);
        assertFalse(s.axis);
        SpotGesture bay = s.with(GuideTarget.Manoeuvre.PERPENDICULAR);
        assertEquals(GuideTarget.Manoeuvre.PERPENDICULAR, bay.proposed);
        assertHeading(SpotGesture.canonical(GuideTarget.Manoeuvre.PERPENDICULAR, true), bay.pose[2]);
        assertCentre(bay, 550, 3050);
    }

    @Test public void theDriversChoiceKeepsTheDrawnAxisOnlyWhenItFits() {
        double a = Math.toRadians(28);
        SpotGesture s = SpotGesture.read(0, 2000, 2000 * Math.cos(a), 2000 + 2000 * Math.sin(a), true);
        double drawn = s.pose[2];
        // Drawn nose to the aisle, backwards; as a parallel space it keeps the axis and faces forward.
        assertHeading(Math.atan2(-Math.sin(a), -Math.cos(a)), drawn);
        assertHeading(a, s.with(GuideTarget.Manoeuvre.PARALLEL).pose[2]);
        assertHeading(SpotGesture.canonical(GuideTarget.Manoeuvre.PERPENDICULAR, true),
                s.with(GuideTarget.Manoeuvre.PERPENDICULAR).pose[2]);
        assertHeading(Math.PI, s.with(GuideTarget.Manoeuvre.U_TURN).pose[2]);
        assertHeading(drawn, s.with(GuideTarget.Manoeuvre.ANGLED).pose[2]);
        double[] c = GuideTarget.centre(s.pose);
        assertCentre(s.with(GuideTarget.Manoeuvre.U_TURN), c[0], c[1]);
        assertCentre(s.rotated(Math.toRadians(5)), c[0], c[1]);
        assertHeading(drawn + Math.toRadians(5), s.rotated(Math.toRadians(5)).pose[2]);
    }

    @Test public void confidenceStartsHeldAndIsLostAfterTenMetresOfDeadReckoning() {
        TargetConfidence c = new TargetConfidence();
        assertEquals(TargetConfidence.START_MM, c.mm(), 0);
        for (int i = 0; i <= 100; i++)
            c.move(new double[] { i * 100, 0, 0 }, 3, true, 250);
        assertEquals(TargetConfidence.START_MM + 10_000 * TargetConfidence.PER_MM, c.mm(), 1);
        assertTrue(c.lost());
        // Back only once a sighting brings it well under the limit, not at the first dip.
        c.fix(600);
        assertTrue(c.lost());
        c.fix(TargetConfidence.ANCHOR_MM);
        assertFalse(c.lost());
        c.reset();
        assertEquals(TargetConfidence.START_MM, c.mm(), 0);
        assertFalse(c.lost());
    }

    @Test public void turningCountsAsWellAsDistance() {
        TargetConfidence c = new TargetConfidence();
        c.move(new double[] { 0, 0, 0 }, 3, true, 0);
        c.move(new double[] { 0, 0, Math.toRadians(10) }, 3, true, 250);
        assertEquals(TargetConfidence.START_MM + 10 * TargetConfidence.PER_DEG_MM, c.mm(), 1);
    }

    @Test public void anUnreadOrUncheckedSpeedLosesTheTargetWhileTheCarMayCreep() {
        TargetConfidence none = new TargetConfidence(), creep = new TargetConfidence(), checked = new TargetConfidence();
        double[] still = { 0, 0, 0 };
        for (int i = 0; i < 40; i++) {
            none.move(still, Float.NaN, true, 250);
            creep.move(still, 0, false, 250);
            checked.move(still, 0, true, 250);
        }
        assertTrue(none.lost());
        assertEquals(TargetConfidence.START_MM + 10 * TargetConfidence.CREEP_MM_PER_S, creep.mm(), 1);
        assertTrue(creep.lost());
        assertEquals(TargetConfidence.START_MM, checked.mm(), 0);
        assertFalse(checked.lost());
    }

    @Test public void theWheelPadActsOncePerPressAndOnlyOnLeftOrRight() {
        WheelPad pad = new WheelPad();
        assertEquals(-1, pad.accept(WheelPad.LEFT, 1000));
        assertEquals(0, pad.accept(WheelPad.LEFT, 1100)); // the release of the same press
        assertEquals(0, pad.accept(WheelPad.LEFT, 1700)); // held: repeats keep it quiet
        assertEquals(-1, pad.accept(WheelPad.LEFT, 1700 + WheelPad.QUIET_MS));
        assertEquals(1, pad.accept(WheelPad.RIGHT, 2500));
        for (int code : new int[] { -1, 6, 7, 8, 5, 87, 88 })
            assertEquals(0, pad.accept(code, 10_000));
    }
}
