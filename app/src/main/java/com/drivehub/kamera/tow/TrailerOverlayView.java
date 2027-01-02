package com.drivehub.kamera.tow;

import android.content.Context;
import android.graphics.*;
import android.os.*;
import android.util.AttributeSet;
import android.view.View;
import android.widget.TextView;
import com.drivehub.kamera.R;
import com.drivehub.kamera.birdseye.RivelaScene;
import com.drivehub.kamera.rivela.GroundProjector;
import java.util.function.*;

/** Same calibrated projection, crop and mirror as the displayed rear camera. */
public final class TrailerOverlayView extends View {
    private Supplier<RivelaScene> scene=()->null;
    private Supplier<TrailerEstimate.Frame> source=TrailerRuntime::snapshot;
    private BooleanSupplier shown=()->false;
    private LongSupplier frameAge=()->-1;
    private TowModeGeometry crop=TowModeGeometry.FULL;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path=new Path();
    private boolean running;
    private TextView status;
    private View reset;
    private boolean drawn;
    private final Runnable tick=new Runnable(){public void run(){
        if(!running)return;
        updateStatus();
        // Redrawing costs a whole window frame: only with a trailer to show, and once to clear it.
        boolean visible=shown.getAsBoolean()&&source.get().active;
        if(visible||drawn)invalidate();
        drawn=visible;
        main.postDelayed(this,50);
    }};
    public TrailerOverlayView(Context c,AttributeSet a){super(c,a);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
    public void bind(Supplier<RivelaScene> scene,BooleanSupplier shown,LongSupplier age,TextView status,View reset){this.scene=scene;this.shown=shown;frameAge=age;this.status=status;this.reset=reset;}
    public void setSource(Supplier<TrailerEstimate.Frame> source){this.source=source;}
    public void setCrop(TowModeGeometry crop){this.crop=crop;invalidate();}
    public void resumeDisplay(){running=true;main.removeCallbacks(tick);main.post(tick);}
    public void pauseDisplay(){running=false;main.removeCallbacks(tick);updateStatus();invalidate();}
    private void updateStatus() {
        if(status==null)return;
        TrailerEstimate.Frame f=source.get();boolean visible=running&&shown.getAsBoolean()&&f.active;
        status.setVisibility(visible?VISIBLE:GONE);if(reset!=null)reset.setVisibility(visible?VISIBLE:GONE);
        if(!visible)return;
        long now=SystemClock.elapsedRealtime();
        if(reset!=null)reset.setEnabled(f.fresh(now)&&f.resetAvailable);
        String text=!f.fresh(now)||!f.inputsReady?getContext().getString(R.string.trailer_input_missing):
                f.resetRequired?getContext().getString(R.string.trailer_align_reset):
                !f.valid?getContext().getString(R.string.trailer_input_missing):
                f.warning?getContext().getString(R.string.trailer_warning):getContext().getString(R.string.trailer_tracking,Math.toDegrees(f.phi));
        if(!text.contentEquals(status.getText()))status.setText(text);
        status.setTextColor(f.warning?0xFFFF7168:Color.WHITE);
    }
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);if(!running||!shown.getAsBoolean())return;
        TrailerEstimate.Frame f=source.get();long age=frameAge.getAsLong();
        if(!f.active||!f.valid||!f.fresh(SystemClock.elapsedRealtime())||age<0||age>500)return;
        RivelaScene s=scene.get();if(s==null)return;
        for(com.drivehub.kamera.rivela.PdcBars.Bar bar:TrailerPath.bars(f,s.car)) {
            paint.setColor(bar.color);
            for(float[] polygon:GroundProjector.band(s.camera(3),bar.xy,bar.widthMm)) {
                path.reset();for(int i=0;i<polygon.length;i+=2){float[] p=crop.imageToView(polygon[i],polygon[i+1],getWidth(),getHeight());if(i==0)path.moveTo(p[0],p[1]);else path.lineTo(p[0],p[1]);}
                path.close();canvas.drawPath(path,paint);
            }
        }
    }
}
