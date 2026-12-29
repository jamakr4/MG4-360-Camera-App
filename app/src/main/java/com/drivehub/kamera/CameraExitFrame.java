package com.drivehub.kamera;

import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.SurfaceView;
import android.view.View;

import androidx.core.view.OneShotPreDrawListener;

import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One-shot copies of the displayed buffers, underneath the existing controls and labels. */
final class CameraExitFrame {
    private static final long MAX_WAIT_MS = 100;
    // On Android 9 PixelCopy can block its caller despite the callback API.
    // Let wheel previews progress independently of the larger GL readback.
    private static final ExecutorService COPIES = Executors.newFixedThreadPool(2,
            job -> new Thread(job, "Camera-exit"));
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayList<SurfaceView> held = new ArrayList<>(4);
    private final View root;
    private final Runnable finish;
    private final Runnable deadline = this::finishNow;
    private volatile boolean done;
    private int pending;

    CameraExitFrame(View root, Runnable finish) {
        this.root = root;
        this.finish = finish;
    }

    /** Called on the UI thread for each live preview before start(). */
    void capture(SurfaceView view) {
        Surface surface = view.getHolder().getSurface();
        int width = view.getWidth(), height = view.getHeight();
        if (!view.isShown() || width <= 0 || height <= 0 || !surface.isValid()) return;
        pending++;
        COPIES.execute(() -> {
            if (done) return;
            try {
                Bitmap image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                PixelCopy.request(surface, image, result ->
                        copied(view, result == PixelCopy.SUCCESS ? image : null), main);
            } catch (RuntimeException | OutOfMemoryError unavailable) {
                main.post(() -> copied(view, null));
            }
        });
    }

    void start() {
        if (pending == 0) finishNow();
        else main.postDelayed(deadline, MAX_WAIT_MS);
    }

    private void copied(SurfaceView view, Bitmap image) {
        if (done) return;
        if (image != null && view.isAttachedToWindow()) {
            view.setForeground(new BitmapDrawable(view.getResources(), image));
            held.add(view);
        }
        if (--pending != 0) return;
        if (held.isEmpty()) {
            finishNow();
            return;
        }
        // Give the window a traversal to display the stills before surface teardown.
        OneShotPreDrawListener.add(root, () -> main.post(deadline));
        root.invalidate();
    }

    void finishNow() {
        if (done) return;
        done = true;
        main.removeCallbacks(deadline);
        finish.run();
    }

    void clear() {
        done = true;
        main.removeCallbacks(deadline);
        for (SurfaceView view : held) view.setForeground(null);
        held.clear();
    }
}
