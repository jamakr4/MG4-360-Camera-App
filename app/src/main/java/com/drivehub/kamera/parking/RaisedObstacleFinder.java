package com.drivehub.kamera.parking;

import java.util.ArrayList;
import java.util.List;

/**
 * Things standing above the ground, seen by the cameras alone (motion stereo): the top view
 * assumes a flat ground, so once the car has moved, the ground re-projects onto itself while a
 * bumper, a post or a wall does not. Two luma grids taken some distance apart are aligned on the
 * ground (odometry first, then a small search that also absorbs its drift), and the cells that
 * still disagree, again and again at the same ground place, are obstacles.
 *
 * <p>Experimental: textureless ground, moving shadows and other moving things fool it; it adds
 * obstacles, it never removes the PDC's. Car frame. Pure, testable on the JVM.
 */
final class RaisedObstacleFinder {
    /** Travel between the two grids: below it, nothing moved enough to tell height. */
    static final double MIN_BASE_MM = 250, MAX_BASE_MM = 1500;
    static final int SEARCH_CELLS = 3, SAMPLE_EVERY = 3, MIN_RESIDUAL = 30;
    static final double SEARCH_DEG = 1, REACH_MM = 4500, EVIDENCE_MM = 100;
    /** Evidence grid in the start frame: 40 m square around where R was engaged. */
    static final int EVIDENCE_SIDE = 400;
    static final int MIN_HITS = 3;
    static final double MIN_HIT_RATIO = 0.6, BEARING_DEG = 5;

    private final GroundGrid grid;
    private short[] previous;
    private double[] previousPose;
    /** Per start-frame cell: hits (residual above threshold) and looks. */
    private final short[] hits = new short[EVIDENCE_SIDE * EVIDENCE_SIDE], looks = new short[EVIDENCE_SIDE * EVIDENCE_SIDE];

    RaisedObstacleFinder(GroundGrid grid) {
        this.grid = grid;
    }

    void reset() {
        previous = null;
        previousPose = null;
        java.util.Arrays.fill(hits, (short) 0);
        java.util.Arrays.fill(looks, (short) 0);
    }

    /**
     * One new grid with the car pose in the start frame {x, y, heading}: the start-frame point
     * of a car-frame point p is (x, y) + rot(heading) p. Returns true when it was compared.
     */
    boolean add(short[] luma, double[] pose) {
        if (previous == null) {
            previous = luma.clone();
            previousPose = pose.clone();
            return false;
        }
        double base = Math.hypot(pose[0] - previousPose[0], pose[1] - previousPose[1]);
        if (base < MIN_BASE_MM && Math.abs(pose[2] - previousPose[2]) < Math.toRadians(3))
            return false;
        if (base <= MAX_BASE_MM)
            compare(luma, pose);
        previous = luma.clone();
        previousPose = pose.clone();
        return true;
    }

    private void compare(short[] luma, double[] pose) {
        // Predicted: current car frame to previous car frame.
        double dh = pose[2] - previousPose[2];
        double ox = pose[0] - previousPose[0], oy = pose[1] - previousPose[1];
        double cp = Math.cos(-previousPose[2]), sp = Math.sin(-previousPose[2]);
        double tx = ox * cp - oy * sp, ty = ox * sp + oy * cp;
        double halfW = GuidePlanner.CAR.widthMm / 2 + 300, halfL = GuidePlanner.CAR.lengthMm / 2 + 300;
        int[] all = new int[GroundGrid.CELLS];
        int count = 0;
        for (int i = 0; i < GroundGrid.CELLS; i++) {
            if (luma[i] < 0 || !grid.seamless(i))
                continue;
            double x = GroundGrid.centreX(i), y = GroundGrid.centreY(i);
            if (Math.abs(x) < halfW && Math.abs(y) < halfL || Math.hypot(x, y) > REACH_MM)
                continue;
            all[count++] = i;
        }
        if (count == 0)
            return;
        int[] cells = java.util.Arrays.copyOf(all, count);
        // Align on the ground: the hypothesis with the least mean difference over a sample.
        // Coarse to fine: the shift at the odometry's heading first, then the heading around it.
        double[] best = { Double.POSITIVE_INFINITY, 0, 0, dh };
        for (int ex = -SEARCH_CELLS; ex <= SEARCH_CELLS; ex++)
            for (int ey = -SEARCH_CELLS; ey <= SEARCH_CELLS; ey++)
                tryShift(best, cells, luma, dh, tx, ty, ex * GroundGrid.CELL_MM, ey * GroundGrid.CELL_MM);
        double shiftX = best[1], shiftY = best[2];
        for (double eh = -SEARCH_DEG; eh <= SEARCH_DEG + 1e-9; eh += 2 * SEARCH_DEG)
            for (int ex = -1; ex <= 1; ex++)
                for (int ey = -1; ey <= 1; ey++)
                    tryShift(best, cells, luma, dh + Math.toRadians(eh), tx, ty, shiftX + ex * GroundGrid.CELL_MM,
                            shiftY + ey * GroundGrid.CELL_MM);
        double bestCost = best[0], bestDx = best[1], bestDy = best[2], bestDh = best[3];
        if (Double.isInfinite(bestCost))
            return;
        double c = Math.cos(bestDh), s = Math.sin(bestDh);
        int[] residual = new int[cells.length];
        int[] target = new int[cells.length];
        long total = 0;
        int n = 0;
        for (int k = 0; k < cells.length; k++) {
            int i = cells[k];
            double x = GroundGrid.centreX(i), y = GroundGrid.centreY(i);
            int j = GroundGrid.cellAt(x * c - y * s + tx + bestDx, x * s + y * c + ty + bestDy);
            target[k] = -1;
            if (j < 0 || previous[j] < 0 || grid.camera[j] != grid.camera[i])
                continue;
            residual[k] = Math.abs(luma[i] - previous[j]);
            target[k] = j;
            total += residual[k];
            n++;
        }
        if (n == 0)
            return;
        double threshold = Math.max(MIN_RESIDUAL, 3.0 * total / n);
        double ch = Math.cos(pose[2]), sh = Math.sin(pose[2]);
        for (int k = 0; k < cells.length; k++) {
            if (target[k] < 0)
                continue;
            int i = cells[k];
            double x = GroundGrid.centreX(i), y = GroundGrid.centreY(i);
            int e = evidenceCell(pose[0] + x * ch - y * sh, pose[1] + x * sh + y * ch);
            if (e < 0 || looks[e] == Short.MAX_VALUE)
                continue;
            looks[e]++;
            if (residual[k] > threshold)
                hits[e]++;
        }
    }

    /** Mean ground difference for one alignment, kept in best {cost, dx, dy, h} when lower. */
    private void tryShift(double[] best, int[] cells, short[] luma, double h, double tx, double ty, double ddx,
            double ddy) {
        double c = Math.cos(h), s = Math.sin(h);
        long sum = 0;
        int n = 0;
        for (int k = 0; k < cells.length; k += SAMPLE_EVERY * SAMPLE_EVERY) {
            int i = cells[k];
            double x = GroundGrid.centreX(i), y = GroundGrid.centreY(i);
            int j = GroundGrid.cellAt(x * c - y * s + tx + ddx, x * s + y * c + ty + ddy);
            if (j < 0 || previous[j] < 0 || grid.camera[j] != grid.camera[i])
                continue;
            sum += Math.abs(luma[i] - previous[j]);
            n++;
        }
        if (n < 50)
            return;
        double cost = (double) sum / n;
        if (cost < best[0]) {
            best[0] = cost;
            best[1] = ddx;
            best[2] = ddy;
            best[3] = h;
        }
    }

    private static int evidenceCell(double x, double y) {
        int c = (int) Math.floor(x / EVIDENCE_MM) + EVIDENCE_SIDE / 2, r = (int) Math.floor(y / EVIDENCE_MM) + EVIDENCE_SIDE / 2;
        return c < 0 || r < 0 || c >= EVIDENCE_SIDE || r >= EVIDENCE_SIDE ? -1 : r * EVIDENCE_SIDE + c;
    }

    /**
     * Obstacles in the current car frame (pose as for add): per bearing from the car, only the
     * nearest one, which is where a standing object meets the ground.
     */
    List<double[]> obstacles(double[] pose) {
        int bins = (int) Math.round(360 / BEARING_DEG);
        double[][] nearest = new double[bins][];
        double c = Math.cos(-pose[2]), s = Math.sin(-pose[2]);
        for (int e = 0; e < hits.length; e++) {
            if (hits[e] < MIN_HITS || hits[e] < MIN_HIT_RATIO * looks[e])
                continue;
            double sx = (e % EVIDENCE_SIDE - EVIDENCE_SIDE / 2 + 0.5) * EVIDENCE_MM,
                    sy = (e / EVIDENCE_SIDE - EVIDENCE_SIDE / 2 + 0.5) * EVIDENCE_MM;
            double dx = sx - pose[0], dy = sy - pose[1];
            double x = dx * c - dy * s, y = dx * s + dy * c, d = Math.hypot(x, y);
            if (d > REACH_MM + 500)
                continue;
            int b = (int) Math.floorMod((long) Math.floor(Math.toDegrees(Math.atan2(y, x)) / BEARING_DEG), (long) bins);
            if (nearest[b] == null || d < Math.hypot(nearest[b][0], nearest[b][1]))
                nearest[b] = new double[] { x, y };
        }
        List<double[]> out = new ArrayList<>();
        for (double[] p : nearest)
            if (p != null)
                out.add(p);
        return out;
    }
}
