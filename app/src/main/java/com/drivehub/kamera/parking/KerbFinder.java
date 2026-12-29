package com.drivehub.kamera.parking;

/**
 * The strongest straight edge on the ground near a point: a kerb, or a painted line. Sobel
 * gradient on the luma grid, then a vote over a few directions around the expected one, each
 * edge cell voting for the line through it across its gradient. Cells on a camera seam never
 * vote: the stitching step between two cameras is a straight edge too.
 *
 * <p>Car frame in, car frame out. Bounded work: only the window's cells, only nAngles angles.
 * Pure, testable on the JVM.
 */
final class KerbFinder {
    /** Weakest luma step that counts as an edge (per cell, Sobel scale). */
    static final int MIN_GRADIENT = 60;
    /** An edge must run at least this long to be a kerb or a line. */
    static final double MIN_SUPPORT_MM = 1200;
    /** A wall's foot may have less contrast than its top: this share of the strongest edge is enough. */
    static final double FOOT_SHARE = 0.35;
    /** Closer to the strongest edge than this, it is the same edge. */
    static final int FOOT_MIN_BINS = 3;
    static final double ANGLE_STEP_DEG = 3, BIN_MM = GroundGrid.CELL_MM;

    /** Found edge: a point on it nearest the window centre, a unit direction, its length. */
    static final class Edge {
        final double x, y, dx, dy, supportMm;

        Edge(double x, double y, double dx, double dy, double supportMm) {
            this.x = x;
            this.y = y;
            this.dx = dx;
            this.dy = dy;
            this.supportMm = supportMm;
        }
    }

    private KerbFinder() {}

    /**
     * Searches a square window (half side radiusMm) around (cx, cy) for edges within maxDevDeg
     * of directionDeg (car frame angle of the edge, from +X towards +Y). Null when none.
     */
    static Edge find(GroundGrid grid, short[] luma, double cx, double cy, double radiusMm,
            double directionDeg, double maxDevDeg) {
        int c0 = Math.max(1, (int) ((cx - radiusMm - GroundGrid.X0) / GroundGrid.CELL_MM));
        int c1 = Math.min(GroundGrid.COLS - 2, (int) ((cx + radiusMm - GroundGrid.X0) / GroundGrid.CELL_MM));
        int r0 = Math.max(1, (int) ((cy - radiusMm - GroundGrid.Y0) / GroundGrid.CELL_MM));
        int r1 = Math.min(GroundGrid.ROWS - 2, (int) ((cy + radiusMm - GroundGrid.Y0) / GroundGrid.CELL_MM));
        if (c1 <= c0 || r1 <= r0)
            return null;
        int nAngles = 1 + 2 * (int) Math.floor(maxDevDeg / ANGLE_STEP_DEG);
        int nBins = (int) Math.ceil(2 * radiusMm * Math.sqrt(2) / BIN_MM) + 2;
        float[] votes = new float[nAngles * nBins];
        int[] counts = new int[nAngles * nBins];
        double[] nx = new double[nAngles], ny = new double[nAngles];
        for (int a = 0; a < nAngles; a++) {
            double t = Math.toRadians(directionDeg + (a - nAngles / 2) * ANGLE_STEP_DEG);
            nx[a] = -Math.sin(t);
            ny[a] = Math.cos(t);
        }
        double halfW = GuidePlanner.CAR.widthMm / 2 + 300, halfL = GuidePlanner.CAR.lengthMm / 2 + 300;
        int cols = GroundGrid.COLS;
        for (int r = r0; r <= r1; r++)
            for (int c = c0; c <= c1; c++) {
                int i = r * cols + c;
                if (!grid.seamless(i))
                    continue;
                double x = GroundGrid.centreX(i), y = GroundGrid.centreY(i);
                // The body's own outline and shadow are the strongest edges of all.
                if (Math.abs(x) < halfW && Math.abs(y) < halfL)
                    continue;
                int a00 = luma[i - cols - 1], a01 = luma[i - cols], a02 = luma[i - cols + 1];
                int a10 = luma[i - 1], a12 = luma[i + 1];
                int a20 = luma[i + cols - 1], a21 = luma[i + cols], a22 = luma[i + cols + 1];
                if (a00 < 0 || a01 < 0 || a02 < 0 || a10 < 0 || a12 < 0 || a20 < 0 || a21 < 0 || a22 < 0)
                    continue;
                int gx = (a02 + 2 * a12 + a22) - (a00 + 2 * a10 + a20);
                int gy = (a20 + 2 * a21 + a22) - (a00 + 2 * a01 + a02);
                double g = Math.hypot(gx, gy);
                if (g < MIN_GRADIENT)
                    continue;
                for (int a = 0; a < nAngles; a++) {
                    // The gradient must cross the line: along its normal.
                    if (Math.abs(gx * nx[a] + gy * ny[a]) < 0.9 * g)
                        continue;
                    double rho = nx[a] * (x - cx) + ny[a] * (y - cy);
                    int bin = (int) Math.round(rho / BIN_MM) + nBins / 2;
                    if (bin < 0 || bin >= nBins)
                        continue;
                    votes[a * nBins + bin] += (float) g;
                    counts[a * nBins + bin]++;
                }
            }
        int best = -1;
        for (int k = 0; k < votes.length; k++)
            if (counts[k] * GroundGrid.CELL_MM >= MIN_SUPPORT_MM && (best < 0 || votes[k] > votes[best]))
                best = k;
        if (best < 0)
            return null;
        int a = best / nBins;
        best = foot(votes, counts, a * nBins, nBins, best, -(nx[a] * cx + ny[a] * cy));
        double rho = (best % nBins - nBins / 2) * BIN_MM;
        double t = Math.toRadians(directionDeg + (a - nAngles / 2) * ANGLE_STEP_DEG);
        return new Edge(cx + nx[a] * rho, cy + ny[a] * rho, Math.cos(t), Math.sin(t),
                counts[best] * GroundGrid.CELL_MM);
    }

    /**
     * The foot of a wall whose top edge won. The grid takes everything as flat ground, so the top
     * lands parallel to the foot but further from the car: the first clear edge on the way to the
     * winner is the foot. Only past the window's centre (the target's middle), seen from the car, so
     * a line painted on the space's near side is never taken. carRho: the car's side of the centre.
     */
    private static int foot(float[] votes, int[] counts, int row, int nBins, int best, double carRho) {
        int middle = row + nBins / 2, away = carRho > 0 ? -1 : 1;
        int first = (int) Math.ceil(GuidePlanner.CAR.widthMm / 4 / BIN_MM);
        for (int n = first; n <= (best - middle) * away - FOOT_MIN_BINS; n++) {
            int k = middle + n * away;
            if (votes[k] >= FOOT_SHARE * votes[best] && votes[k] >= votes[k + away]
                    && counts[k] * GroundGrid.CELL_MM >= MIN_SUPPORT_MM)
                return k;
        }
        return best;
    }
}
