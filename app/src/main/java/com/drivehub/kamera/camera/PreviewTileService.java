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
 * Exported, signature-protected bound service that lends one side-camera preview to a Surface
 * owned by another platform-signed app. Camera work runs on a dedicated worker thread, each
 * attachment registers a camera-handoff demand, and the app's own tile/overlay previews keep
 * priority. The wire contract lives in docs/PREVIEW_TILE_API.md.
 */
public final class PreviewTileService extends Service {
    private static final String TAG = "PreviewTile";
    private static final String CHANNEL_ID = "mg4_preview_tile";
    private static final int NOTIFICATION_ID = 101;
    private static final long MONITOR_INTERVAL_MS = 500;
    private static final long PREVIEW_IO_TIMEOUT_MS = 5000;
    private static final long PREVIEW_STALL_TIMEOUT_MS = 5000;

    private final IBinder binder = new PreviewTileBinder();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ExecutorService previewIo;
    private SharedPreferences prefs;
    private final PreviewTileOutput<Surface> previewOutput = new PreviewTileOutput<>(
            new PreviewTileOutput.Backend<Surface>() {
                @Override public boolean attach(int videoIndex, int sinkId, Surface surface) {
                    return CameraProbe.attachPreviewSink(videoIndex, sinkId, surface);
                }
                @Override public void detach(int videoIndex, int sinkId) {
                    CameraProbe.detachPreviewSink(videoIndex, sinkId);
                }
                @Override public long frameAgeMs(int videoIndex, int sinkId) {
                    return CameraProbe.previewSinkCaptureAgeMs(videoIndex, sinkId);
                }
            });
    private final AtomicBoolean refreshPending = new AtomicBoolean();

    // Consumer state: mutated only on previewIo; volatile for binder-thread queries.
    private volatile int attachedVideoIndex = -1;
    private volatile int attachedUid = -1;
    private volatile Surface attachedSurface;
    private volatile boolean paused;
    private volatile boolean foregroundStarted;
    private volatile boolean destroyed;
    // Stall deadline is measured from the last fresh frame, not from "ever posted".
    private volatile long lastHealthyFrameMs;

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
        // A started service would pin the executor/preference listener; bound clients keep it alive.
        stopSelfResult(startId);
        return START_NOT_STICKY;
    }

    @Nullable
    @Override
    // Manifest permission rejects other callers; the binder re-checks per transaction.
    // Explicit component only: the service declares no intent filter.
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    // Backstop for the single-client case and process death; clients detach() first.
    public boolean onUnbind(Intent intent) {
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
            }
            io.shutdown();
        }
        if (foregroundStarted) stopPreviewForeground();
        super.onDestroy();
    }


    private final class PreviewTileBinder extends Binder {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            try {
                // A oneway reply would lose the status; reject before any camera side effect.
                if ((flags & IBinder.FLAG_ONEWAY) != 0) {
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
        }
    }

    private boolean callerHasPermission() {
        return checkCallingPermission(PreviewTileProtocol.PERMISSION)
                == PackageManager.PERMISSION_GRANTED;
    }


    private int attachLocked(int videoIndex, Surface surface, IBinder clientToken, int callingUid) {
        if (destroyed) return PreviewTileProtocol.STATUS_INTERNAL_ERROR;

        boolean replacing = false;
        if (attachedVideoIndex != -1) {
            if (attachedUid != callingUid) return PreviewTileProtocol.STATUS_BUSY;
            replacing = attachedVideoIndex == videoIndex;
            // Refuse before dropping the current attachment: a switch must not lose a working consumer.
            if (!replacing) {
                if (isCameraAccessBlocked()) return PreviewTileProtocol.STATUS_BLOCKED;
                if (isAppPreviewVisible()) return PreviewTileProtocol.STATUS_BUSY;
            }
        }
        if (isCameraAccessBlocked()) return PreviewTileProtocol.STATUS_BLOCKED;
        if (isAppPreviewVisible()) return PreviewTileProtocol.STATUS_BUSY;
        if (attachedVideoIndex != -1 && !replacing) releaseLocked("switch camera");

        IBinder token = clientToken;
        IBinder.DeathRecipient recipient = () -> onClientDeath(token);
        try {
            // Link first so a replaced attachment is never left unwatched.
            clientToken.linkToDeath(recipient, 0);
        } catch (RemoteException alreadyDead) {
            return PreviewTileProtocol.STATUS_INVALID_ARGUMENT;
        }

        if (isCameraAccessBlocked() || isAppPreviewVisible()) {
            unlinkDeath(clientToken, recipient);
            return isCameraAccessBlocked()
                    ? PreviewTileProtocol.STATUS_BLOCKED
                    : PreviewTileProtocol.STATUS_BUSY;
        }

        // Re-check after the native open: the checks above can be stale and the app preview or handoff may win.
        long handoffToken = CameraHandoffController.generation();
        String demandKey = PreviewTileProtocol.demandKey(videoIndex);
        CameraHandoffController.demand(demandKey, true);
        startPreviewForeground();

        long started = SystemClock.elapsedRealtime();
        boolean attached = false;
        try {
            attached = previewOutput.attach(videoIndex, surface, handoffToken);
        } catch (Throwable failure) {
            Log.w(TAG, "cannot attach camera " + videoIndex, failure);
        }
        long durationMs = SystemClock.elapsedRealtime() - started;
        CameraHandoffController.ready(demandKey, attached, handoffToken);

        if (!attached) {
            if (replacing) {
                // A failed replacement must not leave a phantom attachment.
                releaseLocked("reattach failed");
            } else {
                CameraHandoffController.demand(demandKey, false);
                stopPreviewForeground();
            }
            unlinkDeath(clientToken, recipient);
            return PreviewTileProtocol.STATUS_CAMERA_UNAVAILABLE;
        }

        if (replacing) unlinkDeath(attachedClientToken, clientDeathRecipient);
        attachedVideoIndex = videoIndex;
        attachedSurface = surface;
        attachedUid = callingUid;
        attachedClientToken = clientToken;
        clientDeathRecipient = recipient;
        lastHealthyFrameMs = SystemClock.elapsedRealtime();
        paused = false;

        if (isCameraAccessBlocked()
                || previewOutput.needsReattach(CameraHandoffController.generation())) {
            yieldLocked(videoIndex, "handoff during attach");
            scheduleMonitor();
            return PreviewTileProtocol.STATUS_OK;
        }
        if (isAppPreviewVisible()) {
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

    // The dedicated output can always be released without touching the app's previews.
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
            detachOutput(videoIndex);
        }
        unlinkDeath(token, recipient);
        stopPreviewForeground();
        DevRuntimeLog.add("Preview tile", reason + " camera=" + videoIndex);
    }

    // Yielded: not-ready, no handoff demand, no notification, but keep the attachment so the
    // monitor can reattach once the app preview or OEM takeover is gone.
    private void yieldLocked(int videoIndex, String cause) {
        paused = true;
        detachOutput(videoIndex);
        String demandKey = PreviewTileProtocol.demandKey(videoIndex);
        CameraHandoffController.ready(demandKey, false, CameraHandoffController.generation());
        CameraHandoffController.demand(demandKey, false);
        stopPreviewForeground();
        DevRuntimeLog.add("Preview tile", "yielded camera=" + videoIndex + " (" + cause + ")");
    }

    private void refreshLocked() {
        if (destroyed || attachedVideoIndex == -1) return;
        int videoIndex = attachedVideoIndex;
        boolean blocked = isCameraAccessBlocked();
        boolean appPreviewVisible = isAppPreviewVisible();

        if (blocked || appPreviewVisible) {
            if (!paused) {
                yieldLocked(videoIndex, blocked ? "handoff" : "app preview");
            }
            stopPreviewForeground();
            return;
        }

        // Release and resume may both complete before a queued refresh observes the pause.
        // A changed generation still means the native sink was removed and must be reopened.
        if (!paused && !previewOutput.needsReattach(CameraHandoffController.generation())) {
            long now = SystemClock.elapsedRealtime();
            long frameAgeMs = frameAgeFor(videoIndex, attachedUid);
            // Track freshness, not "ever posted": a frozen stream keeps a finite frame age.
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
        // The app may become visible during the open; yielding only removes our own sink.
        if (isCameraAccessBlocked() || isAppPreviewVisible()) return;

        long handoffToken = CameraHandoffController.generation();
        String demandKey = PreviewTileProtocol.demandKey(videoIndex);
        CameraHandoffController.demand(demandKey, true);
        startPreviewForeground();
        boolean attached = false;
        try {
            attached = previewOutput.attach(videoIndex, surface, handoffToken);
        } catch (Throwable failure) {
            Log.w(TAG, "cannot resume camera " + videoIndex, failure);
        }
        CameraHandoffController.ready(demandKey, attached, handoffToken);
        if (!attached) {
            CameraHandoffController.demand(demandKey, false);
            stopPreviewForeground();
            return;
        }
        if (isCameraAccessBlocked()
                || previewOutput.needsReattach(CameraHandoffController.generation())) {
            yieldLocked(videoIndex, "handoff");
            return;
        }
        if (isAppPreviewVisible()) {
            yieldLocked(videoIndex, "app preview");
            return;
        }
        lastHealthyFrameMs = SystemClock.elapsedRealtime();
        paused = false;
        DevRuntimeLog.add("Preview tile", "resumed camera=" + videoIndex);
    }

    private void detachOutput(int videoIndex) {
        try {
            previewOutput.detach(videoIndex);
        } catch (Throwable failure) {
            Log.w(TAG, "cannot detach camera " + videoIndex, failure);
        }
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


    private long frameAgeFor(int videoIndex, int callingUid) {
        if (attachedVideoIndex != videoIndex || attachedUid != callingUid || paused) return -1;
        try {
            return previewOutput.frameAgeMs(videoIndex, CameraHandoffController.generation());
        } catch (Throwable failure) {
            return -1;
        }
    }

    private int isReadyFor(int callingUid) {
        if (attachedUid != callingUid || paused) return 0;
        long frameAgeMs = frameAgeFor(attachedVideoIndex, callingUid);
        return PreviewTilePolicy.isFrameFresh(frameAgeMs) ? 1 : 0;
    }


    private boolean isCameraAccessBlocked() {
        return (prefs != null && UiPrefs.isOemCameraAccessBlocked(prefs))
                || CameraProbe.isOemCameraAccessBlocked();
    }

    private static boolean isAppPreviewVisible() {
        return TileViewActivity.isVisible()
                || OverlayService.isVisibleForReason(OverlayService.OVERLAY_REASON_SIGNAL);
    }

    // Never pin a binder thread on a wedged camera open; the monitor reconciles later.
    private int runOnPreviewThread(Callable<Integer> job) {
        ExecutorService io = previewIo;
        if (io == null || io.isShutdown()) return PreviewTileProtocol.STATUS_INTERNAL_ERROR;
        try {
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
        }
    }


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
