package com.drivehub.kamera.parking;

/**
 * These represent levels, not independent centimetre measurements per sector
 * or verified sensor detection thresholds. PdcBars substitutes a valid minimum
 * only for sectors at the nearest active level; other sectors use this table
 * directly.
 * Levels 2-9 are measured on one car (see LEVEL_CM); level 1 and the front sensors are
 * still an assumption.
 * They are NOT the same as a factory calibration and should be treated as
 * such!!
 */
public final class PdcDistanceTable {
    /**
     * Levels 2-9: typical rear closest distance measured on an MG4 (SWI68, 2026-12-03, one
     * reverse manoeuvre down to 42 cm): 2 = 42-43, 3 = 52-60, 4 = 69, 5 = 77-89, 6 = 98-101,
     * 7 = 110-113, 8 = 123-125, 9 = 136-150 cm. Level 1 was not reached and keeps the assumed 15.
     */
    private static final int[] LEVEL_CM = { -1, 15, 42, 56, 69, 83, 100, 112, 124, 140 };

    private PdcDistanceTable() {
    }

    public static int cmForLevel(int level) {
        return level >= 1 && level <= 9 ? LEVEL_CM[level] : -1;
    }

    static int nearestLevel(int[] levels) {
        int nearest = 10;
        for (int level : levels)
            if (level >= 1 && level <= 9)
                nearest = Math.min(nearest, level);
        return nearest == 10 ? -1 : nearest;
    }

}
