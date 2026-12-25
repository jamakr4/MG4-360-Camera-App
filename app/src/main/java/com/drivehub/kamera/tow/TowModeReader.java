package com.drivehub.kamera.tow;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Lifecycle-owned polling. The main-thread watchdog also expires a stalled Binder read. */
public final class TowModeReader {
    interface Source {
        void connect(); // Main thread, binding only.
        TowMode.State read() throws Exception; // Worker thread, including all Binder transactions.
        void close(); // Main thread, unbinding only.
    }
    private static volatile TowMode.Sample latest = TowMode.Sample.EMPTY;
    public static TowMode.State latestState() { return latest.freshState(SystemClock.elapsedRealtime()); }

    private final Source source;
    private final Consumer<TowMode.State> listener;
    private final LongSupplier clock;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread thread = new HandlerThread("TowMode-reader");
    private final Handler io;
    private boolean running, closed, inFlight;
    private int generation;
    private long nextReadMs;
    private TowMode.Sample sample = TowMode.Sample.EMPTY;
    private TowMode.State published = TowMode.State.UNKNOWN;
    private final Runnable tick = this::tick;

    public TowModeReader(Context context, Consumer<TowMode.State> listener) {
        this(new OemTowModeSource(context), listener, SystemClock::elapsedRealtime);
    }
    TowModeReader(Source source, Consumer<TowMode.State> listener, LongSupplier clock) {
        this.source = source; this.listener = listener; this.clock = clock;
        thread.start(); io = new Handler(thread.getLooper());
    }
    public void start() {
        if (running || closed) return;
        running = true; generation++; nextReadMs = 0;
        main.post(tick);
    }
    public void stop() {
        if (!running) return;
        running = false; generation++;
        main.removeCallbacks(tick);
        source.close();
        sample = TowMode.Sample.EMPTY;
        publish(TowMode.State.UNKNOWN);
    }
    public void close() {
        if (closed) return;
        closed = true; stop(); thread.quitSafely();
    }
    private void publish(TowMode.State state) {
        latest = state == TowMode.State.UNKNOWN ? TowMode.Sample.EMPTY : sample;
        if (published != state) { published = state; listener.accept(state); }
    }
    private void tick() {
        if (!running) return;
        long now = clock.getAsLong();
        publish(sample.freshState(now));
        if (!running) return; // A listener can stop the reader while handling an expired sample.
        if (!inFlight && now >= nextReadMs) {
            nextReadMs = now + 1000;
            source.connect();
            inFlight = true;
            int token = generation;
            io.post(() -> {
                TowMode.State value;
                try { value = source.read(); }
                catch (Exception | LinkageError failure) { value = TowMode.State.UNKNOWN; }
                TowMode.Sample result = new TowMode.Sample(value, now);
                main.post(() -> {
                    inFlight = false;
                    if (!running || generation != token) return;
                    sample = result;
                    publish(sample.freshState(clock.getAsLong()));
                });
            });
        }
        main.postDelayed(tick, 250);
    }
}
