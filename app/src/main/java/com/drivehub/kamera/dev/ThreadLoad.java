package com.drivehub.kamera.dev;

import android.os.Process;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Which of the app's own tasks use the CPU, from /proc/self/task (always readable: it is this
 * process). Threads of one kind count together, e.g. capture-0 to capture-3 as capture. A thread
 * that ends between two readings is missing from the tasks but not from the app's total.
 */
public final class ThreadLoad {
    private static final int MAX_TASKS = 8;

    static final class Task {
        final String name;
        final long ticks;

        Task(String name, long ticks) {
            this.name = name;
            this.ticks = ticks;
        }
    }

    private Map<Integer, Task> previous;
    private long previousMs, previousAppMs;

    /** Off the main thread. Logs the use since the previous call; the first call only starts. */
    public void log(double cpuPercent, String pace) {
        Map<Integer, Task> tasks = read();
        long now = SystemClock.elapsedRealtime(), app = Process.getElapsedCpuTime();
        if (previous != null && now > previousMs) {
            double available = (now - previousMs) * (double) Math.max(1, Runtime.getRuntime().availableProcessors());
            double tickMs = 1000d / Math.max(1, Os.sysconf(OsConstants._SC_CLK_TCK));
            DevRuntimeLog.addLoad(String.format(Locale.US, "all %s, app %.0f%%, pace %s: ",
                    Double.isNaN(cpuPercent) ? "?" : Math.round(cpuPercent) + "%",
                    100 * (app - previousAppMs) / available, pace)
                    + describe(previous, tasks, 100 * tickMs / available));
        }
        previous = tasks;
        previousMs = now;
        previousAppMs = app;
    }

    private static Map<Integer, Task> read() {
        Map<Integer, Task> tasks = new HashMap<>();
        String[] ids = new File("/proc/self/task").list();
        if (ids == null) return tasks;
        int main = Process.myPid();
        for (String id : ids) {
            try (BufferedReader reader = new BufferedReader(new FileReader("/proc/self/task/" + id + "/stat"))) {
                int tid = Integer.parseInt(id);
                Task task = parse(reader.readLine());
                if (task != null) tasks.put(tid, tid == main ? new Task("main", task.ticks) : task);
            } catch (java.io.IOException | NumberFormatException ended) {
                // The thread ended meanwhile.
            }
        }
        return tasks;
    }

    /** "tid (name) state ..." with user and system time as fields 14 and 15; the name may hold anything. */
    static Task parse(String stat) {
        if (stat == null) return null;
        int open = stat.indexOf('('), close = stat.lastIndexOf(')');
        if (open < 0 || close < open) return null;
        String[] fields = stat.substring(close + 1).trim().split("\\s+");
        if (fields.length < 13) return null;
        try {
            return new Task(kind(stat.substring(open + 1, close)),
                    Long.parseLong(fields[11]) + Long.parseLong(fields[12]));
        } catch (NumberFormatException unreadable) {
            return null;
        }
    }

    /** The name without its trailing number. */
    static String kind(String name) {
        String kind = name.replaceFirst("[\\s\\d_:#-]+$", "");
        return kind.isEmpty() ? name : kind;
    }

    /** The busiest kinds of task first, with their number of threads. */
    static String describe(Map<Integer, Task> before, Map<Integer, Task> after, double percentPerTick) {
        Map<String, long[]> kinds = new HashMap<>();
        for (Map.Entry<Integer, Task> entry : after.entrySet()) {
            Task task = entry.getValue(), old = before.get(entry.getKey());
            // A lower count means the system gave the number to a new thread.
            long used = old == null || old.ticks > task.ticks ? task.ticks : task.ticks - old.ticks;
            if (used == 0) continue;
            long[] sum = kinds.computeIfAbsent(task.name, name -> new long[2]);
            sum[0] += used;
            sum[1]++;
        }
        List<Map.Entry<String, long[]>> sorted = new ArrayList<>(kinds.entrySet());
        sorted.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
        StringBuilder text = new StringBuilder();
        for (Map.Entry<String, long[]> kind : sorted.subList(0, Math.min(MAX_TASKS, sorted.size()))) {
            if (text.length() > 0) text.append(", ");
            text.append(kind.getKey());
            if (kind.getValue()[1] > 1) text.append(" x").append(kind.getValue()[1]);
            text.append(String.format(Locale.US, " %.1f", kind.getValue()[0] * percentPerTick));
        }
        return text.length() == 0 ? "no task" : text.toString();
    }
}
