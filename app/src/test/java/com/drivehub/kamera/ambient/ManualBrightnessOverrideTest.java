package com.drivehub.kamera.ambient;

import static org.junit.Assert.*;
import org.junit.Test;

public class ManualBrightnessOverrideTest {
    private ManualBrightnessOverride active(double target) {
        ManualBrightnessOverride override = new ManualBrightnessOverride(false, false, Double.NaN, 0, 0);
        override.manual(target, 15, 1000);
        return override;
    }

    private void observe(ManualBrightnessOverride override, double target, int sources, long from, long through) {
        for (long now = from; now <= through; now += 250) override.observe(target, sources, now);
    }

    private ManualBrightnessOverride restart(ManualBrightnessOverride override) {
        return new ManualBrightnessOverride(override.active, override.offSeen, override.referenceTarget,
                override.sources, override.protectedUntil);
    }

    @Test public void unchangedSceneKeepsManualValueIndefinitely() {
        ManualBrightnessOverride override = active(.70);
        observe(override, .70, 15, 1000, 3601000);
        assertTrue(override.active);
        assertEquals(.70, override.referenceTarget, 0);
    }

    @Test public void graceEndsBeforeThreeSecondConfirmationStarts() {
        ManualBrightnessOverride override = active(.70);
        observe(override, .05, 15, 1000, 13750);
        assertTrue(override.active);
        assertEquals(2.75, override.changeSeconds(13750), 0);
        assertTrue(override.observe(.05, 15, 14000));
        assertFalse(override.active);
    }

    @Test public void tenPercentagePointsCanResumeInEitherDirection() {
        for (double target : new double[]{.60, .80}) {
            ManualBrightnessOverride override = active(.70);
            observe(override, target, 15, 11000, 14000);
            assertFalse(override.active);
        }
    }

    @Test public void smallAndBriefChangesDoNotResume() {
        ManualBrightnessOverride override = active(.70);
        observe(override, .61, 15, 11000, 20000);
        assertEquals(0, override.changeSeconds(20000), 0);
        observe(override, .05, 15, 20250, 23000);
        assertTrue(override.active);
        override.observe(.70, 15, 23250);
        assertEquals(0, override.changeSeconds(23250), 0);
        observe(override, .05, 15, 23500, 26250);
        assertTrue(override.active);
        override.observe(.05, 15, 26500);
        assertFalse(override.active);
    }

    @Test public void reversingDirectionRestartsConfirmation() {
        ManualBrightnessOverride override = active(.50);
        observe(override, .70, 15, 11000, 13000);
        observe(override, .30, 15, 13250, 16000);
        assertTrue(override.active);
        override.observe(.30, 15, 16250);
        assertFalse(override.active);
    }

    @Test public void anotherManualChangeUpdatesReferenceAndRestartsGrace() {
        ManualBrightnessOverride override = active(.70);
        observe(override, .05, 15, 11000, 13000);
        override.manual(.05, 15, 13000);
        assertEquals(.05, override.referenceTarget, 0);
        assertEquals(10, override.graceSeconds(13000), 0);
        observe(override, .70, 15, 13250, 25750);
        assertTrue(override.active);
        override.observe(.70, 15, 26000);
        assertFalse(override.active);
    }

    @Test public void losingAndRegainingSourcesOnlyReinitializesReference() {
        ManualBrightnessOverride override = active(.70);
        observe(override, .05, 15, 11000, 13000);
        assertTrue(override.observe(.25, 12, 13250)); // Both camera streams stopped.
        assertEquals(.25, override.referenceTarget, 0);
        observe(override, .25, 12, 13500, 20000);
        assertTrue(override.active);
        assertTrue(override.observe(.05, 15, 20250));
        observe(override, .05, 15, 20500, 25000);
        assertTrue(override.active);
    }

    @Test public void missingTargetInterruptsConfirmationEvenWithTheSameMask() {
        ManualBrightnessOverride override = active(.70);
        observe(override, .05, 15, 11000, 13000);
        override.observe(Double.NaN, 15, 13250);
        observe(override, .05, 15, 13500, 16250);
        assertTrue(override.active);
        override.observe(.05, 15, 16500);
        assertFalse(override.active);
    }

    @Test public void legacyPauseAndManualInputWithoutAnEstimateAdoptFirstValidTarget() {
        for (boolean legacy : new boolean[]{false, true}) {
            ManualBrightnessOverride override = new ManualBrightnessOverride(true, false, Double.NaN, 0, 0);
            if (!legacy) override.manual(Double.NaN, 0, 1000);
            override.observe(Double.NaN, 0, 2000);
            assertTrue(override.observe(.70, 12, 3000));
            observe(override, .70, 12, 3250, 20000);
            assertEquals(.70, override.referenceTarget, 0);
            assertTrue(override.active);
        }
    }

    @Test public void restartPreservesGraceButRestartsPendingConfirmation() {
        ManualBrightnessOverride override = restart(active(.70));
        assertEquals(10, override.graceSeconds(1000), 0);
        observe(override, .05, 15, 11000, 13000);
        override = restart(override);
        assertEquals(.70, override.referenceTarget, 0);
        assertEquals(15, override.sources);
        assertEquals(0, override.changeSeconds(13250), 0);
        observe(override, .05, 15, 13250, 16000);
        assertTrue(override.active);
        override.observe(.05, 15, 16250);
        assertFalse(override.active);
    }

    @Test public void workerGapRequiresFreshContinuousConfirmation() {
        ManualBrightnessOverride override = active(.70);
        observe(override, .05, 15, 11000, 13000);
        override.observe(.05, 15, 20000);
        assertTrue(override.active);
        observe(override, .05, 15, 20250, 22750);
        assertTrue(override.active);
        override.observe(.05, 15, 23000);
        assertFalse(override.active);
    }

    @Test public void confirmedIgnitionCycleClearsAcrossServiceRestart() {
        ManualBrightnessOverride override = restart(active(.70));
        override.ignition(0);
        override.ignition(4);
        assertTrue(override.active);
        assertTrue(override.ignition(2));
        override = restart(override);
        override.ignition(0);
        assertTrue(override.active);
        assertTrue(override.ignition(4));
        assertFalse(override.active);
        assertFalse(override.offSeen);
    }

    @Test public void restoringInactiveStateAfterBootNeverReactivatesOldReference() {
        ManualBrightnessOverride override = new ManualBrightnessOverride(false, true, .70, 15, 999999);
        observe(override, .05, 15, 1000, 15000);
        assertFalse(override.active);
        assertFalse(override.offSeen);
    }
}
