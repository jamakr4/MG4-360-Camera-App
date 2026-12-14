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
    /**
     * Anchors along the manoeuvre: a new one each time the car is this far from all the others,
     * the oldest first when several are in view. A parking manoeuvre goes back and forth over
     * the ground it has seen, so the anchor taken at the lock comes back into view and wipes the
     * drift of the legs in between. Further than the reach, an anchor shares too little ground.
     */
    static final int MAX_ANCHORS = 8;
    static final double ANCHOR_SPACING_MM = 1200, ANCHOR_REACH_MM = 3000;
    /**
     * Anchors are compared on edges (the luma's local slope), not on luma: lines, kerbs and joints
     * keep their edges under reversing lights, a cloud or the night, their brightness does not.
     * The band round the body is left out: the car's own shadow moves with it.
     */
    static final double SHADOW_MARGIN_MM = 800;
    static final int EDGE_CAP = 60;
    /** The ground round the target is compared first, this far out of its box: the space itself. */
    static final double RING_MM = 1500;
    /** A fit this far below its window's mean cost is taken whole; a weaker one only in part. */
    static final double ANCHOR_FULL_CONTRAST = 12;

    private static final class Anchor {
        final short[] edges;
        final double[] pose;
        final int[] ring;

        Anchor(short[] edges, double[] pose, int[] ring) {
            this.edges = edges;
            this.pose = pose;
            this.ring = ring;
        }
    }

    private final GroundGrid grid;
    private final int[] cells, anchorCells;
    private short[] previous;
    private final java.util.List<Anchor> anchors = new java.util.ArrayList<>();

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
        cells = stride(all, n);
        anchorCells = select(null);
    }

    private static int[] stride(int[] all, int n) {
        int[] sample = new int[(n + SAMPLE_STRIDE - 1) / SAMPLE_STRIDE];
        for (int k = 0, j = 0; k < n; k += SAMPLE_STRIDE)
            sample[j++] = all[k];
        return sample;
    }

    /** Anchor cells: seamless, clear of the body and its shadow, in reach; near box when given. */
    private int[] select(double[][] box) {
        double halfW = GuidePlanner.CAR.widthMm / 2 + SHADOW_MARGIN_MM, halfL = GuidePlanner.CAR.lengthMm / 2 + SHADOW_MARGIN_MM;
        int[] all = new int[GroundGrid.CELLS];
        int n = 0;
        for (int i = 0; i < GroundGrid.CELLS; i++) {
            if (!grid.seamless(i))
                continue;
            double x = GroundGrid.centreX(i), y = GroundGrid.centreY(i);
            if (Math.abs(x) < halfW && Math.abs(y) < halfL || Math.hypot(x, y) > REACH_MM)
                continue;
            if (box != null && outside(box, x, y) > RING_MM)
                continue;
            all[n++] = i;
        }
        return stride(all, n);
    }

    /** Distance from (x, y) to a convex quad, 0 inside. */
    static double outside(double[][] q, double x, double y) {
        boolean in = true;
        double best = Double.POSITIVE_INFINITY, sign = 0;
        for (int i = 0; i < 4; i++) {
            double[] a = q[i], b = q[(i + 1) % 4];
            double ex = b[0] - a[0], ey = b[1] - a[1], l = ex * ex + ey * ey;
            double cross = ex * (y - a[1]) - ey * (x - a[0]);
            if (sign == 0)
                sign = Math.signum(cross);
            else if (cross != 0 && Math.signum(cross) != sign)
                in = false;
            double t = l == 0 ? 0 : Math.max(0, Math.min(1, ((x - a[0]) * ex + (y - a[1]) * ey) / l));
            best = Math.min(best, Math.hypot(x - a[0] - t * ex, y - a[1] - t * ey));
        }
        return in ? 0 : best;
    }

    /** The luma's local slope per cell (-1 where a neighbour is unseen or on another camera). */
    short[] edges(short[] luma) {
        short[] out = GroundGrid.empty();
        for (int i = 0; i < GroundGrid.CELLS; i++) {
            if (!grid.seamless(i))
                continue;
            int l = luma[i - 1], r = luma[i + 1], u = luma[i - GroundGrid.COLS], d = luma[i + GroundGrid.COLS];
            if (l < 0 || r < 0 || u < 0 || d < 0)
                continue;
            // Magnitude, not |dx| + |dy|: it must not change when the car turns.
            out[i] = (short) Math.round(Math.hypot(r - l, d - u));
        }
        return out;
    }

    void reset() {
        previous = null;
        anchors.clear();
    }

    boolean anchored() {
        return !anchors.isEmpty();
    }

    int anchorCount() {
        return anchors.size();
    }

    void anchor(short[] luma, double[] pose) {
        anchor(luma, pose, null);
    }

    /**
     * This grid, taken at pose (start frame), becomes an anchor unless one already lies within
     * the spacing or the list is full (the old ones carry the least drift). target: the target's
     * box in this grid's car frame, for the ring compared first; null for none.
     */
    void anchor(short[] luma, double[] pose, double[][] target) {
        if (anchors.size() >= MAX_ANCHORS)
            return;
        for (Anchor a : anchors)
            if (Math.hypot(a.pose[0] - pose[0], a.pose[1] - pose[1]) < ANCHOR_SPACING_MM)
                return;
        anchors.add(new Anchor(edges(luma), pose.clone(), target == null ? null : select(target)));
    }

    void dropAnchor() {
        anchors.clear();
    }

    /**
     * The pose (start frame) at which this grid lies back on an anchor, for a grid odometry puts
     * at pose, as {x, y, heading, weight 0..1}; null when no anchor can tell (out of view, too
     * close, no texture, too far off). The oldest anchor in reach is tried first, its ring round
     * the target before the whole view.
     */
    double[] fromAnchor(short[] luma, double[] pose) {
        if (anchors.isEmpty())
            return null;
        short[] e = edges(luma);
        int tries = 0;
        for (Anchor a : anchors) {
            double[] prior = between(a.pose, pose);
            double d = Math.hypot(prior[0], prior[1]);
            if (d < ANCHOR_MIN_TRAVEL_MM || d > ANCHOR_REACH_MM)
                continue;
            // Each try is up to ten searches: the head unit comes first.
            if (++tries > MAX_ANCHOR_TRIES)
                break;
            double[] m = a.ring == null ? null : turnedSearch(e, a.edges, prior, a.ring);
            if (m == null)
                m = turnedSearch(e, a.edges, prior, anchorCells);
            if (m == null || Math.hypot(m[0] - prior[0], m[1] - prior[1]) > ANCHOR_MAX_FIX_MM)
                continue;
            double[] p = compose(a.pose, m);
            return new double[] { p[0], p[1], p[2], Math.min(1, m[4] / ANCHOR_FULL_CONTRAST) };
        }
        return null;
    }

    /**
     * Edges are sharper than luma, so a heading off by a degree or two spoils the shift search
     * before the heading search can fix it: the shift is searched at a few headings round the
     * prior, the lowest cost wins.
     */
    private double[] turnedSearch(short[] e, short[] before, double[] prior, int[] sample) {
        double[] best = null;
        for (double dh : ANCHOR_HEADINGS_DEG) {
            double[] turned = { prior[0], prior[1], prior[2] + Math.toRadians(dh) };
            double[] m = search(e, before, turned, ANCHOR_SEARCH_CELLS, 0, false, sample, EDGE_CAP);
            if (m != null && (best == null || m[3] < best[3]))
                best = m;
        }
        return best;
    }

    static final double[] ANCHOR_HEADINGS_DEG = { 0, -1.5, 1.5, -3, 3 };
    /** Anchors tried per grid, oldest first. */
    static final int MAX_ANCHOR_TRIES = 2;

    /** The pose weight of the way from a to b: odometry a, a camera fit b trusted that much. */
    static double[] blend(double[] a, double[] b, double weight) {
        return new double[] { a[0] + weight * (b[0] - a[0]), a[1] + weight * (b[1] - a[1]),
                a[2] + weight * Math.IEEEremainder(b[2] - a[2], 2 * Math.PI) };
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
        return search(luma, before, prior, searchCells(dtMs), dtMs, true, cells, CAP);
    }

    /** {tx, ty, dh, cost, contrast}: contrast is how far the best fit sits below the window's mean. */
    private double[] search(short[] luma, short[] before, double[] prior, int s, long dtMs, boolean speedBand,
            int[] sample, int cap) {
        int side = 2 * s + 1;
        double[] costs = new double[side * side];
        double best = Double.POSITIVE_INFINITY, sum = 0;
        int bx = 0, by = 0, counted = 0;
        for (int ey = -s; ey <= s; ey++)
            for (int ex = -s; ex <= s; ex++) {
                double c = cost(sample, cap, luma, before, prior[2], prior[0] + ex * GroundGrid.CELL_MM, prior[1] + ey * GroundGrid.CELL_MM);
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
        double contrast = sum / counted - best;
        if (contrast < MIN_CONTRAST)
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
                    double c = cost(sample, cap, luma, before, hk, x, y);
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
            h += step * vertex(cost(sample, cap, luma, before, h - step, tx, ty), best, cost(sample, cap, luma, before, h + step, tx, ty));
            best = cost(sample, cap, luma, before, h, tx, ty);
            int ox = 0, oy = 0;
            for (int ey = -1; ey <= 1; ey++)
                for (int ex = -1; ex <= 1; ex++) {
                    double c = cost(sample, cap, luma, before, h, tx + ex * GroundGrid.CELL_MM, ty + ey * GroundGrid.CELL_MM);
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
        tx += GroundGrid.CELL_MM * vertex(cost(sample, cap, luma, before, h, tx - GroundGrid.CELL_MM, ty), best,
                cost(sample, cap, luma, before, h, tx + GroundGrid.CELL_MM, ty));
        ty += GroundGrid.CELL_MM * vertex(cost(sample, cap, luma, before, h, tx, ty - GroundGrid.CELL_MM), best,
                cost(sample, cap, luma, before, h, tx, ty + GroundGrid.CELL_MM));
        return !speedBand || agreesWithSpeed(tx, ty, prior, dtMs) ? new double[] { tx, ty, h, best, contrast } : null;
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
    private double cost(int[] sample, int cap, short[] luma, short[] before, double h, double tx, double ty) {
        double c = Math.cos(h), s = Math.sin(h);
        long sum = 0;
        int n = 0;
        for (int i : sample) {
            if (luma[i] < 0)
                continue;
            double x = GroundGrid.centreX(i), y = GroundGrid.centreY(i);
            int j = GroundGrid.cellAt(x * c - y * s + tx, x * s + y * c + ty);
            if (j < 0 || before[j] < 0 || grid.camera[j] != grid.camera[i])
                continue;
            sum += Math.min(cap, Math.abs(luma[i] - before[j]));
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
