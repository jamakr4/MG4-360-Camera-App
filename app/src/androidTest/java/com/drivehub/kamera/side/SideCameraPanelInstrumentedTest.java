package com.drivehub.kamera.side;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.view.ViewGroup;

import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.drivehub.kamera.MainActivity;
import com.drivehub.kamera.R;
import com.drivehub.kamera.settings.UiPrefs;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class SideCameraPanelInstrumentedTest {
    @Test public void missingSidesWaitForStartupButOemPauseIsImmediate() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                // Keep both preview surfaces unavailable, even on a device with cameras.
                activity.findViewById(R.id.sideCameraView).setVisibility(View.GONE);
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> {
                SideCameraPanel panel = activity.findViewById(R.id.sideCameraPanel);
                SideCameraView cameras = activity.findViewById(R.id.sideCameraView);
                View left = activity.findViewById(R.id.leftCameraFailure);
                View right = activity.findViewById(R.id.rightCameraFailure);
                panel.pauseDisplay();
                panel.resumeDisplay();
                assertEquals(View.GONE, left.getVisibility());
                assertEquals(View.GONE, right.getVisibility());
                cameras.yieldToOem(true);
                assertEquals(View.VISIBLE, left.getVisibility());
                assertEquals(View.VISIBLE, right.getVisibility());
                cameras.yieldToOem(false);
                assertEquals(View.GONE, left.getVisibility());
                assertEquals(View.GONE, right.getVisibility());
            });
            SystemClock.sleep(400);
            scenario.onActivity(activity -> {
                assertEquals(View.GONE, activity.findViewById(R.id.leftCameraFailure).getVisibility());
                assertEquals(View.GONE, activity.findViewById(R.id.rightCameraFailure).getVisibility());
            });
            AtomicBoolean missing = new AtomicBoolean();
            long deadline = SystemClock.elapsedRealtime() + 3000;
            while (!missing.get() && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(50);
                scenario.onActivity(activity -> missing.set(
                        activity.findViewById(R.id.leftCameraFailure).getVisibility() == View.VISIBLE
                        && activity.findViewById(R.id.rightCameraFailure).getVisibility() == View.VISIBLE));
            }
            assertTrue("Persistent failures must become visible", missing.get());
        }
    }

    @Test public void modePersistsAndAccentUpdatesAcrossActivityAndSurfaceRecreation() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences prefs = UiPrefs.getPrefs(context);
        Map<String, ?> saved = prefs.getAll();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                Button wheels = activity.findViewById(R.id.modeWheels);
                wheels.performClick();
                assertTrue(prefs.getBoolean(UiPrefs.KEY_MAIN_SIDE_CAMERA_WHEELS, false));
                assertTrue(wheels.isSelected());
                assertFalse(activity.findViewById(R.id.modeSides).isSelected());
            });
            scenario.recreate();
            scenario.onActivity(activity -> {
                assertTrue(activity.findViewById(R.id.modeWheels).isSelected());
                SideCameraPanel panel = activity.findViewById(R.id.sideCameraPanel);
                assertEquals(540f / 640, panel.getWidth() / (float) panel.getHeight(), .003f);
                ImageButton close = activity.findViewById(R.id.btnClose);
                ImageButton settings = activity.findViewById(R.id.btnSettings);
                float density = activity.getResources().getDisplayMetrics().density;
                int minimumTouchSize = Math.round(48 * density);
                assertTrue(close.getWidth() >= minimumTouchSize);
                assertTrue(close.getHeight() >= minimumTouchSize);
                assertTrue(settings.getWidth() >= minimumTouchSize);
                assertTrue(settings.getHeight() >= minimumTouchSize);
                Rect closeBounds = new Rect(), cameraBounds = new Rect();
                close.getGlobalVisibleRect(closeBounds);
                ViewGroup cameras = activity.findViewById(R.id.sideCameraView);
                cameras.getChildAt(0).getGlobalVisibleRect(cameraBounds);
                assertTrue("Close must stay above the camera image", closeBounds.bottom <= cameraBounds.top);
                assertEquals(activity.findViewById(R.id.modeWheels).getTop(), settings.getTop());
                assertEquals(activity.findViewById(R.id.modeSides).getBottom(), settings.getBottom());
                prefs.edit().putString(UiPrefs.KEY_ACCENT_COLOR, "#F08020").apply();
            });
            // Preference listeners execute on the main thread after the edit.
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> {
                Button wheels = activity.findViewById(R.id.modeWheels);
                Button sides = activity.findViewById(R.id.modeSides);
                RippleDrawable ripple = (RippleDrawable) wheels.getBackground();
                GradientDrawable selected = (GradientDrawable) ripple.getDrawable(0);
                assertEquals(Color.rgb(240, 128, 32), selected.getColor().getDefaultColor());
                assertEquals(Color.rgb(240, 128, 32), sides.getCurrentTextColor());
                GradientDrawable unselected = (GradientDrawable) ((RippleDrawable) sides.getBackground()).getDrawable(0);
                assertEquals(Color.TRANSPARENT, unselected.getColor().getDefaultColor());
                sides.performClick();
                assertFalse(prefs.getBoolean(UiPrefs.KEY_MAIN_SIDE_CAMERA_WHEELS, true));
            });
            for (int i = 0; i < 5; i++) {
                scenario.moveToState(Lifecycle.State.CREATED);
                scenario.moveToState(Lifecycle.State.RESUMED);
            }
            scenario.recreate();
            scenario.onActivity(activity -> assertTrue(activity.findViewById(R.id.modeSides).isSelected()));
        } finally {
            SharedPreferences.Editor editor = prefs.edit();
            restore(editor, saved, UiPrefs.KEY_MAIN_SIDE_CAMERA_WHEELS);
            restore(editor, saved, UiPrefs.KEY_ACCENT_COLOR);
            assertTrue(editor.commit());
        }
    }

    private static void restore(SharedPreferences.Editor editor, Map<String, ?> saved, String key) {
        Object value = saved.get(key);
        if (value instanceof Boolean) editor.putBoolean(key, (Boolean) value);
        else if (value instanceof String) editor.putString(key, (String) value);
        else editor.remove(key);
    }
}
