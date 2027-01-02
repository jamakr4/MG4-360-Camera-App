package com.drivehub.kamera.dev;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;
import java.util.Locale;

public final class DevRuntimeLog {
    private static final int MAX_LINES = 120, MAX_LOAD_LINES = 60;
    private static final Object LOCK = new Object();
    private static final Deque<String> LINES = new ArrayDeque<>();
    /** Regular CPU readings, apart so that they never push the events out. */
    private static final Deque<String> LOAD_LINES = new ArrayDeque<>();
    private static final SimpleDateFormat TIME_FORMAT = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    private DevRuntimeLog() {
    }

    public static void add(String source, String message) {
        synchronized (LOCK) {
            // SimpleDateFormat is mutable; UI, recorder and takeover worker share this logger.
            String line = TIME_FORMAT.format(new Date()) + "  [" + source + "] " + message;
            LINES.addLast(line);
            while (LINES.size() > MAX_LINES) {
                LINES.removeFirst();
            }
        }
    }

    static void addLoad(String message) {
        synchronized (LOCK) {
            LOAD_LINES.addLast(TIME_FORMAT.format(new Date()) + "  " + message);
            while (LOAD_LINES.size() > MAX_LOAD_LINES) LOAD_LINES.removeFirst();
        }
    }

    public static String snapshot() {
        synchronized (LOCK) {
            if (LINES.isEmpty() && LOAD_LINES.isEmpty()) {
                return "No events yet";
            }
            StringBuilder sb = new StringBuilder();
            for (String line : LINES) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(line);
            }
            if (!LOAD_LINES.isEmpty()) {
                if (sb.length() > 0) sb.append("\n\n");
                sb.append("CPU by task, % of all cores:");
                for (String line : LOAD_LINES) sb.append('\n').append(line);
            }
            return sb.toString();
        }
    }

    public static void clear() {
        synchronized (LOCK) {
            LINES.clear();
            LOAD_LINES.clear();
        }
    }
}
