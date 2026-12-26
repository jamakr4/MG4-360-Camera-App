package com.drivehub.kamera;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.drivehub.kamera.birdseye.BirdseyeDebugActivity;
import com.drivehub.kamera.birdseye.BirdseyeSurface;
import com.drivehub.kamera.side.SideCameraPanel;
import com.drivehub.kamera.side.SideCameraView;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class CameraExitFrameInstrumentedTest {
    @Test public void wheelCameraFailuresAreShownDuringUseButNotAddedDuringClose() throws Exception {
        java.lang.reflect.Method publish = SideCameraView.class.getDeclaredMethod("publishState", int.class);
        publish.setAccessible(true);
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(a -> {
                SideCameraPanel panel = a.findViewById(R.id.sideCameraPanel);
                SideCameraView cameras = a.findViewById(R.id.sideCameraView);
                View left = a.findViewById(R.id.leftCameraFailure);
                View right = a.findViewById(R.id.rightCameraFailure);
                try {
                    publish.invoke(cameras, 3);
                    publish.invoke(cameras, 1);
                    assertEquals(View.GONE, left.getVisibility());
                    assertEquals(View.VISIBLE, right.getVisibility());
                    java.util.List<SurfaceView> captured = new java.util.ArrayList<>();
                    panel.prepareForClose(captured::add);
                    assertEquals(1, captured.size());
                    assertSame(cameras.getChildAt(0), captured.get(0));
                    publish.invoke(cameras, 0);
                    assertEquals(View.GONE, left.getVisibility());
                    assertEquals(View.VISIBLE, right.getVisibility());
                } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
            });
        }
    }

    private static void paint(SurfaceView view, int color) {
        Canvas canvas = view.getHolder().lockCanvas();
        assertNotNull(canvas);
        canvas.drawColor(color);
        view.getHolder().unlockCanvasAndPost(canvas);
    }

    @Test public void copiedCameraPixelsRemainInWindowAfterProducerClearsItsBuffer() throws Exception {
        try (ActivityScenario<BirdseyeDebugActivity> scenario = ActivityScenario.launch(BirdseyeDebugActivity.class)) {
            SurfaceView[] camera = new SurfaceView[1];
            CameraExitFrame[] exit = new CameraExitFrame[1];
            CountDownLatch finished = new CountDownLatch(1);
            AtomicInteger calls = new AtomicInteger();
            scenario.onActivity(a -> {
                camera[0] = new SurfaceView(a);
                a.addContentView(camera[0], new FrameLayout.LayoutParams(160, 128));
            });
            long end = SystemClock.uptimeMillis() + 4000;
            while (!camera[0].getHolder().getSurface().isValid() && SystemClock.uptimeMillis() < end)
                SystemClock.sleep(20);
            scenario.onActivity(a -> paint(camera[0], Color.GREEN));
            // Match BirdseyeView.prepareForClose: stop the continuous loop before copying.
            scenario.onActivity(a -> a.<BirdseyeSurface>findViewById(R.id.surroundDebugSurface)
                    .setContinuousRendering(false));
            scenario.onActivity(a -> {
                exit[0] = new CameraExitFrame(a.getWindow().getDecorView(), () -> {
                    calls.incrementAndGet();
                    finished.countDown();
                });
                exit[0].capture(a.findViewById(R.id.surroundDebugSurface));
                exit[0].capture(camera[0]);
                exit[0].start();
            });
            assertTrue(finished.await(3, TimeUnit.SECONDS));
            scenario.onActivity(a -> {
                assertNotNull("Birdseye frame", a.findViewById(R.id.surroundDebugSurface).getForeground());
                assertNotNull("Side frame", camera[0].getForeground());
                paint(camera[0], Color.BLACK);
                exit[0].finishNow();
                assertEquals(1, calls.get());
            });
            SystemClock.sleep(100);
            // Copy the app window itself: the original SurfaceView buffer isn't part of it.
            Bitmap pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
            CountDownLatch read = new CountDownLatch(1);
            AtomicInteger status = new AtomicInteger(-1);
            scenario.onActivity(a -> {
                int[] location = new int[2];
                camera[0].getLocationInWindow(location);
                int x = location[0] + 80, y = location[1] + 64;
                PixelCopy.request(a.getWindow(), new Rect(x, y, x + 1, y + 1), pixel,
                        result -> { status.set(result); read.countDown(); }, new Handler(Looper.getMainLooper()));
            });
            assertTrue(read.await(3, TimeUnit.SECONDS));
            assertEquals(PixelCopy.SUCCESS, status.get());
            assertEquals(Color.GREEN, pixel.getPixel(0, 0));
            scenario.onActivity(a -> {
                exit[0].clear();
                assertNull(camera[0].getForeground());
                assertNull(a.findViewById(R.id.surroundDebugSurface).getForeground());
            });
        }
    }

    @Test public void missingSurfacesFinishImmediatelyAndOnlyOnce() {
        try (ActivityScenario<BirdseyeDebugActivity> scenario = ActivityScenario.launch(BirdseyeDebugActivity.class)) {
            scenario.onActivity(a -> {
                AtomicInteger calls = new AtomicInteger();
                CameraExitFrame exit = new CameraExitFrame(a.getWindow().getDecorView(), calls::incrementAndGet);
                exit.capture(new SurfaceView(a));
                exit.start();
                assertEquals(1, calls.get());
                exit.finishNow();
                exit.clear();
                assertEquals(1, calls.get());
            });
        }
    }
}
