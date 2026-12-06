package com.drivehub.kamera.birdseye;

import android.widget.CheckBox;
import android.widget.SeekBar;
import android.view.View;
import android.os.SystemClock;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.drivehub.kamera.R;
import com.drivehub.kamera.settings.UiPrefs;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class TrailerDebugInstrumentedTest {
    @Test public void rearCameraActuallyDrawsThePredictedCentreline() {
        android.content.SharedPreferences prefs=UiPrefs.getPrefs(InstrumentationRegistry.getInstrumentation().getTargetContext());
        boolean saved=prefs.getBoolean(UiPrefs.KEY_PARKING_SURROUND_3D,false);
        try(ActivityScenario<BirdseyeDebugActivity> scenario=ActivityScenario.launch(BirdseyeDebugActivity.class)) {
            scenario.onActivity(a->a.findViewById(R.id.surroundMode2d).performClick());
            waitFrame(scenario,false);
            scenario.onActivity(a->{
                ((CheckBox)a.findViewById(R.id.debugTrailerEnabled)).setChecked(true);
                a.findViewById(R.id.debugTrailerReset).performClick();
                a.findViewById(R.id.debugTrailerRear).performClick();
            });
            SystemClock.sleep(200);
            scenario.onActivity(a->{
                View overlay=a.findViewById(R.id.debugTrailerRearOverlay);
                assertTrue(a.trailerFrame.valid);assertTrue(a.trailerFrame.fresh(SystemClock.elapsedRealtime()));
                assertTrue(overlay.isShown());assertTrue(overlay.getWidth()>0&&overlay.getHeight()>0);
                android.graphics.Bitmap image=android.graphics.Bitmap.createBitmap(overlay.getWidth(),overlay.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);
                overlay.draw(new android.graphics.Canvas(image));
                int[] pixels=new int[image.getWidth()*image.getHeight()];image.getPixels(pixels,0,image.getWidth(),0,0,image.getWidth(),image.getHeight());
                int colored=0,minY=image.getHeight(),maxY=-1;
                for(int i=0;i<pixels.length;i++)if((pixels[i]>>>24)>0){colored++;minY=Math.min(minY,i/image.getWidth());maxY=Math.max(maxY,i/image.getWidth());}
                image.recycle();assertTrue("Rear overlay must contain a line, pixels="+colored,colored>10);
                assertTrue("Centreline must be inside the preview, not clipped at its top edge",minY>overlay.getHeight()*.1);
                assertTrue("Centreline must show a useful length",maxY-minY>overlay.getHeight()*.06);
                assertEquals("Rear preview must preserve 720:480 aspect",1.5,overlay.getWidth()/(double)overlay.getHeight(),.01);
            });
            capture("trailer-debug-rear.png");
        }finally{prefs.edit().putBoolean(UiPrefs.KEY_PARKING_SURROUND_3D,saved).commit();}
    }
    private void waitFrame(ActivityScenario<BirdseyeDebugActivity> scenario,boolean threeD) {
        long end=SystemClock.uptimeMillis()+20000;boolean[] done={false};
        while(SystemClock.uptimeMillis()<end) {
            scenario.onActivity(a->{assertNull(a.renderer.error);assertNull(a.renderer.threeDError);done[0]=a.renderer.freshMask==15&&a.renderer.threeDActive==threeD;});
            if(done[0])return;SystemClock.sleep(50);
        }
        fail("Renderer did not become ready");
    }
    private void capture(String name) {
        if(!"true".equals(InstrumentationRegistry.getArguments().getString("trailerUiPreview")))return;
        SystemClock.sleep(750);
        android.graphics.Bitmap image=InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        assertNotNull(image);
        int[] pixels=new int[image.getWidth()*image.getHeight()];image.getPixels(pixels,0,image.getWidth(),0,0,image.getWidth(),image.getHeight());
        int cyan=0;for(int pixel:pixels){int r=(pixel>>16)&255,g=(pixel>>8)&255,b=pixel&255;if(r>=40&&r<=90&&g>=200&&g<=235&&b>=240)cyan++;}

        try(java.io.FileOutputStream out=new java.io.FileOutputStream(new java.io.File(InstrumentationRegistry.getInstrumentation().getTargetContext().getFilesDir(),name))) {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
        }catch(java.io.IOException e){throw new AssertionError(e);}finally{image.recycle();}
        assertTrue("Actual window screenshot must contain the trailer centreline: "+name,cyan>0);
    }
    @Test public void resetStepGapAndBothGroundViewsUseSameAngleWithPdcDisabled() {
        android.content.SharedPreferences prefs=UiPrefs.getPrefs(InstrumentationRegistry.getInstrumentation().getTargetContext());
        boolean saved=prefs.getBoolean(UiPrefs.KEY_PARKING_SURROUND_3D,false);
        try(ActivityScenario<BirdseyeDebugActivity> scenario=ActivityScenario.launch(BirdseyeDebugActivity.class)) {
            scenario.onActivity(a->{
                a.findViewById(R.id.surroundMode2d).performClick();
                ((CheckBox)a.findViewById(R.id.debugTrailerEnabled)).setChecked(true);
                assertFalse(a.trailerFrame.valid);
                a.findViewById(R.id.debugTrailerReset).performClick();assertTrue(a.trailerFrame.valid);
                ((SeekBar)a.findViewById(R.id.surroundDebugSteering)).setProgress(BirdseyeDebugActivity.STEERING_CENTER-6000);
                for(int i=0;i<4;i++)a.findViewById(R.id.debugTrailerStep).performClick();
                assertTrue(a.trailerFrame.phi>0);assertTrue(a.trailerFrame.valid);
                assertTrue(a.trailerFrame.path().length>4);
            });
            waitFrame(scenario,false);capture("trailer-debug-2d.png");
            double[] phi={0};scenario.onActivity(a->{phi[0]=a.trailerFrame.phi;a.findViewById(R.id.surroundMode3d).performClick();});
            waitFrame(scenario,true);capture("trailer-debug-3d.png");
            scenario.onActivity(a->{
                assertEquals(phi[0],a.trailerFrame.phi,0);
                a.findViewById(R.id.debugTrailerRear).performClick();
                assertTrue(a.trailerFrame.valid);
                a.findViewById(R.id.debugTrailerGap).performClick();assertFalse(a.trailerFrame.valid);assertTrue(a.trailerFrame.resetRequired);
                a.findViewById(R.id.debugTrailerStep).performClick();assertFalse(a.trailerFrame.valid);
                a.findViewById(R.id.debugTrailerReset).performClick();assertTrue(a.trailerFrame.valid);assertEquals(0,a.trailerFrame.phi,0);
            });
        }finally{prefs.edit().putBoolean(UiPrefs.KEY_PARKING_SURROUND_3D,saved).commit();}
    }
}
