package com.drivehub.kamera.ambient;

/**
 * Sonnenhöhe (Elevation) nach dem NOAA-Algorithmus (Meeus, vereinfacht).
 * Keine Abhängigkeiten, keine Sonderfälle für Polartag/-nacht nötig.
 */
public final class SolarPosition {

    private SolarPosition() {}

    /**
     * @param latDeg      Breite in Grad (Nord positiv)
     * @param lonDeg      Länge in Grad (Ost positiv)
     * @param epochMillis Wall-Clock-Zeit in UTC (System.currentTimeMillis())
     * @return Elevation in Grad inkl. atmosphärischer Refraktion
     */
    public static double elevationDeg(double latDeg, double lonDeg, long epochMillis) {
        double jd = epochMillis / 86_400_000.0 + 2440587.5;
        double t = (jd - 2451545.0) / 36525.0;

        double l0 = norm360(280.46646 + t * (36000.76983 + t * 0.0003032));
        double m = 357.52911 + t * (35999.05029 - 0.0001537 * t);
        double e = 0.016708634 - t * (0.000042037 + 0.0000001267 * t);

        double mRad = Math.toRadians(m);
        double c = Math.sin(mRad) * (1.914602 - t * (0.004817 + 0.000014 * t))
                + Math.sin(2 * mRad) * (0.019993 - 0.000101 * t)
                + Math.sin(3 * mRad) * 0.000289;

        double omega = Math.toRadians(125.04 - 1934.136 * t);
        double lambda = Math.toRadians(l0 + c - 0.00569 - 0.00478 * Math.sin(omega));

        double eps0 = 23 + (26 + (21.448 - t * (46.815 + t * (0.00059 - t * 0.001813))) / 60) / 60;
        double eps = Math.toRadians(eps0 + 0.00256 * Math.cos(omega));

        double decl = Math.asin(Math.sin(eps) * Math.sin(lambda));

        // Zeitgleichung in Minuten
        double y = Math.pow(Math.tan(eps / 2), 2);
        double l0Rad = Math.toRadians(l0);
        double eqTime = 4 * Math.toDegrees(
                y * Math.sin(2 * l0Rad)
                - 2 * e * Math.sin(mRad)
                + 4 * e * y * Math.sin(mRad) * Math.cos(2 * l0Rad)
                - 0.5 * y * y * Math.sin(4 * l0Rad)
                - 1.25 * e * e * Math.sin(2 * mRad));

        double utcMinutes = Math.floorMod(epochMillis, 86_400_000L) / 60_000.0;
        double trueSolarTime = norm(utcMinutes + eqTime + 4 * lonDeg, 1440);
        double hourAngle = Math.toRadians(trueSolarTime / 4 - 180);

        double lat = Math.toRadians(latDeg);
        double cosZenith = Math.sin(lat) * Math.sin(decl)
                + Math.cos(lat) * Math.cos(decl) * Math.cos(hourAngle);
        cosZenith = Math.max(-1, Math.min(1, cosZenith));
        double elevation = 90 - Math.toDegrees(Math.acos(cosZenith));

        return elevation + refraction(elevation);
    }

    /** Refraktionskorrektur (NOAA). Am Horizont ca. +0,57°. */
    private static double refraction(double elev) {
        if (elev > 85) return 0;
        double te = Math.tan(Math.toRadians(elev));
        double arcSec;
        if (elev > 5) {
            arcSec = 58.1 / te - 0.07 / Math.pow(te, 3) + 0.000086 / Math.pow(te, 5);
        } else if (elev > -0.575) {
            arcSec = 1735 + elev * (-518.2 + elev * (103.4 + elev * (-12.79 + elev * 0.711)));
        } else {
            arcSec = -20.774 / te;
        }
        return arcSec / 3600.0;
    }

    private static double norm360(double x) { return norm(x, 360); }

    private static double norm(double x, double mod) {
        double r = x % mod;
        return r < 0 ? r + mod : r;
    }
}
