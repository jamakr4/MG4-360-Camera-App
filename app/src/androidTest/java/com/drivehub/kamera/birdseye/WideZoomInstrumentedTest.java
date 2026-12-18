package com.drivehub.kamera.birdseye;

import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.drivehub.kamera.MainActivity;
import com.drivehub.kamera.R;
import com.drivehub.kamera.settings.UiPrefs;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Exercises the production view's touch listener and persistent preferences, without camera hardware. */
@RunWith(AndroidJUnit4.class)
public class WideZoomInstrumentedTest {
    private long time=SystemClock.uptimeMillis();

    @Test public void widePinchPersistsAcrossModesPauseAndRecreationAndDoubleTapResets() {
        SharedPreferences prefs=UiPrefs.getPrefs(InstrumentationRegistry.getInstrumentation().getTargetContext());
        String[] keys={UiPrefs.KEY_PARKING_SURROUND_3D,UiPrefs.KEY_PARKING_SURROUND_WIDE,UiPrefs.KEY_PARKING_SURROUND_WIDE_ZOOM};
        java.util.Map<String,?> saved=prefs.getAll();
        prefs.edit().putBoolean(keys[0],false).putBoolean(keys[1],true).remove(keys[2]).commit();
        float[] zoom={0};
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(a->{
                BirdseyeView view=a.findViewById(R.id.birdseyeView);
                BirdseyeRenderer renderer=renderer(view);View surface=view.getChildAt(0);
                float[] orbit=renderer.orbit.values();
                pinch(surface,3,false);
                pinch(surface,3,false);
                assertEquals(2,renderer.wideZoom(),.001f);
                assertEquals(2,prefs.getFloat(keys[2],0),.001f);
                assertArrayEquals(orbit,renderer.orbit.values(),0);
                pinch(surface,.7f,true);
                zoom[0]=renderer.wideZoom();assertTrue(zoom[0]>1&&zoom[0]<2);
                assertEquals(zoom[0],prefs.getFloat(keys[2],0),0);
                view.pauseDisplay();view.resumeDisplay();assertEquals(zoom[0],renderer.wideZoom(),0);
                view.findViewById(R.id.surroundWideToggle).performClick();
                assertFalse(renderer.wideRequested);
                pinch(surface,3,false);doubleTap(surface);
                assertEquals(zoom[0],renderer.wideZoom(),0);
                assertEquals(zoom[0],prefs.getFloat(keys[2],0),0);
                view.findViewById(R.id.surroundWideToggle).performClick();
                assertTrue(renderer.wideRequested);assertEquals(zoom[0],renderer.wideZoom(),0);
                view.findViewById(R.id.surroundModeToggle).performClick();
                assertTrue(renderer.threeDRequested);
                pinch(surface,2,false);
                assertTrue(renderer.orbit.values()[2]<orbit[2]);
                assertEquals(zoom[0],prefs.getFloat(keys[2],0),0);
                view.findViewById(R.id.surroundModeToggle).performClick();
                assertEquals(zoom[0],renderer.wideZoom(),0);
            });
            scenario.recreate();
            scenario.onActivity(a->{
                BirdseyeView view=a.findViewById(R.id.birdseyeView);
                assertTrue(renderer(view).wideRequested);assertEquals(zoom[0],renderer(view).wideZoom(),0);
                pinch(view.getChildAt(0),.2f,false);
                assertEquals(1,renderer(view).wideZoom(),0);
                pinch(view.getChildAt(0),3,false);pinch(view.getChildAt(0),3,false);
                doubleTap(view.getChildAt(0));
                assertEquals(1,renderer(view).wideZoom(),0);
                assertEquals(1,prefs.getFloat(keys[2],0),0);
            });
            scenario.recreate();scenario.onActivity(a->assertEquals(1,renderer(a.findViewById(R.id.birdseyeView)).wideZoom(),0));
        }finally {
            SharedPreferences.Editor edit=prefs.edit();
            for(String key:keys){Object value=saved.get(key);if(value instanceof Boolean)edit.putBoolean(key,(Boolean)value);
                else if(value instanceof Float)edit.putFloat(key,(Float)value);else edit.remove(key);}
            edit.commit();
        }
    }

    private static BirdseyeRenderer renderer(BirdseyeView view) {
        try {
            java.lang.reflect.Field field=BirdseyeView.class.getDeclaredField("renderer");field.setAccessible(true);
            return (BirdseyeRenderer)field.get(view);
        }catch(ReflectiveOperationException error){throw new AssertionError(error);}
    }

    private void pinch(View view,float factor,boolean cancel) {
        MotionEvent.PointerProperties[] properties=new MotionEvent.PointerProperties[2];
        MotionEvent.PointerCoords[] points=new MotionEvent.PointerCoords[2];
        // Start above Android's minimum pinch span, including on narrow car-screen panels.
        float center=view.getWidth()/2f,span=Math.max(view.getWidth()*.2f,100*view.getResources().getDisplayMetrics().density);
        if(factor<1)span*=2;
        for(int i=0;i<2;i++) {
            properties[i]=new MotionEvent.PointerProperties();properties[i].id=i;
            properties[i].toolType=MotionEvent.TOOL_TYPE_FINGER;
            points[i]=new MotionEvent.PointerCoords();points[i].pressure=1;points[i].size=1;
            points[i].y=view.getHeight()/2f;points[i].x=center+(i==0?-span:span);
        }
        time+=600;long down=time;
        touch(view,down,MotionEvent.ACTION_DOWN,1,properties,points);
        touch(view,down,MotionEvent.ACTION_POINTER_DOWN|(1<<MotionEvent.ACTION_POINTER_INDEX_SHIFT),2,properties,points);
        for(int i=1;i<=16;i++) {
            float distance=span*(1+(factor-1)*i/16);
            points[0].x=center-distance;points[1].x=center+distance;
            touch(view,down,MotionEvent.ACTION_MOVE,2,properties,points);
        }
        if(cancel)touch(view,down,MotionEvent.ACTION_CANCEL,2,properties,points);
        else {
            touch(view,down,MotionEvent.ACTION_POINTER_UP|(1<<MotionEvent.ACTION_POINTER_INDEX_SHIFT),2,properties,points);
            touch(view,down,MotionEvent.ACTION_UP,1,properties,points);
        }
    }
    private void touch(View view,long down,int action,int count,MotionEvent.PointerProperties[] properties,MotionEvent.PointerCoords[] points) {
        time+=24;
        MotionEvent event=MotionEvent.obtain(down,time,action,count,properties,points,0,0,1,1,0,0,InputDevice.SOURCE_TOUCHSCREEN,0);
        try{view.dispatchTouchEvent(event);}finally{event.recycle();}
    }
    private void doubleTap(View view) {
        time+=600;
        for(int i=0;i<2;i++) {
            long down=time;
            for(int action:new int[]{MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP}) {
                MotionEvent event=MotionEvent.obtain(down,time,action,view.getWidth()/2f,view.getHeight()/2f,0);
                try{view.dispatchTouchEvent(event);}finally{event.recycle();}
                time+=40;
            }
        }
    }
}
