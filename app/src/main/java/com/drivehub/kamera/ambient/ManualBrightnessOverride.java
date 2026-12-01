package com.drivehub.kamera.ambient;

/** Worker-owned override. Persist its reference and grace period, never a pending change. */
final class ManualBrightnessOverride {
    static final long GRACE_MS = 10000;
    static final long CONFIRM_MS = 3000;
    private static final double CHANGE_THRESHOLD = .10;
    boolean active, offSeen;
    double referenceTarget;
    int sources;
    long protectedUntil;
    private long changeSince = -1, lastObservation = -1;
    private int direction;

    ManualBrightnessOverride(boolean active, boolean offSeen, double referenceTarget,
                             int sources, long protectedUntil) {
        this.active = active;
        this.offSeen = active && offSeen;
        this.referenceTarget = referenceTarget;
        this.sources = sources;
        this.protectedUntil = protectedUntil;
    }

    void manual(double target, int availableSources, long now) {
        active = true;
        referenceTarget = target;
        sources = availableSources;
        protectedUntil = now + GRACE_MS;
        lastObservation = -1;
        resetChange();
    }

    /** Returns true only when persisted state changes. */
    boolean observe(double target, int availableSources, long now) {
        if (!active) return false;
        if (lastObservation < 0 || now < lastObservation || now - lastObservation >= AmbientLightEstimator.FRESH_MS)
            resetChange();
        lastObservation = now;
        if (availableSources != sources || (!Double.isFinite(referenceTarget) && Double.isFinite(target))) {
            sources = availableSources;
            referenceTarget = target;
            resetChange();
            return true;
        }
        if (!Double.isFinite(target) || !Double.isFinite(referenceTarget) || now < protectedUntil ||
                Math.abs(target - referenceTarget) < CHANGE_THRESHOLD - 1e-6) {
            resetChange();
            return false;
        }
        int nextDirection = target > referenceTarget ? 1 : -1;
        if (direction != nextDirection) {
            direction = nextDirection;
            changeSince = now;
        }
        if (now - changeSince < CONFIRM_MS) return false;
        clear();
        return true;
    }

    boolean ignition(int state) {
        if (!active) return false;
        if (state == 1 || state == 2) { // LOCK/OFF
            boolean changed = !offSeen;
            offSeen = true;
            return changed;
        }
        if (offSeen && state >= 3 && state <= 5) { // ACC/ON/START
            clear();
            return true;
        }
        return false;
    }

    double graceSeconds(long now) { return Math.max(0, protectedUntil - now) / 1000.0; }
    double changeSeconds(long now) {
        return changeSince < 0 ? 0 : Math.max(0, now - changeSince) / 1000.0;
    }

    private void resetChange() {
        changeSince = -1;
        direction = 0;
    }

    private void clear() {
        active = offSeen = false;
        referenceTarget = Double.NaN;
        sources = 0;
        protectedUntil = 0;
        resetChange();
    }
}
