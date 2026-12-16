package com.drivehub.kamera.parking;

import java.util.ArrayList;
import java.util.List;

/**
 * Reeds-Shepp paths: the shortest ways for a car with a minimum turning radius, allowed to go
 * forwards and backwards, from one pose to another. Written from Reeds and Shepp (1990), with
 * the two formula corrections that every implementation carries (8.3 and 8.11).
 *
 * <p>Frame of this class: x forward, y left, heading counter-clockwise, all relative to the
 * start pose. Every candidate path is returned, not only the shortest, so that a caller can
 * drop those that hit an obstacle. Pure, testable on the JVM.
 */
final class ReedsShepp {
    static final char L = 'L', R = 'R', S = 'S';
    private static final double ZERO = 1e-9, HALF_PI = Math.PI / 2;

    /** One path. lengths are signed (negative = backwards), in units of the turning radius. */
    static final class Path {
        final char[] types;
        final double[] lengths;
        final double length;

        Path(String types, double... lengths) {
            this.types = types.toCharArray();
            this.lengths = lengths;
            double sum = 0;
            for (double l : lengths)
                sum += Math.abs(l);
            length = sum;
        }

        /** How many times the gear changes along the path. */
        int cusps() {
            int n = 0;
            double last = 0;
            for (double l : lengths) {
                if (Math.abs(l) < ZERO)
                    continue;
                if (last != 0 && Math.signum(l) != Math.signum(last))
                    n++;
                last = l;
            }
            return n;
        }

        @Override public String toString() {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < types.length; i++)
                b.append(types[i]).append(String.format(java.util.Locale.US, "%+.2f ", lengths[i]));
            return b.toString().trim();
        }
    }

    private ReedsShepp() {}

    /** Every path from (0,0,0) to (x,y,phi), x and y in units of the turning radius. */
    static List<Path> all(double x, double y, double phi) {
        List<Path> out = new ArrayList<>();
        csc(x, y, phi, out);
        ccc(x, y, phi, out);
        cccc(x, y, phi, out);
        ccsc(x, y, phi, out);
        ccscc(x, y, phi, out);
        return out;
    }

    /**
     * Poses along a path walked from (0,0,0), one every stepMm: {x, y, heading, direction}
     * with direction +1 forwards and -1 backwards. radiusMm scales the unit path.
     */
    static List<double[]> sample(Path path, double radiusMm, double stepMm) {
        List<double[]> out = new ArrayList<>();
        double x = 0, y = 0, h = 0, step = stepMm / radiusMm;
        out.add(new double[] { 0, 0, 0, path.lengths.length == 0 ? 1 : Math.signum(path.lengths[0]) });
        for (int i = 0; i < path.types.length; i++) {
            double len = path.lengths[i], dir = Math.signum(len), done = 0, total = Math.abs(len);
            while (done < total - ZERO) {
                double v = Math.min(step, total - done) * dir;
                switch (path.types[i]) {
                    case L:
                        x += Math.sin(h + v) - Math.sin(h);
                        y += -Math.cos(h + v) + Math.cos(h);
                        h += v;
                        break;
                    case R:
                        x += -Math.sin(h - v) + Math.sin(h);
                        y += Math.cos(h - v) - Math.cos(h);
                        h -= v;
                        break;
                    default:
                        x += v * Math.cos(h);
                        y += v * Math.sin(h);
                }
                done += Math.abs(v);
                out.add(new double[] { x * radiusMm, y * radiusMm, h, dir });
            }
        }
        return out;
    }

    private static double mod2pi(double x) {
        double v = x % (2 * Math.PI);
        if (v < -Math.PI)
            v += 2 * Math.PI;
        else if (v > Math.PI)
            v -= 2 * Math.PI;
        return v;
    }

    private static void add(List<Path> out, double[] tuv, String types, double... lengths) {
        if (tuv != null)
            out.add(new Path(types, lengths));
    }

    // 8.1
    private static double[] lpSpLp(double x, double y, double phi) {
        double u = Math.hypot(x - Math.sin(phi), y - 1 + Math.cos(phi));
        double t = Math.atan2(y - 1 + Math.cos(phi), x - Math.sin(phi));
        if (t < -ZERO)
            return null;
        double v = mod2pi(phi - t);
        return v >= -ZERO ? new double[] { t, u, v } : null;
    }

    // 8.2
    private static double[] lpSpRp(double x, double y, double phi) {
        double u1 = Math.pow(Math.hypot(x + Math.sin(phi), y - 1 - Math.cos(phi)), 2);
        double t1 = Math.atan2(y - 1 - Math.cos(phi), x + Math.sin(phi));
        if (u1 < 4)
            return null;
        double u = Math.sqrt(u1 - 4), t = mod2pi(t1 + Math.atan2(2, u)), v = mod2pi(t - phi);
        return t >= -ZERO && v >= -ZERO ? new double[] { t, u, v } : null;
    }

    private static void csc(double x, double y, double phi, List<Path> out) {
        double[] r;
        if ((r = lpSpLp(x, y, phi)) != null) add(out, r, "LSL", r[0], r[1], r[2]);
        if ((r = lpSpLp(-x, y, -phi)) != null) add(out, r, "LSL", -r[0], -r[1], -r[2]);
        if ((r = lpSpLp(x, -y, -phi)) != null) add(out, r, "RSR", r[0], r[1], r[2]);
        if ((r = lpSpLp(-x, -y, phi)) != null) add(out, r, "RSR", -r[0], -r[1], -r[2]);
        if ((r = lpSpRp(x, y, phi)) != null) add(out, r, "LSR", r[0], r[1], r[2]);
        if ((r = lpSpRp(-x, y, -phi)) != null) add(out, r, "LSR", -r[0], -r[1], -r[2]);
        if ((r = lpSpRp(x, -y, -phi)) != null) add(out, r, "RSL", r[0], r[1], r[2]);
        if ((r = lpSpRp(-x, -y, phi)) != null) add(out, r, "RSL", -r[0], -r[1], -r[2]);
    }

    // 8.3 (corrected)
    private static double[] lpRmL(double x, double y, double phi) {
        double xi = x - Math.sin(phi), eta = y - 1 + Math.cos(phi);
        double u1 = Math.hypot(xi, eta), theta = Math.atan2(eta, xi);
        if (u1 > 4)
            return null;
        double u = -2 * Math.asin(0.25 * u1), t = mod2pi(theta + 0.5 * u + Math.PI), v = mod2pi(phi - t + u);
        return t >= -ZERO && u <= ZERO ? new double[] { t, u, v } : null;
    }

    private static void ccc(double x, double y, double phi, List<Path> out) {
        double[] r;
        if ((r = lpRmL(x, y, phi)) != null) add(out, r, "LRL", r[0], r[1], r[2]);
        if ((r = lpRmL(-x, y, -phi)) != null) add(out, r, "LRL", -r[0], -r[1], -r[2]);
        if ((r = lpRmL(x, -y, -phi)) != null) add(out, r, "RLR", r[0], r[1], r[2]);
        if ((r = lpRmL(-x, -y, phi)) != null) add(out, r, "RLR", -r[0], -r[1], -r[2]);
        double xb = x * Math.cos(phi) + y * Math.sin(phi), yb = x * Math.sin(phi) - y * Math.cos(phi);
        if ((r = lpRmL(xb, yb, phi)) != null) add(out, r, "LRL", r[2], r[1], r[0]);
        if ((r = lpRmL(-xb, yb, -phi)) != null) add(out, r, "LRL", -r[2], -r[1], -r[0]);
        if ((r = lpRmL(xb, -yb, -phi)) != null) add(out, r, "RLR", r[2], r[1], r[0]);
        if ((r = lpRmL(-xb, -yb, phi)) != null) add(out, r, "RLR", -r[2], -r[1], -r[0]);
    }

    private static double[] tauOmega(double u, double v, double xi, double eta, double phi) {
        double delta = mod2pi(u - v), a = Math.sin(u) - Math.sin(delta), b = Math.cos(u) - Math.cos(delta) - 1;
        double t1 = Math.atan2(eta * a - xi * b, xi * a + eta * b);
        double t2 = 2 * (Math.cos(delta) - Math.cos(v) - Math.cos(u)) + 3;
        double tau = t2 < 0 ? mod2pi(t1 + Math.PI) : mod2pi(t1);
        return new double[] { tau, mod2pi(tau - u + v - phi) };
    }

    // 8.7
    private static double[] lpRupLumRm(double x, double y, double phi) {
        double xi = x + Math.sin(phi), eta = y - 1 - Math.cos(phi), rho = 0.25 * (2 + Math.hypot(xi, eta));
        if (rho > 1)
            return null;
        double u = Math.acos(rho);
        double[] tw = tauOmega(u, -u, xi, eta, phi);
        return tw[0] >= -ZERO && tw[1] <= ZERO ? new double[] { tw[0], u, tw[1] } : null;
    }

    // 8.8
    private static double[] lpRumLumRp(double x, double y, double phi) {
        double xi = x + Math.sin(phi), eta = y - 1 - Math.cos(phi), rho = (20 - xi * xi - eta * eta) / 16;
        if (rho < 0 || rho > 1)
            return null;
        double u = -Math.acos(rho);
        if (u < -HALF_PI)
            return null;
        double[] tw = tauOmega(u, u, xi, eta, phi);
        return tw[0] >= -ZERO && tw[1] >= -ZERO ? new double[] { tw[0], u, tw[1] } : null;
    }

    private static void cccc(double x, double y, double phi, List<Path> out) {
        double[] r;
        if ((r = lpRupLumRm(x, y, phi)) != null) add(out, r, "LRLR", r[0], r[1], -r[1], r[2]);
        if ((r = lpRupLumRm(-x, y, -phi)) != null) add(out, r, "LRLR", -r[0], -r[1], r[1], -r[2]);
        if ((r = lpRupLumRm(x, -y, -phi)) != null) add(out, r, "RLRL", r[0], r[1], -r[1], r[2]);
        if ((r = lpRupLumRm(-x, -y, phi)) != null) add(out, r, "RLRL", -r[0], -r[1], r[1], -r[2]);
        if ((r = lpRumLumRp(x, y, phi)) != null) add(out, r, "LRLR", r[0], r[1], r[1], r[2]);
        if ((r = lpRumLumRp(-x, y, -phi)) != null) add(out, r, "LRLR", -r[0], -r[1], -r[1], -r[2]);
        if ((r = lpRumLumRp(x, -y, -phi)) != null) add(out, r, "RLRL", r[0], r[1], r[1], r[2]);
        if ((r = lpRumLumRp(-x, -y, phi)) != null) add(out, r, "RLRL", -r[0], -r[1], -r[1], -r[2]);
    }

    // 8.9
    private static double[] lpRmSmLm(double x, double y, double phi) {
        double xi = x - Math.sin(phi), eta = y - 1 + Math.cos(phi);
        double rho = Math.hypot(xi, eta), theta = Math.atan2(eta, xi);
        if (rho < 2)
            return null;
        double r = Math.sqrt(rho * rho - 4), u = 2 - r, t = mod2pi(theta + Math.atan2(r, -2)),
                v = mod2pi(phi - HALF_PI - t);
        return t >= -ZERO && u <= ZERO && v <= ZERO ? new double[] { t, u, v } : null;
    }

    // 8.10
    private static double[] lpRmSmRm(double x, double y, double phi) {
        double xi = x + Math.sin(phi), eta = y - 1 - Math.cos(phi);
        double rho = Math.hypot(-eta, xi), theta = Math.atan2(xi, -eta);
        if (rho < 2)
            return null;
        double t = theta, u = 2 - rho, v = mod2pi(t + HALF_PI - phi);
        return t >= -ZERO && u <= ZERO && v <= ZERO ? new double[] { t, u, v } : null;
    }

    private static void ccsc(double x, double y, double phi, List<Path> out) {
        double[] r;
        double h = HALF_PI;
        if ((r = lpRmSmLm(x, y, phi)) != null) add(out, r, "LRSL", r[0], -h, r[1], r[2]);
        if ((r = lpRmSmLm(-x, y, -phi)) != null) add(out, r, "LRSL", -r[0], h, -r[1], -r[2]);
        if ((r = lpRmSmLm(x, -y, -phi)) != null) add(out, r, "RLSR", r[0], -h, r[1], r[2]);
        if ((r = lpRmSmLm(-x, -y, phi)) != null) add(out, r, "RLSR", -r[0], h, -r[1], -r[2]);
        if ((r = lpRmSmRm(x, y, phi)) != null) add(out, r, "LRSR", r[0], -h, r[1], r[2]);
        if ((r = lpRmSmRm(-x, y, -phi)) != null) add(out, r, "LRSR", -r[0], h, -r[1], -r[2]);
        if ((r = lpRmSmRm(x, -y, -phi)) != null) add(out, r, "RLSL", r[0], -h, r[1], r[2]);
        if ((r = lpRmSmRm(-x, -y, phi)) != null) add(out, r, "RLSL", -r[0], h, -r[1], -r[2]);
        double xb = x * Math.cos(phi) + y * Math.sin(phi), yb = x * Math.sin(phi) - y * Math.cos(phi);
        if ((r = lpRmSmLm(xb, yb, phi)) != null) add(out, r, "LSRL", r[2], r[1], -h, r[0]);
        if ((r = lpRmSmLm(-xb, yb, -phi)) != null) add(out, r, "LSRL", -r[2], -r[1], h, -r[0]);
        if ((r = lpRmSmLm(xb, -yb, -phi)) != null) add(out, r, "RSLR", r[2], r[1], -h, r[0]);
        if ((r = lpRmSmLm(-xb, -yb, phi)) != null) add(out, r, "RSLR", -r[2], -r[1], h, -r[0]);
        if ((r = lpRmSmRm(xb, yb, phi)) != null) add(out, r, "RSRL", r[2], r[1], -h, r[0]);
        if ((r = lpRmSmRm(-xb, yb, -phi)) != null) add(out, r, "RSRL", -r[2], -r[1], h, -r[0]);
        if ((r = lpRmSmRm(xb, -yb, -phi)) != null) add(out, r, "LSLR", r[2], r[1], -h, r[0]);
        if ((r = lpRmSmRm(-xb, -yb, phi)) != null) add(out, r, "LSLR", -r[2], -r[1], h, -r[0]);
    }

    // 8.11 (corrected)
    private static double[] lpRmSLmRp(double x, double y, double phi) {
        double xi = x + Math.sin(phi), eta = y - 1 - Math.cos(phi);
        double rho = Math.hypot(xi, eta);
        if (rho < 2)
            return null;
        double u = 4 - Math.sqrt(rho * rho - 4);
        if (u > ZERO)
            return null;
        double t = mod2pi(Math.atan2((4 - u) * xi - 2 * eta, -2 * xi + (u - 4) * eta)), v = mod2pi(t - phi);
        return t >= -ZERO && v >= -ZERO ? new double[] { t, u, v } : null;
    }

    private static void ccscc(double x, double y, double phi, List<Path> out) {
        double[] r;
        double h = HALF_PI;
        if ((r = lpRmSLmRp(x, y, phi)) != null) add(out, r, "LRSLR", r[0], -h, r[1], -h, r[2]);
        if ((r = lpRmSLmRp(-x, y, -phi)) != null) add(out, r, "LRSLR", -r[0], h, -r[1], h, -r[2]);
        if ((r = lpRmSLmRp(x, -y, -phi)) != null) add(out, r, "RLSRL", r[0], -h, r[1], -h, r[2]);
        if ((r = lpRmSLmRp(-x, -y, phi)) != null) add(out, r, "RLSRL", -r[0], h, -r[1], h, -r[2]);
    }
}
