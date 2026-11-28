package com.drivehub.kamera.dashcam;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.SystemClock;

import com.drivehub.kamera.CameraProbe;
import com.drivehub.kamera.birdseye.CameraSnapshotCapture;
import com.drivehub.kamera.birdseye.SnapshotPixels;
import com.drivehub.kamera.dev.DevRuntimeLog;
import com.drivehub.kamera.settings.UiPrefs;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Service-owned capture, independent of the lifetime of the camera view or recorder. */
public final class ParkingSnapshot {
    public static final String KEY_ENABLED = "parkingSnapshotEnabled";
    private static final String TAG = "Parking snapshot";
    private static final long OEM_RELEASE_TIMEOUT_MS = 5000;
    // Capture returns left, right, front, rear. Match the combined dashcam recording layout.
    private static final int[] TILE_CAMERAS = {2, 3, 0, 1};
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "ParkingSnapshot"));
    private Future<?> automatic;
    private Future<?> external;

    public static boolean isEnabled(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_ENABLED, false);
    }

    // Requests and cancellations arrive on the service main thread.
    public void startAutomatic(Context app) {
        if (!worker.isShutdown()) automatic = worker.submit(() -> capture(app, true));
    }

    public void startExternal(Context app) {
        if (worker.isShutdown() || (external != null && !external.isDone())) return;
        external = worker.submit(() -> capture(app, false));
    }

    private void capture(Context app, boolean automaticRequest) {
        try {
            SharedPreferences prefs = UiPrefs.getPrefs(app);
            long deadline = SystemClock.elapsedRealtime() + OEM_RELEASE_TIMEOUT_MS;
            // On R -> P, the OEM view may still be releasing its cameras.
            while (UiPrefs.isOemCameraAccessBlocked(prefs) || CameraProbe.isOemCameraAccessBlocked()) {
                if (prefs.getBoolean(UiPrefs.KEY_EXTERNAL_CAMERA_PAUSED, false))
                    throw new IOException("Camera access paused");
                if (SystemClock.elapsedRealtime() >= deadline)
                    throw new IOException("OEM cameras still in use");
                Thread.sleep(100);
            }
            CameraSnapshotCapture.Set frames = CameraSnapshotCapture.capture();
            if (Thread.currentThread().isInterrupted() || (automaticRequest && !isEnabled(prefs))) return;
            if (!StorageIoGate.begin()) throw new IOException("Storage stopped for eject or shutdown");
            try {
                File base = DashcamStorageManager.resolve(app).baseDir;
                if (base == null) throw new IOException("Selected recording storage unavailable");
                File image = ParkingSnapshotStore.save(base, out -> writeJpeg(frames, out));
                DevRuntimeLog.add(TAG, "Saved " + image.getAbsolutePath());
            } finally {
                StorageIoGate.end();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException | LinkageError | OutOfMemoryError error) {
            DevRuntimeLog.add(TAG, "Skipped: " + error);
        }
    }

    public void cancelAutomatic() {
        if (automatic != null) {
            automatic.cancel(true);
            automatic = null;
        }
    }

    public void close() {
        cancelAutomatic();
        if (external != null) external.cancel(true);
        worker.shutdownNow();
    }

    static void writeJpeg(CameraSnapshotCapture.Set images, OutputStream out) throws IOException {
        int width = CameraSnapshotCapture.WIDTH;
        int height = CameraSnapshotCapture.HEIGHT;
        Bitmap grid = Bitmap.createBitmap(2 * width, 2 * height, Bitmap.Config.ARGB_8888);
        try {
            for (int tile = 0; tile < TILE_CAMERAS.length; tile++) {
                CameraSnapshotCapture.Frame frame = images.frames[TILE_CAMERAS[tile]];
                int[] pixels = SnapshotPixels.argb(frame.raw, width, height, frame.field);
                grid.setPixels(pixels, 0, width, (tile % 2) * width, (tile / 2) * height, width, height);
            }
            if (!grid.compress(Bitmap.CompressFormat.JPEG, 90, out))
                throw new IOException("Could not encode parking snapshot");
        } finally {
            grid.recycle();
        }
    }
}
