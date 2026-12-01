package com.drivehub.kamera.ambient;

import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class BrightnessWriteLimiterTest {
    private static final class Drive {
        final DisplayOutputTest.Store store = new DisplayOutputTest.Store();
        final DisplayOutput output = new DisplayOutput(store);
        final BrightnessWriteLimiter limiter = new BrightnessWriteLimiter();
        final List<Long> attempts = new ArrayList<>();
        final List<Integer> confirmedValues = new ArrayList<>();
        double current;
        long lastTick;

        Drive(int initialRaw) {
            store.raw = initialRaw;
            store.mode = 0;
            current = initialRaw / 255.0;
            assertTrue(output.refresh());
        }

        void tick(long now, double target) {
            assertTrue(output.refresh());
            assertFalse(output.external);
            int previousTarget = limiter.targetRaw;
            double acceptedTarget = limiter.update(target, output.raw);
            if (previousTarget != limiter.targetRaw) current = output.raw / 255.0;
            double dt = lastTick == 0 ? 0 : Math.min(1, (now - lastTick) / 1000.0);
            current = AmbientLightEstimator.smooth(current, acceptedTarget, dt);
            int nextRaw = limiter.nextRaw(current, output.raw);
            if (limiter.shouldWrite(nextRaw, output.raw, output.mode, now)) {
                attempts.add(now);
                if (output.write(nextRaw)) confirmedValues.add(nextRaw);
                limiter.attempted(now);
            }
            lastTick = now;
        }

        void run(double target, long from, long through) {
            for (long now = from; now <= through; now += 150) tick(now, target);
        }
    }

    @Test public void smallNoiseAroundConfirmedBrightnessNeverWrites() {
        Drive drive = new Drive(179);
        for (long now = 1000; now < 121000; now += 150) {
            drive.tick(now, now % 600 < 300 ? .72 : .68);
        }
        assertEquals(0, drive.store.writes);
        assertEquals(179, drive.store.raw);
    }

    @Test public void brighteningUsesFivePointLevelsAndFinishesAtTheExactTarget() {
        Drive drive = new Drive(179);
        drive.run(.87, 1000, 31000);
        int targetRaw = (int)Math.round(.87 * 255);
        assertEquals(targetRaw, drive.store.raw);
        assertTrue(drive.confirmedValues.size() > 1);
        int previousPercent = 70;
        for (int raw : drive.confirmedValues) {
            assertTrue(raw <= targetRaw);
            int percent = (int)Math.round(raw * 100.0 / 255);
            if (raw != targetRaw) {
                assertEquals(0, percent % 5);
                assertTrue(percent - previousPercent >= 5);
                assertEquals(Math.round(percent * 255 / 100.0), raw);
            }
            previousPercent = percent;
        }
    }

    @Test public void intermediateBrighteningDoesNotMakeTinyStepsToAlignTheGrid() {
        BrightnessWriteLimiter limiter = new BrightnessWriteLimiter();
        limiter.update(1.0, 190);
        assertEquals(190, limiter.nextRaw(.76, 190));
        assertEquals(190, limiter.nextRaw(.799, 190));
        assertEquals(204, limiter.nextRaw(.80, 190));
        limiter.reset();
        limiter.update(.75, 180);
        assertEquals(191, limiter.nextRaw(191 / 255.0, 180));
    }

    @Test public void dimmingKeepsItsFineSteps() {
        BrightnessWriteLimiter limiter = new BrightnessWriteLimiter();
        limiter.update(.05, 179);
        assertEquals(176, limiter.nextRaw(.69, 179));
        assertEquals(168, limiter.nextRaw(.66, 179));
        assertEquals(13, limiter.nextRaw(13 / 255.0, 179));
    }

    @Test public void normalChangesAreAtLeastFiveSecondsApartAndFinishExactly() {
        for (double target : new double[]{.60, .80}) {
            Drive drive = new Drive(179);
            drive.run(target, 1000, 31000);
            assertEquals(Math.round(target * 255), drive.store.raw);
            assertTrue(drive.store.writes > 1);
            for (int i = 1; i < drive.attempts.size(); i++)
                assertTrue(drive.attempts.get(i) - drive.attempts.get(i - 1) >= 5000);
            int writes = drive.store.writes;
            drive.run(target, 31150, 61150);
            assertEquals(writes, drive.store.writes);
        }
    }

    @Test public void accumulatedSmallChangesEventuallyCrossTheDeadband() {
        Drive drive = new Drive(179);
        drive.run(.72, 1000, 7000);
        assertEquals(0, drive.store.writes);
        drive.run(.74, 7150, 22150);
        assertEquals(189, drive.store.raw);
        assertTrue(drive.store.writes > 0);
    }

    @Test public void largeChangesBypassTheQuietIntervalButRespectHalfASecond() {
        BrightnessWriteLimiter limiter = new BrightnessWriteLimiter();
        limiter.update(.80, 179);
        assertTrue(limiter.shouldWrite(190, 179, 0, 1000));
        limiter.attempted(1000);
        limiter.update(.05, 190);
        assertTrue(limiter.fastRamp);
        assertFalse(limiter.shouldWrite(180, 190, 0, 1499));
        assertTrue(limiter.shouldWrite(180, 190, 0, 1500));
    }

    @Test public void fastRampContinuesBelowFifteenPointsAndBecomesQuietNearTarget() {
        BrightnessWriteLimiter limiter = new BrightnessWriteLimiter();
        limiter.update(.05, 179);
        assertTrue(limiter.fastRamp);
        limiter.update(.05, 40);
        assertTrue(limiter.fastRamp);
        limiter.update(.05, 20);
        assertFalse(limiter.fastRamp);
        assertEquals(5000, limiter.intervalMs());
    }

    @Test public void darkAndFullBrightnessAreReachedWithBoundedWrites() {
        for (double target : new double[]{.05, 1.0}) {
            Drive drive = new Drive(179);
            drive.run(target, 1000, 61000);
            assertEquals(Math.round(target * 255), drive.store.raw);
            assertTrue(drive.store.writes > 1);
            for (int i = 1; i < drive.attempts.size(); i++)
                assertTrue(drive.attempts.get(i) - drive.attempts.get(i - 1) >= 500);
            int writes = drive.store.writes;
            drive.run(target, 61150, 121150);
            assertEquals(writes, drive.store.writes);
        }
    }

    @Test public void minimumAndMaximumAreReachedEvenWithinTheDeadband() {
        for (int initialRaw : new int[]{14, 254}) {
            Drive drive = new Drive(initialRaw);
            double target = initialRaw == 14 ? .05 : 1.0;
            drive.run(target, 1000, 16000);
            assertEquals(Math.round(target * 255), drive.store.raw);
            assertEquals(1, drive.store.writes);
        }
    }

    @Test public void sourceResetPreservesTheLimitAndDropsThePreviousTarget() {
        BrightnessWriteLimiter limiter = new BrightnessWriteLimiter();
        limiter.update(1.0, 179);
        limiter.attempted(1000);
        limiter.reset();
        assertFalse(limiter.fastRamp);
        assertEquals(-1, limiter.targetRaw);
        assertEquals(180 / 255.0, limiter.update(.70, 180), 0);
        assertFalse(limiter.shouldWrite(180, 180, 0, 10000));
        limiter.update(.05, 180);
        assertFalse(limiter.shouldWrite(170, 180, 0, 1499));
        assertTrue(limiter.shouldWrite(170, 180, 0, 1500));
    }

    @Test public void failedWritesStillConsumeTheRateLimit() {
        Drive drive = new Drive(179);
        drive.store.reject = true;
        drive.run(1.0, 1000, 4000);
        assertEquals(179, drive.store.raw);
        assertFalse(drive.output.external);
        for (int i = 1; i < drive.attempts.size(); i++)
            assertTrue(drive.attempts.get(i) - drive.attempts.get(i - 1) >= 500);
        drive.store.reject = false;
        drive.run(1.0, 4150, 19150);
        assertEquals(255, drive.store.raw);
    }

    @Test public void externalChangeBetweenSchedulingAndWritingTakesPriority() {
        DisplayOutputTest.Store store = new DisplayOutputTest.Store();
        store.raw = 179;
        store.mode = 0;
        DisplayOutput output = new DisplayOutput(store);
        assertTrue(output.refresh());
        BrightnessWriteLimiter limiter = new BrightnessWriteLimiter();
        limiter.update(1.0, output.raw);
        assertTrue(limiter.shouldWrite(190, output.raw, output.mode, 1000));
        store.raw = 64;
        limiter.attempted(1000);
        assertFalse(output.write(190));
        assertTrue(output.external);
        assertEquals(0, store.writes);
        limiter.reset();
        assertEquals(64 / 255.0, limiter.update(64 / 255.0, output.raw), 0);
        assertFalse(limiter.shouldWrite(64, output.raw, output.mode, 1150));
    }

    @Test public void matchingBrightnessOnlyWritesIfManualModeNeedsRestoring() {
        BrightnessWriteLimiter limiter = new BrightnessWriteLimiter();
        limiter.update(179 / 255.0, 179);
        assertFalse(limiter.shouldWrite(179, 179, 0, 1000));
        assertTrue(limiter.shouldWrite(179, 179, 1, 1000));
        limiter.attempted(1000);
        assertFalse(limiter.shouldWrite(179, 179, 1, 5999));
        assertTrue(limiter.shouldWrite(179, 179, 1, 6000));
    }

    @Test public void slowProviderKeepsTheFullIntervalAfterReadbackCompletes() {
        final long[] clock = {1000};
        DisplayOutputTest.Store store = new DisplayOutputTest.Store() {
            @Override public boolean brightness(int raw) {
                clock[0] += 1800;
                return super.brightness(raw);
            }
        };
        store.raw = 179;
        store.mode = 0;
        DisplayOutput output = new DisplayOutput(store);
        assertTrue(output.refresh());
        BrightnessWriteLimiter limiter = new BrightnessWriteLimiter();
        limiter.update(1.0, output.raw);
        assertTrue(limiter.shouldWrite(190, output.raw, output.mode, clock[0]));
        assertTrue(output.write(190));
        limiter.attempted(clock[0]);
        assertFalse(limiter.shouldWrite(210, output.raw, output.mode, clock[0] + 499));
        assertTrue(limiter.shouldWrite(210, output.raw, output.mode, clock[0] + 500));
    }
}
