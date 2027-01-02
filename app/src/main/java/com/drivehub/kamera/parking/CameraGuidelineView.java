package com.drivehub.kamera.parking;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;
import android.os.SystemClock;
import com.drivehub.kamera.birdseye.RivelaScene;
import com.drivehub.kamera.camera.CameraIndex;
import com.drivehub.kamera.rivela.GroundProjector;
import com.drivehub.kamera.rivela.PdcBars;
import com.drivehub.kamera.settings.UiPrefs;
import com.drivehub.kamera.steering.CameraGuidelines;
import com.drivehub.kamera.steering.SteeringGuidance;
import com.drivehub.kamera.steering.WheelGuides;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongFunction;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Ground-projected body bands and mirror guides over the selected front/rear camera. */
public final class CameraGuidelineView extends View {
    private final android.content.SharedPreferences prefs;
    private final CameraGuidelines geometry=new CameraGuidelines();
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<Path> paths=new ArrayList<>();
    private final List<Integer> colors=new ArrayList<>();
    private Supplier<RivelaScene> calibratedScene=()->null;
    private LongFunction<SteeringGuidance.Frame> guidance=now->null;
    private Supplier<CameraIndex> selectedCamera=()->null;
    private LongSupplier mainFrameAge=()->-1;
    private boolean active;
    /** What the last prepare() found to draw. */
    private boolean steeringShown,guideShown;
    private RivelaScene cachedScene;
    private CameraIndex cachedCamera;
    private double cachedCurvature=Double.NaN;
    private WheelGuides.Geometry cachedGeometry;
    private int cachedReachM;
    private boolean cachedStraighten;
    private int cachedViewWidth,cachedViewHeight;
    private GuidedParkingView guide;
    private final List<Path> guidePaths=new ArrayList<>();
    private final List<Integer> guideColors=new ArrayList<>();
    private List<PdcBars.Bar> guideLines;
    private RivelaScene guideScene;
    private CameraIndex guideCamera;
    private int guideViewWidth,guideViewHeight;
    private final Runnable tick=new Runnable() {
        @Override public void run() {
            if(!active)return;
            if(prepare())invalidate();
            postOnAnimation(this);
        }
    };

    public CameraGuidelineView(Context context,AttributeSet attrs) {
        super(context,attrs);
        prefs=UiPrefs.getPrefs(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    public void bind(Supplier<RivelaScene> scene,LongFunction<SteeringGuidance.Frame> guidance,
                     Supplier<CameraIndex> selectedCamera,LongSupplier mainFrameAge) {
        this.calibratedScene=scene;this.guidance=guidance;
        this.selectedCamera=selectedCamera;this.mainFrameAge=mainFrameAge;
    }
    /** The parking guide's space and path, drawn over the steering lines while it is on. */
    public void bindGuide(GuidedParkingView guide) {this.guide=guide;}
    public void resumeDisplay() {active=true;removeCallbacks(tick);postOnAnimation(tick);}
    public void pauseDisplay() {
        active=false;removeCallbacks(tick);paths.clear();colors.clear();cachedScene=null;
        guidePaths.clear();guideColors.clear();guideLines=null;invalidate();
    }
    @Override protected void onDetachedFromWindow() {pauseDisplay();super.onDetachedFromWindow();}

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        prepare();
        if(steeringShown)draw(canvas,paths,colors);
        if(guideShown)draw(canvas,guidePaths,guideColors);
    }

    /** Brings the lines up to date; true when the picture differs from the last one. Run on every
     *  screen frame, so an unchanged picture must cost no redraw. */
    private boolean prepare() {
        boolean steering=steeringShown,parking=guideShown;
        steeringShown=guideShown=false;
        boolean changed=active&&prepareLines();
        return changed||steering!=steeringShown||parking!=guideShown;
    }

    private boolean prepareLines() {
        CameraIndex camera=selectedCamera.get();
        if(camera!=CameraIndex.FRONT&&camera!=CameraIndex.REAR)return false;
        WheelGuides.Direction direction=camera==CameraIndex.FRONT
                ?WheelGuides.Direction.FORWARD:WheelGuides.Direction.REVERSE;
        long age=mainFrameAge.getAsLong();
        if(age<0||age>500)return false;
        RivelaScene scene=calibratedScene.get();
        if(scene==null)return false;
        boolean steering=prepareSteering(camera,direction,scene),parking=prepareGuide(camera,scene);
        return steering||parking;
    }

    /** The guide's path does not wait for a steering sample or the matching gear: it is what to do next. */
    private boolean prepareGuide(CameraIndex camera,RivelaScene scene) {
        if(guide==null||!guide.isGuiding())return false;
        guideShown=true;
        List<PdcBars.Bar> lines=guide.groundLines(scene.car.centerX,scene.car.centerY);
        if(lines!=guideLines||scene!=guideScene||camera!=guideCamera||getWidth()!=guideViewWidth||getHeight()!=guideViewHeight) {
            guidePaths.clear();guideColors.clear();
            project(lines,camera,scene,guidePaths,guideColors);
            guideLines=lines;guideScene=scene;guideCamera=camera;guideViewWidth=getWidth();guideViewHeight=getHeight();
            return true;
        }
        return false;
    }

    private void project(List<PdcBars.Bar> lines,CameraIndex camera,RivelaScene scene,List<Path> paths,List<Integer> colors) {
        for(PdcBars.Bar line:lines) {
            for(float[] polygon:GroundProjector.band(scene.camera(camera==CameraIndex.FRONT?2:3),line.xy,line.widthMm)) {
                Path path=new Path();
                for(int i=0;i<polygon.length;i+=2) {
                    float[] p=imageToView(camera,polygon[i],polygon[i+1],getWidth(),getHeight());
                    if(i==0)path.moveTo(p[0],p[1]);else path.lineTo(p[0],p[1]);
                }
                path.close();paths.add(path);colors.add(line.color);
            }
        }
    }

    private void draw(Canvas canvas,List<Path> paths,List<Integer> colors) {
        for(int i=0;i<paths.size();i++) {
            paint.setColor(colors.get(i));canvas.drawPath(paths.get(i),paint);
        }
    }

    private boolean prepareSteering(CameraIndex camera,WheelGuides.Direction direction,RivelaScene scene) {
        SteeringGuidance.Frame frame=guidance.apply(SystemClock.elapsedRealtime());
        if(frame==null||!frame.guidanceAvailable||frame.direction!=direction)return false;
        steeringShown=true;
        WheelGuides.Geometry type=UiPrefs.getParkingGuideGeometry(prefs);
        int reachM=UiPrefs.getParkingGuideReverseReachM(prefs);
        // The parking guide already shows the whole manoeuvre: no second projection over its path.
        boolean straighten=direction==WheelGuides.Direction.REVERSE&&(guide==null||!guide.isGuiding());
        if(straighten!=cachedStraighten||scene!=cachedScene||camera!=cachedCamera||CameraGuidelines.moved(cachedCurvature,frame.wheels.curvaturePerMm)
                ||type!=cachedGeometry||reachM!=cachedReachM||getWidth()!=cachedViewWidth||getHeight()!=cachedViewHeight) {
            paths.clear();colors.clear();
            project(straighten?geometry.reverseLines(frame.wheels,scene.car.centerX,scene.car.centerY,type,reachM)
                    :geometry.lines(frame.wheels,scene.car.centerX,scene.car.centerY,direction,type,reachM),camera,scene,paths,colors);
            cachedStraighten=straighten;
            cachedScene=scene;cachedCurvature=frame.wheels.curvaturePerMm;
            cachedCamera=camera;
            cachedGeometry=type;cachedReachM=reachM;
            cachedViewWidth=getWidth();cachedViewHeight=getHeight();
            return true;
        }
        return false;
    }

    /** Match the main preview: front is unmirrored, rear is horizontally mirrored. */
    static float[] imageToView(CameraIndex camera,float u,float v,int width,int height) {
        return new float[]{(camera==CameraIndex.REAR?719-u:u)*width/720f,v*height/480f};
    }
}
