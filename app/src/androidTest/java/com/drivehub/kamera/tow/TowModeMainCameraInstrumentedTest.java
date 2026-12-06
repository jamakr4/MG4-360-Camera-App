package com.drivehub.kamera.tow;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.drivehub.kamera.MainActivity;
import com.drivehub.kamera.R;
import com.drivehub.kamera.camera.CameraIndex;
import com.drivehub.kamera.settings.UiPrefs;
import com.drivehub.kamera.signal.SignalService;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Manual rear routing outside R, preference changes, and Activity lifetime use the same crop. */
@RunWith(AndroidJUnit4.class)
public class TowModeMainCameraInstrumentedTest {
    @Test public void trailerStateKeepsUpdatingAfterCameraActivityIsPaused() {
        SharedPreferences prefs=UiPrefs.getPrefs(InstrumentationRegistry.getInstrumentation().getTargetContext());
        String saved=prefs.getString(UiPrefs.KEY_PARKING_TOW_MODE,null);
        UiPrefs.setParkingTowMode(prefs,TowMode.Mode.ON);
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            android.os.SystemClock.sleep(150);
            long before=TrailerRuntime.snapshot().atMs;
            scenario.moveToState(Lifecycle.State.CREATED);
            android.os.SystemClock.sleep(150);
            assertTrue(SignalService.isRunning());
            TrailerEstimate.Frame background=TrailerRuntime.snapshot();
            assertTrue(background.active);assertTrue(background.atMs>before);
            assertTrue(background.fresh(android.os.SystemClock.elapsedRealtime()));
            // No Car API on the emulator: unavailable input must keep the line and warning hidden.
            assertFalse(background.valid);assertFalse(background.warning);assertTrue(background.resetRequired);
        }finally{restore(prefs,saved);}
    }
    private static TowModeGeometry crop(MainActivity activity) {
        try {
            java.lang.reflect.Field field=MainActivity.class.getDeclaredField("towCrop");
            field.setAccessible(true);return (TowModeGeometry)field.get(activity);
        } catch(ReflectiveOperationException error) { throw new AssertionError(error); }
    }
    private static void route(MainActivity activity,CameraIndex camera) {
        try {
            java.lang.reflect.Field field=MainActivity.class.getDeclaredField("cameraRouteReceiver");
            field.setAccessible(true);
            ((android.content.BroadcastReceiver)field.get(activity)).onReceive(activity,
                    new Intent(SignalService.ACTION_ROUTE_CAMERA).putExtra(SignalService.EXTRA_CAMERA_INDEX,camera.getVideoIndex()));
        } catch(ReflectiveOperationException error) { throw new AssertionError(error); }
    }
    private static Object field(Object owner,String name) {
        try {
            java.lang.reflect.Field field=owner.getClass().getDeclaredField(name);
            field.setAccessible(true);return field.get(owner);
        } catch(ReflectiveOperationException error) { throw new AssertionError(error); }
    }
    private static void oemState(MainActivity activity,TowMode.State state) {
        try {
            java.lang.reflect.Method method=MainActivity.class.getDeclaredMethod("onTowModeState",TowMode.State.class);
            method.setAccessible(true);method.invoke(activity,state);
        } catch(ReflectiveOperationException error) { throw new AssertionError(error); }
    }
    @Test public void actualSettingsOnThenRearSwipeShowsWorkingZoomButton() {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences prefs=UiPrefs.getPrefs(context);
        String saved=prefs.getString(UiPrefs.KEY_PARKING_TOW_MODE,null);
        UiPrefs.setParkingTowMode(prefs,TowMode.Mode.OFF);
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withId(R.id.btnSettings))
                    .perform(androidx.test.espresso.action.ViewActions.click());
            androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withId(R.id.tabParking))
                    .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                    .perform(androidx.test.espresso.action.ViewActions.click());
            androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withId(R.id.segParkingTowOn))
                    .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                    .perform(androidx.test.espresso.action.ViewActions.scrollTo(),androidx.test.espresso.action.ViewActions.click())
                    .check(androidx.test.espresso.assertion.ViewAssertions.matches(androidx.test.espresso.matcher.ViewMatchers.isSelected()));
            assertSame(TowMode.Mode.ON,UiPrefs.getParkingTowMode(prefs));
            androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withId(R.id.btnClose))
                    .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                    .perform(androidx.test.espresso.action.ViewActions.click());
            androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withId(R.id.surfaceView))
                    .perform(androidx.test.espresso.action.ViewActions.swipeDown());
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withId(R.id.btnTowZoom))
                    .check(androidx.test.espresso.assertion.ViewAssertions.matches(androidx.test.espresso.matcher.ViewMatchers.isDisplayed()))
                    .perform(androidx.test.espresso.action.ViewActions.click());
            scenario.onActivity(activity->{
                assertEquals(CameraIndex.REAR.getVideoIndex(),field(activity,"currentVideoIndex"));
                assertSame(TowModeGeometry.FULL,crop(activity));
                assertSame(TowMode.Mode.ON,UiPrefs.getParkingTowMode(prefs));
                activity.findViewById(R.id.btnTowZoom).performClick();
                assertSame(TowModeGeometry.FOCUSED,crop(activity));
            });
        } finally {restore(prefs,saved);}
    }
    @Test public void screenButtonTogglesOnlyTheZoomAndKeepsOemPdcSuppressed() {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences prefs=UiPrefs.getPrefs(context);
        String saved=prefs.getString(UiPrefs.KEY_PARKING_TOW_MODE,null);
        UiPrefs.setParkingTowMode(prefs,TowMode.Mode.AUTO);
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity->{
                android.view.View button=activity.findViewById(R.id.btnTowZoom);
                route(activity,CameraIndex.REAR);oemState(activity,TowMode.State.UNKNOWN);
                assertEquals(android.view.View.GONE,button.getVisibility());
                oemState(activity,TowMode.State.ON);
                assertEquals(android.view.View.VISIBLE,button.getVisibility());assertSame(TowModeGeometry.FOCUSED,crop(activity));
                assertEquals(activity.getString(R.string.tow_mode_normal_view),button.getContentDescription());
                button.performClick();assertSame(TowModeGeometry.FULL,crop(activity));
                assertEquals(android.view.View.VISIBLE,button.getVisibility());
                assertEquals(activity.getString(R.string.tow_mode_zoom_view),button.getContentDescription());
                assertSame(TowMode.Mode.AUTO,UiPrefs.getParkingTowMode(prefs));
                assertSame(TowMode.State.ON,field(activity,"oemTowMode"));
                assertEquals(false,field(field(activity,"pdcReader"),"running"));
                oemState(activity,TowMode.State.ON);assertSame(TowModeGeometry.FULL,crop(activity));
                route(activity,CameraIndex.FRONT);assertEquals(android.view.View.GONE,button.getVisibility());
                route(activity,CameraIndex.REAR);assertSame(TowModeGeometry.FULL,crop(activity));
                button.performClick();assertSame(TowModeGeometry.FOCUSED,crop(activity));
                button.performClick();oemState(activity,TowMode.State.OFF);
                assertEquals(android.view.View.GONE,button.getVisibility());
                oemState(activity,TowMode.State.ON);assertSame(TowModeGeometry.FOCUSED,crop(activity));
                UiPrefs.setParkingTowMode(prefs,TowMode.Mode.OFF);assertEquals(android.view.View.GONE,button.getVisibility());
            });
        } finally {restore(prefs,saved);}
    }
    @Test public void normalViewChoiceSurvivesPauseAndRecreationAndButtonFitsAboveActions() {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences prefs=UiPrefs.getPrefs(context);
        String saved=prefs.getString(UiPrefs.KEY_PARKING_TOW_MODE,null);
        UiPrefs.setParkingTowMode(prefs,TowMode.Mode.ON);
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity->{route(activity,CameraIndex.REAR);activity.findViewById(R.id.btnTowZoom).performClick();});
            scenario.moveToState(Lifecycle.State.CREATED);scenario.moveToState(Lifecycle.State.RESUMED);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity->{route(activity,CameraIndex.REAR);assertSame(TowModeGeometry.FULL,crop(activity));});
            scenario.recreate();InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity->{route(activity,CameraIndex.REAR);assertSame(TowModeGeometry.FULL,crop(activity));});
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity->{
                android.view.View button=activity.findViewById(R.id.btnTowZoom),panel=activity.findViewById(R.id.mainCameraPanel);
                assertEquals(android.view.View.VISIBLE,button.getVisibility());
                assertTrue(button.getWidth()>=Math.round(48*activity.getResources().getDisplayMetrics().density));
                assertTrue(button.getRight()<=panel.getWidth());assertTrue(button.getTop()>=0);
                assertTrue(button.getBottom()<activity.findViewById(R.id.btnTriggerEventSave).getTop());
                button.performClick();assertSame(TowModeGeometry.FOCUSED,crop(activity));
            });
        } finally {restore(prefs,saved);}
    }
    private static void restore(SharedPreferences prefs,String saved) {
        if(saved==null)prefs.edit().remove(UiPrefs.KEY_PARKING_TOW_MODE).commit();
        else prefs.edit().putString(UiPrefs.KEY_PARKING_TOW_MODE,saved).commit();
    }
    @Test public void oemTowModePausesPdcForAllZoomChoicesAndRecoversOnOffOrUnknown() {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences prefs=UiPrefs.getPrefs(context);
        String saved=prefs.getString(UiPrefs.KEY_PARKING_TOW_MODE,null);
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity->{
                com.drivehub.kamera.birdseye.BirdseyeView birdseye=(com.drivehub.kamera.birdseye.BirdseyeView)field(activity,"birdseyeView");
                com.drivehub.kamera.parking.PdcGeometry geometry=birdseye.pdcGeometry();
                for(TowMode.Mode mode:TowMode.Mode.values()) {
                    UiPrefs.setParkingTowMode(prefs,mode);route(activity,CameraIndex.REAR);
                    assertTrue("OEM TowMode is owned by the background service",SignalService.isRunning());
                    geometry.set(new com.drivehub.kamera.parking.PdcSnapshot(new int[]{1,3,6,9},80,0,android.os.SystemClock.elapsedRealtime()));
                    oemState(activity,TowMode.State.ON);
                    assertFalse(geometry.isEnabled());
                    assertSame(com.drivehub.kamera.parking.PdcSnapshot.EMPTY,geometry.snapshot());
                    assertEquals(false,field(field(activity,"pdcReader"),"running"));
                    assertEquals(false,field(field(activity,"pdcOverlay"),"active"));
                    assertSame(mode==TowMode.Mode.OFF?TowModeGeometry.FULL:TowModeGeometry.FOCUSED,crop(activity));
                    for(TowMode.State recovered:new TowMode.State[]{TowMode.State.OFF,TowMode.State.UNKNOWN}) {
                        oemState(activity,recovered);
                        assertTrue(geometry.isEnabled());
                        assertSame(com.drivehub.kamera.parking.PdcSnapshot.EMPTY,geometry.snapshot());
                        assertEquals(true,field(field(activity,"pdcReader"),"running"));
                        assertEquals(true,field(field(activity,"pdcOverlay"),"active"));
                        oemState(activity,TowMode.State.ON);
                    }
                }
            });
        } finally {
            if(saved==null)prefs.edit().remove(UiPrefs.KEY_PARKING_TOW_MODE).commit();
            else prefs.edit().putString(UiPrefs.KEY_PARKING_TOW_MODE,saved).commit();
        }
    }
    @Test public void manualRearFocusFollowsSelectionAndResetsOutsideTheForeground() {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences prefs=UiPrefs.getPrefs(context);
        String saved=prefs.getString(UiPrefs.KEY_PARKING_TOW_MODE,null);
        UiPrefs.setParkingTowMode(prefs,TowMode.Mode.ON);
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            // Let the service's initial gear route settle, then manually select the rear camera.
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            java.util.concurrent.atomic.AtomicReference<MainActivity> previous=new java.util.concurrent.atomic.AtomicReference<>();
            scenario.onActivity(activity->{
                previous.set(activity);assertFalse(SignalService.isReverseActive());
                route(activity,CameraIndex.REAR);
                assertSame(TowModeGeometry.FOCUSED,crop(activity));
                UiPrefs.setParkingTowMode(prefs,TowMode.Mode.OFF);
                assertSame(TowModeGeometry.FULL,crop(activity));
                UiPrefs.setParkingTowMode(prefs,TowMode.Mode.AUTO);
                assertSame(TowModeGeometry.FULL,crop(activity)); // No MG service on the emulator.
                UiPrefs.setParkingTowMode(prefs,TowMode.Mode.ON);
                assertSame(TowModeGeometry.FOCUSED,crop(activity));
            });
            scenario.moveToState(Lifecycle.State.CREATED);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(()->assertSame(TowModeGeometry.FULL,crop(previous.get())));
            scenario.moveToState(Lifecycle.State.RESUMED);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity->{route(activity,CameraIndex.REAR);assertSame(TowModeGeometry.FOCUSED,crop(activity));});
            scenario.recreate();
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity->{
                route(activity,CameraIndex.REAR);
                assertSame(TowModeGeometry.FOCUSED,crop(activity));
                route(activity,CameraIndex.FRONT);
                assertSame(TowModeGeometry.FULL,crop(activity));
            });
        } finally {
            if(saved==null)prefs.edit().remove(UiPrefs.KEY_PARKING_TOW_MODE).commit();
            else prefs.edit().putString(UiPrefs.KEY_PARKING_TOW_MODE,saved).commit();
        }
    }
}
