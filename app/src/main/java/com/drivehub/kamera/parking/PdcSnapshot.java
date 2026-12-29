package com.drivehub.kamera.parking;

/**
 * Read-only rear PDC values, in cm; sector order physical rear left to right.
 */
public final class PdcSnapshot {
    public static final long MAX_AGE_MS = 500;
    // Before EMPTY: static fields initialise in source order.
    private static final int[] NO_SECTORS = { -1, -1, -1, -1 };
    public static final PdcSnapshot EMPTY = new PdcSnapshot(new int[] { -1, -1, -1, -1 }, -1, -1, 0);
    private final int[] levels, rawLevels, frontLevels, rawFrontLevels;
    private final int rawClosestCm, rawFrontClosestCm;
    public final int closestCm, status, frontClosestCm;
    public final long sampledMs;

    public PdcSnapshot(int[] levels, int closestCm, int status, long sampledMs) {
        this(levels, closestCm, NO_SECTORS, -1, status, sampledMs);
    }

    /** Front sectors physical front left to right, like the rear ones. */
    public PdcSnapshot(int[] levels, int closestCm, int[] frontLevels, int frontClosestCm, int status, long sampledMs) {
        if (levels.length != 4 || frontLevels.length != 4)
            throw new IllegalArgumentException("Four rear and four front sectors required");
        this.rawLevels = levels.clone();
        this.levels = valid(levels);
        this.rawClosestCm = closestCm;
        this.closestCm = validCm(closestCm);
        this.rawFrontLevels = frontLevels.clone();
        this.frontLevels = valid(frontLevels);
        this.rawFrontClosestCm = frontClosestCm;
        this.frontClosestCm = validCm(frontClosestCm);
        this.status = status;
        this.sampledMs = sampledMs;
    }

    private static int[] valid(int[] raw) {
        int[] out = raw.clone();
        for (int i = 0; i < 4; i++)
            if (out[i] < 0 || out[i] > 9)
                out[i] = -1;
        return out;
    }

    private static int validCm(int cm) {
        return cm > 0 && cm < 255 ? cm : -1;
    }

    /** values: four front sectors then the front closest distance, as FrontPdcSource reads them. */
    public PdcSnapshot withFront(int[] values) {
        return new PdcSnapshot(rawLevels, rawClosestCm, java.util.Arrays.copyOf(values, 4), values[4], status, sampledMs);
    }

    /** The same values sampled at another time, for replay. */
    public PdcSnapshot restamp(long sampledMs) {
        return new PdcSnapshot(rawLevels, rawClosestCm, rawFrontLevels, rawFrontClosestCm, status, sampledMs);
    }

    /** The same sample without its rear sectors, for when only the front ones may be shown. */
    public PdcSnapshot frontOnly() {
        return new PdcSnapshot(NO_SECTORS, -1, rawFrontLevels, rawFrontClosestCm, status, sampledMs);
    }

    public boolean hasFrontSectors() {
        for (int v : frontLevels)
            if (v >= 0)
                return true;
        return false;
    }

    public int[] frontSpatialLevels() {
        int[] spatial = frontLevels.clone();
        for (int i = 0; i < spatial.length; i++)
            if (spatial[i] < 0)
                spatial[i] = 0;
        return spatial;
    }

    public int frontLevel(int sector) {
        return frontLevels[sector];
    }

    public int level(int sector) {
        return levels[sector];
    }

    public boolean fresh(long nowMs) {
        return sampledMs > 0 && nowMs >= sampledMs && nowMs - sampledMs <= MAX_AGE_MS;
    }

    public boolean hasSectors() {
        for (int v : levels)
            if (v >= 0)
                return true;
        return false;
    }

    public boolean hasObstacle() {
        for (int v : levels)
            if (v > 0)
                return true;
        return false;
    }

    /** Invalid sectors have no spatial bar; valid neighbours keep their levels. */
    public int[] spatialLevels() {
        int[] spatial = levels.clone();
        for (int i = 0; i < spatial.length; i++)
            if (spatial[i] < 0)
                spatial[i] = 0;
        return spatial;
    }

    public String diagnostic(long nowMs) {
        return "raw=" + java.util.Arrays.toString(rawLevels) + " closest=" + rawClosestCm + "cm status=" + status
                + " valid=" + java.util.Arrays.toString(levels) + " cmAvailable=" + (closestCm > 0) + " available="
                + hasSectors() + " frontRaw=" + java.util.Arrays.toString(rawFrontLevels) + " frontClosest="
                + rawFrontClosestCm + "cm frontAvailable=" + hasFrontSectors() + " age="
                + (sampledMs == 0 ? "unavailable" : Math.max(0, nowMs - sampledMs) + "ms") + " fresh=" + fresh(nowMs);
    }
}
