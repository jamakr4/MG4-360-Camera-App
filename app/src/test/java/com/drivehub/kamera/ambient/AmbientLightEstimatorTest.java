package com.drivehub.kamera.ambient;

import static org.junit.Assert.*;
import java.util.Arrays;
import org.junit.Test;

public class AmbientLightEstimatorTest {
    private final AmbientLightEstimator estimator = new AmbientLightEstimator();

    private void sample(AmbientLightEstimator.Mirror mirror, long time, int y) {
        Arrays.fill(mirror.luma, (byte)y);
        mirror.received(time);
    }

    @Test public void sustainedHeadlightEitherSideDoesNotRaiseNightDisplay() {
        for (boolean leftLit : new boolean[]{false, true}) {
            AmbientLightEstimator drive = new AmbientLightEstimator();
            for (long t = 1000; t <= 181000; t += 333) {
                sample(drive.left, t, leftLit ? 235 : 33);
                sample(drive.right, t, leftLit ? 33 : 235);
                if (t >= 1666) assertEquals(.05, drive.estimate(t, -12).target, .001);
            }
        }
    }

    @Test public void brightImagesUseNightFallbackEvenAfterSustainedIllumination() {
        for (long t = 1000; t < 7000; t += 333) {
            sample(estimator.left, t, 235);
            sample(estimator.right, t, 235);
            assertEquals(AmbientLightEstimator.Source.SOLAR, estimator.estimate(t, -8).source);
            assertEquals(.22, estimator.estimate(t, -8).target, .001);
        }
    }

    @Test public void coveredLensDoesNotTriggerDimming() {
        for (long t = 1000; t < 3000; t += 333) {
            sample(estimator.left, t, 16);
            sample(estimator.right, t, 105);
            assertTrue(estimator.left.covered);
            assertTrue(Double.isNaN(estimator.estimate(t, Double.NaN).target));
        }
    }

    @Test public void midtonesUseFallback() {
        for (long t = 1000; t < 4000; t += 333) {
            sample(estimator.left, t, 94);
            sample(estimator.right, t, 77);
            assertTrue(Double.isNaN(estimator.estimate(t, Double.NaN).target));
        }
        assertEquals(.70, estimator.estimate(4000, 10).target, .001);
    }

    @Test public void dimmingRequiresThreeDistinctDarkFrames() {
        for (int i = 0; i < 3; i++) {
            long t = 1000 + i * 333;
            sample(estimator.left, t, 33);
            estimator.left.received(t); // duplicate delivery
            double target = estimator.estimate(t, Double.NaN).target;
            if (i < 2) assertTrue(Double.isNaN(target));
            else assertEquals(.05, target, .001);
        }
        assertTrue(Double.isNaN(estimator.estimate(2666, Double.NaN).target));
    }

    @Test public void nightFallbackReachesFivePercent() {
        estimator.headlight(true, 2000, -6);
        estimator.headlight(true, 6000, -6);
        assertEquals(.05, estimator.estimate(6000, -6).target, .0001);
    }

    @Test public void coldStartAndBeamDebounce() {
        assertTrue(Double.isNaN(estimator.estimate(1000, Double.NaN).target));
        estimator.headlight(true, 1000, 15);
        estimator.headlight(true, 10999, 15);
        assertEquals(.7, estimator.estimate(10999, 15).target, .001);
        estimator.headlight(true, 11000, 15);
        assertEquals(.5, estimator.estimate(11000, 15).target, .001);
        estimator.headlight(false, 11001, 15);
        estimator.headlight(false, 12001, 15);
        assertEquals(.70, estimator.estimate(12001, 15).target, .001);
        estimator.headlight(null, 13000, Double.NaN);
        assertTrue(Double.isNaN(estimator.estimate(13000, Double.NaN).target));
    }

    @Test public void overcastReferenceSettlesAtSeventyPercentWithOrWithoutGps() {
        for (double sun : new double[]{Double.NaN, 15}) {
            for (long t = 1000; t < 5000; t += 333) {
                sample(estimator.left, t, 94);
                sample(estimator.right, t, 77);
                estimator.headlight(false, t, sun);
            }
            assertEquals(.70, estimator.estimate(4996, sun).target, .0001);
        }
        for (double starting : new double[]{.2, 1}) {
            double value = starting;
            for (int i = 0; i < 400; i++) value = AmbientLightEstimator.smooth(value, .7, .15);
            assertEquals(179, Math.round(255 * value));
        }
    }

    @Test public void smoothingIsTimeBasedAndAsymmetric() {
        assertEquals(1 - .8 / Math.E, AmbientLightEstimator.smooth(.2, 1, .7), 1e-6);
        assertEquals(.2 + .8 / Math.E, AmbientLightEstimator.smooth(1, .2, 4), 1e-6);
    }

    @Test public void bilateralDaylightPreservesLowerCurveAndExtendsToFullBrightness() {
        int[] medians = {98, 110, 155, 170, 190, 210, 255};
        double[] targets = {.70, .70, .85, .90, .95, 1.0, 1.0};
        for (int i = 0; i < medians.length; i++) {
            AmbientLightEstimator drive = new AmbientLightEstimator();
            drive.headlight(false, 1000, 14);
            drive.headlight(false, 2000, 14);
            sample(drive.left, 2000, medians[i]);
            sample(drive.right, 2000, 255);
            AmbientLightEstimator.Estimate result = drive.estimate(2000, 14);
            assertEquals(targets[i], result.target, 1e-6);
            if (medians[i] > 110) assertEquals(AmbientLightEstimator.Source.DAYLIGHT, result.source);
        }
    }

    @Test public void oneSidedDaytimeGlareCannotRaiseTheOvercastReference() {
        for (boolean leftLit : new boolean[]{false, true}) {
            AmbientLightEstimator drive = new AmbientLightEstimator();
            for (long now = 1000; now < 181000; now += 333) {
                sample(drive.left, now, leftLit ? 235 : 98);
                sample(drive.right, now, leftLit ? 98 : 235);
                drive.headlight(false, now, 14);
                assertEquals(.70, drive.estimate(now, 14).target, 1e-6);
            }
        }
    }

    @Test public void daylightBoostRequiresBothFreshMirrorsAndKnownDaylight() {
        estimator.headlight(false, 1000, 14);
        estimator.headlight(false, 2000, 14);
        sample(estimator.left, 2000, 210);
        sample(estimator.right, 2000, 210);
        assertEquals(1.0, estimator.estimate(2000, 14).target, 1e-6);
        assertEquals(.70, estimator.estimate(2000, Double.NaN).target, 1e-6);
        assertEquals(.25, estimator.estimate(2000, -8).target, 1e-6);
        assertEquals(.70, estimator.estimate(3000, 14).target, 1e-6);
        sample(estimator.left, 3000, 210);
        assertEquals(.70, estimator.estimate(3000, 14).target, 1e-6);
        sample(estimator.right, 3000, 16);
        assertEquals(.70, estimator.estimate(3000, 14).target, 1e-6);
    }

    @Test public void headlightsOnKeepTheirDaytimeFallbackWithBrightMirrors() {
        estimator.headlight(true, 1000, 14);
        estimator.headlight(true, 11000, 14);
        sample(estimator.left, 11000, 180);
        sample(estimator.right, 11000, 180);
        assertEquals(.50, estimator.estimate(11000, 14).target, 1e-6);
    }

    @Test public void daylightBoostFadesInAboveTheHorizon() {
        estimator.headlight(false, 1000, 3);
        estimator.headlight(false, 2000, 3);
        sample(estimator.left, 2000, 170);
        sample(estimator.right, 2000, 170);
        assertEquals(.475, estimator.estimate(2000, 0).target, 1e-6);
        assertEquals(.6875, estimator.estimate(2000, 3).target, 1e-6);
        assertEquals(.90, estimator.estimate(2000, 6).target, 1e-6);
    }

    @Test public void fullDaylightTargetActuallyReachesAndroidRaw255() {
        estimator.headlight(false, 1000, 6);
        estimator.headlight(false, 2000, 6);
        double current = .70;
        for (long now = 2000; now <= 8000; now += 150) {
            sample(estimator.left, now, 210);
            sample(estimator.right, now, 210);
            current = AmbientLightEstimator.smooth(current, estimator.estimate(now, 6).target, .15);
        }
        assertEquals(255, Math.round(current * 255));
    }

    @Test public void oneBrightMirrorCannotLiftTheOtherPastNinetyPercent() {
        for (boolean leftLit : new boolean[]{false, true}) {
            AmbientLightEstimator drive = new AmbientLightEstimator();
            drive.headlight(false, 1000, 14);
            drive.headlight(false, 2000, 14);
            sample(drive.left, 2000, leftLit ? 255 : 170);
            sample(drive.right, 2000, leftLit ? 170 : 255);
            assertEquals(.90, drive.estimate(2000, 14).target, 1e-6);
        }
    }

    @Test public void sourceAvailabilityTracksFreshUsableFeedsAndConfirmedBeam() {
        assertEquals(0, estimator.availableSources(1000, Double.NaN));
        sample(estimator.left, 1000, 33);
        sample(estimator.right, 1000, 105);
        estimator.headlight(true, 1000, -12);
        assertEquals(7, estimator.availableSources(1000, -12));
        assertEquals(4, estimator.availableSources(2000, -12));
        sample(estimator.left, 5000, 33);
        sample(estimator.right, 5000, 16); // Covered camera is unusable.
        estimator.headlight(true, 5000, -12);
        assertEquals(13, estimator.availableSources(5000, -12));
        estimator.headlight(null, 5001, Double.NaN);
        assertEquals(1, estimator.availableSources(5001, Double.NaN));
    }

    @Test public void brightnessChangesWithFreshFramesKeepTheSameAvailability() {
        sample(estimator.left, 1000, 105);
        sample(estimator.right, 1000, 105);
        int before = estimator.availableSources(1000, 10);
        for (long now = 1333; now <= 1999; now += 333) {
            sample(estimator.left, now, 33);
            sample(estimator.right, now, 33);
        }
        assertEquals(before, estimator.availableSources(1999, 10));
        assertEquals(AmbientLightEstimator.Source.DARK, estimator.estimate(1999, 10).source);
    }
}
