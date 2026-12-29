package com.drivehub.kamera.parking;

import android.content.Context;
import android.os.SystemClock;
import com.drivehub.kamera.helper.vehiclesensors.CarApiFactory;
import com.drivehub.kamera.helper.vehiclesensors.CarServiceConnection;
import java.lang.reflect.Method;

/**
 * The four wheel ground speeds the SWI68 property table lists (WHL_GND_VEL_*, float) and
 * their validity flags. Unit and sign are unconfirmed; the recorder keeps the raw values.
 */
final class WheelSpeedSource {
    /** L driven, L non-driven, R driven, R non-driven. The MG4 drives its rear wheels. */
    static final int[] SPEED_IDS = { 0x2160a1cc, 0x2160a1cd, 0x2160a1ce, 0x2160a1cf };
    static final int[] VALID_IDS = { 0x2140a1d3, 0x2140a1d4, 0x2140a1d5, 0x2140a1d6 };
    private final CarServiceConnection connection;
    private Object manager;
    private Method getter;
    private boolean global;
    private String state = "idle";

    WheelSpeedSource(Context context) {
        Context app = context.getApplicationContext();
        connection = new CarServiceConnection(() -> CarApiFactory.create(app), SystemClock::elapsedRealtime);
    }

    /** speeds[4] then valid[4] (1, 0, or -1 unknown); null when no route answers. */
    float[] read() {
        try {
            if (!connect())
                return null;
            float[] out = new float[8];
            int failures = 0;
            for (int i = 0; i < 4; i++) {
                Float speed = value(SPEED_IDS[i], Float.class);
                Integer valid = value(VALID_IDS[i], Integer.class);
                if (speed == null)
                    failures++;
                out[i] = speed == null ? Float.NaN : speed;
                out[4 + i] = valid == null ? -1 : valid;
            }
            if (failures == 4) {
                state = "no wheel speed answered";
                connection.failed(new IllegalStateException(state));
                manager = null;
                return null;
            }
            state = connection.state();
            return out;
        } catch (Exception | LinkageError failure) {
            manager = null;
            connection.failed(failure);
            state = connection.state();
            return null;
        }
    }

    private boolean connect() throws Exception {
        if (manager != null)
            return true;
        if (!connection.ready())
            return false;
        for (String name : new String[] { "property", "parkingassistance" }) {
            Object found = connection.manager(name);
            if (found == null)
                continue;
            try {
                getter = found.getClass().getMethod("getGlobalProperty", Class.class, int.class);
                global = true;
            } catch (NoSuchMethodException notSaic) {
                try {
                    getter = found.getClass().getMethod("getProperty", Class.class, int.class, int.class);
                    global = false;
                } catch (NoSuchMethodException none) {
                    continue;
                }
            }
            manager = found;
            connection.connected(name);
            return true;
        }
        throw new IllegalStateException("No property manager with a typed getter");
    }

    @SuppressWarnings("unchecked")
    private <T> T value(int id, Class<T> type) {
        try {
            Object value = global ? getter.invoke(manager, type, id) : getter.invoke(manager, type, id, 0);
            if (type.isInstance(value))
                return (T) value;
            if (value == null)
                return null;
            Object status = value.getClass().getMethod("getStatus").invoke(value);
            if (!(status instanceof Number) || ((Number) status).intValue() != 0)
                return null;
            Object raw = value.getClass().getMethod("getValue").invoke(value);
            return type.isInstance(raw) ? (T) raw : null;
        } catch (Exception failure) {
            return null;
        }
    }

    String diagnostic() {
        return "wheels " + state;
    }

    void close() {
        manager = null;
        getter = null;
        connection.close();
        state = "idle";
    }
}
