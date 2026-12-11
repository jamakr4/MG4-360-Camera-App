package com.drivehub.kamera.parking;

import java.util.Locale;

/** One CSV row every 100 ms of a manoeuvre: what the recorder writes and the replay reads. */
public final class ManoeuvreLog {
    public static final String HEADER = "t_ms,gear,speed_kmh,steer_deg,"
            + "whl_l_drvn,whl_l_non,whl_r_drvn,whl_r_non,valid_l_drvn,valid_l_non,valid_r_drvn,valid_r_non,"
            + "rear_l,rear_ml,rear_mr,rear_r,rear_cm,front_l,front_ml,front_mr,front_r,front_cm";
    static final int COLUMNS = 22;

    public final long tMs;
    public final int gear;
    public final float speedKmh, steerDeg;
    /** L driven, L non-driven, R driven, R non-driven, then their four validity flags. */
    public final float[] wheels;
    public final PdcSnapshot pdc;

    public ManoeuvreLog(long tMs, int gear, float speedKmh, float steerDeg, float[] wheels, PdcSnapshot pdc) {
        if (wheels.length != 8)
            throw new IllegalArgumentException("Four speeds and four validity flags");
        this.tMs = tMs;
        this.gear = gear;
        this.speedKmh = speedKmh;
        this.steerDeg = steerDeg;
        this.wheels = wheels.clone();
        this.pdc = pdc;
    }

    public float rearLeftKmh() { return wheels[0]; }

    public float rearRightKmh() { return wheels[2]; }

    public String format() {
        StringBuilder out = new StringBuilder().append(tMs).append(',').append(gear).append(',')
                .append(number(speedKmh)).append(',').append(number(steerDeg));
        for (int i = 0; i < 4; i++)
            out.append(',').append(number(wheels[i]));
        for (int i = 4; i < 8; i++)
            out.append(',').append((int) wheels[i]);
        for (int i = 0; i < 4; i++)
            out.append(',').append(pdc.level(i));
        out.append(',').append(pdc.closestCm);
        for (int i = 0; i < 4; i++)
            out.append(',').append(pdc.frontLevel(i));
        return out.append(',').append(pdc.frontClosestCm).toString();
    }

    /** Null for the header, a blank or a malformed line. */
    public static ManoeuvreLog parse(String line) {
        if (line == null || line.startsWith("t_ms"))
            return null;
        String[] f = line.trim().split(",", -1);
        if (f.length != COLUMNS)
            return null;
        try {
            float[] wheels = new float[8];
            for (int i = 0; i < 8; i++)
                wheels[i] = Float.parseFloat(f[4 + i]);
            int[] rear = new int[4], front = new int[4];
            for (int i = 0; i < 4; i++) {
                rear[i] = Integer.parseInt(f[12 + i]);
                front[i] = Integer.parseInt(f[17 + i]);
            }
            long t = Long.parseLong(f[0]);
            PdcSnapshot pdc = new PdcSnapshot(rear, Integer.parseInt(f[16]), front, Integer.parseInt(f[21]), -1, t);
            return new ManoeuvreLog(t, Integer.parseInt(f[1]), Float.parseFloat(f[2]), Float.parseFloat(f[3]), wheels, pdc);
        } catch (NumberFormatException malformed) {
            return null;
        }
    }

    private static String number(float value) {
        return Float.isNaN(value) ? "NaN" : String.format(Locale.US, "%.2f", value);
    }
}
