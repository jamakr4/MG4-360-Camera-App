package com.drivehub.kamera.parking;

/**
 * The left steering-wheel pad as a shortcut to the side cameras. The pad's left and right arrive
 * on SystemUI's hard-key broadcast in SAIC's own numbering (9, 10: the instrument-cluster pad, as
 * EVHardware's PhysicalButtonEventDecoder reads it); whether this head unit sends them, and with
 * which extras, is what the Dev log line is for until the car confirms it.
 *
 * <p>A broadcast is never consumed: the cluster still gets its own press, so the pad keeps every
 * command it had. One press may arrive as several events (down, up, repeats), so a key acts once
 * and then not again until it has been quiet for {@link #QUIET_MS}. Pure, JVM-tested.
 */
public final class WheelPad {
    public static final String ACTION = "com.android.systemui.ACTION_HARD_KEY_EVENT";
    public static final int LEFT = 9, RIGHT = 10;
    static final long QUIET_MS = 700;

    private int lastKey = -1;
    private long lastMs;

    /** -1 for left, +1 for right, 0 for anything else or the same press again. */
    public int accept(int keyCode, long nowMs) {
        if (keyCode != LEFT && keyCode != RIGHT)
            return 0;
        boolean again = keyCode == lastKey && nowMs - lastMs < QUIET_MS;
        lastKey = keyCode;
        lastMs = nowMs;
        return again ? 0 : keyCode == LEFT ? -1 : 1;
    }
}
