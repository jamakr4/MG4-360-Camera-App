package com.drivehub.kamera.side;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;
import com.drivehub.kamera.birdseye.RivelaScene;
import com.drivehub.kamera.steering.CameraGuidelines;
import com.drivehub.kamera.steering.MirrorGuides;
import com.drivehub.kamera.steering.SteeringGuidance;
import com.drivehub.kamera.steering.WheelGuides;
import java.util.function.BooleanSupplier;
import java.util.function.LongFunction;
import java.util.function.Supplier;

/**
 * The mirror-tip path in D over both side tiles (#158): judge a barrier or a gate post against
 * the mirrors, the widest point of the car. Spans the two tiles and the gap between them.
 */
public final class SideGuideOverlay extends View {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path=new Path();
    private Supplier<RivelaScene> scene=()->null;
    private LongFunction<SteeringGuidance.Frame> guidance=now->null;
    private BooleanSupplier corrected=()->false;
    private boolean active;
    /** What path holds: shown now, and drawn for which scene, curvature and size. */
    private boolean shown;
    private RivelaScene drawnScene;
    private double drawnCurvature=Double.NaN;
    private int drawnWidth,drawnHeight;
    private final Runnable tick=new Runnable() {
        @Override public void run() {
            if(!active)return;
            if(prepare())invalidate();
            postOnAnimation(this);
        }
    };

    public SideGuideOverlay(Context context,AttributeSet attrs) {
        super(context,attrs);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(CameraGuidelines.MIRROR_COLOR);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    /** corrected: the tiles show the metric side strip the lines are mapped to. */
    void bind(Supplier<RivelaScene> scene,LongFunction<SteeringGuidance.Frame> guidance,BooleanSupplier corrected) {
        this.scene=scene;this.guidance=guidance;this.corrected=corrected;
    }
    void resumeDisplay() {active=true;removeCallbacks(tick);postOnAnimation(tick);}
    void pauseDisplay() {active=false;removeCallbacks(tick);invalidate();}
    @Override protected void onDetachedFromWindow() {pauseDisplay();super.onDetachedFromWindow();}

    /** Brings the lines up to date; true when the picture differs from the last one. Run on every
     *  screen frame, so an unchanged picture must cost no redraw. */
    private boolean prepare() {
        RivelaScene s=active&&corrected.getAsBoolean()?scene.get():null;
        SteeringGuidance.Frame frame=s==null?null:guidance.apply(SystemClock.elapsedRealtime());
        boolean before=shown;
        shown=frame!=null&&frame.guidanceAvailable&&frame.direction==WheelGuides.Direction.FORWARD;
        if(!shown||before&&s==drawnScene&&getWidth()==drawnWidth&&getHeight()==drawnHeight
                &&!CameraGuidelines.moved(drawnCurvature,frame.wheels.curvaturePerMm))return shown!=before;
        drawnScene=s;drawnCurvature=frame.wheels.curvaturePerMm;drawnWidth=getWidth();drawnHeight=getHeight();
        // Layout units of SideCameraPanel: two 254-wide tiles, 8 apart.
        float unit=getWidth()/(2f*SideCameraGeometry.TILE_WIDTH+8),tileW=SideCameraGeometry.TILE_WIDTH*unit,tileH=getHeight();
        paint.setStrokeWidth(4*unit);
        path.reset();
        for(int camera=0;camera<2;camera++) {
            float[] line=MirrorGuides.line(s.calibration,camera,frame.wheels.curvaturePerMm);
            if(line.length<4)continue;
            float left=camera*(tileW+8*unit);
            for(int i=0;i<line.length;i+=2) {
                float x=left+line[i]*tileW,y=line[i+1]*tileH;
                if(i==0)path.moveTo(x,y);else path.lineTo(x,y);
            }
        }
        return true;
    }

    @Override protected void onDraw(Canvas canvas) {
        prepare();
        if(shown)canvas.drawPath(path,paint);
    }
}
