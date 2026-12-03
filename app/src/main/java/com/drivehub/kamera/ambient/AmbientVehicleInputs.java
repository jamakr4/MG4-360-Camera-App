package com.drivehub.kamera.ambient;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;

import com.drivehub.kamera.helper.vehiclesensors.CarApiFactory;
import com.drivehub.kamera.helper.vehiclesensors.CarServiceConnection;

import java.util.Locale;

/**
 * Read-only MG4 inputs. Each feed can fail independently on another firmware.
 */
final class AmbientVehicleInputs implements LocationListener {
    private static final int VEH_SIDE_LGHT = 0x21409323;
    private static final int AREA_GLOBAL = 0x01000000;
    private static final int IGNITION = 289412477;
    private static final long MAX_INCOMING_FIX_AGE = 7 * 86400000L;
    private static final long LOCATION_REFRESH_MS = 60000, LOCATION_RETRY_MS = 10000;
    private static final String[] LOCATION_PROVIDERS = { "fused", LocationManager.GPS_PROVIDER };
    private final CarServiceConnection car;
    private final LocationManager gps;
    private final SharedPreferences prefs;
    private final Context appContext;
    private final Looper looper;
    private final long[] renewLocationAfter = new long[LOCATION_PROVIDERS.length];
    private final String[] locationStatus = { "waiting", "waiting" };
    private long nextGpsCheck, nextVehicleCheck;
    double elevation = Double.NaN;
    Boolean lamp;
    int ignition;

    AmbientVehicleInputs(Context context, SharedPreferences prefs, Looper looper) {
        this.prefs = prefs;
        this.looper = looper;
        gps = context.getSystemService(LocationManager.class);
        appContext = context.getApplicationContext();
        car = new CarServiceConnection(() -> CarApiFactory.create(context), SystemClock::elapsedRealtime);
    }

    /** Fine or coarse is enough for the solar elevation; a revoked grant must not end in an exception. */
    private boolean locationGranted() {
        return appContext.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED
                || appContext.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    @android.annotation.SuppressLint("MissingPermission") // checked by locationGranted() just above the calls
    void update(long now) {
        if (now >= nextGpsCheck) {
            if (gps != null && !locationGranted()) {
                java.util.Arrays.fill(locationStatus, "no location permission");
            } else if (gps != null) {
                // Try fused directly
                for (int i = 0; i < LOCATION_PROVIDERS.length; i++) {
                    String provider = LOCATION_PROVIDERS[i];
                    String error = "";
                    try {
                        accept(gps.getLastKnownLocation(provider));
                    } catch (RuntimeException e) {
                        error = "cache " + e.getClass().getSimpleName() + "; ";
                    }
                    if (now >= renewLocationAfter[i]) {
                        try {
                            gps.requestLocationUpdates(provider, LOCATION_REFRESH_MS, 0, this, looper);
                            renewLocationAfter[i] = now + LOCATION_REFRESH_MS;
                        } catch (RuntimeException e) {
                            renewLocationAfter[i] = 0;
                            error += "updates " + e.getClass().getSimpleName();
                        }
                    }
                    locationStatus[i] = error + (renewLocationAfter[i] > now ? "listening" : "");
                }
            }
            long wall = System.currentTimeMillis();
            long fix = prefs.getLong("ambientFixTime", 0);
            // Keep the last accepted coordinates through signal loss and restarts.
            // Only the time advances for the solar calculation.
            elevation = fix > 0 && wall >= fix
                    ? SolarPosition.elevationDeg(prefs.getFloat("ambientLat", 0),
                            prefs.getFloat("ambientLon", 0), wall)
                    : Double.NaN;
            nextGpsCheck = now + (Double.isFinite(elevation) ? LOCATION_REFRESH_MS : LOCATION_RETRY_MS);
        }
        if (now < nextVehicleCheck)
            return;
        nextVehicleCheck = now + 1000;
        lamp = null;
        ignition = 0;
        try {
            if (!car.ready())
                return;
        } catch (Exception | LinkageError e) {
            car.failed(e);
            return;
        }
        try {
            Object manager = car.manager("property");
            if (manager != null) {
                int value = (int) manager.getClass().getMethod("getIntProperty", int.class, int.class)
                        .invoke(manager, VEH_SIDE_LGHT, AREA_GLOBAL);
                // SWi68 uses position-light state 3 for night; negative readings are unknown.
                if (value >= 0)
                    lamp = value == 3;
            }
        } catch (Exception | LinkageError ignored) {
        }
        try {
            Object manager = car.manager("sensor");
            if (manager == null)
                return;
            Object event = manager.getClass().getMethod("getLatestSensorEvent", int.class).invoke(manager, IGNITION);
            if (event != null) {
                int[] values = (int[]) event.getClass().getField("intValues").get(event);
                if (values != null && values.length > 0)
                    ignition = values[0];
            }
        } catch (Exception | LinkageError ignored) {
        }
    }

    private void accept(Location fix) {
        if (fix == null)
            return;
        double lat = fix.getLatitude(), lon = fix.getLongitude();
        long wall = System.currentTimeMillis();
        if (!Double.isFinite(lat) || Math.abs(lat) > 90 || !Double.isFinite(lon) || Math.abs(lon) > 180 ||
                (lat == 0 && lon == 0) || fix.getTime() > wall || wall - fix.getTime() > MAX_INCOMING_FIX_AGE ||
                fix.getTime() <= prefs.getLong("ambientFixTime", 0))
            return;
        prefs.edit().putFloat("ambientLat", (float) lat).putFloat("ambientLon", (float) lon)
                .putLong("ambientFixTime", fix.getTime())
                .putString("ambientFixProvider", fix.getProvider()).apply();
        elevation = SolarPosition.elevationDeg(lat, lon, wall);
    }

    String locationDiagnostic() {
        long fix = prefs.getLong("ambientFixTime", 0);
        long age = System.currentTimeMillis() - fix;
        String position = fix > 0 && age >= 0 ? String.format(Locale.ROOT, "%s · age %.0f s%s",
                prefs.getString("ambientFixProvider", "saved"), age / 1000.0,
                age > MAX_INCOMING_FIX_AGE ? " · cached" : "") : "no valid fix";
        if (gps == null)
            return "Location: unavailable · " + position;
        return "Location: " + position + " · fused " + locationStatus[0] + " · gps " + locationStatus[1];
    }

    @Override
    public void onLocationChanged(Location fix) {
        accept(fix);
    }

    @Override
    public void onProviderDisabled(String provider) {
        for (int i = 0; i < LOCATION_PROVIDERS.length; i++) {
            if (LOCATION_PROVIDERS[i].equals(provider)) {
                renewLocationAfter[i] = 0;
                locationStatus[i] = "disabled";
            }
        }
    }

    @Override
    public void onProviderEnabled(String provider) {
        nextGpsCheck = 0;
    }

    @Override
    public void onStatusChanged(String provider, int status, Bundle extras) {
    }

    void close() {
        if (gps != null) {
            try {
                gps.removeUpdates(this);
            } catch (RuntimeException ignored) {
            }
        }
        car.close();
    }
}
