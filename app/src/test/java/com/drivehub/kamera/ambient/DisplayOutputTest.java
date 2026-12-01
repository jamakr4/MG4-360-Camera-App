package com.drivehub.kamera.ambient;

import static org.junit.Assert.*;
import org.junit.Test;

public class DisplayOutputTest {
    static class Store implements DisplayOutput.Settings {
        int raw = 90, mode = 1;
        int writes;
        boolean reject, throwOnWrite;
        public int raw() { return raw; }
        public int mode() { return mode; }
        public boolean manual() { mode = 0; return true; }
        public boolean brightness(int next) {
            assertEquals(0, mode);
            writes++;
            if (throwOnWrite) throw new SecurityException();
            if (!reject) raw = next;
            return !reject;
        }
    }

    @Test public void rejectsDoNotConfirmOrMimicManualInput() {
        Store store = new Store();
        DisplayOutput output = new DisplayOutput(store);
        store.reject = true;
        assertFalse(output.write(160));
        assertEquals(90, output.raw);
        assertFalse(output.external);
        store.throwOnWrite = true;
        assertFalse(output.write(160));
        assertEquals(90, output.raw);
        assertFalse(output.external);
    }

    @Test public void ownEchoAndIdenticalTargetNeverPauseOrRepeatWrite() {
        Store store = new Store();
        DisplayOutput output = new DisplayOutput(store);
        assertTrue(output.write(100));
        output.refresh();
        assertFalse(output.external);
        assertTrue(output.write(100));
        assertEquals(1, store.writes);
        store.raw = 177; // external write races the next observer delivery
        assertFalse(output.write(105));
        assertTrue(output.external);
        assertEquals(177, output.raw);
        assertEquals(1, store.writes);
    }

    @Test public void forcedStartupWriteReappliesAnIdenticalSettingToThePanel() {
        for (int initialMode : new int[]{0, 1}) {
            final int[] panelRaw = {13};
            Store store = new Store() {
                @Override public boolean brightness(int next) {
                    boolean accepted = super.brightness(next);
                    if (accepted) panelRaw[0] = next;
                    return accepted;
                }
            };
            store.raw = 179;
            store.mode = initialMode;
            DisplayOutput output = new DisplayOutput(store);
            assertTrue(output.refresh());
            assertEquals(179, output.raw);
            assertEquals(13, panelRaw[0]);
            assertTrue(output.write(179, true));
            assertEquals(179, panelRaw[0]);
            assertEquals(1, store.writes);
            assertEquals(0, store.mode);
            assertTrue(output.refresh());
            assertFalse(output.external);
            assertTrue(output.write(179));
            assertEquals(1, store.writes);
        }
    }

    @Test public void rejectedForcedWriteCannotConfirmFromAnAlreadyMatchingReadback() {
        Store store = new Store();
        store.raw = 179;
        store.mode = 0;
        DisplayOutput output = new DisplayOutput(store);
        store.reject = true;
        assertFalse(output.write(179, true));
        assertFalse(output.external);
        store.throwOnWrite = true;
        assertFalse(output.write(179, true));
        assertFalse(output.external);
        store.reject = store.throwOnWrite = false;
        assertTrue(output.write(179, true));
        assertEquals(3, store.writes);
    }

    @Test public void externalInputTakesPriorityOverForcedStartupWrite() {
        Store store = new Store();
        store.raw = 179;
        store.mode = 0;
        DisplayOutput output = new DisplayOutput(store);
        assertTrue(output.refresh());
        store.raw = 64;
        assertFalse(output.write(179, true));
        assertTrue(output.external);
        assertEquals(64, store.raw);
        assertEquals(0, store.writes);
    }

    @Test public void modeOnlyChangeIsExternal() {
        Store store = new Store();
        DisplayOutput output = new DisplayOutput(store);
        output.write(100);
        store.mode = 1;
        output.refresh();
        assertTrue(output.external);
    }

    @Test public void sceneChangeResumesFromConfirmedManualValueWithoutAnExternalEcho() {
        Store store = new Store();
        DisplayOutput output = new DisplayOutput(store);
        assertTrue(output.write(179));
        store.raw = 64;
        assertTrue(output.refresh());
        assertTrue(output.external);
        ManualBrightnessOverride override = new ManualBrightnessOverride(false, false, Double.NaN, 0, 0);
        output.external = false;
        override.manual(.70, 15, 1000);
        for (long now = 1000; now <= 11000; now += 250) override.observe(.70, 15, now);
        assertTrue(override.active);
        assertEquals(1, store.writes);
        for (long now = 11250; now <= 14250; now += 250) override.observe(.05, 15, now);
        assertFalse(override.active);
        assertTrue(output.refresh());
        assertEquals(64, output.raw);
        double current = output.raw / 255.0;
        current = AmbientLightEstimator.smooth(current, .05, .15);
        assertTrue(output.write((int)Math.round(current * 255)));
        assertTrue(store.raw < 64);
        assertTrue(store.raw > 13);
        output.refresh();
        assertFalse(output.external);
        assertEquals(2, store.writes);
    }
}
