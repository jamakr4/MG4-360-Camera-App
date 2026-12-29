package com.drivehub.kamera.birdseye;

import android.view.View;
import android.widget.TextView;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.drivehub.kamera.MainActivity;
import com.drivehub.kamera.CameraProbe;
import com.drivehub.kamera.R;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.nio.ByteBuffer;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class MainCameraLayoutInstrumentedTest {
    private static final String RHD=com.drivehub.kamera.settings.UiPrefs.KEY_RHD_MODE;
    private final android.content.SharedPreferences uiPrefs=com.drivehub.kamera.settings.UiPrefs.getPrefs(
            InstrumentationRegistry.getInstrumentation().getTargetContext());
    private boolean hadRhd,savedRhd;
    @Before public void useDefaultLayout() {
        hadRhd=uiPrefs.contains(RHD);savedRhd=uiPrefs.getBoolean(RHD,false);
        uiPrefs.edit().putBoolean(RHD,false).commit();
    }
    @After public void restoreLayout() {
        android.content.SharedPreferences.Editor edit=uiPrefs.edit();
        if(hadRhd)edit.putBoolean(RHD,savedRhd);else edit.remove(RHD);
        edit.commit();
    }
    private void assertPanels(MainCameraLayout root) {
        MainCameraGeometry g=new MainCameraGeometry(root.getWidth()-root.getPaddingLeft()-root.getPaddingRight(),
                root.getHeight()-root.getPaddingTop()-root.getPaddingBottom());
        int[] ids={R.id.sideCameraPanel,R.id.mainCameraPanel,R.id.birdseyeView};
        for(int i=0;i<3;i++) {
            View child=root.findViewById(ids[i]);int[] p=g.panels[i];
            assertEquals(p[0]+root.getPaddingLeft(),child.getLeft());
            assertEquals(p[1]+root.getPaddingTop(),child.getTop());
            assertEquals(p[2]-p[0],child.getWidth());assertEquals(p[3]-p[1],child.getHeight());
        }
    }
    @Test public void actualPanelsAndAllCentralControlsStayInsideCenterAcrossInsetsAndLifecycle() {
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(a->{
                MainCameraLayout root=a.findViewById(R.id.main);assertPanels(root);
                View center=a.findViewById(R.id.mainCameraPanel);
                for(int id:new int[]{R.id.surfaceView,R.id.mainPreviewOemPaused,R.id.tvStatus,
                        R.id.recordingStatusPill,R.id.bg_tishi,R.id.warningBanner,R.id.btnTriggerEventSave,R.id.btnRecordTestClip})
                    assertSame(center,a.findViewById(id).getParent());
                // Same real ViewGroup policy at physical reference size, including asymmetric insets.
                MainCameraLayout isolated=new MainCameraLayout(a,null);
                for(int id:new int[]{R.id.sideCameraPanel,R.id.mainCameraPanel,R.id.birdseyeView}) {
                    View v=new View(a);v.setId(id);isolated.addView(v);
                }
                for(int[] size:new int[][]{{1920,640},{960,800},{2000,700}}) {
                    isolated.setPadding(size[0]==2000?32:0,size[0]==2000?20:0,size[0]==2000?48:0,size[0]==2000?40:0);
                    isolated.measure(View.MeasureSpec.makeMeasureSpec(size[0],View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(size[1],View.MeasureSpec.EXACTLY));
                    isolated.layout(0,0,size[0],size[1]);assertPanels(isolated);
                }
            });
            for(int i=0;i<3;i++){scenario.moveToState(Lifecycle.State.CREATED);scenario.moveToState(Lifecycle.State.RESUMED);}
            scenario.recreate();InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(a->assertPanels(a.findViewById(R.id.main)));
        }
    }
    @Test public void rhdMirrorsOuterPanelsAndTheirButtonsButKeepsCameraSides() {
        String threeD=com.drivehub.kamera.settings.UiPrefs.KEY_PARKING_SURROUND_3D;
        boolean had3d=uiPrefs.contains(threeD),saved3d=uiPrefs.getBoolean(threeD,false);
        int[] buttons={R.id.btnClose,R.id.btnDashcamReview,R.id.btnSettings,R.id.modeWheels,R.id.modeSides,
                R.id.surroundModeToggle,R.id.surroundWideToggle,R.id.surroundGuidesToggle};
        int[] ltr=new int[buttons.length];
        uiPrefs.edit().putBoolean(threeD,false).commit();
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(a->{
                assertPanels(a.findViewById(R.id.main));
                for(int i=0;i<buttons.length;i++)ltr[i]=a.findViewById(buttons[i]).getLeft();
            });
            uiPrefs.edit().putBoolean(RHD,true).commit();
            android.os.SystemClock.sleep(500);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(a->{
                View side=a.findViewById(R.id.sideCameraPanel),birdseye=a.findViewById(R.id.birdseyeView);
                assertTrue(birdseye.getRight()<=side.getLeft());
                for(int i=0;i<buttons.length;i++) {
                    View button=a.findViewById(buttons[i]);
                    assertEquals(((View)button.getParent()).getWidth()-ltr[i],button.getRight(),1);
                }
                assertTrue(a.findViewById(R.id.leftCameraFailure).getLeft()
                        <a.findViewById(R.id.rightCameraFailure).getLeft());
            });
        } finally {
            android.content.SharedPreferences.Editor edit=uiPrefs.edit();
            if(had3d)edit.putBoolean(threeD,saved3d);else edit.remove(threeD);
            edit.commit();
        }
    }
    @Test public void nativeBirdseyeRespectsOemGateAndRejectsInvalidOwnersAndBuffers() {
        boolean previous=CameraProbe.isOemCameraAccessBlocked();
        try {
            CameraProbe.setOemCameraAccessBlocked(true);
            for(int camera=0;camera<4;camera++) assertFalse(BirdseyeNative.attach(99999,camera));
            assertEquals(0,BirdseyeNative.copy(99999,0,ByteBuffer.allocateDirect(720*480*2),0));
            assertFalse(BirdseyeNative.attach(0,0));assertFalse(BirdseyeNative.attach(1,4));
            BirdseyeNative.detach(99999);
        } finally {CameraProbe.setOemCameraAccessBlocked(previous);}
    }
    @Test public void externalPauseBlocksBirdseyeSnapshotsAndExclusiveLeases() {
        boolean external=com.drivehub.kamera.settings.UiPrefs.getPrefs(
                InstrumentationRegistry.getInstrumentation().getTargetContext())
                .getBoolean(com.drivehub.kamera.settings.UiPrefs.KEY_EXTERNAL_CAMERA_PAUSED,false);
        int owner=654321;
        try {
            CameraProbe.setExternalCameraAccessBlocked(true);
            CameraProbe.releaseCameraPreviewsForHandoff();
            for(int camera=0;camera<4;camera++) {
                assertFalse(BirdseyeNative.attach(owner,camera));
                assertFalse(BirdseyeNative.attachSnapshot(owner,camera));
                assertFalse(BirdseyeNative.hold(owner,camera));
                assertEquals(0,BirdseyeNative.copy(owner,camera,ByteBuffer.allocateDirect(720*480*2),0));
            }
            assertArrayEquals(new int[]{0,0,1},CameraProbe.cameraOwnershipSnapshot());
        } finally {
            BirdseyeNative.detach(owner);BirdseyeNative.releaseHold(owner);
            CameraProbe.setExternalCameraAccessBlocked(external);
        }
    }
    @Test public void actionButtonsShareOneRowAndPdcStaysAboveThemWhenTestRecordingIsToggled() {
        android.content.SharedPreferences prefs=com.drivehub.kamera.settings.UiPrefs.getPrefs(
                InstrumentationRegistry.getInstrumentation().getTargetContext());
        boolean hadValue=prefs.contains("testRecordEnabled"),saved=prefs.getBoolean("testRecordEnabled",true);
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(a->{
                MainCameraLayout root=a.findViewById(R.id.main);
                View center=a.findViewById(R.id.mainCameraPanel),dashcam=a.findViewById(R.id.btnTriggerEventSave),
                        test=a.findViewById(R.id.btnRecordTestClip);
                TextView pdc=a.findViewById(R.id.pdcStatus);
                TextView wheels=a.findViewById(R.id.modeWheels);
                View sides=a.findViewById(R.id.sideCameraPanel);
                for(boolean enabled:new boolean[]{true,false,true,false}) {
                    prefs.edit().putBoolean("testRecordEnabled",enabled).commit();a.refreshTestRecordButtonState();
                    // The live status must stay above both action buttons.
                    pdc.setText("○   ●   ●   ○   77 cm");
                    pdc.setVisibility(View.VISIBLE);
                    for(int[] size:new int[][]{{1920,640},{1280,480},{960,640}}) {
                        root.measure(View.MeasureSpec.makeMeasureSpec(size[0],View.MeasureSpec.EXACTLY),
                                View.MeasureSpec.makeMeasureSpec(size[1],View.MeasureSpec.EXACTLY));
                        root.layout(0,0,size[0],size[1]);
                        assertEquals(sides.getTop()+wheels.getTop(),center.getTop()+dashcam.getTop(),1);
                        assertEquals(wheels.getHeight(),dashcam.getHeight(),1);
                        assertEquals(wheels.getTextSize(),((TextView)dashcam).getTextSize(),.05f);
                        assertEquals(wheels.getTypeface(),((TextView)dashcam).getTypeface());
                        for(View button:new View[]{dashcam,test}) {
                            if(button.getVisibility()==View.GONE)continue;
                            TextView label=(TextView)button;
                            assertEquals(1,label.getLineCount());
                            assertTrue(label.getPaint().measureText(label.getText().toString())
                                    <=label.getWidth()-label.getPaddingLeft()-label.getPaddingRight());
                        }
                        assertTrue(dashcam.getWidth()>0);assertTrue(dashcam.getLeft()>=0);
                        assertTrue(dashcam.getRight()<=center.getWidth());
                        assertTrue(pdc.getTop()>=0);assertTrue(pdc.getBottom()<dashcam.getTop());
                        assertTrue(pdc.getLeft()>=0);assertTrue(pdc.getRight()<=center.getWidth());
                        assertEquals(center.getWidth()/2.0,(pdc.getLeft()+pdc.getRight())/2.0,1);
                        assertEquals(1,pdc.getLineCount());
                        assertTrue(pdc.getPaint().measureText(pdc.getText().toString())
                                <=pdc.getWidth()-pdc.getPaddingLeft()-pdc.getPaddingRight());
                        if(enabled) {
                            assertEquals(View.VISIBLE,test.getVisibility());assertTrue(test.getWidth()>0);
                            assertEquals(dashcam.getTop(),test.getTop());assertEquals(dashcam.getBottom(),test.getBottom());
                            assertTrue(dashcam.getRight()<test.getLeft());assertTrue(test.getRight()<=center.getWidth());
                            assertEquals(center.getWidth()/2.0,(dashcam.getLeft()+test.getRight())/2.0,1);
                        } else {
                            assertEquals(View.GONE,test.getVisibility());
                            assertEquals(center.getWidth()/2.0,(dashcam.getLeft()+dashcam.getRight())/2.0,1);
                            assertTrue(dashcam.getWidth()>=Math.round(300*center.getHeight()/640f));
                        }
                    }
                }
            });
        } finally {
            android.content.SharedPreferences.Editor edit=prefs.edit();
            if(hadValue)edit.putBoolean("testRecordEnabled",saved);else edit.remove("testRecordEnabled");edit.commit();
        }
    }
}
