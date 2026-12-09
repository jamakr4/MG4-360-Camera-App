package com.drivehub.kamera.parking;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.drivehub.kamera.birdseye.BirdseyeCalibration;
import com.drivehub.kamera.birdseye.BirdseyeSynthetic;
import com.drivehub.kamera.birdseye.RivelaScene;
import com.drivehub.kamera.settings.UiPrefs;
import com.drivehub.kamera.steering.GearSnapshot;
import com.drivehub.kamera.steering.SteeringGuidance;
import com.drivehub.kamera.steering.SteeringSnapshot;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Exercises the production Canvas paths and freshness gates without opening cameras. */
@RunWith(AndroidJUnit4.class)
public class RearGuidelineInstrumentedTest {
    private static final class Fixture implements AutoCloseable {
        final Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        final SharedPreferences prefs=UiPrefs.getPrefs(context);
        final String[] keys={UiPrefs.KEY_PARKING_GUIDE_WIDTH_MODE,UiPrefs.KEY_PARKING_GUIDE_CUSTOM_WIDTH_MM,
                UiPrefs.KEY_PARKING_GUIDE_GEOMETRY,UiPrefs.KEY_PARKING_GUIDE_STYLE};
        final java.util.Map<String,?> saved=prefs.getAll();
        final RearGuidelineView view=new RearGuidelineView(context,null);
        final SteeringGuidance guidance=new SteeringGuidance();
        RivelaScene scene=new RivelaScene(BirdseyeCalibration.parse(BirdseyeSynthetic.calibrationBytes()));
        boolean rearShown=true,enabled=true;
        long mainAge=0,steerAge=0,gearAge=0;
        int gear=2;
        float raw;
        Fixture() {
            prefs.edit().putString(keys[0],"mirrors").putString(keys[2],"front_bumper").commit();
            view.bind(()->scene,now->guidance.update(SteeringSnapshot.value(raw,0,now-steerAge,0),
                    GearSnapshot.value(gear,now-gearAge),enabled,now),()->rearShown,()->mainAge);
            view.layout(0,0,720,480);view.resumeDisplay();
        }
        Bitmap render() {
            Bitmap image=Bitmap.createBitmap(view.getWidth(),view.getHeight(),Bitmap.Config.ARGB_8888);
            view.draw(new Canvas(image));return image;
        }
        int[] pixels() {
            Bitmap image=render();int[] pixels=new int[image.getWidth()*image.getHeight()];
            image.getPixels(pixels,0,image.getWidth(),0,0,image.getWidth(),image.getHeight());image.recycle();return pixels;
        }
        int count() {int n=0;for(int pixel:pixels())if((pixel>>>24)!=0)n++;return n;}
        @Override public void close() {
            view.pauseDisplay();SharedPreferences.Editor edit=prefs.edit();
            for(String key:keys) {
                Object value=saved.get(key);
                if(value instanceof String)edit.putString(key,(String)value);
                else if(value instanceof Integer)edit.putInt(key,(Integer)value);else edit.remove(key);
            }
            edit.commit();
        }
    }
    private static void ui(Runnable test) {InstrumentationRegistry.getInstrumentation().runOnMainSync(test);}

    @Test public void straightAndBothLocksDrawTranslucentBodyBandsAndThinWhiteMirrorLines() {
        ui(()->{try(Fixture f=new Fixture()) {
            for(String type:new String[]{"front_bumper","axles"}) {
                f.prefs.edit().putString(f.keys[2],type).commit();
                for(float angle:new float[]{0,-516.95f,516.95f}) {
                    f.guidance.reset();f.raw=angle;int[] pixels=f.pixels();int white=0,body=0,edges=0;
                    for(int pixel:pixels)if((pixel>>>24)!=0) {
                        assertEquals(0xFFFFFF,pixel&0xFFFFFF);
                        if((pixel>>>24)==255)white++;
                        else if((pixel>>>24)==102)body++;else edges++;
                    }
                    assertTrue(white>10);assertTrue(body>10);assertTrue(edges>10);
                    Bitmap image=f.render();
                    try(java.io.OutputStream out=new java.io.FileOutputStream(
                            new java.io.File(f.context.getCacheDir(),"rear-guidelines-"+type+"-"+(int)angle+".png"))) {
                        assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,out));
                    }catch(java.io.IOException e){throw new AssertionError(e);}finally{image.recycle();}
                    // Perspective can join antialiased edges at lock in this small projection.
                    // At straight, all four guides must be separated by visible gaps.
                    if(angle==0)assertEquals("Two separate guides per side",4,components(pixels,720));
                }
            }
        }});
    }
    @Test public void staleInputsOtherGearsCameraSelectionAndPauseRemoveCachedPathsImmediately() {
        ui(()->{try(Fixture f=new Fixture()) {
            assertTrue(f.count()>0);
            for(long age:new long[]{-1,501,10000}){f.mainAge=age;assertEquals(0,f.count());}
            f.mainAge=500;assertTrue(f.count()>0);f.mainAge=0;
            f.steerAge=501;assertEquals(0,f.count());f.steerAge=0;
            f.raw=Float.NaN;assertEquals(0,f.count());f.raw=0;
            f.gearAge=501;assertEquals(0,f.count());f.gearAge=0;
            for(int gear:new int[]{0,1,3,4}){f.gear=gear;assertEquals(0,f.count());}f.gear=2;
            f.enabled=false;assertEquals(0,f.count());f.enabled=true;
            f.rearShown=false;assertEquals(0,f.count());f.rearShown=true;
            RivelaScene scene=f.scene;f.scene=null;assertEquals(0,f.count());f.scene=scene;
            assertTrue(f.count()>0);f.view.pauseDisplay();assertEquals(0,f.count());
            f.view.resumeDisplay();assertTrue(f.count()>0);
        }});
    }
    @Test public void widthAndStyleDoNotChangeEitherGeometryWhileResizeRebuildsPaths() {
        ui(()->{try(Fixture f=new Fixture()) {
            for(String type:new String[]{"front_bumper","axles"}) {
                f.prefs.edit().putString(f.keys[0],"mirrors").putString(f.keys[2],type).commit();
                f.guidance.reset();f.raw=516.95f;
                int[] original=f.pixels();
                for(String style:new String[]{"lines","simple","outer_lines"}) {
                    f.prefs.edit().putString(f.keys[3],style).commit();assertArrayEquals(original,f.pixels());
                }
                f.prefs.edit().putString(f.keys[0],"body").commit();assertArrayEquals(original,f.pixels());
                f.prefs.edit().putString(f.keys[0],"custom").putInt(f.keys[1],2500).commit();
                assertArrayEquals(original,f.pixels());
                f.view.layout(0,0,930,640);assertTrue(f.count()>0);
                f.view.layout(0,0,720,480);assertArrayEquals(original,f.pixels());
            }
        }});
    }
    @Test public void geometrySettingRebuildsGuidesWithoutChangingSteeringOrViewSize() {
        ui(()->{try(Fixture f=new Fixture()) {
            for(float angle:new float[]{0,-516.95f,516.95f}) {
                f.prefs.edit().putString(f.keys[2],"front_bumper").commit();
                f.guidance.reset();f.raw=angle;int[] bumper=f.pixels();
                f.prefs.edit().putString(f.keys[2],"axles").commit();
                assertTrue(f.count()>0);
                assertFalse(java.util.Arrays.equals(bumper,f.pixels()));
                f.prefs.edit().putString(f.keys[2],"front_bumper").commit();
                assertArrayEquals(bumper,f.pixels());
            }
        }});
    }
    private static int components(int[] pixels,int width) {
        boolean[] seen=new boolean[pixels.length];int[] queue=new int[pixels.length];int count=0;
        for(int start=0;start<pixels.length;start++) {
            if(seen[start]||(pixels[start]>>>24)==0)continue;
            count++;int head=0,tail=0;queue[tail++]=start;seen[start]=true;
            while(head<tail) {
                int p=queue[head++],x=p%width,y=p/width;
                for(int dy=-1;dy<=1;dy++)for(int dx=-1;dx<=1;dx++) {
                    int xx=x+dx,yy=y+dy,n=yy*width+xx;
                    if(xx<0||xx>=width||yy<0||n>=pixels.length||seen[n]||(pixels[n]>>>24)==0)continue;
                    seen[n]=true;queue[tail++]=n;
                }
            }
        }
        return count;
    }
}
