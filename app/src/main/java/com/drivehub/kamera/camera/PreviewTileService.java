package com.drivehub.kamera.camera;

import android.app.Notification;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Parcelable;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.drivehub.kamera.CameraProbe;
import com.drivehub.kamera.R;
import com.drivehub.kamera.dev.DevRuntimeLog;
import com.drivehub.kamera.helper.app.NotificationChannelHelper;
import com.drivehub.kamera.settings.UiPrefs;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Exported, signature-protected bound service that plays one side-camera preview into a
 * {@link Surface} owned by another platform-signed app, for example a launcher dashboard card.
 *
 * <p>It is a thin coordination layer on top of the app's existing camera path:
 * {@link CameraProbe#attachPreview(int, Surface)} and {@link CameraProbe#detachPreview(int)}
 * manage the preview exactly like {@link OverlayService} and {@link TileViewActivity} do.
 * Every attachment registers a demand with {@link CameraHandoffController} under its own
 * {@code preview-tile-<videoIndex>} key, so external camera handoff and OEM takeovers cover
 * this output too. The camera gate releases the native preview; the service reports
 * {@code not ready} while an OEM app or an external handoff owns the cameras and reattaches
 * when they are available again.
 *
 * <p>There is only one "main preview" output per camera and the app's own tile view and
 * turn-signal overlay use the same one. The service therefore yields to them and never
 * detaches that shared output while one of the app's own previews is visible; the residual
 * race and the long-term dedicated-sink alternative are documented in
 * {@code docs/PREVIEW_TILE_API.md}.
 *
 * <p>The wire contract (transaction codes, parcel layout, status values) is documented in
 * {@code docs/PREVIEW_TILE_API.md} and mirrored by {@link PreviewTileProtocol}. Bind requests
 * are restricted by the signature-level permission declared in the manifest; the transaction
 * path re-checks it as defence in depth. The service is bound by explicit component only
 * (no intent filter), matching the app's other exported receivers.
 *
 * <p>Only one consumer at a time is supported. Camera work runs on a dedicated
 * {@code PreviewTile} worker thread, never on the binder or UI thread.
 */
public final class PreviewTileService extends Service {
    private static final String TAG = "PreviewTile";
    private static final String CHANNEL_ID = "mg4_preview_tile";
    private static final int NOTIFICATION_ID = 101;
    /** How often a bound consumer is checked for camera handoff and app-preview priority. */
    private static final long MONITOR_INTERVAL_MS = 500;
    /** Upper bound for one binder transaction's wait on the camera worker. */
    private static final long PREVIEW_IO_TIMEOUT_MS = 5000;
    /**
     * Release a preview that stopped producing fresh frames. Normally a client that destroyed
     * its Surface without detaching, or a native window post that never completes again.
     */
    private static final long PREVIEW_STALL_TIMEOUT_MS = 5000;

    private final IBinder binder = new PreviewTileBinder();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    // Camera work runs here so a slow device open never blocks a binder thread that is still
    // needed for frame-age queries, and never blocks the UI thread at all.
    private ExecutorService previewIo;
    private SharedPreferences prefs;
    // Coalesces monitor/preference ticks into one queued reconcile; without it every 500 ms
    // tick adds a task even while the previous one is still blocked in a camera open.
    private final AtomicBoolean refreshPending = new AtomicBoolean();

    // Consumer state. Mutated only on previewIo; volatile so binder-thread queries see it.
    private volatile int attachedVideoIndex = -1;
    private volatile int attachedUid = -1;
    private volatile Surface attachedSurface;
    private volatile boolean paused;
    private volatile boolean foregroundStarted;
    private volatile boolean destroyed;
    // Last time the preview produced a frame within the ready window; the stall deadline is
    // measured from here, not from "ever posted" (a frozen stream keeps a finite frame age).
    private volatile long lastHealthyFrameMs;

    // Only touched on previewIo.
    private IBinder attachedClientToken;
    private IBinder.DeathRecipient clientDeathRecipient;

    private final SharedPreferences.OnSharedPreferenceChangeListener cameraAccessListener =
            (sharedPreferences, key) -> {
                if (UiPrefs.KEY_EXTERNAL_CAMERA_PAUSED.equals(key)
                        || UiPrefs.KEY_OEM_AVM_ACTIVE.equals(key)
                        || UiPrefs.KEY_OEM_AVM_COEXIST.equals(key)
                        || UiPrefs.KEY_OEM_CAMERA_ACCESS_BLOCKED.equals(key)
                        || UiPrefs.KEY_OEM_TAKEOVER_YIELD.equals(key)) {
                    refreshAsync();
                }
            };

    private final Runnable monitor = new Runnable() {
        @Override
        public void run() {
            if (destroyed) return;
            refreshAsync();
            // Keep polling while a consumer is attached so a yielded preview comes back after
            // an OEM takeover or after the app's own turn-signal overlay closes.
            if (attachedVideoIndex != -1) mainHandler.postDelayed(this, MONITOR_INTERVAL_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = UiPrefs.getPrefs(this);
        prefs.registerOnSharedPreferenceChangeListener(cameraAccessListener);
        NotificationChannelHelper.ensureChannel(this, CHANNEL_ID,
                getString(R.string.preview_tile_channel));
        previewIo = Executors.newSingleThreadExecutor(job -> new Thread(job, "PreviewTile"));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // The service is designed to be bound, but the signature permission also lets a
        // platform-signed app startService() it. START_NOT_STICKY only controls restarts after
        // a kill; the started state itself would pin this service (executor, preference
        // listener, camera capability) until someone stops it. Drop that state immediately.
        // A bound client is unaffected: the binding keeps the service alive on its own.
        stopSelfResult(startId);
        return START_NOT_STICKY;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        // The manifest's android:permission rejects callers without the signature permission
        // before this method runs. The binder checks it again per transaction. Bind by
        // explicit component; the service declares no intent filter.
        return binder;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        // onUnbind fires when the last client disconnected. Clients are told to detach()
        // first (a second bound client would otherwise keep the attachment), but this is the
        // backstop for the normal single-client case and for process death.
        enqueue(() -> releaseLocked("client unbound"));
        return false;
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        mainHandler.removeCallbacks(monitor);
        if (prefs != null) prefs.unregisterOnSharedPreferenceChangeListener(cameraAccessListener);
        ExecutorService io = previewIo;
        if (io != null) {
            try {
                io.execute(() -> releaseLocked("service destroyed"));
            } catch (RejectedExecutionException ignored) {
                // The executor is already gone; there is no preview left to release here.
            }
            io.shutdown();
        }
        if (foregroundStarted) stopPreviewForeground();
        super.onDestroy();
    }

    // Binder

    private final class PreviewTileBinder extends Binder {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            try {
                if ((flags & IBinder.FLAG_ONEWAY) != 0) {
                    // Every transaction carries a result, and attach()/detach() change camera
                    // state. A oneway call would silently lose the status, so reject it before
                    // it has any side effect.
                    Log.w(TAG, "oneway preview tile transaction " + code + " rejected");
                    return false;
                }
                switch (code) {
                    case PreviewTileProtocol.TRANSACTION_ATTACH:
                        return attachTransaction(data, reply, Binder.getCallingUid());
                    case PreviewTileProtocol.TRANSACTION_DETACH:
                        return detachTransaction(data, reply, Binder.getCallingUid());
                    case PreviewTileProtocol.TRANSACTION_FRAME_AGE_MS:
                        return frameAgeTransaction(data, reply, Binder.getCallingUid());
                    case PreviewTileProtocol.TRANSACTION_IS_READY:
                        return isReadyTransaction(data, reply, Binder.getCallingUid());
                    case PreviewTileProtocol.TRANSACTION_GET_API_VERSION:
                        return apiVersionTransaction(data, reply, Binder.getCallingUid());
                    default:
                        return super.onTransact(code, data, reply, flags);
                }
            } catch (SecurityException wrongInterface) {
                // enforceInterface() throws when the caller wrote a different descriptor.
                Log.w(TAG, "preview tile transaction " + code + " rejected: wrong interface token",
                        wrongInterface);
                writeFailureReply(reply, code, PreviewTileProtocol.STATUS_INVALID_ARGUMENT);
                return true;
            } catch (Throwable failure) {
                Log.w(TAG, "preview tile transaction " + code + " failed", failure);
                writeFailureReply(reply, code, PreviewTileProtocol.STATUS_INTERNAL_ERROR);
                return true;
            }
        }
    }

    private boolean attachTransaction(Parcel data, Parcel reply, int callingUid)
            throws RemoteException {
        data.enforceInterface(PreviewTileProtocol.DESCRIPTOR);
        int videoIndex = data.readInt();
        int width = data.readInt();
        int height = data.readInt();
        Surface surface = readSurface(data);
        IBinder clientToken = data.readStrongBinder();
        int status;
        if (!callerHasPermission()) {
            status = PreviewTileProtocol.STATUS_PERMISSION_DENIED;
        } else if (!PreviewTileProtocol.isSupportedCamera(videoIndex)
                || !PreviewTileProtocol.isSupportedTileSize(width, height)
                || surface == null || !surface.isValid() || clientToken == null) {
            status = PreviewTileProtocol.STATUS_INVALID_ARGUMENT;
        } else {
            status = runOnPreviewThread(() -> attachLocked(
                    videoIndex, surface, clientToken, callingUid));
        }
        if (reply != null) reply.writeInt(status);
        return true;
    }

    private static Surface readSurface(Parcel data) {
        try {
            Object received = data.readParcelable(Surface.class.getClassLoader());
            // A Parcelable that is not a Surface (or a read failure) is a client contract
            // error, not an internal exception: report STATUS_INVALID_ARGUMENT.
            return received instanceof Surface ? (Surface) received : null;
        } catch (RuntimeException malformed) {
            Log.w(TAG, "cannot read the attached Surface from the parcel", malformed);
            return null;
        }
    }

    private boolean detachTransaction(Parcel data, Parcel reply, int callingUid)
            throws RemoteException {
        data.enforceInterface(PreviewTileProtocol.DESCRIPTOR);
        int status = !callerHasPermission()
                ? PreviewTileProtocol.STATUS_PERMISSION_DENIED
                : runOnPreviewThread(() -> detachLocked(callingUid));
        if (reply != null) reply.writeInt(status);
        return true;
    }

    private boolean frameAgeTransaction(Parcel data, Parcel reply, int callingUid)
            throws RemoteException {
        data.enforceInterface(PreviewTileProtocol.DESCRIPTOR);
        int videoIndex = data.readInt();
        long frameAgeMs = callerHasPermission() ? frameAgeFor(videoIndex, callingUid) : -1;
        if (reply != null) reply.writeLong(frameAgeMs);
        return true;
    }

    private boolean isReadyTransaction(Parcel data, Parcel reply, int callingUid)
            throws RemoteException {
        data.enforceInterface(PreviewTileProtocol.DESCRIPTOR);
        int ready = callerHasPermission() ? isReadyFor(callingUid) : 0;
        if (reply != null) reply.writeInt(ready);
        return true;
    }

    private boolean apiVersionTransaction(Parcel data, Parcel reply, int callingUid)
            throws RemoteException {
        data.enforceInterface(PreviewTileProtocol.DESCRIPTOR);
        int apiVersion = callerHasPermission() ? PreviewTileProtocol.API_VERSION : -1;
        if (reply != null) reply.writeInt(apiVersion);
        return true;
    }

    /**
     * Writes the documented failure sentinel for the transaction. All successful replies are
     * written once, after the operation, so this runs at parcel position 0 in practice; the
     * catch keeps a partially written reply from throwing inside {@code onTransact}.
     */
    private static void writeFailureReply(Parcel reply, int code, int intStatus) {
        if (reply == null) return;
        try {
            if (code == PreviewTileProtocol.TRANSACTION_FRAME_AGE_MS) {
                reply.writeLong(-1);
            } else if (code == PreviewTileProtocol.TRANSACTION_IS_READY) {
                reply.writeInt(0);
            } else if (code == PreviewTileProtocol.TRANSACTION_GET_API_VERSION) {
                reply.writeInt(-1);
            } else {
                reply.writeInt(intStatus);
            }
        } catch (RuntimeException ignored) {
            // A consumed or oneway reply parcel cannot carry a result; the caller used the
            // contract incorrectly and there is nothing safe left to report.
        }
    }

    private boolean callerHasPermission() {
        return checkCallingPermission(PreviewTileProtocol.PERMISSION)
                == PackageManager.PERMISSION_GRANTED;
    }

    // Preview lifecycle, all called on previewIo

    private int attachLocked(int videoIndex, Surface surface, IBinder clientToken, int callingUid) {
        if (destroyed) return PreviewTileProtocol.STATUS_INTERNAL_ERROR;

        boolean replacing = false;
        if (attachedVideoIndex != -1) {
            if (attachedUid != callingUid) return PreviewTileProtocol.STATUS_BUSY;
            replacing = attachedVideoIndex == videoIndex;
            if (!replacing) {
                // Refuse before dropping the current attachment; a blocked/yielded service
                // should not lose a working consumer just because a switch was attempted.
                if (isCameraAccessBlocked()) return PreviewTileProtocol.STATUS_BLOCKED;
                if (isAppPreviewVisible()) return PreviewTileProtocol.STATUS_BUSY;
            }
        }
        if (isCameraAccessBlocked()) return PreviewTileProtocol.STATUS_BLOCKED;
        if (isAppPreviewVisible()) return PreviewTileProtocol.STATUS_BUSY;
        if (attachedVideoIndex != -1 && !replacing) releaseLocked("switch camera");

        // Watch the token of *this* call. A same-camera Surface replacement moves the death
        // link to the newly passed token, so a client that recreated its helper does not lose
        // crash cleanup, and the previous link is unregistered together with its own
        // recipient. Link first so the attachment is never unwatched.
        IBinder token = clientToken;
        IBinder.DeathRecipient recipient = () -> onClientDeath(token);
        try {
            clientToken.linkToDeath(recipient, 0);
        } catch (RemoteException alreadyDead) {
            return PreviewTileProtocol.STATUS_INVALID_ARGUMENT;
        }

        // Re-check what can invalidate the attach: the checks above can be hundreds of
        // milliseconds old by now (native camera work), and the app's own preview or a
        // handoff gate can win that race. The monitor covers what still slips through; a
        // dedicated preview sink / ownership query is the long-term fix.
        if (isCameraAccessBlocked() || isAppPreviewVisible()) {
            unlinkDeath(clientToken, recipient);
            return isCameraAccessBlocked()
                    ? PreviewTileProtocol.STATUS_BLOCKED
                    : PreviewTileProtocol.STATUS_BUSY;
        }

        long handoffToken = CameraHandoffController.generation();
        String demandKey = PreviewTileProtocol.demandKey(videoIndex);
        CameraHandoffController.demand(demandKey, true);
        startPreviewForeground();

        long started = SystemClock.elapsedRealtime();
        boolean attached = false;
        try {
            attached = CameraProbe.attachPreview(videoIndex, surface);
        } catch (Throwable failure) {
            Log.w(TAG, "cannot attach camera " + videoIndex, failure);
        }
        long durationMs = SystemClock.elapsedRealtime() - started;
        CameraHandoffController.ready(demandKey, attached, handoffToken);

        if (!attached) {
            if (replacing) {
                // The native side has already replaced and stopped the previous preview, so
                // keeping the old fields would leave a phantom attachment (BUSY for other
                // consumers, no producer). Drop the whole attachment atomically.
                releaseLocked("reattach failed");
            } else {
                CameraHandoffController.demand(demandKey, false);
                stopPreviewForeground();
            }
            unlinkDeath(clientToken, recipient);
            return PreviewTileProtocol.STATUS_CAMERA_UNAVAILABLE;
        }

        // Commit the new attachment and replace the previous death link in one step.
        if (replacing) unlinkDeath(attachedClientToken, clientDeathRecipient);
        attachedVideoIndex = videoIndex;
        attachedSurface = surface;
        attachedUid = callingUid;
        attachedClientToken = clientToken;
        clientDeathRecipient = recipient;
        lastHealthyFrameMs = SystemClock.elapsedRealtime();
        paused = false;

        if (isCameraAccessBlocked()) {
            // The gate closed while the native open ran; it already released the output
            // natively, so do not keep a phantom attachment (attach() returns
            // STATUS_CAMERA_UNAVAILABLE instead of STATUS_BLOCKED in this race).
            releaseLocked("handoff during attach");
            return PreviewTileProtocol.STATUS_CAMERA_UNAVAILABLE;
        }
        if (isAppPreviewVisible()) {
            // The app's own preview became visible during the native open. Yield now instead
            // of waiting one monitor tick, but do not detach the shared output: the app may
            // already own it by now and detaching would tear the app's preview down.
            yieldLocked(videoIndex, "app preview");
            scheduleMonitor();
            return PreviewTileProtocol.STATUS_OK;
        }

        String timing = "camera " + videoIndex + " attach ready in " + durationMs + " ms";
        Log.i(TAG, timing);
        DevRuntimeLog.add("Preview tile", timing);
        scheduleMonitor();
        return PreviewTileProtocol.STATUS_OK;
    }

    private int detachLocked(int callingUid) {
        if (attachedVideoIndex == -1) return PreviewTileProtocol.STATUS_OK;
        if (attachedUid != callingUid) return PreviewTileProtocol.STATUS_NOT_OWNER;
        releaseLocked("detached");
        return PreviewTileProtocol.STATUS_OK;
    }

    private void releaseLocked(String reason) {
        int videoIndex = attachedVideoIndex;
        IBinder token = attachedClientToken;
        IBinder.DeathRecipient recipient = clientDeathRecipient;
        attachedVideoIndex = -1;
        attachedUid = -1;
        attachedSurface = null;
        attachedClientToken = null;
        clientDeathRecipient = null;
        paused = false;
        mainHandler.removeCallbacks(monitor);

        if (videoIndex != -1) {
            String demandKey = PreviewTileProtocol.demandKey(videoIndex);
            CameraHandoffController.ready(demandKey, false,
                    CameraHandoffController.generation());
            CameraHandoffController.demand(demandKey, false);
            // The app's own tile view / turn-signal overlay share this main-preview output
            // and own it while visible. Detaching then would blank the safety-relevant app
            // preview, so only release the output while no own preview is visible. Residual
            // race: the app can attach between this check and the detach (documented).
            if (PreviewTilePolicy.shouldDetachSharedPreview(isAppPreviewVisible())) {
                try {
                    CameraProbe.detachPreview(videoIndex);
                } catch (Throwable failure) {
                    Log.w(TAG, "cannot detach camera " + videoIndex, failure);
                }
            } else {
                DevRuntimeLog.add("Preview tile",
                        "skip detach, app preview owns camera=" + videoIndex);
            }
        }
        unlinkDeath(token, recipient);
        stopPreviewForeground();
        DevRuntimeLog.add("Preview tile", reason + " camera=" + videoIndex);
    }

    /**
     * Marks an attached consumer as yielded: not-ready, no handoff demand and no notification,
     * but keeps the attachment so the monitor can reattach when the app's preview is gone.
     * The native output is not detached here on purpose: while the app's own preview is
     * visible it may already own the shared output (see the M1 note in the API document).
     */
    private void yieldLocked(int videoIndex, String cause) {
        paused = true;
        String demandKey = PreviewTileProtocol.demandKey(videoIndex);
        CameraHandoffController.ready(demandKey, false, CameraHandoffController.generation());
        // A yielded preview is "not needed": leaving a ready=0 demand registered would make a
        // concurrent RESUME_CAMERAS evaluate to timeout instead of claimed. The resume path
        // below registers the demand again before it attaches.
        CameraHandoffController.demand(demandKey, false);
        stopPreviewForeground();
        DevRuntimeLog.add("Preview tile", "yielded camera=" + videoIndex + " (" + cause + ")");
    }

    /**
     * Reconciles the attached consumer with camera handoff and with the app's own previews.
     * Called from the monitor and from camera-access preference changes, on previewIo.
     */
    private void refreshLocked() {
        if (destroyed || attachedVideoIndex == -1) return;
        int videoIndex = attachedVideoIndex;
        boolean blocked = isCameraAccessBlocked();
        boolean appPreviewVisible = isAppPreviewVisible();

        if (blocked || appPreviewVisible) {
            if (!paused) {
                // The native camera gate has already released every preview output when the
                // handoff closes; the explicit detach below only covers OEM paths that flip
                // preferences without touching the native gate. Never detach while the app's
                // own preview owns the shared output.
                if (blocked && PreviewTilePolicy.shouldDetachSharedPreview(appPreviewVisible)) {
                    try {
                        CameraProbe.detachPreview(videoIndex);
                    } catch (Throwable failure) {
                        Log.w(TAG, "cannot release yielded camera " + videoIndex, failure);
                    }
                }
                yieldLocked(videoIndex, blocked ? "handoff" : "app preview");
            }
            // No camera is produced for the external consumer while yielded.
            stopPreviewForeground();
            return;
        }

        if (!paused) {
            // Track the last healthy frame. A stream that posted once and then froze (a
            // blocked native window post, a Surface that stopped consuming) keeps a finite
            // frame age forever, so "ever posted" is not a safety net: the deadline must be
            // measured from the last fresh sample.
            long now = SystemClock.elapsedRealtime();
            long frameAgeMs = frameAgeFor(videoIndex, attachedUid);
            if (PreviewTilePolicy.isFrameFresh(frameAgeMs)) {
                lastHealthyFrameMs = now;
            } else if (PreviewTilePolicy.isStalled(frameAgeMs, lastHealthyFrameMs, now,
                    PREVIEW_STALL_TIMEOUT_MS)) {
                releaseLocked(frameAgeMs < 0 ? "preview stopped" : "preview stalled");
            }
            return;
        }

        Surface surface = attachedSurface;
        if (surface == null || !surface.isValid()) {
            releaseLocked("surface invalid");
            return;
        }
        // Check once more right before the native attach (the yield may have ended a moment
        // ago); the residual race is documented in the API document.
        if (isCameraAccessBlocked() || isAppPreviewVisible()) return;

        long handoffToken = CameraHandoffController.generation();
        String demandKey = PreviewTileProtocol.demandKey(videoIndex);
        CameraHandoffController.demand(demandKey, true);
        startPreviewForeground();
        boolean attached = false;
        try {
            attached = CameraProbe.attachPreview(videoIndex, surface);
        } catch (Throwable failure) {
            Log.w(TAG, "cannot resume camera " + videoIndex, failure);
        }
        CameraHandoffController.ready(demandKey, attached, handoffToken);
        if (!attached) {
            CameraHandoffController.demand(demandKey, false);
            stopPreviewForeground();
            return;
        }
        if (isCameraAccessBlocked()) {
            // The gate closed during the native open; it has released the output again.
            yieldLocked(videoIndex, "handoff");
            return;
        }
        if (isAppPreviewVisible()) {
            // Lost the race with the app's own preview again; yield without detaching it.
            yieldLocked(videoIndex, "app preview");
            return;
        }
        lastHealthyFrameMs = SystemClock.elapsedRealtime();
        paused = false;
        DevRuntimeLog.add("Preview tile", "resumed camera=" + videoIndex);
    }

    private void scheduleMonitor() {
        mainHandler.removeCallbacks(monitor);
        mainHandler.post(monitor);
    }

    private void onClientDeath(IBinder token) {
        DevRuntimeLog.add("Preview tile",
                "consumer binder died camera=" + attachedVideoIndex + " uid=" + attachedUid);
        enqueue(() -> {
            if (token.equals(attachedClientToken)) releaseLocked("consumer died");
        });
    }

    // Queries, called from binder threads

    private long frameAgeFor(int videoIndex, int callingUid) {
        if (attachedVideoIndex != videoIndex || attachedUid != callingUid || paused) return -1;
        try {
            return CameraProbe.mainPreviewFrameAgeMs(videoIndex);
        } catch (Throwable failure) {
            return -1;
        }
    }

    private int isReadyFor(int callingUid) {
        if (attachedUid != callingUid || paused) return 0;
        long frameAgeMs = frameAgeFor(attachedVideoIndex, callingUid);
        return PreviewTilePolicy.isFrameFresh(frameAgeMs) ? 1 : 0;
    }

    // Same-process helpers

    private boolean isCameraAccessBlocked() {
        return (prefs != null && UiPrefs.isOemCameraAccessBlocked(prefs))
                || CameraProbe.isOemCameraAccessBlocked();
    }

    /**
     * The side-camera main preview output is shared with the app's own views. The four-tile
     * overview owns all four main previews, and the turn-signal overlay owns one side preview.
     * Both keep priority over an external consumer; the service yields and retries later.
     */
    private static boolean isAppPreviewVisible() {
        return TileViewActivity.isVisible()
                || OverlayService.isVisibleForReason(OverlayService.OVERLAY_REASON_SIGNAL);
    }

    private int runOnPreviewThread(Callable<Integer> job) {
        ExecutorService io = previewIo;
        if (io == null || io.isShutdown()) return PreviewTileProtocol.STATUS_INTERNAL_ERROR;
        try {
            // Never pin a binder thread on a wedged camera open; the operation may still
            // complete later and the monitor reconciles the real state.
            return io.submit(job).get(PREVIEW_IO_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return PreviewTileProtocol.STATUS_INTERNAL_ERROR;
        } catch (ExecutionException failure) {
            Log.w(TAG, "preview operation failed", failure.getCause());
            return PreviewTileProtocol.STATUS_INTERNAL_ERROR;
        } catch (TimeoutException timeout) {
            Log.w(TAG, "preview operation timed out after " + PREVIEW_IO_TIMEOUT_MS + " ms");
            return PreviewTileProtocol.STATUS_INTERNAL_ERROR;
        } catch (RejectedExecutionException rejected) {
            return PreviewTileProtocol.STATUS_INTERNAL_ERROR;
        }
    }

    private void enqueue(Runnable job) {
        ExecutorService io = previewIo;
        if (io == null) return;
        try {
            io.execute(job);
        } catch (RejectedExecutionException ignored) {
            // Service shutdown; the queued cleanup is no longer needed.
        }
    }

    private void refreshAsync() {
        if (destroyed) return;
        if (!refreshPending.compareAndSet(false, true)) return;
        enqueue(() -> {
            refreshPending.set(false);
            refreshLocked();
        });
    }

    private static void unlinkDeath(IBinder token, IBinder.DeathRecipient recipient) {
        if (token == null || recipient == null) return;
        try {
            token.unlinkToDeath(recipient, 0);
        } catch (Throwable ignored) {
            // The client process may already be gone; there is nothing left to unlink.
        }
    }

    // Foreground notification, so camera access stays allowed while the launcher owns the screen.

    private void startPreviewForeground() {
        if (foregroundStarted) return;
        try {
            Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_menu_camera)
                    .setContentTitle(getString(R.string.app_name))
                    .setContentText(getString(R.string.preview_tile_notification_text))
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setShowWhen(false)
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .build();
            startForeground(NOTIFICATION_ID, notification);
            foregroundStarted = true;
        } catch (RuntimeException failure) {
            Log.w(TAG, "cannot show preview foreground notification", failure);
        }
    }

    private void stopPreviewForeground() {
        if (!foregroundStarted) return;
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (RuntimeException failure) {
            Log.w(TAG, "cannot remove preview foreground notification", failure);
        }
        foregroundStarted = false;
    }
}
