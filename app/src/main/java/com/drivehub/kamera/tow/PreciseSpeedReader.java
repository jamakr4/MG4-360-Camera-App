package com.drivehub.kamera.tow;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import java.util.Locale;

/** Lifecycle-bound 20 Hz reader; all Car API/IPC work runs on its own worker. */
public final class PreciseSpeedReader {
    public static final int PROPERTY=0x11600207;
    public static final long POLL_MS=50;
    public interface Listener { void sample(SpeedSample snapshot); }
    interface Source { SpeedSample read(); void close(); }
    private static volatile SpeedSample latest=SpeedSample.EMPTY;
    private final Listener listener;
    private final Source source;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final HandlerThread thread=new HandlerThread("Vehicle-speed-reader");
    private final Handler io;
    private String lastSourceState="";
    private boolean running,closed; // Lifecycle methods are called on the main thread.
    private volatile int generation;

    public PreciseSpeedReader(Context context,Listener listener) { this(new CarSpeedSource(context),listener); }
    PreciseSpeedReader(Source source,Listener listener) {
        this.source=source; this.listener=listener; thread.start(); io=new Handler(thread.getLooper());
    }
    public void start() {
        if (running || closed) return;
        running=true; int token=++generation;
        io.post(()->tick(token));
    }
    public void stop() {
        running=false; ++generation;
        io.removeCallbacksAndMessages(null);
        main.removeCallbacksAndMessages(null);
        latest=SpeedSample.EMPTY; listener.sample(SpeedSample.EMPTY);
        io.post(source::close);
    }
    public void close() {
        if (closed) return;
        stop(); closed=true; io.post(thread::quitSafely);
    }
    private void tick(int token) {
        if (token!=generation) return;
        SpeedSample value;
        try { value=source.read(); }
        catch (RuntimeException | LinkageError error) {
            value=SpeedSample.unavailable(error.getClass().getSimpleName(),SystemClock.elapsedRealtime());
        }
        if (value==null) value=SpeedSample.unavailable("no sample",SystemClock.elapsedRealtime());
        if (value.available && !value.fresh(SystemClock.elapsedRealtime()))
            value=value.from("stale speed event");
        final SpeedSample result=value;
        if(!result.state.equals(lastSourceState)){com.drivehub.kamera.dev.DevRuntimeLog.add("Vehicle speed",result.state);lastSourceState=result.state;}
        main.post(()->{
            if (token!=generation) return;
            latest=result; listener.sample(result);
        });
        if (token==generation) io.postDelayed(()->tick(token),POLL_MS);
    }
    public static String diagnostic() {
        SpeedSample s=latest;
        long now=SystemClock.elapsedRealtime();
        return String.format(Locale.ROOT,"0x11600207 / signed Float m/s\n%s%s\nraw=%.4f m/s; read age=%d ms; sensor timestamp=%d ns",
                s.state,s.fresh(now)?"":" (unavailable/stale)",s.metresPerSecond,Math.max(0,now-s.readElapsedMs),s.sensorTimestampNs);
    }
}
