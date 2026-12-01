package com.drivehub.kamera.ambient;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.provider.Settings;

import com.drivehub.kamera.CameraProbe;
import com.drivehub.kamera.R;
import com.drivehub.kamera.settings.UiPrefs;
import java.util.Locale;

/** SignalService owns this session. All platform I/O and estimation are serialized off the UI. */
public final class AmbientBrightnessService implements SharedPreferences.OnSharedPreferenceChangeListener {
    public static final String ENABLED = "ambientBrightnessEnabled";
    private static final String PAUSED = "ambientManualPause", OFF = "ambientIgnitionOff", BOOT = "ambientPauseBoot";
    private static final String REFERENCE = "ambientManualReference", SOURCES = "ambientManualSources",
            PROTECTED_UNTIL = "ambientManualProtectedUntil", MANUAL_RAW = "ambientManualRaw",
            MANUAL_MODE = "ambientManualMode";
    private static volatile String diagnostic = "Off";
    private final Context context;
    private final SharedPreferences prefs;
    private Session session;

    public AmbientBrightnessService(Context context) {
        this.context = context.getApplicationContext();
        prefs = UiPrefs.getPrefs(context);
        prefs.registerOnSharedPreferenceChangeListener(this);
        sync();
    }

    public static String diagnostic() { return diagnostic; }

    public static void setEnabled(SharedPreferences prefs, boolean enabled) {
        clearOverride(prefs).putBoolean(ENABLED, enabled).apply();
    }

    public static void onBoot(Context context) {
        if (boot(context) < 0) clearOverride(UiPrefs.getPrefs(context)).apply();
    }

    private static SharedPreferences.Editor clearOverride(SharedPreferences prefs) {
        return prefs.edit().remove(PAUSED).remove(OFF).remove(BOOT).remove(REFERENCE).remove(SOURCES)
                .remove(PROTECTED_UNTIL).remove(MANUAL_RAW).remove(MANUAL_MODE);
    }

    private static int boot(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    }

    @Override public void onSharedPreferenceChanged(SharedPreferences p, String key) {
        if (ENABLED.equals(key)) sync();
    }

    private void sync() {
        if (prefs.getBoolean(ENABLED, false)) {
            if (session == null) {
                session = new Session();
                CameraProbe.enableAmbientSampling(true);
                session.handler.post(session::start);
            }
        } else stop();
    }

    private void stop() {
        if (session == null) return;
        Session old = session;
        session = null;
        old.closed = true;
        CameraProbe.enableAmbientSampling(false);
        old.handler.post(old::close);
        diagnostic = "Off";
    }

    public void close() {
        prefs.unregisterOnSharedPreferenceChangeListener(this);
        stop();
    }

    private final class Session {
        final HandlerThread thread = new HandlerThread("Ambient brightness");
        final Handler handler;
        final ContentResolver resolver = context.getContentResolver();
        final AmbientLightEstimator estimator = new AmbientLightEstimator();
        final BrightnessWriteLimiter writeLimiter = new BrightnessWriteLimiter();
        final DisplayOutput output = new DisplayOutput(new DisplayOutput.Settings() {
            public int raw() { return Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, -1); }
            public int mode() { return Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, -1); }
            public boolean manual() { return Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL); }
            public boolean brightness(int raw) { return Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, raw); }
        });
        volatile boolean closed;
        ContentObserver observer;
        AmbientVehicleInputs vehicle;
        ManualBrightnessOverride manualOverride;
        int bootCount;
        boolean observing;
        boolean initialWritePending = true;
        double current = Double.NaN;
        long lastTick, retryAfter, nextReport;
        boolean wasCamera;

        Session() {
            thread.start();
            handler = new Handler(thread.getLooper());
        }

        void start() {
            if (closed) return;
            vehicle = new AmbientVehicleInputs(context, prefs, thread.getLooper());
            bootCount = boot(context);
            boolean sameBoot = prefs.getInt(BOOT, bootCount) == bootCount;
            manualOverride = new ManualBrightnessOverride(sameBoot && prefs.getBoolean(PAUSED, false),
                    prefs.getBoolean(OFF, false),
                    Double.longBitsToDouble(prefs.getLong(REFERENCE, Double.doubleToLongBits(Double.NaN))),
                    prefs.getInt(SOURCES, 0), prefs.getLong(PROTECTED_UNTIL, 0));
            if (manualOverride.active) initialWritePending = false;
            if (!sameBoot) saveOverride();
            observer = new ContentObserver(handler) {
                @Override public void onChange(boolean self) {
                    if (!closed && output.refresh()) checkExternal();
                }
            };
            try {
                resolver.registerContentObserver(Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS), false, observer);
                resolver.registerContentObserver(Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS_MODE), false, observer);
                observing = true;
            } catch (RuntimeException e) { output.status = "observer: " + e.getClass().getSimpleName(); }
            output.refresh();
            // A user may have adjusted Android settings while this service was stopped.
            if (manualOverride.active && output.raw >= 0 &&
                    ((prefs.getInt(MANUAL_RAW, output.raw) != output.raw) ||
                            (prefs.getInt(MANUAL_MODE, output.mode) != output.mode))) output.external = true;
            tick();
        }

        private void saveOverride() {
            if (closed || !prefs.getBoolean(ENABLED, false)) return;
            SharedPreferences.Editor editor = prefs.edit().putBoolean(PAUSED, manualOverride.active)
                    .putBoolean(OFF, manualOverride.offSeen).putInt(BOOT, bootCount);
            if (manualOverride.active) {
                editor.putLong(REFERENCE, Double.doubleToLongBits(manualOverride.referenceTarget))
                        .putInt(SOURCES, manualOverride.sources)
                        .putLong(PROTECTED_UNTIL, manualOverride.protectedUntil)
                        .putInt(MANUAL_RAW, output.raw).putInt(MANUAL_MODE, output.mode);
            } else {
                editor.remove(REFERENCE).remove(SOURCES).remove(PROTECTED_UNTIL).remove(MANUAL_RAW).remove(MANUAL_MODE);
            }
            editor.apply();
        }

        private void checkExternal() {
            if (!output.external) return;
            output.external = false;
            long now = SystemClock.elapsedRealtime();
            AmbientLightEstimator.Estimate estimate = estimator.estimate(now, vehicle.elevation);
            manualOverride.manual(estimate.target, estimator.availableSources(now, vehicle.elevation), now);
            initialWritePending = false;
            saveOverride();
            current = Double.NaN;
            writeLimiter.reset();
        }

        private void sample(AmbientLightEstimator.Mirror mirror, int video) {
            long stamp = CameraProbe.readAmbientMirror(video, mirror.time, mirror.luma);
            if (stamp > 0) mirror.received(stamp);
        }

        private void tick() {
            if (closed) return;
            sample(estimator.left, 16);
            sample(estimator.right, 14);
            long now = SystemClock.elapsedRealtime();
            vehicle.update(now);
            if (manualOverride.ignition(vehicle.ignition)) {
                current = Double.NaN;
                saveOverride();
            }
            estimator.headlight(vehicle.lamp, now, vehicle.elevation);
            AmbientLightEstimator.Estimate estimate = estimator.estimate(now, vehicle.elevation);
            output.refresh();
            checkExternal();
            if (manualOverride.observe(estimate.target, estimator.availableSources(now, vehicle.elevation), now)) {
                current = Double.NaN;
                saveOverride();
            }
            boolean camera = estimate.source == AmbientLightEstimator.Source.DARK;
            if (wasCamera != camera || lastTick == 0 || now - lastTick >= 1000) {
                current = Double.NaN;
                writeLimiter.reset();
            }
            wasCamera = camera;
            if (observing && !closed && !manualOverride.active && Double.isFinite(estimate.target) && now >= retryAfter) {
                if (!Double.isFinite(current) && output.refresh()) current = output.raw / 255.0;
                checkExternal();
                if (Double.isFinite(current) && !manualOverride.active) {
                    int previousTarget = writeLimiter.targetRaw;
                    double target = writeLimiter.update(estimate.target, output.raw);
                    if (previousTarget != writeLimiter.targetRaw) current = output.raw / 255.0;
                    double dt = lastTick == 0 ? 0 : Math.min(1, (now - lastTick) / 1000.0);
                    current = AmbientLightEstimator.smooth(current, target, dt);
                    // The boot-time setting can disagree with the visible backlight on this head unit.
                    // Apply the first calculated target explicitly before normal deduplication.
                    int raw = initialWritePending ? (int)Math.round(estimate.target * 255) :
                            writeLimiter.nextRaw(current, output.raw);
                    if (!closed && (initialWritePending ||
                            writeLimiter.shouldWrite(raw, output.raw, output.mode, SystemClock.elapsedRealtime()))) {
                        boolean confirmed = output.write(raw, initialWritePending);
                        // Measure from completed I/O: a slow provider must not shorten the next interval.
                        writeLimiter.attempted(SystemClock.elapsedRealtime());
                        if (confirmed && initialWritePending) {
                            initialWritePending = false;
                            current = output.raw / 255.0;
                            writeLimiter.reset();
                        }
                        if (!confirmed) {
                            checkExternal();
                            current = Double.NaN;
                            retryAfter = now + 5000;
                        }
                    }
                }
            } else {
                current = Double.NaN;
                writeLimiter.reset();
            }
            if (!closed && now >= nextReport) {
                diagnostic = String.format(Locale.ROOT,
                        "L  %s\nR  %s\n%s · %s · sun %s° · beam %s · ignition %d\n%s\ntarget %s%% · output %s%% · stored %s%% · %s %s\nwrite interval %.1f s",
                        estimator.left.describe(now), estimator.right.describe(now), estimate.source.label, estimate.reason,
                        AmbientLightEstimator.number(vehicle.elevation), vehicle.lamp == null ? "—" : vehicle.lamp,
                        vehicle.ignition, vehicle.locationDiagnostic(), AmbientLightEstimator.number(estimate.target * 100),
                        writeLimiter.targetRaw < 0 ? "—" : AmbientLightEstimator.number(writeLimiter.targetRaw * 100.0 / 255),
                        output.raw < 0 ? "—" : AmbientLightEstimator.number(output.raw * 100.0 / 255),
                        manualOverride.active ? context.getString(R.string.ambient_manual_override,
                                AmbientLightEstimator.number(manualOverride.referenceTarget * 100),
                                manualOverride.graceSeconds(now), manualOverride.changeSeconds(now)) : "",
                        output.status, writeLimiter.intervalMs() / 1000.0);
                nextReport = now + 500;
            }
            lastTick = now;
            if (!closed) handler.postDelayed(this::tick, 150);
        }

        void close() {
            if (observer != null) resolver.unregisterContentObserver(observer);
            if (vehicle != null) vehicle.close();
            handler.removeCallbacksAndMessages(null);
            thread.quitSafely();
        }
    }
}
