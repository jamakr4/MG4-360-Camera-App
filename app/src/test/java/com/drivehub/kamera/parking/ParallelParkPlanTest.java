package com.drivehub.kamera.parking;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.drivehub.kamera.steering.VehicleGeometry;
import org.junit.Test;

public class ParallelParkPlanTest {
    private static final VehicleGeometry CAR = VehicleGeometry.MG4;

    @Test public void theCarEndsParallelInLineWithTheCarInFront() {
        ParallelParkPlan plan = ParallelParkPlan.build(true);
        double[] end = ParallelParkPlan.walk(plan.legs, Double.MAX_VALUE);
        assertEquals(0, end[2], 1e-9);
        assertEquals(CAR.widthMm + ParallelParkPlan.DEFAULT_GAP_MM, end[0], 1);
    }

    @Test public void theSpaceNeededIsAPlausibleParallelSpace() {
        double needed = ParallelParkPlan.build(true).spaceNeededMm;
        assertTrue("needed " + needed, needed > CAR.lengthMm + 600 && needed < CAR.lengthMm + 3000);
    }

    @Test public void leftIsTheMirrorOfRight() {
        ParallelParkPlan right = ParallelParkPlan.build(true), left = ParallelParkPlan.build(false);
        assertEquals(right.spaceNeededMm, left.spaceNeededMm, 1e-6);
        for (int i = 0; i < right.ghost.length; i += 2)
            assertEquals(right.ghost[i], -left.ghost[i ^ 2], 1e-6);
    }

    @Test public void aWiderStartGapNeedsMoreSpace() {
        assertTrue(ParallelParkPlan.build(true, 1200).spaceNeededMm > ParallelParkPlan.build(true, 500).spaceNeededMm);
    }

    @Test public void legsAreWalkedInOrder() {
        ParallelParkPlan plan = ParallelParkPlan.build(true);
        double first = plan.legs.get(0).lengthMm;
        assertEquals(plan.legs.get(0).lengthMm > 0 ? 0 : 1, plan.legAt(0));
        assertEquals(1, plan.legAt(first + 1));
        assertEquals(2, plan.legAt(plan.totalMm() - 1));
        assertEquals(-1, plan.legAt(plan.totalMm() + 1));
        assertEquals(plan.legs.get(1).lengthMm - 1, plan.leftInLeg(first + 1), 1e-6);
    }
}
