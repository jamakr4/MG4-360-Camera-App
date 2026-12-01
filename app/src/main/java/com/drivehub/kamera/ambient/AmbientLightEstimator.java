package com.drivehub.kamera.ambient;

import java.util.Arrays;
import java.util.Locale;

/** Single worker, elapsed-realtime milliseconds. The analog mirrors supply luma samples. */
final class AmbientLightEstimator {
    static final long FRESH_MS = 1000;
    private static final double MIN_BRIGHTNESS = .05;
    // Driver's daylight reference: overcast, low beams off.
    private static final double DAY_FALLBACK = .70;
    private static final double DAY_BRIGHT = .90, DAY_MAX = 1.0;
    // Initial daylight calibration: overcast mirror medians stay below 110.
    private static final int DAY_BOOST_START_Y = 110, DAY_BOOST_BRIGHT_Y = 170, DAY_BOOST_FULL_Y = 210;
    final Mirror left = new Mirror(), right = new Mirror();
    private long bitSince;
    private Boolean rawBit, beam;

    static final class Mirror {
        final byte[] luma = new byte[108];
        private final int[] histogram = new int[256];
        long time;
        double hz, highlights;
        int median, darkSamples;
        boolean covered;

        void received(long stamp) {
            if (stamp <= time) return;
            long delta = stamp - time;
            hz = time == 0 || delta > FRESH_MS ? 0 :
                    (hz == 0 ? 1000.0 / delta : 0.8 * hz + 200.0 / delta);
            if (delta >= FRESH_MS) darkSamples = 0;
            time = stamp;
            Arrays.fill(histogram, 0);
            int dark = 0, pale = 0;
            for (byte b : luma) {
                int y = b & 255;
                histogram[y]++;
                if (y <= 40) dark++;
                if (y >= 230) pale++;
            }
            median = quantile(.5);
            highlights = pale / (double) luma.length;
            // A near-black, textureless field is indistinguishable from a covered lens.
            covered = quantile(.95) <= 24 && quantile(.95) - quantile(.05) <= 5;
            darkSamples = !covered && dark >= .80 * luma.length ? Math.min(3, darkSamples + 1) : 0;
        }

        private int quantile(double q) {
            int count = 0;
            for (int i = 0; i < histogram.length; i++) {
                count += histogram[i];
                if (count >= luma.length * q) return i;
            }
            return 255;
        }

        boolean fresh(long now) { return time > 0 && now >= time && now - time < FRESH_MS; }
        String describe(long now) {
            if (time == 0) return "—";
            return String.format(Locale.ROOT, "%.1f Hz · %d ms · Y50 %d · peaks %.0f%% · %s",
                    fresh(now) ? hz : 0, now - time, median, highlights * 100,
                    !fresh(now) ? "stale" : covered ? "black" : darkSamples >= 3 ? "dark" : "active");
        }
    }

    static String number(double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%.1f", value) : "—";
    }

    enum Source {
        DARK("camera Y"),
        DAYLIGHT("camera Y + sun + beam"),
        SOLAR("sun"), SOLAR_BEAM("sun + beam"), BEAM("beam"), HOLD("hold");
        final String label;
        Source(String label) { this.label = label; }
    }

    static final class Estimate {
        final Source source;
        final String reason;
        final double target;
        Estimate(Source source, String reason, double target) {
            this.source = source;
            this.reason = reason;
            this.target = target;
        }
    }

    void headlight(Boolean value, long now, double sun) {
        if (value == null) {
            rawBit = beam = null;
            return;
        }
        if (!value.equals(rawBit)) {
            rawBit = value;
            bitSince = now;
        }
        long debounce = !value ? 1000 : sun >= 6 ? 10000 : 4000;
        if (now - bitSince >= debounce) beam = value;
    }

    Estimate estimate(long now, double sun) {
        Source source;
        String reason;
        double target;
        if (dark(left, now) || dark(right, now)) {
            target = MIN_BRIGHTNESS;
            source = Source.DARK;
            reason = "persistent widespread darkness";
        } else if (Double.isFinite(sun)) {
            double day = clamp((sun + 6) / 12, 0, 1);
            target = Boolean.TRUE.equals(beam) ? MIN_BRIGHTNESS + (.50 - MIN_BRIGHTNESS) * day :
                    Boolean.FALSE.equals(beam) ? .25 + (DAY_FALLBACK - .25) * day :
                            .22 + (DAY_FALLBACK - .22) * day;
            source = beam == null ? Source.SOLAR : Source.SOLAR_BEAM;
            reason = "fallback";
        } else if (beam != null) {
            target = beam ? .25 : DAY_FALLBACK;
            source = Source.BEAM;
            reason = "fallback";
        } else {
            return new Estimate(Source.HOLD, "no reliable source", Double.NaN);
        }
        if (source != Source.DARK && Boolean.FALSE.equals(beam) && Double.isFinite(sun) && sun > 0 &&
                left.fresh(now) && right.fresh(now) && !left.covered && !right.covered) {
            // The darker mirror limits one-sided glare, even when it lasts for minutes.
            int median = Math.min(left.median, right.median);
            double daylightTarget = DAY_FALLBACK +
                    (DAY_BRIGHT - DAY_FALLBACK) * clamp((median - DAY_BOOST_START_Y) /
                            (double)(DAY_BOOST_BRIGHT_Y - DAY_BOOST_START_Y), 0, 1) +
                    (DAY_MAX - DAY_BRIGHT) * clamp((median - DAY_BOOST_BRIGHT_Y) /
                            (double)(DAY_BOOST_FULL_Y - DAY_BOOST_BRIGHT_Y), 0, 1);
            double boost = (daylightTarget - DAY_FALLBACK) * clamp(sun / 6, 0, 1);
            if (boost > 0) {
                target += boost;
                source = Source.DAYLIGHT;
                reason = "bilateral daylight boost";
            }
        }
        return new Estimate(source, reason, target);
    }

    private static boolean dark(Mirror m, long now) { return m.fresh(now) && m.darkSamples >= 3; }

    /** Availability, independent of brightness: losing or regaining a feed is not a scene change. */
    int availableSources(long now, double sun) {
        return (left.fresh(now) && !left.covered ? 1 : 0) |
                (right.fresh(now) && !right.covered ? 2 : 0) |
                (Double.isFinite(sun) ? 4 : 0) | (beam != null ? 8 : 0);
    }

    static double smooth(double previous, double target, double seconds) {
        double next = previous + (target - previous) * -Math.expm1(-seconds / (target < previous ? 4 : .7));
        // Finish on the same Android raw value whether approaching the target from above or below.
        return Math.abs(target - next) < .5 / 255 ? target : next;
    }
    private static double clamp(double x, double min, double max) {
        return Math.max(min, Math.min(max, x));
    }
}
