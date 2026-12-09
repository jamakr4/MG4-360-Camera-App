package com.drivehub.kamera.parking;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;
import android.widget.TextView;
import com.drivehub.kamera.birdseye.RivelaScene;
import com.drivehub.kamera.rivela.GroundProjector;
import com.drivehub.kamera.rivela.PdcBars;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
/** Ground-projected rear bands over the existing full-surface, horizontally mirrored rear feed. */
public final class PdcOverlayView extends View {
    private static volatile String projectionState="inactive";
    private static volatile int inputBars,projectedPolygons;
    private static volatile long projectionAtMs;
    public static String projectionDiagnostic() {
        return "Main rear PDC projection: "+projectionState+"; bars="+inputBars+", polygons="+projectedPolygons
                +"; updated "+(projectionAtMs==0?"never":Math.max(0,SystemClock.elapsedRealtime()-projectionAtMs)+"ms ago");
    }
    private static void recordProjection(String state,int bars,int polygons) {
        inputBars=bars;projectedPolygons=polygons;projectionState=state;projectionAtMs=SystemClock.elapsedRealtime();
    }
    private Supplier<RivelaScene> calibratedScene=()->null;
    private PdcGeometry pdc;
    private TextView status;
    private BooleanSupplier rearShown=()->false;
    private LongSupplier mainPreviewFrameAgeMs=()->-1;
    private boolean active;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path=new Path();
    private String lastStatus="";
    private final Runnable tick=new Runnable(){public void run(){if(!active)return;updateStatus();invalidate();main.postDelayed(this,50);}};
    public PdcOverlayView(Context context,AttributeSet attrs) {super(context,attrs);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
    /** rearShown includes reverse gear; the age must belong to the displayed main output. */
    public void bind(Supplier<RivelaScene> calibratedScene,PdcGeometry pdc,TextView status,
            BooleanSupplier rearShown,LongSupplier mainPreviewFrameAgeMs) {
        this.calibratedScene=calibratedScene;this.pdc=pdc;this.status=status;
        this.rearShown=rearShown;this.mainPreviewFrameAgeMs=mainPreviewFrameAgeMs;
    }
    private volatile com.drivehub.kamera.steering.SteeringSnapshot steering=com.drivehub.kamera.steering.SteeringSnapshot.EMPTY;
    private final com.drivehub.kamera.steering.SteeringModel steeringModel=new com.drivehub.kamera.steering.SteeringModel();
    /** Any thread: the wheel angle the reverse path follows. */
    public void setSteering(com.drivehub.kamera.steering.SteeringSnapshot value){steering=value;}
    /** The path's two edges and its metre marks: ground lines this wide, in mm. */
    static final double PATH_LINE_MM=70,PATH_MARK_MM=40;
    static final int PATH_COLOUR=0xE6FFD60A,PATH_MARK_COLOUR=0xB3FFFFFF;
    public void resumeDisplay() {active=true;main.removeCallbacks(tick);main.post(tick);}
    public void pauseDisplay() {active=false;main.removeCallbacks(tick);if(status!=null)status.setVisibility(GONE);recordProjection("paused",0,0);invalidate();}
    void updateStatus() {
        if(status==null||pdc==null)return;
        PdcSnapshot snapshot=pdc.snapshot();
        boolean show=active&&rearShown.getAsBoolean()&&snapshot.fresh(SystemClock.elapsedRealtime())&&snapshot.hasSectors();
        status.setVisibility(show?VISIBLE:GONE);
        if(!show)return;
        android.text.SpannableStringBuilder text=new android.text.SpannableStringBuilder();
        StringBuilder key=new StringBuilder();
        for(int i=0;i<4;i++) {
            int level=snapshot.level(i),start=text.length(),band=PdcBars.band(level);
            text.append(level<0?"–":level==0?"○":"●");
            text.setSpan(new android.text.style.ForegroundColorSpan(band<0?0xFFA0A0A0:PdcBars.BAND_COLOR[band]),start,text.length(),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if(i<3)text.append("   ");key.append(level).append('/');
        }
        if(snapshot.closestCm>0&&snapshot.hasObstacle())text.append("   ").append(Integer.toString(snapshot.closestCm)).append(" cm");
        key.append(snapshot.closestCm);
        if(!key.toString().equals(lastStatus)) {
            lastStatus=key.toString();status.setText(text);
            StringBuilder spoken=new StringBuilder("PDC ");
            for(int i=0;i<4;i++){if(i>0)spoken.append(", ");spoken.append(snapshot.level(i)<0?"–":Integer.toString(snapshot.level(i)));}
            if(snapshot.closestCm>0&&snapshot.hasObstacle())spoken.append("; ").append(snapshot.closestCm).append(" cm");
            status.setContentDescription(spoken);
        }
    }
    /**
     * Where the rear corners go over the next 3 m in reverse at the current wheel angle, drawn
     * on the ground in the rear image like the PDC bands, with a mark every metre. Nothing when
     * the wheel angle is unknown: a straight path would be a guess.
     */
    private void drawSteeringPath(Canvas canvas,RivelaScene scene) {
        com.drivehub.kamera.steering.SteeringSnapshot w=steering;
        if(!w.fresh(SystemClock.elapsedRealtime()))return;
        com.drivehub.kamera.steering.SteeringModel.Solution pose=steeringModel.solve(w.rawDegrees);
        if(!pose.valid)return;
        double k=pose.curvaturePerMm,travel=ReverseCompanionOverlay.CompanionView.PATH_MM;
        double cx=scene.car.centerX,half=scene.car.width/2,rear=scene.car.rear();
        double axle=com.drivehub.kamera.steering.VehicleGeometry.MG4.rearAxleY(scene.car.centerY);
        int n=24;
        double[][] sides={sweep(k,cx-half,rear,axle,travel,n,cx),sweep(k,cx+half,rear,axle,travel,n,cx)};
        com.drivehub.kamera.rivela.FisheyeCamera cam=scene.camera(3);
        paint.setColor(PATH_COLOUR);
        for(double[] side:sides)fill(canvas,GroundProjector.band(cam,side,PATH_LINE_MM));
        paint.setColor(PATH_MARK_COLOUR);
        for(int m=1;m*1000<=travel;m++) {
            int i=(int)Math.round(n*m*1000/travel);
            double[] mark={sides[0][2*i],sides[0][2*i+1],sides[1][2*i],sides[1][2*i+1]};
            fill(canvas,GroundProjector.band(cam,mark,PATH_MARK_MM));
        }
    }

    /** reverseSweep in the scene's frame: the same model, about the scene car's own centre. */
    private static double[] sweep(double k,double x,double y,double axleY,double travel,int n,double cx) {
        double[] p=ReverseCompanionOverlay.CompanionView.reverseSweep(k,x-cx,y,axleY,travel,n);
        for(int i=0;i<p.length;i+=2)p[i]+=cx;
        return p;
    }

    private void fill(Canvas canvas,List<float[]> polys) {
        for(float[] points:polys) {
            path.reset();
            for(int k=0;k<points.length;k+=2) {
                float[] p=imageToView(points[k],points[k+1],getWidth(),getHeight());
                if(k==0)path.moveTo(p[0],p[1]);else path.lineTo(p[0],p[1]);
            }
            path.close();canvas.drawPath(path,paint);
        }
    }

    static final int[] CROSS_TRAFFIC_COLOUR={0,0xE6FFB300,0xF2FF3B30};
    /**
     * The OEM rear cross-traffic alert, on the edge the traffic comes from. The feed is mirrored,
     * so the car's left is the screen's left. Drawn even without a fresh frame or calibration.
     */
    private void drawCrossTraffic(Canvas canvas) {
        long now=SystemClock.elapsedRealtime();
        float w=getWidth(),h=getHeight(),band=w*.05f;
        for(int side=0;side<2;side++) {
            int level=RearCrossTraffic.level(side,now);
            if(level==0)continue;
            // Level 2 blinks at 4 Hz on the 50 ms redraw tick; level 1 stays steady.
            if(level==2&&(now/125)%2==1)continue;
            paint.setColor(CROSS_TRAFFIC_COLOUR[level]);
            float outer=side==RearCrossTraffic.LEFT?0:w,inner=side==RearCrossTraffic.LEFT?band:w-band;
            canvas.drawRect(Math.min(outer,inner),0,Math.max(outer,inner),h,paint);
            // An arrow pointing inwards, the way the traffic is coming.
            float tip=side==RearCrossTraffic.LEFT?band*3:w-band*3;
            path.reset();path.moveTo(inner,h*.35f);path.lineTo(tip,h*.5f);path.lineTo(inner,h*.65f);path.close();
            canvas.drawPath(path,paint);
        }
    }

    public static float[] imageToView(float u,float v,int width,int height) {
        return new float[]{(719-u)*width/720f,v*height/480f};
    }
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if(!active||pdc==null||!rearShown.getAsBoolean()){recordProjection("inactive or not showing rear in R",0,0);return;}
        drawCrossTraffic(canvas);
        long age=mainPreviewFrameAgeMs.getAsLong();
        if(age<0||age>500){recordProjection("no fresh main camera frame",0,0);return;}
        RivelaScene scene=calibratedScene.get();if(scene==null){recordProjection("no calibration",0,0);return;}
        drawSteeringPath(canvas,scene);
        List<Integer> colors=new ArrayList<>();
        List<PdcBars.Bar> bars=pdc.bars(scene.car,SystemClock.elapsedRealtime());
        List<float[]> polys=GroundProjector.bars(scene.camera(3),bars,colors);
        recordProjection("projected",bars.size(),polys.size());
        for(int i=0;i<polys.size();i++) {
            float[] points=polys.get(i);path.reset();
            for(int k=0;k<points.length;k+=2) {
                float[] p=imageToView(points[k],points[k+1],getWidth(),getHeight());
                if(k==0)path.moveTo(p[0],p[1]);else path.lineTo(p[0],p[1]);
            }
            path.close();paint.setColor(colors.get(i));canvas.drawPath(path,paint);
        }
    }
}
