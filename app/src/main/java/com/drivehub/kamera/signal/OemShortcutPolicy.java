package com.drivehub.kamera.signal;

import com.drivehub.kamera.steering.VehicleMotionSnapshot;

/** One manual intent per press, even if SystemUI also opens AVMActivity. Main thread only. */
final class OemShortcutPolicy {
    static final int LEFT = 17, RIGHT = 286;
    static final long KEY_INTERVAL_MS = 500;
    private static final long ECHO_MS = 1200, TIMEOUT_MS = 2000;
    enum Action { NONE, OPEN, CLOSE }

    private boolean ignoreLeftUp, ignoreRightUp;
    private long lastKey = -KEY_INTERVAL_MS, ignoreOemUntil, requestedAt;
    private Action pending = Action.NONE;

    static boolean allowed(OemTakeoverController.Snapshot owner, boolean disabled, boolean reversing,
                           VehicleMotionSnapshot motion, long now) {
        return !disabled && !reversing && owner != null && owner.receiverBlocked
                && (owner.state == OemTakeoverController.State.EXCLUSIVE || owner.closingManualWindow())
                && motion.fresh(now) && (motion.gear == 1 || motion.gear == 3 || motion.gear == 4);
    }

    static boolean canOpen(float speedKmh) {
        return speedKmh >= 0 && speedKmh <= 15;
    }

    boolean shortRelease(int code, boolean down, boolean longPress, long now) {
        if (code != LEFT && code != RIGHT) return false;
        boolean ignored = code == LEFT ? ignoreLeftUp : ignoreRightUp;
        if (code == LEFT) ignoreLeftUp = longPress || (down && ignored);
        else ignoreRightUp = longPress || (down && ignored);
        if (longPress || down || ignored || now - lastKey < KEY_INTERVAL_MS) return false;
        lastKey = now;
        return true;
    }

    void keyConfirmed(boolean wasVisible, long now) {
        // The OEM window may already be covering our Activity when the Binder reply arrives.
        pending = wasVisible ? Action.CLOSE : Action.OPEN;
        requestedAt = now;
        ignoreOemUntil = now + ECHO_MS;
    }

    boolean oemStarted(long now) {
        if (now < ignoreOemUntil || pending != Action.NONE) return false;
        pending = Action.OPEN;
        requestedAt = now;
        return true;
    }

    boolean waiting() { return pending != Action.NONE; }

    Action poll(boolean exclusive, boolean checkingKey, float speed, long now) {
        if (now - requestedAt >= TIMEOUT_MS
                || (pending == Action.OPEN && !canOpen(speed))) {
            pending = Action.NONE;
        }
        if (!exclusive || checkingKey) return Action.NONE;
        Action result = pending;
        pending = Action.NONE;
        if (result != Action.NONE) ignoreOemUntil = Math.max(ignoreOemUntil, now + KEY_INTERVAL_MS);
        return result;
    }

    void reset() {
        ignoreLeftUp = ignoreRightUp = false;
        lastKey = -KEY_INTERVAL_MS;
        ignoreOemUntil = 0;
        pending = Action.NONE;
    }
}
