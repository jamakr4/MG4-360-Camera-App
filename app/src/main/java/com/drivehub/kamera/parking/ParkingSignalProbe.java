package com.drivehub.kamera.parking;

import android.content.Context;
import android.os.SystemClock;
import com.drivehub.kamera.helper.vehiclesensors.CarApiFactory;
import com.drivehub.kamera.helper.vehiclesensors.CarServiceConnection;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

/**
 * Read-only survey of parking signals the app does not use yet (#153, #154, #155).
 * Property ids come from the SWI68 firmware's own name table; whether this head
 * unit answers them is what the probe is for. It never writes anything.
 */
public final class ParkingSignalProbe {
    static final int[] IDS = {
            0x2140b972, 0x2140b973, 0x2140b974, 0x2140b975, // FRT_LEFT / MID_LEFT / MID_RIGHT / RIGHT _OBS_SHOW
            0x2140b97a,                                     // FRT_OBS_CLOSEST_DISTANCE
            0x2140b950, 0x2140b953, 0x2140b954,             // APA_STS, APA_AUTO_PARKING_MODE, APA_AUTO_PARKING_INFO_DSP
            0x2140b951, 0x2140b952,                         // APA_PARKING_OUT_IN_OPTIONS, APA_PARKING_LEFT_RIGHT_OPTIONS
            0x2160b955,                                     // APA_PARKING_PROGRESS_BAR (float)
            0x2140b956, 0x2140b957, 0x2140b958, 0x2140b959, // APA_PARKING_SPACE_LENGTH / X / Y / AZIMUTH: a slot found
            0x2140b95a,                                     // APA_PAUSE_TIMER
            0x2140b970, 0x2140b971,                         // PDC_FRONT_REAR_STS, SENSOR_QUANTITY_INFO_INITIAL
            // Node-availability block read by vehiclesettingservice VehicleConditionBinder. BMS and VCU
            // exist on every MG4: their value tells what APA's value means (present or absent).
            0x2140157e, 0x2140157f, 0x21401580, 0x21401581, // AC, BCM, SCS, APA _AVLBLY
            0x21401582, 0x21401583, 0x21401584, 0x21401585, // PEPS, FVCM, PLCM, BMS _AVLBLY
            0x21401586, 0x21401587, 0x21401588, 0x214015a7, // HCU, RADAR, MSM, VCU _AVLBLY
            0x11510306,                                     // WHEEL_TICK (AOSP, int64 vector)
            0x2160a1cc, 0x2160a1cd, 0x2160a1ce, 0x2160a1cf, // WHL_GND_VEL_L_DRVN / L_NON_DRVN / R_DRVN / R_NON_DRVN
            0x2140a1d3, 0x2140a1d4, 0x2140a1d5, 0x2140a1d6, // their _V validity flags
    };
    static final String[] NAMES = {
            "FRT_LEFT_OBS_SHOW", "FRT_MID_LEFT_OBS_SHOW", "FRT_MID_RIGHT_OBS_SHOW", "FRT_RIGHT_OBS_SHOW",
            "FRT_OBS_CLOSEST_DISTANCE", "APA_STS", "APA_AUTO_PARKING_MODE", "APA_AUTO_PARKING_INFO_DSP",
            "APA_PARKING_OUT_IN_OPTIONS", "APA_PARKING_LEFT_RIGHT_OPTIONS", "APA_PARKING_PROGRESS_BAR",
            "APA_PARKING_SPACE_LENGTH", "APA_PARKING_SPACE_X", "APA_PARKING_SPACE_Y", "APA_PARKING_SPACE_AZIMUTH",
            "APA_PAUSE_TIMER", "PDC_FRONT_REAR_STS", "SENSOR_QUANTITY_INFO_INITIAL",
            "AC_AVLBLY", "BCM_AVLBLY", "SCS_AVLBLY", "APA_AVLBLY", "PEPS_AVLBLY", "FVCM_AVLBLY", "PLCM_AVLBLY",
            "BMS_AVLBLY", "HCU_AVLBLY", "RADAR_AVLBLY", "MSM_AVLBLY", "VCU_AVLBLY",
            "WHEEL_TICK",
            "WHL_GND_VEL_L_DRVN", "WHL_GND_VEL_L_NON_DRVN", "WHL_GND_VEL_R_DRVN", "WHL_GND_VEL_R_NON_DRVN",
            "WHL_GND_VEL_L_DRVN_V", "WHL_GND_VEL_L_NON_DRVN_V", "WHL_GND_VEL_R_DRVN_V", "WHL_GND_VEL_R_NON_DRVN_V",
    };
    private static final long CONNECT_TIMEOUT_MS = 6000, MIN_INTERVAL_MS = 5000;

    private static volatile String result = "Parking signal probe: not run (open Dev status)";
    private static volatile boolean running;
    private static volatile long lastRunMs;

    private ParkingSignalProbe() {
    }

    public static String result() {
        return result;
    }

    /** Starts one background survey unless one ran in the last few seconds. */
    public static void refresh(Context context) {
        long now = SystemClock.elapsedRealtime();
        if (running || (lastRunMs > 0 && now - lastRunMs < MIN_INTERVAL_MS))
            return;
        running = true;
        lastRunMs = now;
        Context app = context.getApplicationContext();
        new Thread(() -> {
            try {
                result = "Parking signal probe (read-only):\n" + carProperties(app) + AroundViewProbe.read(app)
                        + avmSystemProperties();
            } finally {
                running = false;
            }
        }, "Parking-signal-probe").start();
    }

    private static String carProperties(Context app) {
        CarServiceConnection connection = new CarServiceConnection(() -> CarApiFactory.create(app),
                SystemClock::elapsedRealtime);
        StringBuilder out = new StringBuilder();
        try {
            long deadline = SystemClock.elapsedRealtime() + CONNECT_TIMEOUT_MS;
            while (!connection.ready()) {
                if (SystemClock.elapsedRealtime() > deadline)
                    return "car: " + connection.state() + "\n";
                SystemClock.sleep(100);
            }
            for (String service : new String[] { "property", "parkingassistance" }) {
                Object manager;
                try {
                    manager = connection.manager(service);
                } catch (Exception | LinkageError failure) {
                    out.append("car/").append(service).append(": ").append(describe(failure)).append('\n');
                    continue;
                }
                if (manager == null) {
                    out.append("car/").append(service).append(": no manager\n");
                    continue;
                }
                for (int i = 0; i < IDS.length; i++)
                    out.append("car/").append(service).append(' ').append(NAMES[i]).append(" 0x")
                            .append(Integer.toHexString(IDS[i])).append(" = ").append(read(manager, IDS[i]))
                            .append('\n');
            }
        } catch (Exception | LinkageError failure) {
            out.append("car: ").append(describe(failure)).append('\n');
        } finally {
            connection.close();
        }
        return out.toString();
    }

    /** VehiclePropertyType bits of the id pick the value class. */
    static Class<?> valueType(int id) {
        switch (id & 0x00ff0000) {
            case 0x00600000: return Float.class;
            case 0x00510000: return Long[].class;
            case 0x00410000: return Integer[].class;
            default: return Integer.class;
        }
    }

    /** SAIC's own services call getGlobalProperty(Class, id); AOSP has getProperty. */
    private static String read(Object manager, int id) {
        Class<?> type = valueType(id);
        try {
            Object value;
            try {
                value = manager.getClass().getMethod("getGlobalProperty", Class.class, int.class)
                        .invoke(manager, type, id);
            } catch (NoSuchMethodException notSaic) {
                try {
                    value = manager.getClass().getMethod("getProperty", Class.class, int.class, int.class)
                            .invoke(manager, type, id, 0);
                } catch (NoSuchMethodException older) {
                    value = manager.getClass().getMethod("getProperty", int.class, int.class).invoke(manager, id, 0);
                }
            }
            return format(value);
        } catch (Exception | LinkageError failure) {
            return describe(failure);
        }
    }

    /** Prints a bare value, or a CarPropertyValue's status, timestamp and value. */
    static String format(Object value) {
        if (value == null)
            return "null";
        if (value.getClass().isArray())
            return arrayText(value);
        try {
            Object status = value.getClass().getMethod("getStatus").invoke(value);
            Object stamp = value.getClass().getMethod("getTimestamp").invoke(value);
            Object raw = value.getClass().getMethod("getValue").invoke(value);
            return "status=" + status + " t=" + stamp + " value=" + format(raw);
        } catch (Exception notPropertyValue) {
            return String.valueOf(value);
        }
    }

    private static String arrayText(Object array) {
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < Array.getLength(array); i++)
            out.append(i == 0 ? "" : ",").append(Array.get(array, i));
        return out.append(']').toString();
    }

    private static String describe(Throwable failure) {
        Throwable cause = CarServiceConnection.cause(failure);
        return cause.getClass().getSimpleName() + ": " + cause.getMessage();
    }

    /** Every arcsoft.avm.* system property, to find the AVM's own front PDC names. */
    private static String avmSystemProperties() {
        StringBuilder out = new StringBuilder();
        try {
            Process process = new ProcessBuilder("getprop").redirectErrorStream(true).start();
            try (BufferedReader lines = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = lines.readLine()) != null)
                    if (line.startsWith("[arcsoft.avm."))
                        out.append("prop ").append(line).append('\n');
            }
            process.waitFor();
        } catch (Exception failure) {
            out.append("getprop: ").append(describe(failure)).append('\n');
        }
        return out.length() == 0 ? "getprop: no arcsoft.avm.* property\n" : out.toString();
    }
}
