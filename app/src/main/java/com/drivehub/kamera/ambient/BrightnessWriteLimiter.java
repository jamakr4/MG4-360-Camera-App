package com.drivehub.kamera.ambient;

/** Latches significant targets and limits automatic writes on the brightness worker. */
final class BrightnessWriteLimiter {
    private static final int MIN_CHANGE_RAW = 8; // At least 3 percentage points on Android's 0–255 scale.
    private static final int LARGE_CHANGE_RAW = 39; // At least 15 percentage points.
    private static final int MIN_BRIGHTNESS_RAW = 13;
    private static final int BRIGHTEN_STEP_PERCENT = 5;
    private static final long QUIET_INTERVAL_MS = 5000, RAMP_INTERVAL_MS = 500;
    int targetRaw = -1;
    boolean fastRamp;
    private long lastAttempt = -1;

    double update(double requestedTarget, int confirmedRaw) {
        int requestedRaw = (int)Math.round(requestedTarget * 255);
        if (targetRaw < 0) targetRaw = confirmedRaw;
        if (Math.abs(requestedRaw - targetRaw) >= MIN_CHANGE_RAW ||
                requestedRaw == MIN_BRIGHTNESS_RAW || requestedRaw == 255) targetRaw = requestedRaw;
        if (Math.abs(targetRaw - confirmedRaw) < MIN_CHANGE_RAW) fastRamp = false;
        else if (Math.abs(targetRaw - confirmedRaw) >= LARGE_CHANGE_RAW) fastRamp = true;
        return targetRaw / 255.0;
    }

    /** Use 5-percent levels while brightening, then allow the exact final target. */
    int nextRaw(double smoothed, int confirmedRaw) {
        int raw = (int)Math.round(smoothed * 255);
        if (raw <= confirmedRaw) return raw;
        if (raw >= targetRaw) return targetRaw;
        int percent = (int)Math.floor(smoothed * 100 / BRIGHTEN_STEP_PERCENT) * BRIGHTEN_STEP_PERCENT;
        int confirmedPercent = (int)Math.round(confirmedRaw * 100.0 / 255);
        if (percent - confirmedPercent < BRIGHTEN_STEP_PERCENT) return confirmedRaw;
        return (int)Math.round(percent * 255 / 100.0);
    }

    boolean shouldWrite(int nextRaw, int confirmedRaw, int mode, long now) {
        if (mode == 0 && (targetRaw == confirmedRaw || nextRaw == confirmedRaw)) return false;
        if (lastAttempt >= 0 && now - lastAttempt < intervalMs()) return false;
        // Finish an accepted target exactly, including its final sub-threshold step.
        return mode != 0 || fastRamp || Math.abs(nextRaw - confirmedRaw) >= MIN_CHANGE_RAW ||
                nextRaw == targetRaw;
    }

    void attempted(long now) { lastAttempt = now; }
    long intervalMs() { return fastRamp ? RAMP_INTERVAL_MS : QUIET_INTERVAL_MS; }

    void reset() {
        targetRaw = -1;
        fastRamp = false;
        // Preserve the rate limit across source changes, manual input and failed writes.
    }
}
