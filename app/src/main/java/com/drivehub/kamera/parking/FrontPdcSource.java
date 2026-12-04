package com.drivehub.kamera.parking;

import android.content.Context;
import android.os.SystemClock;
import com.drivehub.kamera.helper.vehiclesensors.CarApiFactory;
import com.drivehub.kamera.helper.vehiclesensors.CarServiceConnection;
import java.lang.reflect.Method;

/**
 * Front PDC through the "parkingassistance" car manager, read the way SAIC's own
 * vehiclesettingservice reads PDC_FRONT_REAR_STS: getGlobalProperty(Integer.class, id).
 * Unverified on the car: any failure yields no front sectors, never a stale value.
 */
final class FrontPdcSource implements PdcReader.FrontSource {
    /** FRT_LEFT / FRT_MID_LEFT / FRT_MID_RIGHT / FRT_RIGHT _OBS_SHOW, then FRT_OBS_CLOSEST_DISTANCE. */
    static final int[] IDS = { 0x2140b972, 0x2140b973, 0x2140b974, 0x2140b975, 0x2140b97a };
    private final CarServiceConnection connection;
    private Object manager;
    private Method getter;
    private boolean global, typed;
    private String readError = "";

    FrontPdcSource(Context context) {
        Context app = context.getApplicationContext();
        connection = new CarServiceConnection(() -> CarApiFactory.create(app), SystemClock::elapsedRealtime);
    }

    FrontPdcSource(CarServiceConnection connection) {
        this.connection = connection;
    }

    @Override public int[] read() {
        try {
            if (!connect())
                return null;
            int[] values = new int[IDS.length];
            int errors = 0;
            readError = "";
            for (int i = 0; i < IDS.length; i++) {
                values[i] = read(IDS[i]);
                if (values[i] == Integer.MIN_VALUE) {
                    errors++;
                    values[i] = -1;
                }
            }
            if (errors == IDS.length) {
                connection.failed(new IllegalStateException(readError));
                manager = null;
                getter = null;
                return null;
            }
            return values;
        } catch (Exception | LinkageError failure) {
            manager = null;
            getter = null;
            connection.failed(failure);
            return null;
        }
    }

    private boolean connect() throws Exception {
        if (manager != null)
            return true;
        if (!connection.ready())
            return false;
        Object found = connection.manager("parkingassistance");
        if (found == null)
            throw new IllegalStateException("No parkingassistance manager");
        Class<?> type = found.getClass();
        try {
            getter = type.getMethod("getGlobalProperty", Class.class, int.class);
            global = true;
        } catch (NoSuchMethodException notSaic) {
            global = false;
            try {
                getter = type.getMethod("getProperty", Class.class, int.class, int.class);
                typed = true;
            } catch (NoSuchMethodException older) {
                getter = type.getMethod("getProperty", int.class, int.class);
                typed = false;
            }
        }
        manager = found;
        connection.connected("parkingassistance");
        return true;
    }

    /** Integer.MIN_VALUE marks a failed read, -1 an unavailable value. */
    private int read(int id) {
        try {
            Object value = global ? getter.invoke(manager, Integer.class, id)
                    : typed ? getter.invoke(manager, Integer.class, id, 0) : getter.invoke(manager, id, 0);
            return PdcReader.decode(value, global || typed);
        } catch (Exception failure) {
            Throwable cause = CarServiceConnection.cause(failure);
            readError = "0x" + Integer.toHexString(id) + ": " + cause.getClass().getSimpleName() + ": "
                    + cause.getMessage();
            return Integer.MIN_VALUE;
        }
    }

    @Override public String diagnostic() {
        return "front " + connection.state() + (manager == null ? "" : global ? " / getGlobalProperty" : " / getProperty")
                + (readError.isEmpty() ? "" : " / " + readError);
    }

    @Override public void close() {
        manager = null;
        getter = null;
        readError = "";
        connection.close();
    }
}
