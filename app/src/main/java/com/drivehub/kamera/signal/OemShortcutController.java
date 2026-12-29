package com.drivehub.kamera.signal;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.RemoteException;
import android.os.SystemClock;
import androidx.core.content.ContextCompat;
import com.drivehub.kamera.MainActivity;
import com.drivehub.kamera.camera.CameraIndex;
import com.drivehub.kamera.helper.vehiclesensors.OemVehicleService;
import com.drivehub.kamera.settings.UiPrefs;
import java.lang.ref.WeakReference;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/** Observe only. SystemUI still receives the key and the takeover worker owns all OEM closes. */
final class OemShortcutController {
    private static final String HARDKEY = "com.saic.keyevent.hardkey.report";
    private static final String EXTRA = "android.intent.extra.hardkey.";
    private static final long SETTLE_MS = 150;
    private final Context context;
    private final Handler main;
    private final Supplier<ComponentName> foreground;
    private final OemVehicleService vehicle;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final OemShortcutPolicy policy = new OemShortcutPolicy();
    private final Runnable dispatch = this::dispatch;
    private boolean registered, closed;
    private long generation, checkingUntil;
    private WeakReference<MainActivity> target = new WeakReference<>(null);
    private WeakReference<MainActivity> atDown = new WeakReference<>(null);
    private int downCode;
    private long downAt;

    OemShortcutController(Context context, Handler main, Supplier<ComponentName> foreground) {
        this.context = context;
        this.main = main;
        this.foreground = foreground;
        vehicle = new OemVehicleService(context);
    }

    void configure() {
        if (closed) return;
        if (disabled()) {
            cancel();
            if (registered) context.unregisterReceiver(receiver);
            registered = false;
            vehicle.close();
        } else if (!registered) {
            vehicle.connect();
            // The raw SAIC action isn't protected. Require a platform input sender.
            try {
                ContextCompat.registerReceiver(context, receiver, new IntentFilter(HARDKEY),
                        "android.permission.INJECT_EVENTS", main, ContextCompat.RECEIVER_EXPORTED);
                registered = true;
            } catch (RuntimeException error) {
                SignalService.traceCameraEvent("OEM star receiver unavailable: " + error.getClass().getSimpleName());
            }
        }
    }

    private boolean disabled() {
        android.content.SharedPreferences prefs = UiPrefs.getPrefs(context);
        return UiPrefs.shouldYieldToOem(prefs) || prefs.getBoolean(UiPrefs.KEY_EXTERNAL_CAMERA_PAUSED, false);
    }

    private boolean allowed() {
        return !closed && OemShortcutPolicy.allowed(SignalService.takeoverSnapshot(),
                disabled(), SignalService.isReverseActive(), SignalService.vehicleMotion(), SystemClock.elapsedRealtime());
    }

    void checkAccess() {
        if ((policy.waiting() || checkingUntil != 0 || downCode != 0) && !allowed()) cancel();
    }

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context ignored, Intent intent) {
            if (!registered || !HARDKEY.equals(intent.getAction()) || !intent.hasExtra(EXTRA + "down") || !allowed()) return;
            int code = intent.getIntExtra(EXTRA + "keycode", -1);
            if (code != OemShortcutPolicy.LEFT && code != OemShortcutPolicy.RIGHT) return;
            boolean down = intent.getBooleanExtra(EXTRA + "down", false);
            boolean longPress = intent.getBooleanExtra(EXTRA + "longpress", false);
            long now = SystemClock.elapsedRealtime();
            if (down && !longPress) {
                downCode = code;
                downAt = now;
                atDown = new WeakReference<>(MainActivity.resumedCameraActivity());
            }
            if (policy.shortRelease(code, down, longPress, now)) {
                MainActivity current = MainActivity.resumedCameraActivity();
                if (current == null && code == downCode && now - downAt < 1000) current = atDown.get();
                checkKey(code, now, new WeakReference<>(current));
            }
            if (!down) downCode = 0;
        }
    };

    private void checkKey(int code, long now, WeakReference<MainActivity> atPress) {
        if (atPress.get() == null && !OemShortcutPolicy.canOpen(SignalService.vehicleMotion().speedKmh)) return;
        vehicle.connect();
        long token = ++generation;
        checkingUntil = now + OemShortcutPolicy.KEY_INTERVAL_MS;
        io.execute(() -> {
            boolean enabled;
            try { enabled = vehicle.cameraKeyEnabled(code == OemShortcutPolicy.RIGHT); }
            catch (RemoteException | RuntimeException error) { enabled = false; }
            boolean cameraKey = enabled;
            main.post(() -> {
                if (token != generation) return;
                boolean timely = SystemClock.elapsedRealtime() < checkingUntil;
                checkingUntil = 0;
                if (!cameraKey || !timely || !allowed()) return;
                target = atPress;
                policy.keyConfirmed(target.get() != null, now);
                schedule();
            });
        });
    }

    void oemStarted() {
        if (allowed() && OemShortcutPolicy.canOpen(SignalService.vehicleMotion().speedKmh)
                && policy.oemStarted(SystemClock.elapsedRealtime())) schedule();
    }

    private void schedule() {
        // Let the takeover worker sample the OEM task before dispatching either route.
        main.removeCallbacks(dispatch);
        main.postDelayed(dispatch, SETTLE_MS);
    }

    private void dispatch() {
        ComponentName top = foreground.get();
        if (!allowed()) { cancel(); return; }
        long now = SystemClock.elapsedRealtime();
        boolean ready = top != null && !OemTakeoverManager.OEM_PACKAGE.equals(top.getPackageName())
                && SignalService.takeoverSnapshot().state == OemTakeoverController.State.EXCLUSIVE;
        OemShortcutPolicy.Action action = policy.poll(ready, now < checkingUntil,
                SignalService.vehicleMotion().speedKmh, now);
        if (policy.waiting()) { schedule(); return; }
        if (action == OemShortcutPolicy.Action.NONE) return;
        if (top == null || ReverseForegroundPolicy.protectedComponent(top.getPackageName(), top.getClassName())
                || "com.saicmotor.voicevui.activity.VoiceActivity".equals(top.getClassName())) return;
        if (action == OemShortcutPolicy.Action.CLOSE) {
            MainActivity activity = target.get();
            if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
                SignalService.traceCameraEvent("OEM star: close camera");
                activity.closeFromUser();
            }
        } else if (!MainActivity.isMainVisible()) {
            try {
                context.startActivity(MainActivity.showCameraIntent(context, CameraIndex.FRONT.getVideoIndex()));
                SignalService.traceCameraEvent("OEM shortcut: open camera");
            } catch (RuntimeException error) {
                SignalService.traceCameraEvent("OEM shortcut rejected: " + error.getClass().getSimpleName());
            }
        }
    }

    private void cancel() {
        generation++;
        downCode = 0;
        atDown.clear();
        checkingUntil = 0;
        target.clear();
        policy.reset();
        main.removeCallbacks(dispatch);
    }

    void close() {
        closed = true;
        cancel();
        if (registered) context.unregisterReceiver(receiver);
        vehicle.close();
        io.shutdownNow();
    }
}
