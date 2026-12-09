package com.drivehub.kamera.parking;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import com.drivehub.kamera.signal.SignalService;
import com.drivehub.kamera.dev.DevRuntimeLog;
import java.util.function.BooleanSupplier;

/**
 * Polls rear sectors (in R), front sectors (in R or slow, see pdcWindow), minimum distances and status off
 * the UI thread.
 */
public final class PdcReader {
    public static final int STATUS = 0x2140b970, CLOSEST_CM = 0x2140b97b;
    public static final int[] SECTORS = { 0x2140b976, 0x2140b977, 0x2140b978, 0x2140b979 };

    public interface Listener {
        void sample(PdcSnapshot snapshot);
    }

    /** Four front sectors then the front closest cm, or null when unavailable. */
    interface FrontSource {
        int[] read();

        void close();

        String diagnostic();
    }

    /** The OEM front sensors work in slow manoeuvres; above this the front bars would only distract. */
    static final float FRONT_MAX_KMH = 10;

    /** pdcWindow, or a replay in progress. */
    public static boolean pdcWindow() {
        return ManoeuvreReplay.active() || realWindow();
    }

    /** Reverse, or a known speed slow enough for front PDC. Unknown speed counts as moving (#147). */
    public static boolean realWindow() {
        if (SignalService.isReverseActive())
            return true;
        float kmh = com.drivehub.kamera.helper.vehiclesensors.VehicleSpeedReader.readSpeedKmhOrNaN();
        return kmh <= FRONT_MAX_KMH;
    }

    interface Source {
        PdcSnapshot read();

        void close();

        String diagnostic();
    }

    private static volatile PdcSnapshot latest = PdcSnapshot.EMPTY;
    private static volatile String sourceState = "paused";

    public static String diagnostic() {
        return sourceState + "\n" + latest.diagnostic(SystemClock.elapsedRealtime())
                + "\nSpatial positions: new table; valid closest cm replaces nearest-level sectors only; not calibrated"
                + "\nRCTA left/right: " + RearCrossTraffic.level(RearCrossTraffic.LEFT, SystemClock.elapsedRealtime())
                + "/" + RearCrossTraffic.level(RearCrossTraffic.RIGHT, SystemClock.elapsedRealtime())
                + "\n" + PdcOverlayView.projectionDiagnostic();
    }

    private final Source source;
    private final FrontSource front;
    /** Only the real reader has one; test readers leave the shared RCTA state alone. */
    private AroundViewFrontSource crossTraffic;
    private final BooleanSupplier reverse, window;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread thread = new HandlerThread("Rear-PDC-reader");
    private final Handler io;
    private boolean running, closed;
    private volatile int generation;
    private String lastState = "";

    public PdcReader(Context context, Listener listener) {
        this(new SystemPropertyPdcSource(), frontChain(context), SignalService::isReverseActive,
                PdcReader::pdcWindow, listener);
        crossTraffic = new AroundViewFrontSource(context);
    }

    /** Car property first (SAIC's own call), then the around-view hub, then AVM system properties. */
    static FrontSource frontChain(Context context) {
        return new FrontSourceChain(new String[] { "car", "aroundview", "props" }, new FrontPdcSource(context),
                new AroundViewFrontSource(context), new PropertyFrontSource());
    }

    PdcReader(Source source, BooleanSupplier reverse, Listener listener) {
        this(source, null, reverse, reverse, listener);
    }

    PdcReader(Source source, FrontSource front, BooleanSupplier reverse, BooleanSupplier window, Listener listener) {
        this.source = source;
        this.front = front;
        this.reverse = reverse;
        this.window = window;
        this.listener = listener;
        thread.start();
        io = new Handler(thread.getLooper());
    }

    public void start() {
        if (running || closed)
            return;
        running = true;
        int token = ++generation;
        io.post(() -> tick(token));
    }

    public void stop() {
        running = false;
        int token = ++generation;
        io.removeCallbacksAndMessages(null);
        publish(PdcSnapshot.EMPTY, "paused", token);
        io.post(source::close);
        if (front != null)
            io.post(front::close);
        if (crossTraffic != null) {
            io.post(crossTraffic::close);
            RearCrossTraffic.set(null, SystemClock.elapsedRealtime());
        }
    }

    public void close() {
        if (closed)
            return;
        stop();
        closed = true;
        io.post(thread::quitSafely);
    }

    private void publish(PdcSnapshot value, String state, int token) {
        main.post(() -> {
            if (token != generation)
                return;
            latest = value;
            sourceState = state;
            listener.sample(value);
        });
    }

    private void tick(int token) {
        if (token != generation)
            return;
        if (ManoeuvreReplay.active()) {
            ManoeuvreLog row = ManoeuvreReplay.step(SystemClock.elapsedRealtime());
            if (row != null) {
                publish(row.pdc.restamp(SystemClock.elapsedRealtime()), "REPLAY " + ManoeuvreReplay.source(), token);
                if (token == generation)
                    io.postDelayed(() -> tick(token), 100);
                return;
            }
        }
        PdcSnapshot value = PdcSnapshot.EMPTY;
        String state = "outside R";
        try {
            boolean inReverse = reverse.getAsBoolean(), inWindow = inReverse || window.getAsBoolean();
            if (inReverse) {
                value = source.read();
                state = source.diagnostic();
            } else
                source.close();
            if (crossTraffic != null) {
                if (inReverse)
                    RearCrossTraffic.set(crossTraffic.rearCarWarnings(), SystemClock.elapsedRealtime());
                else
                    crossTraffic.close();
            }
            long now = SystemClock.elapsedRealtime();
            if (value == null || !value.fresh(now))
                value = PdcSnapshot.EMPTY;
            if (front != null) {
                if (inWindow) {
                    // A missing rear sample must not hide valid front sectors.
                    if (value == PdcSnapshot.EMPTY)
                        value = new PdcSnapshot(new int[] { -1, -1, -1, -1 }, -1, -1, now);
                    int[] frontValues = front.read();
                    if (frontValues != null)
                        value = value.withFront(frontValues);
                    state += "; " + front.diagnostic();
                } else
                    front.close();
            }
        } catch (RuntimeException | LinkageError failure) {
            value = PdcSnapshot.EMPTY;
            state = failure.getClass().getSimpleName() + ": " + failure.getMessage();
        }
        // Re-check the gear: R may have ended during the read.
        if (!value.fresh(SystemClock.elapsedRealtime()))
            value = PdcSnapshot.EMPTY;
        else if (!reverse.getAsBoolean())
            value = window.getAsBoolean() ? value.frontOnly() : PdcSnapshot.EMPTY;
        if (!state.equals(lastState)) {
            DevRuntimeLog.add("Rear PDC", state);
            lastState = state;
        }
        publish(value, state, token);
        if (token == generation)
            io.postDelayed(() -> tick(token), 100);
    }

    /**
     * The legacy typed overload returns E directly; the newer overload returns
     * CarPropertyValue<E>.
     */
    static int decode(Object value, boolean typed) {
        try {
            if (typed && value instanceof Number)
                return ((Number) value).intValue();
            if (value == null)
                return -1;
            Object status = value.getClass().getMethod("getStatus").invoke(value);
            if (!(status instanceof Number) || ((Number) status).intValue() != 0)
                return -1;
            Object raw = value.getClass().getMethod("getValue").invoke(value);
            return raw instanceof Number ? ((Number) raw).intValue() : -1;
        } catch (Exception e) {
            return -1;
        }
    }
}
