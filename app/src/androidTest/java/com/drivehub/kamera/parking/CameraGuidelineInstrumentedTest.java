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
import com.drivehub.kamera.camera.CameraIndex;
import com.drivehub.kamera.steering.CameraGuidelines;
import com.drivehub.kamera.steering.SteeringModel;
import com.drivehub.kamera.steering.WheelGuides;
import com.drivehub.kamera.settings.UiPrefs;
import com.drivehub.kamera.steering.GearSnapshot;
import com.drivehub.kamera.steering.SteeringGuidance;
import com.drivehub.kamera.steering.SteeringSnapshot;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Exercises the production Canvas paths and freshness gates without opening cameras. */
@RunWith(AndroidJUnit4.class)
public class CameraGuidelineInstrumentedTest {
    private static final class Fixture implements AutoCloseable {
        final Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        final SharedPreferences prefs=UiPrefs.getPrefs(context);
        final String[] keys={UiPrefs.KEY_PARKING_GUIDE_WIDTH_MODE,UiPrefs.KEY_PARKING_GUIDE_CUSTOM_WIDTH_MM,
                UiPrefs.KEY_PARKING_GUIDE_GEOMETRY,UiPrefs.KEY_PARKING_GUIDE_STYLE};
        final java.util.Map<String,?> saved=prefs.getAll();
        final CameraGuidelineView view=new CameraGuidelineView(context,null);
        final SteeringGuidance guidance=new SteeringGuidance();
        RivelaScene scene=new RivelaScene(BirdseyeCalibration.parse(BirdseyeSynthetic.calibrationBytes()));
        CameraIndex camera;
        boolean shown=true,enabled=true;
        long mainAge=0,steerAge=0,gearAge=0;
        int gear=2;
        float raw;
        Fixture(CameraIndex camera) {
            this.camera=camera;gear=camera==CameraIndex.FRONT?4:2;
            prefs.edit().putString(keys[0],"mirrors").putString(keys[2],"front_bumper").commit();
            view.bind(()->scene,now->guidance.update(SteeringSnapshot.value(raw,0,now-steerAge,0),
                    GearSnapshot.value(gear,now-gearAge),enabled,now),()->shown?this.camera:null,()->mainAge);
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

    private static void eachCamera(java.util.function.Consumer<Fixture> test) {
        ui(()->{for(CameraIndex camera:new CameraIndex[]{CameraIndex.REAR,CameraIndex.FRONT})
            try(Fixture f=new Fixture(camera)){test.accept(f);}});
    }

    @Test public void straightAndBothLocksDrawTranslucentBodyBandsAndThinWhiteMirrorLines() {
        eachCamera(f->{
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
                            new java.io.File(f.context.getCacheDir(),"camera-guidelines-"+f.camera+"-"+type+"-"+(int)angle+".png"))) {
                        assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,out));
                    }catch(java.io.IOException e){throw new AssertionError(e);}finally{image.recycle();}
                    // Perspective can join antialiased edges at lock in this small projection.
                    // At straight, all four guides must be separated by visible gaps.
                    if(angle==0)assertEquals("Two separate guides per side",4,components(pixels,720));
                }
            }
        });
    }
    @Test public void staleInputsOtherGearsCameraSelectionAndPauseRemoveCachedPathsImmediately() {
        eachCamera(f->{
            assertTrue(f.count()>0);
            for(long age:new long[]{-1,501,10000}){f.mainAge=age;assertEquals(0,f.count());}
            f.mainAge=500;assertTrue(f.count()>0);f.mainAge=0;
            f.steerAge=501;assertEquals(0,f.count());f.steerAge=0;
            f.raw=Float.NaN;assertEquals(0,f.count());f.raw=0;
            f.gearAge=501;assertEquals(0,f.count());f.gearAge=0;
            for(int gear:new int[]{0,1,3,f.camera==CameraIndex.FRONT?2:4}){f.gear=gear;assertEquals(0,f.count());}
            f.gear=f.camera==CameraIndex.FRONT?4:2;
            f.enabled=false;assertEquals(0,f.count());f.enabled=true;
            f.shown=false;assertEquals(0,f.count());f.shown=true;
            RivelaScene scene=f.scene;f.scene=null;assertEquals(0,f.count());f.scene=scene;
            assertTrue(f.count()>0);f.view.pauseDisplay();assertEquals(0,f.count());
            f.view.resumeDisplay();assertTrue(f.count()>0);
        });
    }
    @Test public void widthAndStyleDoNotChangeEitherGeometryWhileResizeRebuildsPaths() {
        eachCamera(f->{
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
        });
    }
    @Test public void geometrySettingRebuildsGuidesWithoutChangingSteeringOrViewSize() {
        eachCamera(f->{
            for(float angle:new float[]{0,-516.95f,516.95f}) {
                f.prefs.edit().putString(f.keys[2],"front_bumper").commit();
                f.guidance.reset();f.raw=angle;int[] bumper=f.pixels();
                f.prefs.edit().putString(f.keys[2],"axles").commit();
                assertTrue(f.count()>0);
                // The rear camera follows the body sides at the rear axle whatever the line type.
                assertEquals(f.camera==CameraIndex.REAR,java.util.Arrays.equals(bumper,f.pixels()));
                f.prefs.edit().putString(f.keys[2],"front_bumper").commit();
                assertArrayEquals(bumper,f.pixels());
            }
        });
    }
    @Test public void cameraChangesAtUnchangedSteeringRebuildPathsAndRejectOtherViewsAndGears() {
        ui(()->{try(Fixture f=new Fixture(CameraIndex.REAR)) {
            f.raw=199.3f;int[] rear=f.pixels();
            f.camera=CameraIndex.FRONT;assertEquals(0,f.count()); // Still reverse gear.
            f.gear=4;int[] front=f.pixels();assertTrue(f.count()>0);
            assertFalse(java.util.Arrays.equals(rear,front));
            f.mainAge=501;assertEquals(0,f.count());f.mainAge=0;assertArrayEquals(front,f.pixels());
            for(CameraIndex side:new CameraIndex[]{CameraIndex.LEFT,CameraIndex.RIGHT}) {
                f.camera=side;assertEquals(0,f.count());
            }
            f.camera=CameraIndex.REAR;assertEquals(0,f.count()); // Still drive gear.
            f.gear=2;assertArrayEquals(rear,f.pixels());
            f.camera=CameraIndex.FRONT;f.gear=4;assertArrayEquals(front,f.pixels());
        }});
    }
    @Test public void projectedBandCentresMatchTheDisplayedCameraAndItsOrientation() {
        eachCamera(f->{
            f.raw=199.3f;f.guidance.reset();int[] pixels=f.pixels();
            WheelGuides.Direction direction=f.camera==CameraIndex.FRONT
                    ?WheelGuides.Direction.FORWARD:WheelGuides.Direction.REVERSE;
            java.util.List<com.drivehub.kamera.rivela.PdcBars.Bar> lines=new CameraGuidelines().lines(
                    new SteeringModel().solve(f.raw),f.scene.car.centerX,f.scene.car.centerY,
                    direction,WheelGuides.Geometry.FRONT_BUMPER);
            int checked=0;
            for(int side=0;side<2;side++) {
                double[] xy=lines.get(side).xy;
                for(int i=4;i<xy.length-4;i+=10) {
                    double[] projected=new double[3];
                    f.scene.camera(f.camera==CameraIndex.FRONT?2:3).projectWorld(xy[i],xy[i+1],0,projected);
                    int x=(int)Math.round(f.camera==CameraIndex.REAR?719-projected[0]:projected[0]);
                    int y=(int)Math.round(projected[1]);
                    if(x<2||x>=718||y<2||y>=478||projected[2]>95)continue;
                    boolean painted=false;
                    for(int dy=-2;dy<=2;dy++)for(int dx=-2;dx<=2;dx++)
                        painted|=(pixels[(y+dy)*720+x+dx]>>>24)!=0;
                    assertTrue("Missing calibrated ground point in "+f.camera,painted);checked++;
                }
            }
            assertTrue("Must verify visible band points in "+f.camera,checked>10);
        });
    }
    @Test public void imageMappingKeepsFrontUnmirroredAndRearMirroredAtAnyViewSize() {
        assertArrayEquals(new float[]{100,200},CameraGuidelineView.imageToView(CameraIndex.FRONT,100,200,720,480),0);
        assertArrayEquals(new float[]{619,200},CameraGuidelineView.imageToView(CameraIndex.REAR,100,200,720,480),0);
        assertArrayEquals(new float[]{200,400},CameraGuidelineView.imageToView(CameraIndex.FRONT,100,200,1440,960),0);
        assertArrayEquals(new float[]{1238,400},CameraGuidelineView.imageToView(CameraIndex.REAR,100,200,1440,960),0);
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
