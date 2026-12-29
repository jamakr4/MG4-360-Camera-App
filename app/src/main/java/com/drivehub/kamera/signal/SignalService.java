package com.drivehub.kamera.signal;

import com.drivehub.kamera.R;
import com.drivehub.kamera.ambient.AmbientBrightnessService;

import com.drivehub.kamera.MainActivity;
import com.drivehub.kamera.CameraProbe;
import com.drivehub.kamera.camera.CameraHandoffController;
import com.drivehub.kamera.camera.CameraIndex;
import com.drivehub.kamera.camera.IpkCameraOverlay;
import com.drivehub.kamera.camera.OverlayService;
import com.drivehub.kamera.camera.TileViewActivity;
import com.drivehub.kamera.dashcam.DashcamSettingsController;
import com.drivehub.kamera.dashcam.ParkingSnapshot;
import com.drivehub.kamera.dashcam.ParkingSnapshotTriggerReceiver;
import com.drivehub.kamera.dashcam.RecordingService;
import com.drivehub.kamera.dev.DevRuntimeLog;
import com.drivehub.kamera.dev.SystemPerformanceOverlay;
import com.drivehub.kamera.helper.app.NotificationChannelHelper;
import com.drivehub.kamera.helper.vehiclesensors.SystemPropertiesHelper;
import com.drivehub.kamera.helper.vehiclesensors.CarApiFactory;
import com.drivehub.kamera.helper.vehiclesensors.CarServiceConnection;
import com.drivehub.kamera.helper.vehiclesensors.VehicleSpeedReader;
import com.drivehub.kamera.settings.UiPrefs;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.ComponentName;
import android.content.ServiceConnection;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.app.ActivityManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import java.lang.reflect.Method;

/**
 * Observes gear and turn-signal state independently:
 * - left signal  -> left camera overlay
 * - right signal -> right camera overlay
 * - no signal    -> hide overlay
 *
 * Priority: Car API via reflection.
 * Fallback: SystemProperties polling (arcsoft.avm.mCurCarTurnLamp).
 */
public class SignalService extends Service {

    private static final String TAG = "SignalService";
    private static final String CHANNEL_ID = "mg4_signal";
    private static final int NOTIF_ID = 100;
    private static final long HAZARD_TRIGGER_COOLDOWN_MS = 30_000L;
    private static final long LANE_CHANGE_SPEED_POLL_MS = 250L;

    private static final long CAR_CONNECTION_CHECK_MS = 2_000L;
    private static final int HAZARD_LIGHTS_STATE_PROP_ID = 0x11400e03;
    private static final int HAZARD_LIGHTS_SWITCH_PROP_ID = 0x11400e13;
    /** Gear value reported by {@code arcsoft.avm.mCurCarGear} when reverse is engaged. */
    private static final int REVERSE_GEAR_VALUE = 2;
    /** P as this car reports it (manoeuvre CSVs: 1 parked, 2 in R, 4 while driving). */
    private static final String OEM_AVM_PACKAGE = "com.saicmotor.hmi.aroundview";
    // Broadcasts emitted by AVMActivity in the OEM AVM app (verified via decompiled smali).
    private static final String ACTION_RESTORE_OEM_CAMERA = "com.drivehub.kamera.action.RESTORE_OEM_CAMERA";
    private static final String EXTRA_RESTORE_RESULT = "restoreOemResult";
    private static final String ACTION_AVM_START = "com.saicmotor.hmi.aroundview.ACTION_START";
    private static final String ACTION_AVM_STOP = "com.saicmotor.hmi.aroundview.ACTION_STOP";
    // Inbound launch trigger to the OEM AVM app — sniffed here only for debugging visibility.
    private static final String ACTION_OEM_LAUNCH = "com.saicmotor.hmi.aroundview.startAVMActivity";
    // AVMActivity writes its lifecycle to this sysprop. "Start" is set in onCreate BEFORE
    // V4l2_Init claims the cameras — our earliest reliable warning that we must release them.
    private static final String OEM_LIFECYCLE_PROP = "arcsoft.avm.ActivityLifecycle";
    private static final String OEM_LIFECYCLE_START = "Start";
    private static final String OEM_LIFECYCLE_DESTROYED = "DestroyEnd";
    private static final long OEM_LIFECYCLE_POLL_MS = 75L;
    public static final String ACTION_ROUTE_CAMERA = "com.drivehub.kamera.ACTION_ROUTE_CAMERA";
    public static final String EXTRA_CAMERA_INDEX = "camera_index";
    public static final String ACTION_CLOSE_PARKING = "com.drivehub.kamera.action.CLOSE_AUTO_PARKING";
    public static final String EXTRA_PARKING_SESSION = "parking_session";
    public static final String ACTION_CLOSE_ON_PARK = "com.drivehub.kamera.action.CLOSE_ON_PARK";
    public static final String EXTRA_PARK_CLOSE_VIEW = "park_close_view";
    public static final String EXTRA_PARK_CLOSE_TRANSITION = "park_close_transition";
    private static final long PARKING_SPEED_POLL_MS = 250;

    private static volatile SignalService sInstance;

    private com.drivehub.kamera.tow.TrailerRuntime trailerRuntime;
    private IpkCameraOverlay ipkRearview;

    private void hideCameraOverlays() {
        if (ipkRearview != null) ipkRearview.hide();
        OverlayService.hideOverlay(this);
    }

    private Object car;
    private AmbientBrightnessService ambientBrightness;
    private CarTurnSignalSource turnLampSource;
    private String lastTurnLampSourceState = "";
    private final Runnable carConnectionRunnable = this::maintainCarApiListener;
    private android.content.BroadcastReceiver debugBroadcastReceiver;

    private HandlerThread pollThread;
    private Handler pollHandler;
    private volatile boolean polling;
    private volatile int pollGeneration;
    private HandlerThread oemLifecycleThread;
    private Handler oemLifecycleHandler;
    private volatile boolean oemLifecycleMonitoring;
    private volatile int oemMonitorGeneration;
    private com.drivehub.kamera.birdseye.ExclusiveCameraLease exclusiveCameraLease;
    private OemTakeoverManager takeoverManager;
    private OemShortcutController shortcuts;
    private final OemPresencePolicy takeoverPresence = new OemPresencePolicy();
    private volatile String lastOemLifecycle = "";
    private volatile int lastOemGear = Integer.MIN_VALUE;
    private long lastOemGearSampleMs;
    private long oemAbsentSince;
    private SharedPreferences.OnSharedPreferenceChangeListener oemCoexistPrefListener;
    private SystemPerformanceOverlay systemPerformanceOverlay;
    private com.drivehub.kamera.parking.ReverseCompanionOverlay reverseCompanion;
    private com.drivehub.kamera.parking.ManoeuvreRecorder manoeuvreRecorder;
    private int lastLamp = Integer.MIN_VALUE;
    private int currentLamp = 0;
    private volatile int currentGear = 0;
    private boolean companionShown;
    private volatile com.drivehub.kamera.steering.GearSnapshot guidanceGear=com.drivehub.kamera.steering.GearSnapshot.EMPTY;
    private volatile com.drivehub.kamera.steering.VehicleMotionSnapshot vehicleMotion=com.drivehub.kamera.steering.VehicleMotionSnapshot.EMPTY;
    private int currentMode = -1; // -1:init, 0:none, 1:left, 2:right, 3:reverse, 4:rearview
    // A lamp value read while the OEM AVM owns the screen can be stale by the time its
    // Activity is closed. Do not let that value resurrect our signal overlay; wait for a
    // sample that was read after the OEM hand-off instead.
    private long waitForSignalSampleAfterOemReleaseAtMs = 0L; // mainHandler only
    private boolean lastObservedOemForeground = false;
    private volatile long overlayShownAtMs = 0L;
    private volatile long lastHazardTriggerAtMs = 0L;
    private boolean lastLaneChangeSpeedEligible = true;
    private long rearviewTempHiddenUntilMs = 0L; // mainHandler only
    private long signalTempHiddenUntilMs = 0L;   // mainHandler only
    private final Handler mainHandler = new Handler();
    private final ReverseLaunchPolicy reverseLaunch = new ReverseLaunchPolicy();
    private final ParkingAutomationPolicy parkingAutomation = new ParkingAutomationPolicy();
    private final ParkingSnapshot parkingSnapshot = new ParkingSnapshot();
    private final ParkClosePolicy parkClose = new ParkClosePolicy();
    private volatile ReverseForegroundController reverseForeground;
    private final Runnable parkingSpeedRunnable = this::pollParkingSpeed;
    private final OemOverlayRecovery oemOverlayRecovery = new OemOverlayRecovery();
    private final Runnable oemOverlayRestoreRunnable = new Runnable() {
        @Override public void run() {
            if (!oemOverlayRecovery.isPending()) return;
            Boolean foreground = readOemAvmForegroundState();
            boolean destroyed = OEM_LIFECYCLE_DESTROYED.equals(
                    SystemPropertiesHelper.getString(OEM_LIFECYCLE_PROP));
            if (oemOverlayRecovery.canRestore(foreground, isOemAvmLatchedActive(), destroyed,
                    currentGear == REVERSE_GEAR_VALUE,
                    SystemClock.elapsedRealtime())) {
                int gear = SystemPropertiesHelper.getInt("arcsoft.avm.mCurCarGear", currentGear);
                if (gear == REVERSE_GEAR_VALUE) {
                    onVehicleStateSample(currentLamp, gear, SystemClock.elapsedRealtime());
                    mainHandler.postDelayed(this, OemOverlayRecovery.SETTLE_MS);
                    return;
                }
                oemOverlayRecovery.cancel();
                setCameraAccessBlocked(SignalService.this, false);
                lastLamp = Integer.MIN_VALUE;
                lastGear = Integer.MIN_VALUE;
                currentMode = -1;
                // CarLampManager may only send changes. Read a fresh sample ourselves
                // so a stationary car does not need another indicator or gear event.
                int lamp = readTurnLampNow();
                onVehicleStateSample(lamp, gear, SystemClock.elapsedRealtime());
                DevRuntimeLog.add("SignalService", "OEM closed => display decision restored with fresh vehicle state");
                return;
            }
            mainHandler.postDelayed(this, OemOverlayRecovery.SETTLE_MS);
        }
    };
    private final Runnable hideRunnable = new Runnable() {
        @Override
        public void run() {
            clearOverlayShownTimestamp();
            lastLamp = Integer.MIN_VALUE;
            lastGear = Integer.MIN_VALUE;
            currentMode = -1;
            updateOverlayDecision();
            Log.i(TAG, "Signal off (delayed) => overlay state reapplied");
        }
    };

    private final Runnable rearviewRestoreRunnable = () -> {
        rearviewTempHiddenUntilMs = 0L;
        lastLamp = Integer.MIN_VALUE;
        lastGear = Integer.MIN_VALUE;
        currentMode = -1;
        updateOverlayDecision();
        Log.i(TAG, "Rearview temp-hide expired => overlay state reapplied");
    };

    private final Runnable signalRestoreRunnable = () -> {
        signalTempHiddenUntilMs = 0L;
        lastLamp = Integer.MIN_VALUE;
        lastGear = Integer.MIN_VALUE;
        currentMode = -1;
        updateOverlayDecision();
        Log.i(TAG, "Signal temp-hide expired => overlay state reapplied");
    };

    private final Runnable laneChangeSpeedRunnable = this::updateOverlayDecision;

    public static void start(Context context) {
        Intent i = new Intent(context, SignalService.class);
        context.startForegroundService(i);
    }

    public static boolean isRunning() {
        return sInstance != null;
    }

    public static void setPerformanceOverlayEnabled(Context context, boolean enabled) {
        Context appContext = context.getApplicationContext();
        UiPrefs.setDevPerformanceOverlayEnabled(UiPrefs.getPrefs(appContext), enabled);
        SignalService instance = sInstance;
        if (instance != null) {
            instance.mainHandler.post(instance::syncPerformanceOverlayState);
        } else if (enabled) {
            try {
                start(appContext);
            } catch (Throwable t) {
                Log.w(TAG, "Failed to start service for performance overlay", t);
            }
        }
    }

    public static void setOemAvmActive(Context context, boolean active) {
        SharedPreferences prefs = UiPrefs.getPrefs(context);
        boolean wasActive = UiPrefs.isOemAvmActive(prefs);
        UiPrefs.setOemAvmActive(prefs, active);
        if (!active) UiPrefs.setOemManualVisit(prefs, false);
        // Publish the request before releasing devices, so concurrent decisions cannot unblock it.
        if (active && UiPrefs.shouldYieldToOem(prefs)) setCameraAccessBlocked(context, true);
        DevRuntimeLog.add("SignalService", "OEM latch=" + active);
        SignalService inst = sInstance;
        if (inst == null) {
            if (active) {
                OverlayService.hideOverlay(context);
            }
            if (!active) setCameraAccessBlocked(context, false);
            return;
        }
        inst.mainHandler.post(() -> {
            if (active) {
                inst.oemAbsentSince = 0;
                inst.mainHandler.removeCallbacks(inst.oemOverlayRestoreRunnable);
                inst.oemOverlayRecovery.cancel();
                inst.waitForSignalSampleAfterOemReleaseAtMs = 0L;
                inst.mainHandler.removeCallbacks(inst.hideRunnable);
                inst.clearOverlayShownTimestamp();
                inst.hideCameraOverlays();
            } else if (wasActive && UiPrefs.shouldYieldToOem(prefs)) {
                inst.waitForSignalSampleAfterOemReleaseAtMs = SystemClock.elapsedRealtime();
                inst.oemOverlayRecovery.start();
                inst.mainHandler.removeCallbacks(inst.oemOverlayRestoreRunnable);
                inst.mainHandler.post(inst.oemOverlayRestoreRunnable);
                inst.clearOverlayShownTimestamp();
                inst.hideCameraOverlays();
                DevRuntimeLog.add("SignalService", "OEM released => waiting for fresh lamp sample");
            }
            inst.lastLamp = Integer.MIN_VALUE;
            inst.lastGear = Integer.MIN_VALUE;
            inst.currentMode = -1;
            inst.updateOverlayDecision();
        });
    }

    /** Called on the main thread after the external native gate and preference are updated. */
    public static void onExternalCameraAccessChanged(Context context) {
        SignalService inst = sInstance;
        if (inst == null) {
            refreshCameraAccess(context);
            SharedPreferences prefs = UiPrefs.getPrefs(context);
            TurnSignal lamp = TurnSignal.fromValue(SystemPropertiesHelper.getInt("arcsoft.avm.mCurCarTurnLamp", 0));
            boolean needsOutput = UiPrefs.isDigitalRearviewEnabled(prefs)
                    || (UiPrefs.isOverlayOnSignalEnabled(prefs) && (lamp == TurnSignal.LEFT || lamp == TurnSignal.RIGHT));
            if (!prefs.getBoolean(UiPrefs.KEY_EXTERNAL_CAMERA_PAUSED, false) && needsOutput) {
                CameraHandoffController.demand("signal-policy", true);
                try { start(context); }
                catch (RuntimeException error) {
                    CameraHandoffController.demand("signal-policy", false);
                    throw error;
                }
            }
            return;
        }
        if (UiPrefs.getPrefs(context).getBoolean(UiPrefs.KEY_EXTERNAL_CAMERA_PAUSED, false))
            inst.hideCameraOverlays();
        inst.lastLamp = inst.lastGear = Integer.MIN_VALUE;
        inst.currentMode = -1;
        inst.updateOverlayDecision();
    }

    public static boolean isReverseActive() {
        SignalService inst = sInstance;
        return inst != null && inst.currentGear == REVERSE_GEAR_VALUE;
    }

    /** Immutable read from the existing gear worker; no property access on UI/GL threads. */
    public static com.drivehub.kamera.steering.GearSnapshot guidanceGear() {
        SignalService inst=sInstance;
        return inst!=null&&inst.oemLifecycleMonitoring?inst.guidanceGear:com.drivehub.kamera.steering.GearSnapshot.EMPTY;
    }
    public static com.drivehub.kamera.steering.VehicleMotionSnapshot vehicleMotion() {
        SignalService inst=sInstance;
        return inst!=null&&inst.oemLifecycleMonitoring?inst.vehicleMotion:com.drivehub.kamera.steering.VehicleMotionSnapshot.EMPTY;
    }

    /** Synchronize ownership before an Activity creates/resumes its preview surfaces. */
    public static void refreshCameraAccess(Context context) {
        SignalService inst = sInstance;
        if (inst != null) {
            if (Looper.myLooper() == inst.mainHandler.getLooper()) inst.updateOemCameraAccess();
            else inst.mainHandler.post(inst::updateOemCameraAccess);
        } else {
            SharedPreferences prefs = UiPrefs.getPrefs(context);
            if (!UiPrefs.shouldYieldToOem(prefs)) setCameraAccessBlocked(context, false);
            else if (UiPrefs.isOemAvmActive(prefs)
                    || SystemPropertiesHelper.getInt("arcsoft.avm.mCurCarGear", 0) == REVERSE_GEAR_VALUE)
                setCameraAccessBlocked(context, true);
        }
    }

    /** Called by the serialized takeover worker before changing receiver ownership. */
    static void setTakeoverYield(Context context, boolean yield) {
        SharedPreferences prefs = UiPrefs.getPrefs(context);
        if (prefs.getBoolean(UiPrefs.KEY_OEM_TAKEOVER_YIELD, false) == yield) return;
        if (!prefs.edit().putBoolean(UiPrefs.KEY_OEM_TAKEOVER_YIELD, yield).commit())
            throw new IllegalStateException("Cannot persist camera yield state");
        if (!yield && UiPrefs.isOemAllowed(prefs)) {
            // Recovery settling belongs to the main-thread coexist policy; do not override it
            // from the takeover poller while the OEM Activity is still tearing down.
            refreshCameraAccess(context);
        } else {
            setCameraAccessBlocked(context, yield);
        }
    }

    public static void traceCameraEvent(String message) {
        SignalService service = sInstance;
        if (service != null && service.takeoverManager != null) service.takeoverManager.recordEvent(message);
        else DevRuntimeLog.add("Camera lifecycle", message);
    }

    public static OemTakeoverController.Snapshot takeoverSnapshot() {
        SignalService service = sInstance;
        return service == null || service.takeoverManager == null ? null : service.takeoverManager.snapshot();
    }

    public static void restoreOemCamera(Context context) {
        restoreOemCamera(context, null);
    }

    /** Every call requests an explicit restore, independently of the current switch value. */
    public static void restoreOemCamera(Context context, java.util.function.Consumer<Boolean> onComplete) {
        UiPrefs.setOemAvmCoexistEnabled(UiPrefs.getPrefs(context), true);
        android.os.ResultReceiver result = onComplete == null ? null
                : new android.os.ResultReceiver(new Handler(Looper.getMainLooper())) {
                    @Override protected void onReceiveResult(int code, android.os.Bundle data) {
                        onComplete.accept(code == android.app.Activity.RESULT_OK);
                    }
                };
        SignalService service = sInstance;
        if (service != null && service.takeoverManager != null) {
            service.requestOemRestore(result);
        } else {
            // Preserve the explicit request while a fresh service/installation is starting.
            Intent request = new Intent(context, SignalService.class).setAction(ACTION_RESTORE_OEM_CAMERA);
            if (result != null) request.putExtra(EXTRA_RESTORE_RESULT, result);
            try { context.startForegroundService(request); }
            catch (RuntimeException error) {
                Log.w(TAG, "Could not start OEM restore", error);
                if (result != null) result.send(android.app.Activity.RESULT_CANCELED, null);
            }
        }
    }

    private void requestOemRestore(android.os.ResultReceiver result) {
        takeoverManager.requestRestore(restored -> {
            if (result != null) result.send(restored
                    ? android.app.Activity.RESULT_OK : android.app.Activity.RESULT_CANCELED, null);
        });
    }

    private static synchronized void setCameraAccessBlocked(Context context, boolean blocked) {
        SharedPreferences prefs = UiPrefs.getPrefs(context);
        if (!blocked && prefs.getBoolean(UiPrefs.KEY_OEM_TAKEOVER_YIELD, false)) return;
        if (!blocked && UiPrefs.shouldYieldToOem(prefs)
                && (UiPrefs.isOemAvmActive(prefs) || isReverseActive())) return;
        boolean previous = prefs.getBoolean(UiPrefs.KEY_OEM_CAMERA_ACCESS_BLOCKED, false);
        if (blocked && !previous) RecordingService.pauseForOemRequest(context);
        CameraProbe.setOemCameraAccessBlocked(blocked);
        if (previous == blocked) return;
        prefs.edit().putBoolean(UiPrefs.KEY_OEM_CAMERA_ACCESS_BLOCKED, blocked).apply();
        DevRuntimeLog.add(TAG, "OEM camera ownership blocked=" + blocked);
        if (!blocked) RecordingService.resumeAfterOemRequest(context);
    }

    private boolean updateOemCameraAccess() {
        boolean coexist = isOemCoexistActive();
        boolean requested = currentGear == REVERSE_GEAR_VALUE || isOemAvmLatchedActive();
        if (!coexist) {
            mainHandler.removeCallbacks(oemOverlayRestoreRunnable);
            oemOverlayRecovery.cancel();
        } else if (!requested && !oemOverlayRecovery.isPending()
                && UiPrefs.getPrefs(this).getBoolean(UiPrefs.KEY_OEM_CAMERA_ACCESS_BLOCKED, false)) {
            // Includes leaving R when OEM never emitted a stop broadcast.
            oemOverlayRecovery.start();
            mainHandler.post(oemOverlayRestoreRunnable);
        }
        boolean blocked = UiPrefs.getPrefs(this).getBoolean(UiPrefs.KEY_OEM_TAKEOVER_YIELD, false)
                || coexist && (requested || oemOverlayRecovery.isPending());
        boolean entering = blocked && !UiPrefs.getPrefs(this)
                .getBoolean(UiPrefs.KEY_OEM_CAMERA_ACCESS_BLOCKED, false);
        setCameraAccessBlocked(this, blocked);
        if (entering) hideCameraOverlays();
        return blocked || UiPrefs.getPrefs(this).getBoolean(UiPrefs.KEY_EXTERNAL_CAMERA_PAUSED, false);
    }

    public static void requestRecheck() {
        SignalService inst = sInstance;
        if (inst == null) return;
        inst.mainHandler.post(() -> {
            inst.lastLamp = Integer.MIN_VALUE;
            inst.lastGear = Integer.MIN_VALUE;
            inst.currentMode = -1;
            inst.updateOverlayDecision();
        });
    }

    public static void startRearviewTempHide(Context context) {
        SignalService inst = sInstance;
        if (inst == null) return;
        inst.mainHandler.post(() -> {
            int durationSec = UiPrefs.getDigitalRearviewTapToHideDurationSec(UiPrefs.getPrefs(context));
            long durationMs = durationSec * 1000L;
            inst.rearviewTempHiddenUntilMs = android.os.SystemClock.elapsedRealtime() + durationMs;
            inst.mainHandler.removeCallbacks(inst.rearviewRestoreRunnable);
            inst.mainHandler.postDelayed(inst.rearviewRestoreRunnable, durationMs);
            inst.lastLamp = Integer.MIN_VALUE;
            inst.lastGear = Integer.MIN_VALUE;
            inst.currentMode = -1;
            inst.updateOverlayDecision();
            Log.i(TAG, "Rearview temp-hide started for " + durationSec + "s");
        });
    }

    public static void cancelRearviewTempHide(Context context) {
        SignalService inst = sInstance;
        if (inst == null) return;
        inst.mainHandler.post(() -> {
            if (inst.rearviewTempHiddenUntilMs == 0L) return;
            inst.mainHandler.removeCallbacks(inst.rearviewRestoreRunnable);
            inst.rearviewTempHiddenUntilMs = 0L;
            inst.lastLamp = Integer.MIN_VALUE;
            inst.lastGear = Integer.MIN_VALUE;
            inst.currentMode = -1;
            inst.updateOverlayDecision();
            Log.i(TAG, "Rearview temp-hide cancelled");
        });
    }

    public static void startSignalTempHide(Context context) {
        SignalService inst = sInstance;
        if (inst == null) return;
        inst.mainHandler.post(() -> {
            int durationSec = UiPrefs.getSignalOverlayTapToHideDurationSec(UiPrefs.getPrefs(context));
            long durationMs = durationSec * 1000L;
            inst.signalTempHiddenUntilMs = android.os.SystemClock.elapsedRealtime() + durationMs;
            inst.mainHandler.removeCallbacks(inst.signalRestoreRunnable);
            inst.mainHandler.postDelayed(inst.signalRestoreRunnable, durationMs);
            inst.lastLamp = Integer.MIN_VALUE;
            inst.lastGear = Integer.MIN_VALUE;
            inst.currentMode = -1;
            inst.updateOverlayDecision();
            Log.i(TAG, "Signal temp-hide started for " + durationSec + "s");
        });
    }

    public static void cancelSignalTempHide(Context context) {
        SignalService inst = sInstance;
        if (inst == null) return;
        inst.mainHandler.post(() -> {
            if (inst.signalTempHiddenUntilMs == 0L) return;
            inst.mainHandler.removeCallbacks(inst.signalRestoreRunnable);
            inst.signalTempHiddenUntilMs = 0L;
            inst.lastLamp = Integer.MIN_VALUE;
            inst.lastGear = Integer.MIN_VALUE;
            inst.currentMode = -1;
            inst.updateOverlayDecision();
            Log.i(TAG, "Signal temp-hide cancelled");
        });
    }

    public static String getCurrentTurnLampDebugText() {
        SignalService inst = sInstance;
        if (inst != null) {
            return String.valueOf(inst.currentLamp);
        }
        String value = SystemPropertiesHelper.getString("arcsoft.avm.mCurCarTurnLamp");
        return value.isEmpty() ? "null" : value;
    }

    public static String getCurrentHazardDebugText(Context context) {
        SignalService inst = sInstance;
        if (inst != null) {
            return inst.readHazardDebugText();
        }
        return buildHazardDebugText(readHazardPropertyValue(context, null, HAZARD_LIGHTS_STATE_PROP_ID),
                readHazardPropertyValue(context, null, HAZARD_LIGHTS_SWITCH_PROP_ID));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        shortcuts = new OemShortcutController(this, mainHandler, this::readForegroundActivity);
        trailerRuntime=new com.drivehub.kamera.tow.TrailerRuntime(this);
        reverseForeground=new ReverseForegroundController(this,mainHandler,
                ()->!UiPrefs.isOemCameraAccessBlocked(UiPrefs.getPrefs(this))&&!CameraProbe.isOemCameraAccessBlocked(),
                job->{Handler worker=oemLifecycleHandler;return worker!=null&&worker.post(job);},
                reason->{cancelParkingAutomation(reason);reverseLaunch.dismiss();});
        MainActivity resumed=MainActivity.resumedCameraActivity();
        if(resumed!=null)reverseForeground.cameraResumed(resumed,false);
        exclusiveCameraLease=new com.drivehub.kamera.birdseye.ExclusiveCameraLease(message->DevRuntimeLog.add("Camera ownership",message));
        ipkRearview = new IpkCameraOverlay(this);
        systemPerformanceOverlay = new SystemPerformanceOverlay(this);
        reverseCompanion = new com.drivehub.kamera.parking.ReverseCompanionOverlay(this);
        com.drivehub.kamera.parking.ManoeuvreReplay.sync(this,
                UiPrefs.isDevManoeuvreReplayEnabled(UiPrefs.getPrefs(this)));
        manoeuvreRecorder = new com.drivehub.kamera.parking.ManoeuvreRecorder(this);
        syncManoeuvreRecorder();
        NotificationChannelHelper.ensureChannel(this, CHANNEL_ID, "MG4 Signal");
        registerDebugBroadcastSniffer();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification n = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.notification_signal_text))
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();
        startForeground(NOTIF_ID, n);
        if (ambientBrightness == null) ambientBrightness = new AmbientBrightnessService(this);
        boolean externalSnapshot = intent != null
                && ParkingSnapshotTriggerReceiver.ACTION_TRIGGER_PARKING_SNAPSHOT.equals(intent.getAction());
        if (externalSnapshot && takeoverManager != null) {
            parkingSnapshot.startExternal(getApplicationContext());
            return START_STICKY;
        }
        // Reserve camera devices as soon as the foreground service is established. This
        // must not wait for model preparation, a visible Activity, R or a recorder.
        if (takeoverManager == null) {
            // Receiver preparation must not suspend healthy camera previews.
            takeoverManager = new OemTakeoverManager(this, exclusiveCameraLease, () -> currentGear,
                    this::sampleOemPresence,
                    () -> mainHandler.post(() -> { if (sInstance == this) updateOverlayDecision(); }));
        }
        if (intent != null && ACTION_RESTORE_OEM_CAMERA.equals(intent.getAction())) {
            requestOemRestore(intent.getParcelableExtra(EXTRA_RESTORE_RESULT));
        }
        registerOemCoexistListener();
        applyOemCoexistState();
        com.drivehub.kamera.birdseye.RivelaAssets.prewarm(getApplicationContext());

        syncPerformanceOverlayState();

        startCarApiListener();
        updateOverlayDecision();
        if (externalSnapshot) parkingSnapshot.startExternal(getApplicationContext());
        return START_STICKY;
    }

    private void syncPerformanceOverlayState() {
        if (systemPerformanceOverlay == null) return;
        if (UiPrefs.isDevPerformanceOverlayEnabled(UiPrefs.getPrefs(this))) {
            systemPerformanceOverlay.start();
        } else {
            systemPerformanceOverlay.stop();
        }
    }

    private void startCarApiListener() {
        if (turnLampSource != null) return;
        ServiceConnection observer = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder service) {
                mainHandler.post(carConnectionRunnable);
            }
            @Override public void onServiceDisconnected(ComponentName name) {
                mainHandler.post(carConnectionRunnable);
            }
        };
        CarServiceConnection connection = new CarServiceConnection(() -> {
            car = CarApiFactory.create(this, observer);
            return car;
        }, SystemClock::elapsedRealtime);
        turnLampSource = new CarTurnSignalSource(connection, mainHandler::post, (lamp, sampledAt) -> {
            int gear = SystemPropertiesHelper.getInt("arcsoft.avm.mCurCarGear", currentGear);
            onVehicleStateSample(lamp, gear, sampledAt);
        }, SystemClock::elapsedRealtime, this::maintainCarApiListener);
        maintainCarApiListener();
    }

    private void maintainCarApiListener() {
        mainHandler.removeCallbacks(carConnectionRunnable);
        if (turnLampSource == null) return;
        boolean subscribed = turnLampSource.refresh();
        boolean allowPolling = UiPrefs.isDevSignalPollingEnabled(UiPrefs.getPrefs(this));
        if (subscribed || !allowPolling) stopPropertyPollingFallback();
        else startPropertyPollingFallback();
        if (!subscribed && !allowPolling && currentLamp != TurnSignal.OFF.getValue()) {
            // No active source: clear a previously polled/callback signal instead of retaining it forever.
            onVehicleStateSample(TurnSignal.OFF.getValue(), currentGear, SystemClock.elapsedRealtime());
        }
        String state = subscribed ? "CarLampManager callback"
                : (allowPolling ? "System property fallback: " : "Polling disabled; callback unavailable: ")
                        + turnLampSource.state();
        if (!state.equals(lastTurnLampSourceState)) {
            lastTurnLampSourceState = state;
            Log.i(TAG, "Turn signal source: " + state);
            DevRuntimeLog.add(TAG, "Turn signal source: " + state);
        }
        // Connection watchdog only: a healthy subscription does not reread the lamp value.
        mainHandler.postDelayed(carConnectionRunnable, CAR_CONNECTION_CHECK_MS);
    }

    private int readTurnLampNow() {
        Integer direct = turnLampSource == null ? null : turnLampSource.readCurrent();
        if (direct != null) return direct;
        return UiPrefs.isDevSignalPollingEnabled(UiPrefs.getPrefs(this))
                ? SystemPropertiesHelper.getInt("arcsoft.avm.mCurCarTurnLamp", currentLamp) : currentLamp;
    }

    private void startPropertyPollingFallback() {
        if (!UiPrefs.isDevSignalPollingEnabled(UiPrefs.getPrefs(this))) return;
        if (pollThread != null) return;
        pollThread = new HandlerThread("SignalPollThread");
        pollThread.start();
        pollHandler = new Handler(pollThread.getLooper());
        final Handler worker = pollHandler;
        final int token = ++pollGeneration;
        polling = true;
        worker.post(new Runnable() {
            @Override
            public void run() {
                if (!polling || token != pollGeneration
                        || !UiPrefs.isDevSignalPollingEnabled(UiPrefs.getPrefs(SignalService.this))) return;
                final int lamp = SystemPropertiesHelper.getInt("arcsoft.avm.mCurCarTurnLamp", 0);
                final int gear = SystemPropertiesHelper.getInt("arcsoft.avm.mCurCarGear", 0);
                final long sampledAtMs = SystemClock.elapsedRealtime();
                mainHandler.post(() -> {
                    if (!polling || token != pollGeneration
                            || !UiPrefs.isDevSignalPollingEnabled(UiPrefs.getPrefs(SignalService.this))) return;
                    onVehicleStateSample(lamp, gear, sampledAtMs);
                });
                if (polling && token == pollGeneration) worker.postDelayed(this, readNextPollingDelayMs(lamp));
            }
        });
    }

    private void stopPropertyPollingFallback() {
        polling = false;
        ++pollGeneration;
        if (pollHandler != null) {
            pollHandler.removeCallbacksAndMessages(null);
            pollHandler = null;
        }
        if (pollThread != null) {
            pollThread.quitSafely();
            pollThread = null;
        }
    }

    private void onVehicleStateSample(int lamp, int gear, long sampledAtMs) {
        currentLamp = lamp;
        currentGear = gear;
        // R ends an OEM visit: exclusive mode takes the reversing cameras back.
        if (currentGear == REVERSE_GEAR_VALUE) UiPrefs.setOemManualVisit(UiPrefs.getPrefs(this), false);
        updateOemCameraAccess();
        if (waitForSignalSampleAfterOemReleaseAtMs > 0L
                && sampledAtMs >= waitForSignalSampleAfterOemReleaseAtMs) {
            waitForSignalSampleAfterOemReleaseAtMs = 0L;
            DevRuntimeLog.add("SignalService", "Fresh lamp sample after OEM release: " + lamp);
        }
        reconcileOemAvmState();
        updateParkingGear(gear);
        updateOverlayDecision();
        syncReverseCompanion();
    }

    private void onGearStateSample(int gear) {
        if (gear != Integer.MIN_VALUE) currentGear = gear;
        // R ends an OEM visit: exclusive mode takes the reversing cameras back.
        if (currentGear == REVERSE_GEAR_VALUE) UiPrefs.setOemManualVisit(UiPrefs.getPrefs(this), false);
        updateOemCameraAccess();
        reconcileOemAvmState();
        updateParkingGear(gear);
        updateOverlayDecision();
        syncReverseCompanion();
    }

    private void syncManoeuvreRecorder() {
        if (manoeuvreRecorder != null)
            manoeuvreRecorder.update(UiPrefs.isDevManoeuvreRecorderEnabled(UiPrefs.getPrefs(this)));
    }

    /** Only while the OEM rear view owns the cameras: R with Allow OEM, and the Parking setting on. */
    private void syncReverseCompanion() {
        if (reverseCompanion == null) return;
        SharedPreferences prefs = UiPrefs.getPrefs(this);
        // On the car, R only: a replay left switched on in Dev showed it at every stop in P.
        // A replay still shows it where no gear is reported at all (the emulator). A parallel-parking
        // plan is still tracked out of R (N on the way, D for the forward reprise moves) and comes back
        // with the next R; P ends it, and driving off ends it in the view itself.
        // The car always publishes its AVM gear; currentGear alone is 0 until the first gear change.
        boolean emulator = SystemPropertiesHelper.getInt("arcsoft.avm.mCurCarGear", -1) < 0;
        boolean enabled = UiPrefs.isReverseCompanionEnabled(prefs);
        boolean reverse = currentGear == REVERSE_GEAR_VALUE && UiPrefs.shouldYieldToOem(prefs);
        boolean replay = emulator && com.drivehub.kamera.parking.ManoeuvreReplay.active();
        boolean show = enabled && (reverse || replay);
        if (show != companionShown) {
            companionShown = show;
            DevRuntimeLog.add("SignalService", "Reverse companion " + (show ? "shown" : "hidden")
                    + ": gear=" + currentGear + " reverse=" + reverse + " replay=" + replay);
        }
        reverseCompanion.update(show);
    }

    private boolean isOemCoexistActive() {
        try {
            return UiPrefs.shouldYieldToOem(UiPrefs.getPrefs(this));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void registerOemCoexistListener() {
        if (oemCoexistPrefListener != null) return;
        SharedPreferences prefs = UiPrefs.getPrefs(this);
        oemCoexistPrefListener = (sp, key) -> {
            if (UiPrefs.KEY_DEV_MANOEUVRE_RECORDER.equals(key)) mainHandler.post(this::syncManoeuvreRecorder);
            if (UiPrefs.KEY_REVERSE_COMPANION.equals(key)) mainHandler.post(this::syncReverseCompanion);
            if (UiPrefs.KEY_DEV_REVERSE_COMPANION_CLUSTER.equals(key)) mainHandler.post(() -> {
                // The screen is chosen when the windows are added: close them, then reopen if still in R.
                if (reverseCompanion != null) reverseCompanion.update(false);
                syncReverseCompanion();
            });
            if (UiPrefs.KEY_DEV_MANOEUVRE_REPLAY.equals(key)) mainHandler.post(() -> {
                com.drivehub.kamera.parking.ManoeuvreReplay.sync(this, UiPrefs.isDevManoeuvreReplayEnabled(sp));
                syncReverseCompanion();
            });
            if (UiPrefs.KEY_DEV_SIGNAL_POLLING_ENABLED.equals(key)) {
                if (Looper.myLooper() == mainHandler.getLooper()) maintainCarApiListener();
                else mainHandler.post(carConnectionRunnable);
            }
            if (UiPrefs.KEY_OEM_TAKEOVER_YIELD.equals(key) || UiPrefs.KEY_OEM_AVM_COEXIST.equals(key) || UiPrefs.KEY_OEM_MANUAL_VISIT.equals(key)
                    || UiPrefs.KEY_EXTERNAL_CAMERA_PAUSED.equals(key)) {
                mainHandler.post(this::applyOemCoexistState);
                mainHandler.post(this::syncReverseCompanion);
            } else if (ParkingSnapshot.KEY_ENABLED.equals(key) && !ParkingSnapshot.isEnabled(sp)) {
                parkingSnapshot.cancelAutomatic();
            } else if (UiPrefs.KEY_PARKING_REVERSE_FOREGROUND.equals(key)) {
                mainHandler.post(()->{if(reverseForeground!=null)reverseForeground.vehicleSample(guidanceGear);});
            } else if (UiPrefs.KEY_PARKING_AUTO_CLOSE_ON_PARK.equals(key)) {
                boolean enabled = UiPrefs.isParkingAutoCloseOnParkEnabled(sp);
                // Invalidate queued requests immediately when a UI toggle is switched off.
                if (Looper.myLooper() == mainHandler.getLooper()) parkClose.configure(enabled);
                else mainHandler.post(() -> parkClose.configure(enabled));
            } else if (UiPrefs.KEY_PARKING_AUTO_CLOSE.equals(key)
                    || UiPrefs.KEY_PARKING_AUTO_CLOSE_SPEED.equals(key)
                    || UiPrefs.KEY_PARKING_AUTO_OPEN_DRIVE.equals(key)) {
                mainHandler.post(() -> {
                    configureParkingAutomation();
                    refreshParkingSpeedMonitoring();
                });
            } else if (UiPrefs.KEY_DIGITAL_REARVIEW_DISPLAY_TARGET.equals(key)
                    || UiPrefs.KEY_DIGITAL_REARVIEW_IPK_SCREEN.equals(key)) {
                requestRecheck();
            } else if (UiPrefs.KEY_DIGITAL_REARVIEW_ENABLED.equals(key)) {
                mainHandler.post(() -> {
                    // Any explicit pref change cancels the temp-hide so the new state takes effect immediately.
                    mainHandler.removeCallbacks(rearviewRestoreRunnable);
                    rearviewTempHiddenUntilMs = 0L;
                    applyOemCoexistState();
                    requestRecheck();
                });
            }
        };
        prefs.registerOnSharedPreferenceChangeListener(oemCoexistPrefListener);
    }

    private void unregisterOemCoexistListener() {
        if (oemCoexistPrefListener == null) return;
        try {
            UiPrefs.getPrefs(this).unregisterOnSharedPreferenceChangeListener(oemCoexistPrefListener);
        } catch (Throwable ignored) {
        }
        oemCoexistPrefListener = null;
    }

    private void applyOemCoexistState() {
        shortcuts.configure();
        updateOemCameraAccess();
        // Gear changes must still be observed when CarLampManager is available and coexist is off.
        startOemLifecycleMonitor();
        if (!isOemCoexistActive()) {
            // OEM coexist is off — release any stuck latch and resume recording.
            if (isOemAvmLatchedActive()) {
                setOemAvmActive(this, false);
                RecordingService.resumeAfterOemRequest(this);
            }
        }
        updateReverseLaunch();
    }

    private void startOemLifecycleMonitor() {
        if (oemLifecycleThread != null) return;
        oemLifecycleThread = new HandlerThread("OemAvmLifecycleMonitor");
        oemLifecycleThread.start();
        oemLifecycleHandler = new Handler(oemLifecycleThread.getLooper());
        oemLifecycleMonitoring = true;
        guidanceGear=com.drivehub.kamera.steering.GearSnapshot.EMPTY;
        vehicleMotion=com.drivehub.kamera.steering.VehicleMotionSnapshot.EMPTY;
        final int token=++oemMonitorGeneration;
        final Handler monitor=oemLifecycleHandler;
        // The AVM sysprop is sticky across reboots — if the previous session ended with "Start"
        // (crash, force-kill) and AVM is no longer actually in the foreground, treating that
        // stale value as the baseline causes the next genuine open→close cycle to fire a
        // "resume" without a preceding "pause". Reset stale Starts to DestroyEnd so the next
        // real Start triggers the pause path correctly.
        String initialState = SystemPropertiesHelper.getString(OEM_LIFECYCLE_PROP);
        if (isOemCoexistActive() && OEM_LIFECYCLE_START.equals(initialState) && !isOemAvmInForeground()) {
            DevRuntimeLog.add("SignalService",
                    "OEM lifecycle: stale 'Start' on monitor start — resetting baseline");
            initialState = OEM_LIFECYCLE_DESTROYED;
        }
        lastOemLifecycle = initialState;
        lastOemGear = Integer.MIN_VALUE;
        lastOemGearSampleMs = 0;
        DevRuntimeLog.add("SignalService",
                "OEM lifecycle monitor started, initial='" + initialState + "'");
        monitor.post(new Runnable() {
            @Override
            public void run() {
                if (!oemLifecycleMonitoring||token!=oemMonitorGeneration) return;
                // CarLampManager may not emit a callback when only the gear changes.
                int rawGear = SystemPropertiesHelper.getInt("arcsoft.avm.mCurCarGear", Integer.MIN_VALUE);
                int gear = rawGear==Integer.MIN_VALUE?currentGear:rawGear;
                float speedKmh=VehicleSpeedReader.readSpeedKmhOrNaN();
                long sampledAt = SystemClock.elapsedRealtime();
                if(!oemLifecycleMonitoring||token!=oemMonitorGeneration)return;
                guidanceGear=com.drivehub.kamera.steering.GearSnapshot.value(rawGear,sampledAt);
                vehicleMotion=com.drivehub.kamera.steering.VehicleMotionSnapshot.value(speedKmh,rawGear,sampledAt);
                ReverseForegroundController foregroundController=reverseForeground;
                if(foregroundController!=null)foregroundController.sampleOnWorker();
                if (rawGear != lastOemGear || (sampledAt - lastOemGearSampleMs >= 250
                        && (gear == REVERSE_GEAR_VALUE
                        || UiPrefs.isOemCameraAccessBlocked(UiPrefs.getPrefs(SignalService.this))))) {
                    lastOemGear = rawGear;
                    lastOemGearSampleMs = sampledAt;
                    mainHandler.post(() -> { if (oemLifecycleMonitoring&&token==oemMonitorGeneration) onGearStateSample(rawGear); });
                }
                String state = SystemPropertiesHelper.getString(OEM_LIFECYCLE_PROP);
                if (!state.equals(lastOemLifecycle)) {
                    String prev = lastOemLifecycle;
                    lastOemLifecycle = state;
                    mainHandler.post(() -> {if(oemLifecycleMonitoring&&token==oemMonitorGeneration)onOemLifecycleChanged(prev,state);});
                }
                if(oemLifecycleMonitoring&&token==oemMonitorGeneration)monitor.postDelayed(this, OEM_LIFECYCLE_POLL_MS);
            }
        });
    }

    private void stopOemLifecycleMonitor() {
        if (oemLifecycleThread == null) return;
        DevRuntimeLog.add("SignalService", "OEM lifecycle monitor stopped");
        oemLifecycleMonitoring = false;++oemMonitorGeneration;
        guidanceGear=com.drivehub.kamera.steering.GearSnapshot.EMPTY;
        vehicleMotion=com.drivehub.kamera.steering.VehicleMotionSnapshot.EMPTY;
        if (oemLifecycleHandler != null) {
            oemLifecycleHandler.removeCallbacksAndMessages(null);
        }
        oemLifecycleThread.quitSafely();
        oemLifecycleThread = null;
        oemLifecycleHandler = null;
        lastObservedOemForeground = false;
        oemAbsentSince = 0;
    }

    private void onOemLifecycleChanged(String prev, String next) {
        traceCameraEvent("OEM lifecycle " + prev + " -> " + next);
        if (!isOemCoexistActive()) {
            if (OEM_LIFECYCLE_START.equals(next)) shortcuts.oemStarted();
            updateReverseLaunch();
            return;
        }
        DevRuntimeLog.add("SignalService", "OEM lifecycle: '" + prev + "' => '" + next + "'");
        if (OEM_LIFECYCLE_START.equals(next)) {
            setOemAvmActive(this, true);
            RecordingService.pauseForOemRequest(this);
        } else if (OEM_LIFECYCLE_DESTROYED.equals(next)) {
            setOemAvmActive(this, false);
            RecordingService.resumeAfterOemRequest(this);
        }
    }

    private String readHazardDebugText() {
        return buildHazardDebugText(
                readHazardPropertyValue(this, car, HAZARD_LIGHTS_STATE_PROP_ID),
                readHazardPropertyValue(this, car, HAZARD_LIGHTS_SWITCH_PROP_ID)
        );
    }

    private static String buildHazardDebugText(Integer stateValue, Integer switchValue) {
        return "state=" + formatHazardDebugValue(stateValue) + " switch=" + formatHazardDebugValue(switchValue);
    }

    private static String formatHazardDebugValue(Integer value) {
        return value == null ? "null" : String.valueOf(value);
    }

    private static Integer readHazardPropertyValue(Context context, Object existingCar, int propertyId) {
        Object localCar = existingCar;
        boolean disconnectAfterRead = false;
        try {
            if (localCar == null) {
                Class<?> carClass = Class.forName("android.car.Car");
                Method createCar = carClass.getMethod("createCar", Context.class);
                localCar = createCar.invoke(null, context);
                if (localCar == null) return null;
                Method connect = carClass.getMethod("connect");
                connect.invoke(localCar);
                disconnectAfterRead = true;
            }

            Method getCarManager = localCar.getClass().getMethod("getCarManager", String.class);
            Object propertyManager = getCarManager.invoke(localCar, "property");
            if (propertyManager == null) return null;

            Method getProperty = propertyManager.getClass().getMethod(
                    "getProperty", Class.class, int.class, int.class);
            Object value = getProperty.invoke(propertyManager, Integer.class, propertyId, 0);
            return value instanceof Integer ? (Integer) value : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (disconnectAfterRead && localCar != null) {
                try {
                    Method disconnect = localCar.getClass().getMethod("disconnect");
                    disconnect.invoke(localCar);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private DigitalRearviewPolicy.Outputs rearviewOutputs() {
        SharedPreferences prefs = UiPrefs.getPrefs(this);
        boolean enabled = UiPrefs.isDigitalRearviewEnabled(prefs);
        boolean oemBlocked = enabled && (isOemAvmLatchedActive() || isOemAvmInForeground());
        return DigitalRearviewPolicy.selectOutputs(enabled,
                UiPrefs.getDigitalRearviewDisplayTarget(prefs), isRearviewTempHidden(),
                MainActivity.isMainVisible() || MainActivity.isSettingsDialogOpen(),
                currentGear == REVERSE_GEAR_VALUE || TileViewActivity.isVisible() || oemBlocked);
    }

    private void updateIpkRearview(DigitalRearviewPolicy.Outputs outputs) {
        if (ipkRearview == null) return;
        if (outputs.ipk) ipkRearview.show();
        else if (outputs.fadeIpkExit) ipkRearview.hideWithFade();
        else ipkRearview.hide();
    }

    private boolean isParkingAutomationReady() {
        OemTakeoverController.Snapshot ownership = takeoverSnapshot();
        return ownership != null && ownership.state == OemTakeoverController.State.EXCLUSIVE
                && ownership.receiverBlocked && !isOemCoexistActive()
                && !UiPrefs.getPrefs(this).getBoolean(UiPrefs.KEY_EXTERNAL_CAMERA_PAUSED, false);
    }

    /** Main-thread only. Keep the existing reverse launch and dismissal policy. */
    private void updateReverseLaunch() {
        shortcuts.checkAccess();
        if(reverseForeground!=null)reverseForeground.vehicleSample(guidanceGear);
        boolean ready = isParkingAutomationReady();
        configureParkingAutomation();
        if (!ready) cancelParkingAutomation("camera access unavailable");
        ReverseLaunchPolicy.Decision decision = reverseLaunch.update(!ready, currentGear,
                MainActivity.isMainVisible(), false, ready, SystemClock.elapsedRealtime());
        if(decision.showCamera) {
            openAutomaticParking(CameraIndex.REAR, "R");
        }
    }

    private void configureParkingAutomation() {
        SharedPreferences prefs = UiPrefs.getPrefs(this);
        parkingAutomation.configure(UiPrefs.isParkingAutoCloseEnabled(prefs),
                UiPrefs.getParkingAutoCloseSpeedKmh(prefs));
    }

    private void updateParkingGear(int gear) {
        parkClose.configure(UiPrefs.isParkingAutoCloseOnParkEnabled(UiPrefs.getPrefs(this)));
        ParkClosePolicy.Request close = parkClose.onGear(gear, MainActivity.foregroundCameraViewId());
        if (gear != 1) {
            parkingSnapshot.cancelAutomatic();
        } else if (parkClose.enteredPark() && ParkingSnapshot.isEnabled(UiPrefs.getPrefs(this))) {
            parkingSnapshot.startAutomatic(getApplicationContext());
        }
        if (close != null) {
            DevRuntimeLog.add(TAG, "Parking close requested: P, transition=" + close.transition);
            sendBroadcast(new Intent(ACTION_CLOSE_ON_PARK).setPackage(getPackageName())
                    .putExtra(EXTRA_PARK_CLOSE_VIEW, close.viewId)
                    .putExtra(EXTRA_PARK_CLOSE_TRANSITION, close.transition));
        }
        configureParkingAutomation();
        boolean ready = isParkingAutomationReady();
        if (!ready) cancelParkingAutomation("camera access unavailable");
        if (parkingAutomation.onGear(ready,
                UiPrefs.isParkingAutoOpenDriveEnabled(UiPrefs.getPrefs(this)), gear,
                MainActivity.isMainVisible())) openAutomaticParking(CameraIndex.FRONT, "P -> D");
        if (parkingAutomation.session() == null) mainHandler.removeCallbacks(parkingSpeedRunnable);
    }

    private void openAutomaticParking(CameraIndex camera, String reason) {
        String session = parkingAutomation.session();
        if (session == null) {
            session = java.util.UUID.randomUUID().toString();
            parkingAutomation.begin(session);
        }
        try {
            startActivity(MainActivity.showAutomaticParkingIntent(this, camera.getVideoIndex(), session));
            DevRuntimeLog.add(TAG, "Parking automatic open: " + reason);
        } catch (RuntimeException error) {
            cancelParkingAutomation("opening failed");
            Log.w(TAG, "Parking camera launch failed", error);
        }
    }

    private void refreshParkingSpeedMonitoring() {
        mainHandler.removeCallbacks(parkingSpeedRunnable);
        if (parkingAutomation.shouldPollSpeed()) mainHandler.postDelayed(parkingSpeedRunnable, PARKING_SPEED_POLL_MS);
    }

    private void pollParkingSpeed() {
        onParkingSpeedSample(VehicleSpeedReader.readSpeedKmhOrNaN());
        refreshParkingSpeedMonitoring();
    }

    private void onParkingSpeedSample(float speedKmh) {
        if (!isParkingAutomationReady()) {
            cancelParkingAutomation("camera access unavailable");
            return;
        }
        configureParkingAutomation();
        if (parkingAutomation.onSpeed(speedKmh)) {
            sendBroadcast(new Intent(ACTION_CLOSE_PARKING).setPackage(getPackageName())
                    .putExtra(EXTRA_PARKING_SESSION, parkingAutomation.session()));
        }
    }

    private void cancelParkingAutomation(String reason) {
        if (parkingAutomation.session() != null) DevRuntimeLog.add(TAG, "Parking session ended: " + reason);
        parkingAutomation.cancel();
        mainHandler.removeCallbacks(parkingSpeedRunnable);
    }

    /** Activity callbacks and the speed policy share the main thread. */
    public static boolean onParkingActivityShown(String session) {
        SignalService inst = sInstance;
        if (inst == null) return false;
        if (session == null || !inst.isParkingAutomationReady()) {
            inst.cancelParkingAutomation("manual view or camera handoff");
            return false;
        }
        boolean accepted = inst.parkingAutomation.shown(session);
        if (accepted) {
            inst.configureParkingAutomation();
            inst.refreshParkingSpeedMonitoring();
        }
        return accepted;
    }

    public static void onParkingActivityStopped(String session, boolean recreating) {
        onParkingActivityStopped(session,recreating,false);
    }

    public static void onParkingActivityStopped(String session,boolean recreating,boolean temporarilyHidden) {
        SignalService inst = sInstance;
        if (inst == null || !inst.parkingAutomation.matches(session)) return;
        if (recreating||temporarilyHidden) {
            inst.parkingAutomation.recreating(session);
            inst.mainHandler.removeCallbacks(inst.parkingSpeedRunnable);
        } else {
            inst.cancelParkingAutomation("view closed or backgrounded");
            inst.reverseLaunch.dismiss();
        }
    }

    public static boolean closeAutomaticParkingSession(String session) {
        SignalService inst = sInstance;
        if (inst == null || !inst.isParkingAutomationReady()) return false;
        inst.configureParkingAutomation();
        if (!inst.parkingAutomation.canClose(session)) return false;
        DevRuntimeLog.add(TAG, "Parking automatic close: speed threshold reached");
        inst.cancelParkingAutomation("automatic close");
        inst.reverseLaunch.dismiss();
        return true;
    }

    public static void onMainClosedByUser() {
        SignalService inst=sInstance;
        if(inst!=null) {
            if(inst.reverseForeground!=null)inst.reverseForeground.dismiss("user closed camera");
            inst.parkClose.viewStopped(MainActivity.foregroundCameraViewId());
            inst.cancelParkingAutomation("manual close");
            inst.reverseLaunch.dismiss();
        }
    }

    public static void onMainCameraResumed(MainActivity activity,boolean userOpen) {
        SignalService inst=sInstance;
        if(inst!=null&&inst.reverseForeground!=null)inst.reverseForeground.cameraResumed(activity,userOpen);
    }
    public static void onMainCameraPaused(MainActivity activity) {
        SignalService inst=sInstance;
        if(inst!=null&&inst.reverseForeground!=null)inst.reverseForeground.cameraPaused(activity);
    }
    public static boolean retainReverseSession(MainActivity activity) {
        SignalService inst=sInstance;
        return inst!=null&&inst.reverseForeground!=null&&inst.reverseForeground.retainSession(activity);
    }
    public static String reverseForegroundDiagnostic() {
        SignalService inst=sInstance;
        return inst!=null&&inst.reverseForeground!=null?inst.reverseForeground.diagnostic():"R foreground: service stopped";
    }

    public static void onParkCloseViewStarted(String viewId) {
        SignalService inst = sInstance;
        if (inst != null) inst.parkClose.viewStarted(viewId);
    }

    public static void onParkCloseViewStopped(String viewId) {
        SignalService inst = sInstance;
        if (inst != null) inst.parkClose.viewStopped(viewId);
    }

    public static ParkClosePolicy.Request pendingParkClose(String viewId) {
        SignalService inst = sInstance;
        if (inst == null || viewId == null || !viewId.equals(MainActivity.foregroundCameraViewId())) return null;
        inst.parkClose.configure(UiPrefs.isParkingAutoCloseOnParkEnabled(UiPrefs.getPrefs(inst)));
        return inst.parkClose.pendingFor(viewId);
    }

    /** Main-thread only; P-close is independent of automatic-session and OEM ownership checks. */
    public static boolean closeOnPark(String viewId, String transition) {
        SignalService inst = sInstance;
        if (inst == null || inst.currentGear != 1 || viewId == null
                || !viewId.equals(MainActivity.foregroundCameraViewId())) return false;
        inst.parkClose.configure(UiPrefs.isParkingAutoCloseOnParkEnabled(UiPrefs.getPrefs(inst)));
        if (!inst.parkClose.consume(viewId, transition)) return false;
        DevRuntimeLog.add(TAG, "Parking automatic close: P, transition=" + transition);
        inst.cancelParkingAutomation("P");
        inst.reverseLaunch.dismiss();
        return true;
    }

    public static void onExclusiveOemStart() {
        SignalService inst=sInstance;
        if(inst!=null)inst.mainHandler.post(()->{if(!inst.isOemCoexistActive())inst.updateReverseLaunch();});
    }

    private void updateOverlayDecision() {
        try { updateOverlayDecisionForCameraAccess(); }
        finally { CameraHandoffController.demand("signal-policy", false); }
    }

    private void updateOverlayDecisionForCameraAccess() {
        updateReverseLaunch();
        // OEM ownership takes priority over main routing, including reverse and Settings.
        if (updateOemCameraAccess()) return;
        if (oemOverlayRecovery.isPending()) return;
        // Update the independent IPK output before applying any main-screen routing or cache.
        final DigitalRearviewPolicy.Outputs rearview = rearviewOutputs();
        updateIpkRearview(rearview);
        final TurnSignal signal = TurnSignal.fromValue(currentLamp);
        refreshLaneChangeSpeedMonitoring(signal);
        final boolean laneChangeSpeedEligible = isSignalAllowedAtCurrentSpeed();

        // Skip work if nothing changed.
        if (currentLamp == lastLamp
                && currentGear == readCachedGear()
                && laneChangeSpeedEligible == lastLaneChangeSpeedEligible) {
            return;
        }
        int previousLamp = lastLamp;
        cacheGear(currentGear);
        lastLamp = currentLamp;
        lastLaneChangeSpeedEligible = laneChangeSpeedEligible;
        maybeTriggerDashcamEventForHazards(previousLamp);

        int nextMode;
        if (currentGear == REVERSE_GEAR_VALUE) {
            nextMode = 3;
        } else if (signal == TurnSignal.LEFT && !isSignalTempHidden()
                && !isWaitingForSignalSampleAfterOemRelease()
                && laneChangeSpeedEligible) {
            nextMode = 1;
        } else if (signal == TurnSignal.RIGHT && !isSignalTempHidden()
                && !isWaitingForSignalSampleAfterOemRelease()
                && laneChangeSpeedEligible) {
            nextMode = 2;
        } else if (rearview.infotainment) {
            nextMode = 4;
        } else {
            nextMode = 0;
        }

        if (nextMode == currentMode) return;
        int previousMode = currentMode;

        // If MainActivity is visible, do not use the overlay; route the main preview camera instead.
        // The mirror's infotainment output is paused while our app UI is visible.
        if (MainActivity.shouldBlockOverlay()) {
            OverlayService.hideOverlay(this);
            if (delaySignalExit(previousMode, nextMode, false)) return;
            currentMode = nextMode;
            mainHandler.removeCallbacks(hideRunnable);
            if (nextMode == 1 || nextMode == 2) markOverlayShownNow();
            else clearOverlayShownTimestamp();
            // Signal off must restore the gear view rather than leave a side camera selected.
            CameraIndex targetCamera = (nextMode == 3) ? CameraIndex.REAR
                    : (nextMode == 1) ? CameraIndex.LEFT
                    : (nextMode == 2) ? CameraIndex.RIGHT
                    : CameraIndex.FRONT;
            Intent i = new Intent(ACTION_ROUTE_CAMERA);
            i.setPackage(getPackageName());
            i.putExtra(EXTRA_CAMERA_INDEX, targetCamera.getVideoIndex());
            sendBroadcast(i);
            Log.i(TAG, "Main visible => route camera to main preview: " + targetCamera);
            return;
        }

        // TileView holds all four cameras directly — suppress every overlay to avoid conflicts.
        if (TileViewActivity.isVisible()) {
            currentMode = nextMode;
            mainHandler.removeCallbacks(hideRunnable);
            clearOverlayShownTimestamp();
            OverlayService.hideOverlay(this);
            Log.i(TAG, "TileView visible => suppress overlay (mode " + nextMode + ")");
            return;
        }

        // Signal overlay and digital rearview are controlled separately.
        if ((nextMode == 1 || nextMode == 2) && !isOverlayEnabled()) {
            currentMode = nextMode;
            // Also hide any leftover overlay if the setting is disabled.
            mainHandler.removeCallbacks(hideRunnable);
            clearOverlayShownTimestamp();
            OverlayService.hideOverlay(this);
            Log.i(TAG, "Overlay disabled in settings => no overlay, only listening.");
            return;
        }

        if (nextMode == 3) { // reverse
            currentMode = nextMode;
            // Full MainActivity handles exclusive R; coexist leaves the OEM in control.
            mainHandler.removeCallbacks(hideRunnable);
            clearOverlayShownTimestamp();
            OverlayService.hideOverlay(this);
            Log.i(TAG, "Reverse => no overlay (disabled for reverse)");
            return;
        }

        // Prefer the OEM AVM latch from broadcasts so we can react immediately before
        // ActivityManager catches up and the OEM app is actually top-most.
        if (isOemAvmLatchedActive() || isOemAvmInForeground()) {
            currentMode = nextMode;
            mainHandler.removeCallbacks(hideRunnable);
            clearOverlayShownTimestamp();
            OverlayService.hideOverlay(this);
            Log.i(TAG, "OEM AVM active/visible (turn signal) => skip overlay.");
            return;
        }

        if (delaySignalExit(previousMode, nextMode, nextMode == 4)) return;

        currentMode = nextMode;
        mainHandler.removeCallbacks(hideRunnable);
        if (nextMode == 1) {
            markOverlayShownNow();
            OverlayService.showOverlay(this, CameraIndex.LEFT.getVideoIndex());
            Log.i(TAG, "Left signal => overlay " + CameraIndex.LEFT);
        } else if (nextMode == 2) {
            markOverlayShownNow();
            OverlayService.showOverlay(this, CameraIndex.RIGHT.getVideoIndex());
            Log.i(TAG, "Right signal => overlay " + CameraIndex.RIGHT);
        } else if (nextMode == 4) {
            clearOverlayShownTimestamp();
            OverlayService.showOverlay(this, CameraIndex.REAR.getVideoIndex(),
                    OverlayService.OVERLAY_REASON_DIGITAL_REARVIEW);
            Log.i(TAG, "Digital rearview => overlay " + CameraIndex.REAR);
        } else {
            clearOverlayShownTimestamp();
            if (previousMode == -2 && !isSignalTempHidden()) {
                OverlayService.hideOverlayWithFade(this);
            } else {
                OverlayService.hideOverlay(this);
            }
            Log.i(TAG, "No active overlay mode => overlay hide");
        }
    }

    /** Main preview and floating tile share the same short-indication timing. */
    private boolean delaySignalExit(int previousMode, int nextMode, boolean returningToRearview) {
        if ((previousMode != 1 && previousMode != 2) || (nextMode != 0 && nextMode != 4))
            return false;
        currentMode = -2;
        // Switching to the floating mirror only waits for the remaining minimum on-time.
        long delayMs = returningToRearview ? computeRemainingMinShowMs() : computeOverlayHideDelayMs();
        mainHandler.removeCallbacks(hideRunnable);
        mainHandler.postDelayed(hideRunnable, delayMs);
        Log.i(TAG, "Signal off => will reapply camera state after " + delayMs + "ms");
        return true;
    }

    private void maybeTriggerDashcamEventForHazards(int previousLamp) {
        if (TurnSignal.fromValue(currentLamp) != TurnSignal.HAZARD) {
            return;
        }
        if (previousLamp == Integer.MIN_VALUE || TurnSignal.fromValue(previousLamp) == TurnSignal.HAZARD) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if ((now - lastHazardTriggerAtMs) < HAZARD_TRIGGER_COOLDOWN_MS) {
            Log.i(TAG, "Hazard trigger ignored due to cooldown");
            return;
        }
        lastHazardTriggerAtMs = now;
        RecordingService.triggerEventSave(this);
        Log.i(TAG, "Hazard lights => dashcam event trigger");
    }

    // Simple gear-change cache so mode transitions are not missed.
    private int lastGear = Integer.MIN_VALUE;
    private int readCachedGear() {
        return lastGear;
    }
    private void cacheGear(int g) {
        lastGear = g;
    }

    private boolean isOverlayEnabled() {
        try {
            return UiPrefs.isOverlayOnSignalEnabled(UiPrefs.getPrefs(this));
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean isSignalAllowedAtCurrentSpeed() {
        try {
            SharedPreferences prefs = UiPrefs.getPrefs(this);
            return LaneChangeMode.allowsSignalCamera(
                    UiPrefs.isLaneChangesOnlyEnabled(prefs),
                    VehicleSpeedReader.readSpeedKmh(),
                    UiPrefs.getLaneChangeMinSpeedKmh(prefs)
            );
        } catch (Throwable t) {
            return false;
        }
    }

    private void refreshLaneChangeSpeedMonitoring(TurnSignal signal) {
        mainHandler.removeCallbacks(laneChangeSpeedRunnable);
        try {
            if ((signal == TurnSignal.LEFT || signal == TurnSignal.RIGHT)
                    && UiPrefs.isLaneChangesOnlyEnabled(UiPrefs.getPrefs(this))) {
                mainHandler.postDelayed(laneChangeSpeedRunnable, LANE_CHANGE_SPEED_POLL_MS);
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean isRearviewTempHidden() {
        return rearviewTempHiddenUntilMs > 0L
                && android.os.SystemClock.elapsedRealtime() < rearviewTempHiddenUntilMs;
    }

    private boolean isSignalTempHidden() {
        return signalTempHiddenUntilMs > 0L
                && android.os.SystemClock.elapsedRealtime() < signalTempHiddenUntilMs;
    }

    private boolean isWaitingForSignalSampleAfterOemRelease() {
        return waitForSignalSampleAfterOemReleaseAtMs > 0L;
    }

    private long readOverlayHideDelayMs() {
        SharedPreferences sp = UiPrefs.getPrefs(this);
        return UiPrefs.getOverlayHideDelayMs(sp);
    }

    private long readOverlayMinShowMs() {
        SharedPreferences sp = UiPrefs.getPrefs(this);
        return UiPrefs.getOverlayMinShowMs(sp);
    }

    private int readNextPollingDelayMs(int lamp) {
        SharedPreferences sp = UiPrefs.getPrefs(this);
        TurnSignal signal = TurnSignal.fromValue(lamp);
        if (signal == TurnSignal.LEFT || signal == TurnSignal.RIGHT) {
            return UiPrefs.getDevSignalOffPollMs(sp);
        }
        return UiPrefs.getDevDefaultPollMs(sp);
    }

    private void markOverlayShownNow() {
        overlayShownAtMs = SystemClock.elapsedRealtime();
    }

    private void clearOverlayShownTimestamp() {
        overlayShownAtMs = 0L;
    }

    private long computeOverlayHideDelayMs() {
        long hideDelayMs = readOverlayHideDelayMs();
        long minShowMs = readOverlayMinShowMs();
        long shownAtMs = overlayShownAtMs;
        if (shownAtMs <= 0L || minShowMs <= 0L) {
            return hideDelayMs;
        }
        long elapsedVisibleMs = Math.max(0L, SystemClock.elapsedRealtime() - shownAtMs);
        long remainingMinShowMs = Math.max(0L, minShowMs - elapsedVisibleMs);
        return Math.max(hideDelayMs, remainingMinShowMs);
    }

    // Only the remaining min-show time, without adding the regular hide delay.
    // Used when transitioning from a signal overlay to rearview (mode 4).
    private long computeRemainingMinShowMs() {
        long minShowMs = readOverlayMinShowMs();
        long shownAtMs = overlayShownAtMs;
        if (shownAtMs <= 0L || minShowMs <= 0L) {
            return 0L;
        }
        long elapsedVisibleMs = Math.max(0L, SystemClock.elapsedRealtime() - shownAtMs);
        return Math.max(0L, minShowMs - elapsedVisibleMs);
    }

    private boolean isOemAvmInForeground() {
        return Boolean.TRUE.equals(readOemAvmForegroundState());
    }

    /** The task can be visible even when the short-lived Start property was missed. */
    private boolean sampleOemPresence() {
        ComponentName top = readForegroundActivity();
        Boolean foreground = top == null ? null : OEM_AVM_PACKAGE.equals(top.getPackageName());
        OemTakeoverController.Snapshot owner = takeoverSnapshot();
        if (Boolean.TRUE.equals(foreground) && (OEM_AVM_PACKAGE + ".AVMActivity").equals(top.getClassName())
                && owner != null && owner.state == OemTakeoverController.State.EXCLUSIVE) {
            mainHandler.post(() -> { if (sInstance == this) shortcuts.oemStarted(); });
        }
        return takeoverPresence.busy(foreground, SystemPropertiesHelper.getString(OEM_LIFECYCLE_PROP),
                SystemClock.elapsedRealtime());
    }

    private Boolean readOemAvmForegroundState() {
        ComponentName top = readForegroundActivity();
        return top == null ? null : OEM_AVM_PACKAGE.equals(top.getPackageName());
    }

    private ComponentName readForegroundActivity() {
        try {
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return null;
            // Because this is a system app, getRunningTasks(1) is usually permitted.
            java.util.List<ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(1);
            if (tasks == null || tasks.isEmpty()) return null;
            return tasks.get(0).topActivity;
        } catch (Throwable t) {
            Log.w(TAG, "isOemAvmInForeground failed: " + t);
            return null;
        }
    }

    private boolean isOemAvmLatchedActive() {
        try {
            return UiPrefs.isOemAvmActive(UiPrefs.getPrefs(this));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void reconcileOemAvmState() {
        // RecordingService supervises both broadcasts and foreground state while recording.
        if (RecordingService.isSupervisingOem()) return;
        if (!isOemCoexistActive()) {
            lastObservedOemForeground = false;
            return;
        }
        Boolean foreground = readOemAvmForegroundState();
        boolean latched = isOemAvmLatchedActive();

        if (Boolean.TRUE.equals(foreground)) {
            oemAbsentSince = 0;
            lastObservedOemForeground = true;
            if (!latched && VehicleSpeedReader.readSpeedKmh() <= UiPrefs.getDevOemAvmMaxSpeedKmh(UiPrefs.getPrefs(this))) {
                DevRuntimeLog.add("SignalService", "OEM foreground fallback => pause");
                setOemAvmActive(this, true);
                RecordingService.pauseForOemRequest(this);
            }
            return;
        }

        if (!Boolean.FALSE.equals(foreground) || !latched) {
            oemAbsentSince = 0;
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (oemAbsentSince == 0) oemAbsentSince = now;
        // A startup request can precede the OEM Activity. Also recover a stale persisted latch
        // without requiring a running recorder or a new indicator/gear event.
        long grace = lastObservedOemForeground ? OemOverlayRecovery.SETTLE_MS : 8000;
        if (currentGear != REVERSE_GEAR_VALUE && now - oemAbsentSince >= grace) {
            DevRuntimeLog.add("SignalService", "OEM confirmed absent => resume");
            setOemAvmActive(this, false);
            RecordingService.resumeAfterOemRequest(this);
            oemAbsentSince = 0;
            lastObservedOemForeground = false;
        }
    }


    @Override
    public void onDestroy() {
        super.onDestroy();
        shortcuts.close();
        if(trailerRuntime!=null){trailerRuntime.close();trailerRuntime=null;}
        if (ambientBrightness != null) ambientBrightness.close();
        if (systemPerformanceOverlay != null) {
            systemPerformanceOverlay.stop();
            systemPerformanceOverlay = null;
        }
        if (reverseCompanion != null) {
            reverseCompanion.update(false);
            reverseCompanion = null;
        }
        if (manoeuvreRecorder != null) {
            manoeuvreRecorder.update(false);
            manoeuvreRecorder = null;
        }
        if (debugBroadcastReceiver != null) {
            try {
                unregisterReceiver(debugBroadcastReceiver);
            } catch (Throwable ignored) {
            }
            debugBroadcastReceiver = null;
        }
        if (turnLampSource != null) {
            turnLampSource.close();
            turnLampSource = null;
        }
        car = null;
        mainHandler.removeCallbacks(carConnectionRunnable);
        stopPropertyPollingFallback();
        stopOemLifecycleMonitor();
        if(reverseForeground!=null){reverseForeground.close();reverseForeground=null;}
        if (takeoverManager != null) { takeoverManager.close(); takeoverManager = null; }
        if(exclusiveCameraLease!=null){exclusiveCameraLease.close();exclusiveCameraLease=null;}
        unregisterOemCoexistListener();
        mainHandler.removeCallbacks(hideRunnable);
        mainHandler.removeCallbacks(rearviewRestoreRunnable);
        mainHandler.removeCallbacks(signalRestoreRunnable);
        mainHandler.removeCallbacks(laneChangeSpeedRunnable);
        mainHandler.removeCallbacks(oemOverlayRestoreRunnable);
        cancelParkingAutomation("service stopped");
        parkingSnapshot.close();
        parkClose.reset();
        oemOverlayRecovery.cancel();
        hideCameraOverlays();
        if (ipkRearview != null) { ipkRearview.close(); ipkRearview = null; }
        sInstance = null;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void registerDebugBroadcastSniffer() {
        if (debugBroadcastReceiver != null) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_AVM_START);
        filter.addAction(ACTION_AVM_STOP);
        filter.addAction(ACTION_OEM_LAUNCH);
        debugBroadcastReceiver = new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || intent.getAction() == null) return;
                DevRuntimeLog.add("Broadcast", intent.getAction() + formatIntentDebug(intent));
            }
        };
        try {
            androidx.core.content.ContextCompat.registerReceiver(this, debugBroadcastReceiver, filter,
                    androidx.core.content.ContextCompat.RECEIVER_EXPORTED);
            DevRuntimeLog.add("SignalService", "debug sniffer registered for OEM actions");
        } catch (Throwable t) {
            DevRuntimeLog.add("SignalService", "debug sniffer failed: " + t.getClass().getSimpleName());
        }
    }

    private static String formatIntentDebug(Intent intent) {
        StringBuilder sb = new StringBuilder();
        if (intent.getPackage() != null) {
            sb.append(" pkg=").append(intent.getPackage());
        }
        if (intent.getComponent() != null) {
            sb.append(" cmp=").append(intent.getComponent().flattenToShortString());
        }
        if (intent.getExtras() != null && !intent.getExtras().isEmpty()) {
            sb.append(" extras=").append(intent.getExtras().keySet());
        }
        return sb.toString();
    }
}
