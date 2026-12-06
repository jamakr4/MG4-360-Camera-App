package com.drivehub.kamera.parking;

import java.nio.ByteBuffer;

/**
 * The ground around the car as a coarse luma grid, read straight from the cameras' UYVY frames
 * through a lookup table built once per calibration: no GPU read-back, no colour conversion,
 * one byte read per cell. The table says, for each cell, which camera sees it best and where
 * its luma byte sits in that camera's 720x480 frame.
 *
 * <p>Car frame: mm, origin at the body centre, X right, Y rear. Pure, testable on the JVM.
 */
final class GroundGrid {
    /** Cell size and extent: 8 m wide, 11 m long, 35 200 cells. */
    static final double CELL_MM = 50, X0 = -4000, Y0 = -5000;
    static final int COLS = 160, ROWS = 220, CELLS = COLS * ROWS;
    static final int FRAME_W = 720, FRAME_H = 480, STRIDE = FRAME_W * 2;
    /** Below this projection weight, a camera's view of the cell is too oblique to trust. */
    static final double MIN_WEIGHT = 0.05;

    /** Ground point (car frame, mm) to frame pixel {u, v, weight}; weight 0 = not seen. */
    interface Projector {
        double[] project(int camera, double carX, double carY);
    }

    /** Per cell: the camera (-1 = none) and the luma byte offset in its frame. */
    final byte[] camera = new byte[CELLS];
    final int[] offset = new int[CELLS];
    /** Cells of each camera, so one frame only touches its own cells. */
    private final int[][] cellsOf = new int[4][];

    GroundGrid(Projector projector) {
        int[] counts = new int[4];
        double halfW = GuidePlanner.CAR.widthMm / 2, halfL = GuidePlanner.CAR.lengthMm / 2;
        for (int i = 0; i < CELLS; i++) {
            double x = centreX(i), y = centreY(i);
            camera[i] = -1;
            // Under the car the cameras see the body, not the ground.
            if (Math.abs(x) < halfW && Math.abs(y) < halfL)
                continue;
            double best = MIN_WEIGHT;
            for (int c = 0; c < 4; c++) {
                double[] p = projector.project(c, x, y);
                if (p == null || p[2] <= best)
                    continue;
                int u = (int) Math.round(p[0]), v = (int) Math.round(p[1]);
                if (u < 0 || v < 0 || u >= FRAME_W || v >= FRAME_H)
                    continue;
                best = p[2];
                camera[i] = (byte) c;
                // UYVY: U Y0 V Y1, so pixel u's luma is byte 2u+1 of its row.
                offset[i] = v * STRIDE + u * 2 + 1;
            }
            if (camera[i] >= 0)
                counts[camera[i]]++;
        }
        for (int c = 0; c < 4; c++)
            cellsOf[c] = new int[counts[c]];
        int[] fill = new int[4];
        for (int i = 0; i < CELLS; i++)
            if (camera[i] >= 0)
                cellsOf[camera[i]][fill[camera[i]]++] = i;
    }

    static double centreX(int cell) {
        return X0 + (cell % COLS + 0.5) * CELL_MM;
    }

    static double centreY(int cell) {
        return Y0 + (cell / COLS + 0.5) * CELL_MM;
    }

    /** Cell under a car-frame point, or -1 outside the grid. */
    static int cellAt(double x, double y) {
        int c = (int) Math.floor((x - X0) / CELL_MM), r = (int) Math.floor((y - Y0) / CELL_MM);
        return c < 0 || r < 0 || c >= COLS || r >= ROWS ? -1 : r * COLS + c;
    }

    /** Copies one camera's cells from its packed UYVY frame into luma (0..255; -1 = never seen). */
    void sample(int cam, ByteBuffer uyvy, short[] luma) {
        int limit = uyvy.capacity();
        for (int i : cellsOf[cam]) {
            int o = offset[i];
            if (o < limit)
                luma[i] = (short) (uyvy.get(o) & 0xFF);
        }
    }

    /** A grid with every cell unseen. */
    static short[] empty() {
        short[] luma = new short[CELLS];
        java.util.Arrays.fill(luma, (short) -1);
        return luma;
    }

    private boolean[] seamless;

    /** True when the cell and its 8 neighbours are seen by one same camera (no stitching seam). */
    boolean seamless(int cell) {
        if (seamless == null) {
            boolean[] mask = new boolean[CELLS];
            for (int i = 0; i < CELLS; i++)
                mask[i] = computeSeamless(i);
            seamless = mask;
        }
        return seamless[cell];
    }

    private boolean computeSeamless(int cell) {
        int col = cell % COLS, row = cell / COLS;
        if (col == 0 || row == 0 || col == COLS - 1 || row == ROWS - 1)
            return false;
        byte c = camera[cell];
        if (c < 0)
            return false;
        for (int dr = -1; dr <= 1; dr++)
            for (int dc = -1; dc <= 1; dc++)
                if (camera[cell + dr * COLS + dc] != c)
                    return false;
        return true;
    }
}
