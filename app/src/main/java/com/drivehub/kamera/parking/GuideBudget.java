package com.drivehub.kamera.parking;

/**
 * Keeps the guide's camera work from ever weighing on the head unit. Every vision cycle reports
 * the CPU time it used; above MAX_SHARE of one core the cycles space out, and if they still
 * cost too much at the slowest pace, motion stereo (the dearest part) switches off for the rest
 * of the manoeuvre. A busy head unit (load average above MAX_LOAD, or CPU above MAX_CPU_PERCENT
 * where the load average cannot be read) skips vision altogether.
 * Planning is not throttled here: it is cheap and the driver needs it.
 */
final class GuideBudget {
    /** All vision work together stays under this share of one CPU core. */
    static final double MAX_SHARE = 0.05;
    static final long MIN_PERIOD_MS = 250, MAX_PERIOD_MS = 4000, START_PERIOD_MS = 500;
    /** MT2712: six cores. Above this one-minute load the head unit is busy enough. */
    static final double MAX_LOAD = 4.0;
    /** The same limit where the load average is unreadable: use of all cores together, percent. */
    static final double MAX_CPU_PERCENT = 85;

    private long periodMs = START_PERIOD_MS;
    private boolean stereo = true;
    private int overruns;
    private double share;

    synchronized long periodMs() {
        return periodMs;
    }

    synchronized boolean stereoAllowed() {
        return stereo;
    }

    synchronized double share() {
        return share;
    }

    /** One vision cycle used cpuNs of CPU, all threads together. */
    synchronized void spent(long cpuNs) {
        double s = cpuNs / 1e6 / periodMs;
        share = share == 0 ? s : 0.7 * share + 0.3 * s;
        if (share > MAX_SHARE) {
            if (periodMs < MAX_PERIOD_MS)
                periodMs = Math.min(MAX_PERIOD_MS, periodMs * 2);
            else if (++overruns >= 3)
                stereo = false;
        } else {
            overruns = 0;
            if (share < MAX_SHARE / 3)
                periodMs = Math.max(MIN_PERIOD_MS, periodMs * 3 / 4);
        }
    }

    /** cpuPercent decides when the load is NaN (unreadable). Both NaN allows: the CPU share cap still holds. */
    static boolean visionAllowed(double loadAverage, double cpuPercent) {
        return Double.isNaN(loadAverage) ? !(cpuPercent > MAX_CPU_PERCENT) : loadAverage <= MAX_LOAD;
    }

    /** The one-minute load average, or NaN. */
    static double loadAverage() {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/loadavg"))) {
            String line = r.readLine();
            return line == null ? Double.NaN : Double.parseDouble(line.split(" ")[0]);
        } catch (Exception unreadable) {
            return Double.NaN;
        }
    }
}
