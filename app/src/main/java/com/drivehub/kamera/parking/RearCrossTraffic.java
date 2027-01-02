package com.drivehub.kamera.parking;

/**
 * Rear cross-traffic alert (RCTA) levels the OEM around-view hub publishes in reverse:
 * leftRearCarWarning / rightRearCarWarning, 0 none, 1 and 2 the two warning levels
 * (CarAdapterConstant.RCTA_LEVEL_1_WARNING / _2_ in the car's firmware).
 */
public final class RearCrossTraffic {
    public static final int LEFT = 0, RIGHT = 1;
    private static volatile int[] levels = { 0, 0 };
    private static volatile long sampledMs;

    private RearCrossTraffic() {
    }

    /** Null clears: no reading is no warning, never the last one held. */
    static void set(int[] raw, long nowMs) {
        levels = raw == null || raw.length != 2 ? new int[] { 0, 0 } : new int[] { valid(raw[0]), valid(raw[1]) };
        sampledMs = nowMs;
    }

    /** 0, 1 or 2 for the car's left or right; 0 once the reading is older than a PDC sample may be. */
    public static int level(int side, long nowMs) {
        return nowMs - sampledMs > PdcSnapshot.MAX_AGE_MS || nowMs < sampledMs ? 0 : levels[side];
    }

    private static int valid(int raw) {
        return raw == 1 || raw == 2 ? raw : 0;
    }
}
