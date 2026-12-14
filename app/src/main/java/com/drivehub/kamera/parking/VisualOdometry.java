package com.drivehub.kamera.parking;

/**
 * How far the car moved between two ground grids, read from the images alone. The top view is
 * a picture of the ground, so the motion is the shift and turn that lay the new grid back on
 * the previous one. Needed because the car reports none below 1 km/h: vehicle speed comes in
 * whole km/h and SWI68 publishes no wheel speeds, so a target held by odometry alone rode along
 * with the car while it crept.
 *
 * <p>Search around the odometry's prediction (zero when creeping): the shift at the predicted
 * heading on a cell grid, then the heading around the best shift, then a parabola through the
 * neighbouring costs for a fraction of a cell. The cost is the mean absolute luma difference,
 * capped so a raised object (which does not lie on the ground) cannot dominate it. A result is
 * refused rather than guessed: too few cells, ground without texture, a best fit no better than
 * its surroundings, a second equally good fit elsewhere, or a best fit on the edge of the
 * search (the car moved further than the window).
 *
 * <p>Car frame as {@link GroundGrid}. Pure, testable on the JVM.
 */
final class VisualOdometry {
    /** Shift window, cells either way, at the fastest pace; widened with the time between grids. */
    static final int MIN_SEARCH_CELLS = 5, MAX_SEARCH_CELLS = 10;
    static final double HEADING_SPAN_DEG = 3, HEADING_STEP_DEG = 0.75;
    /** Every n-th usable cell is compared: a prime stride, so the sample does not alias on rows. */
    static final int SAMPLE_STRIDE = 7, MIN_SAMPLES = 300;
    static final double REACH_MM = 4500, BODY_MARGIN_MM = 300;
    /** A luma difference beyond this is an outlier (a raised object, a moving shadow). */
    static final int CAP = 40;
    /** The best fit must beat the window's mean cost by this much, or the ground has no texture. */
    static final double MIN_CONTRAST = 3;
    /** A second fit this close in cost and further than this from the best one is an ambiguity. */
    static final double AMBIGUOUS_COST = 0.5;
    static final int AMBIGUOUS_CELLS = 2;
    /** Speed error of the prediction (whole km/h) that the window must cover, mm per second. */
    static final double PRIOR_ERROR_MM_PER_S = 0.6 / 3.6 * 1000;
    /**
     * The car reports whole km/h, read as a floor (0.9 km/h reads 0): over dtMs the true travel
     * lies between the prior's and one km/h more. A fit outside that band, give or take half a
     * cell, is refused. On the car (2026-12-07, 1 to 5 km/h) the target rode along; the likely
     * cause is a still pattern fixed to the car (its shadow, lens shading, reversing lights) laying
     * a grid on the previous one at zero shift, a fit that cancelled the speed's motion.
     */
    static final double SPEED_STEP_MM_PER_S = 1000 / 3.6;

    /**
     * The ground anchor: the grid seen when the target locked. Grid to grid, small errors add up and
     * the target slid off its place (owner, 2026-12-14); against the anchor they do not, as long as
     * the ground it saw is still in view. Anything marked on it counts: lines, stains, kerbs, the
     * foot of a post. Narrow window and short reach: it corrects a drift, it does not find the car.
     */
    static final int ANCHOR_SEARCH_CELLS = 4;
    static final double ANCHOR_MAX_FIX_MM = 150;
    /** Closer to the anchor than this, a pattern fixed to the car (its shadow) fits at zero shift. */
    static final double ANCHOR_MIN_TRAVEL_MM = 400;

    private final GroundGrid grid;
    private final int[] cells;
    private short[] previous, anchor;
    private double[] anchorPose;

    VisualOdometry(GroundGrid grid) {
        this.grid = grid;
        double halfW = GuidePlanner.CAR.widthMm / 2 + BODY_MARGIN_MM, halfL = GuidePlanner.CAR.lengthMm / 2 + BODY_MARGIN_MM;
        int[] all = new int[GroundGrid.CELLS];
        int n = 0;
        for (int i = 0; i < GroundGrid.CELLS; i++) {
            if (!grid.seamless(i))
                continue;
            double x = GroundGrid.centreX(i), y = GroundGrid.centreY(i);
            if (Math.abs(x) < halfW && Math.abs(y) < halfL || Math.hypot(x, y) > REACH_MM)
                continue;
            all[n++] = i;
        }
        int[] sample = new int[(n + SAMPLE_STRIDE - 1) / SAMPLE_STRIDE];
        for (int k = 0, j = 0; k < n; k += SAMPLE_STRIDE)
            sample[j++] = all[k];
        cells = sample;
    }

    void reset() {
        previous = null;
        anchor = null;
    }

    boolean anchored() {
        return anchor != null;
    }

    /** This grid, taken at pose (start frame), becomes the ground anchor. */
    void anchor(short[] luma, double[] pose) {
        anchor = luma.clone();
        anchorPose = pose.clone();
    }

    void dropAnchor() {
        anchor = null;
    }

    /**
     * The pose (start frame) at which this grid lies back on the anchor, for a grid odometry puts
     * at pose; null when the anchor cannot tell (out of view, too close, no texture, too far off).
     */
    double[] fromAnchor(short[] luma, double[] pose) {
        if (anchor == null)
            return null;
        double[] prior = between(anchorPose, pose);
        if (Math.hypot(prior[0], prior[1]) < ANCHOR_MIN_TRAVEL_MM)
            return null;
        double[] m = search(luma, anchor, prior, ANCHOR_SEARCH_CELLS, 0, false);
        if (m == null || Math.hypot(m[0] - prior[0], m[1] - prior[1]) > ANCHOR_MAX_FIX_MM)
            return null;
        return compose(anchorPose, m);
    }

    /** Window half-width in cells for grids taken dtMs apart. */
    static int searchCells(long dtMs) {
        double mm = PRIOR_ERROR_MM_PER_S * Math.max(0, dtMs) / 1000;
        return (int) Math.max(MIN_SEARCH_CELLS, Math.min(MAX_SEARCH_CELLS, Math.ceil(mm / GroundGrid.CELL_MM) + 2));
    }

    /**
     * The motion from the previous grid to this one as {tx, ty, dh, cost}: a point p of the
     * current car frame sat at rot(dh) p + (tx, ty) in the previous car frame. prior: the same
     * motion predicted by odometry. Null for the first grid or when the images cannot tell.
     * This grid becomes the previous one either way.
     */
    double[] measure(short[] luma, double[] prior, long dtMs) {
        short[] before = previous;
        previous = luma.clone();
        if (before == null)
            return null;
        return search(luma, before, prior, searchCells(dtMs), dtMs, true);
    }

    private double[] search(short[] luma, short[] before, double[] prior, int s, long dtMs, boolean speedBand) {
        int side = 2 * s + 1;
        double[] costs = new double[side * side];
        double best = Double.POSITIVE_INFINITY, sum = 0;
        int bx = 0, by = 0, counted = 0;
        for (int ey = -s; ey <= s; ey++)
            for (int ex = -s; ex <= s; ex++) {
                double c = cost(luma, before, prior[2], prior[0] + ex * GroundGrid.CELL_MM, prior[1] + ey * GroundGrid.CELL_MM);
                costs[(ey + s) * side + ex + s] = c;
                if (Double.isNaN(c))
                    continue;
                sum += c;
                counted++;
                if (c < best) {
                    best = c;
                    bx = ex;
                    by = ey;
                }
            }
        if (counted < side * side / 2 || Double.isInfinite(best))
            return null;
        if (Math.abs(bx) == s || Math.abs(by) == s)
            return null;
        if (sum / counted - best < MIN_CONTRAST)
            return null;
        for (int ey = -s; ey <= s; ey++)
            for (int ex = -s; ex <= s; ex++) {
                double c = costs[(ey + s) * side + ex + s];
                if (Math.max(Math.abs(ex - bx), Math.abs(ey - by)) > AMBIGUOUS_CELLS && c < best + AMBIGUOUS_COST)
                    return null;
            }
        // The heading around the best shift, which may move by a cell when the car turns.
        double h = prior[2], tx = prior[0] + bx * GroundGrid.CELL_MM, ty = prior[1] + by * GroundGrid.CELL_MM;
        double steps = Math.round(HEADING_SPAN_DEG / HEADING_STEP_DEG);
        for (int k = (int) -steps; k <= steps; k++) {
            if (k == 0)
                continue;
            double hk = prior[2] + Math.toRadians(k * HEADING_STEP_DEG);
            for (int ey = -1; ey <= 1; ey++)
                for (int ex = -1; ex <= 1; ex++) {
                    double x = prior[0] + (bx + ex) * GroundGrid.CELL_MM, y = prior[1] + (by + ey) * GroundGrid.CELL_MM;
                    double c = cost(luma, before, hk, x, y);
                    if (c < best) {
                        best = c;
                        h = hk;
                        tx = x;
                        ty = y;
                    }
                }
        }
        // A fraction of a heading step, then the shift again at that heading, twice: a turn of
        // 0.96 degrees per grid taken as 0.75 drifted 3 degrees over a 1.8 m reverse (render check).
        double step = Math.toRadians(HEADING_STEP_DEG);
        for (int pass = 0; pass < 2; pass++) {
            h += step * vertex(cost(luma, before, h - step, tx, ty), best, cost(luma, before, h + step, tx, ty));
            best = cost(luma, before, h, tx, ty);
            int ox = 0, oy = 0;
            for (int ey = -1; ey <= 1; ey++)
                for (int ex = -1; ex <= 1; ex++) {
                    double c = cost(luma, before, h, tx + ex * GroundGrid.CELL_MM, ty + ey * GroundGrid.CELL_MM);
                    if (c < best) {
                        best = c;
                        ox = ex;
                        oy = ey;
                    }
                }
            tx += ox * GroundGrid.CELL_MM;
            ty += oy * GroundGrid.CELL_MM;
        }
        // A fraction of a cell on each axis, from the costs on either side.
        tx += GroundGrid.CELL_MM * vertex(cost(luma, before, h, tx - GroundGrid.CELL_MM, ty), best,
                cost(luma, before, h, tx + GroundGrid.CELL_MM, ty));
        ty += GroundGrid.CELL_MM * vertex(cost(luma, before, h, tx, ty - GroundGrid.CELL_MM), best,
                cost(luma, before, h, tx, ty + GroundGrid.CELL_MM));
        return !speedBand || agreesWithSpeed(tx, ty, prior, dtMs) ? new double[] { tx, ty, h, best } : null;
    }

    /** Is a travel of (tx, ty) one the speed allows, given the travel it predicted over dtMs? */
    static boolean agreesWithSpeed(double tx, double ty, double[] prior, long dtMs) {
        double seen = Math.hypot(tx, ty), told = Math.hypot(prior[0], prior[1]), slack = GroundGrid.CELL_MM / 2.0;
        return seen >= told - slack && seen <= told + SPEED_STEP_MM_PER_S * Math.max(0, dtMs) / 1000 + slack;
    }

    /** Offset of a parabola's lowest point from the middle sample, in samples (-0.5..0.5). */
    static double vertex(double left, double middle, double right) {
        double curve = left - 2 * middle + right;
        if (Double.isNaN(curve) || curve <= 0)
            return 0;
        return Math.max(-0.5, Math.min(0.5, (left - right) / (2 * curve)));
    }

    /** Mean capped luma difference for one motion hypothesis; NaN on too few overlapping cells. */
    private double cost(short[] luma, short[] before, double h, double tx, double ty) {
        double c = Math.cos(h), s = Math.sin(h);
        long sum = 0;
        int n = 0;
        for (int i : cells) {
            if (luma[i] < 0)
                continue;
            double x = GroundGrid.centreX(i), y = GroundGrid.centreY(i);
            int j = GroundGrid.cellAt(x * c - y * s + tx, x * s + y * c + ty);
            if (j < 0 || before[j] < 0 || grid.camera[j] != grid.camera[i])
                continue;
            sum += Math.min(CAP, Math.abs(luma[i] - before[j]));
            n++;
        }
        return n < MIN_SAMPLES ? Double.NaN : (double) sum / n;
    }

    /** Pose composition: a then b, poses {x, y, heading} as in ParkingScene.pose(). */
    static double[] compose(double[] a, double[] b) {
        double c = Math.cos(a[2]), s = Math.sin(a[2]);
        return new double[] { a[0] + b[0] * c - b[1] * s, a[1] + b[0] * s + b[1] * c, a[2] + b[2] };
    }

    /** The motion from pose a to pose b, in a's frame: compose(a, between(a, b)) = b. */
    static double[] between(double[] a, double[] b) {
        double c = Math.cos(-a[2]), s = Math.sin(-a[2]), dx = b[0] - a[0], dy = b[1] - a[1];
        return new double[] { dx * c - dy * s, dx * s + dy * c, b[2] - a[2] };
    }
}
