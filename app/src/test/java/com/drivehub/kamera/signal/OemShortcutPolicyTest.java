package com.drivehub.kamera.signal;

import com.drivehub.kamera.steering.VehicleMotionSnapshot;
import org.junit.Test;
import static com.drivehub.kamera.signal.OemShortcutPolicy.Action.*;
import static com.drivehub.kamera.signal.OemTakeoverController.State.*;
import static org.junit.Assert.*;

public class OemShortcutPolicyTest {
    private final OemShortcutPolicy policy = new OemShortcutPolicy();

    @Test public void onlyShortStarReleasesAndNoRepeatWithinHalfASecond() {
        assertFalse(policy.shortRelease(291, false, false, 0));
        assertFalse(policy.shortRelease(17, true, false, 1));
        assertFalse(policy.shortRelease(17, true, true, 250));
        assertFalse(policy.shortRelease(17, false, false, 310));
        assertTrue(policy.shortRelease(286, false, false, 400));
        assertFalse(policy.shortRelease(286, false, false, 899));
        assertTrue(policy.shortRelease(17, false, false, 900));
    }

    @Test public void launcherWaitsForVerifiedRecoveryThenOpensOnce() {
        assertTrue(policy.oemStarted(0));
        assertEquals(NONE, policy.poll(false, false, 0, 150));
        assertFalse(policy.oemStarted(200));
        assertEquals(OPEN, policy.poll(true, false, 15, 450));
        assertFalse(policy.oemStarted(500));
        assertEquals(NONE, policy.poll(true, false, 0, 600));
        assertTrue(policy.oemStarted(1100));
    }

    @Test public void starAndSystemUiLaunchAreOneToggleInEitherOrder() {
        policy.keyConfirmed(false, 0);
        assertFalse(policy.oemStarted(75));
        assertEquals(OPEN, policy.poll(true, false, 0, 150));
        policy.keyConfirmed(true, 550);
        assertEquals(CLOSE, policy.poll(true, false, 0, 700));
        assertFalse(policy.oemStarted(1100));

        assertTrue(policy.oemStarted(3000));
        assertEquals(NONE, policy.poll(true, true, 0, 3150));
        policy.keyConfirmed(true, 3000);
        assertEquals(CLOSE, policy.poll(true, false, 0, 3300));
        assertEquals(NONE, policy.poll(true, false, 0, 3400));
        assertFalse(policy.oemStarted(3500));
    }

    @Test public void invalidSpeedTimeoutOrHandoffCannotReopenLater() {
        for (float speed : new float[]{15.1f, Float.NaN, -1}) {
            policy.keyConfirmed(false, 0);
            assertEquals(NONE, policy.poll(true, false, speed, 150));
            assertFalse(policy.waiting());
        }
        policy.keyConfirmed(true, 500);
        assertEquals(CLOSE, policy.poll(true, false, 20, 650));
        policy.keyConfirmed(false, 2000);
        assertEquals(NONE, policy.poll(true, false, 0, 4000));
        policy.keyConfirmed(false, 5000);
        policy.reset();
        assertEquals(NONE, policy.poll(true, false, 0, 5150));
    }

    @Test public void onlyWhileExclusiveOrClosingAManualWindowWithFreshNonReverseGear() {
        VehicleMotionSnapshot parked = VehicleMotionSnapshot.value(0, 1, 0);
        OemTakeoverController.Snapshot ready = new OemTakeoverController.Snapshot(EXCLUSIVE, "ready", true);
        for (int gear : new int[]{0, 1, 2, 3, 4, 5}) {
            assertEquals(gear == 1 || gear == 3 || gear == 4, OemShortcutPolicy.allowed(ready,
                    false, false, VehicleMotionSnapshot.value(8, gear, 0), 100));
        }
        assertFalse(OemShortcutPolicy.allowed(ready, true, false, parked, 0));
        assertFalse(OemShortcutPolicy.allowed(ready, false, true, parked, 0));
        assertFalse(OemShortcutPolicy.allowed(ready, false, false, parked, 501));
        assertFalse(OemShortcutPolicy.allowed(ready, false, false, VehicleMotionSnapshot.EMPTY, 0));
        assertFalse(OemShortcutPolicy.allowed(null, false, false, parked, 0));
        for (OemTakeoverController.State state : OemTakeoverController.State.values()) {
            assertFalse(OemShortcutPolicy.allowed(new OemTakeoverController.Snapshot(state, "", false),
                    false, false, parked, 0));
            assertEquals(state == EXCLUSIVE, OemShortcutPolicy.allowed(
                    new OemTakeoverController.Snapshot(state, "closing_existing_oem", true),
                    false, false, parked, 0));
        }
    }
}
