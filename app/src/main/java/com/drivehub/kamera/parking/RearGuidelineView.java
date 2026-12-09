package com.drivehub.kamera.parking;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;
import android.os.SystemClock;
import com.drivehub.kamera.birdseye.RivelaScene;
import com.drivehub.kamera.rivela.GroundProjector;
import com.drivehub.kamera.rivela.PdcBars;
import com.drivehub.kamera.settings.UiPrefs;
import com.drivehub.kamera.steering.RearGuidelines;
import com.drivehub.kamera.steering.SteeringGuidance;
import com.drivehub.kamera.steering.WheelGuides;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.LongFunction;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Body bands and thin mirror guides over the mirrored main rear camera. */
public final class RearGuidelineView extends View {
    private final android.content.SharedPreferences prefs;
    private final RearGuidelines geometry=new RearGuidelines();
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<Path> paths=new ArrayList<>();
    private final List<Integer> colors=new ArrayList<>();
    private Supplier<RivelaScene> calibratedScene=()->null;
    private LongFunction<SteeringGuidance.Frame> guidance=now->null;
    private BooleanSupplier rearShown=()->false;
    private LongSupplier mainFrameAge=()->-1;
    private boolean active;
    private RivelaScene cachedScene;
    private double cachedCurvature=Double.NaN;
    private WheelGuides.Geometry cachedGeometry;
    private int cachedViewWidth,cachedViewHeight;
    private final Runnable tick=new Runnable() {
        @Override public void run() {
            if(!active)return;
            invalidate();postOnAnimation(this);
        }
    };

    public RearGuidelineView(Context context,AttributeSet attrs) {
        super(context,attrs);
        prefs=UiPrefs.getPrefs(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    public void bind(Supplier<RivelaScene> scene,LongFunction<SteeringGuidance.Frame> guidance,
                     BooleanSupplier rearShown,LongSupplier mainFrameAge) {
        this.calibratedScene=scene;this.guidance=guidance;
        this.rearShown=rearShown;this.mainFrameAge=mainFrameAge;
    }
    public void resumeDisplay() {active=true;removeCallbacks(tick);postOnAnimation(tick);}
    public void pauseDisplay() {
        active=false;removeCallbacks(tick);paths.clear();colors.clear();cachedScene=null;invalidate();
    }
    @Override protected void onDetachedFromWindow() {pauseDisplay();super.onDetachedFromWindow();}

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if(!active||!rearShown.getAsBoolean())return;
        long age=mainFrameAge.getAsLong();
        if(age<0||age>500)return;
        RivelaScene scene=calibratedScene.get();
        if(scene==null)return;
        SteeringGuidance.Frame frame=guidance.apply(SystemClock.elapsedRealtime());
        if(frame==null||!frame.guidanceAvailable||frame.direction!=WheelGuides.Direction.REVERSE)return;
        WheelGuides.Geometry type=UiPrefs.getParkingGuideGeometry(prefs);
        if(scene!=cachedScene||frame.wheels.curvaturePerMm!=cachedCurvature
                ||type!=cachedGeometry||getWidth()!=cachedViewWidth||getHeight()!=cachedViewHeight) {
            paths.clear();colors.clear();
            for(PdcBars.Bar line:geometry.lines(frame.wheels,scene.car.centerX,scene.car.centerY,type)) {
                for(float[] polygon:GroundProjector.band(scene.camera(3),line.xy,line.widthMm)) {
                    Path path=new Path();
                    for(int i=0;i<polygon.length;i+=2) {
                        float[] p=PdcOverlayView.imageToView(polygon[i],polygon[i+1],getWidth(),getHeight());
                        if(i==0)path.moveTo(p[0],p[1]);else path.lineTo(p[0],p[1]);
                    }
                    path.close();paths.add(path);colors.add(line.color);
                }
            }
            cachedScene=scene;cachedCurvature=frame.wheels.curvaturePerMm;
            cachedGeometry=type;
            cachedViewWidth=getWidth();cachedViewHeight=getHeight();
        }
        for(int i=0;i<paths.size();i++) {
            paint.setColor(colors.get(i));canvas.drawPath(paths.get(i),paint);
        }
    }
}
