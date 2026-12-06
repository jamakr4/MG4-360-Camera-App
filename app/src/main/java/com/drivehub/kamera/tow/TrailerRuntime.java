package com.drivehub.kamera.tow;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import com.drivehub.kamera.settings.UiPrefs;
import com.drivehub.kamera.steering.*;

/** Owned by SignalService, never by a camera Activity. No persisted dead-reckoned angle. */
public final class TrailerRuntime implements AutoCloseable {
    public static final String SPEED_PERMISSION="android.car.permission.CAR_SPEED";
    private static volatile TrailerEstimate.Frame latest=TrailerEstimate.EMPTY;
    private static volatile TrailerRuntime instance;
    public static TrailerEstimate.Frame snapshot(){return latest;}
    public static void resetAligned(){TrailerRuntime r=instance;if(r!=null)r.main.post(()->r.reset());}
    public static String diagnostic(){TrailerRuntime r=instance;return "CAR_SPEED permission: "+(r==null?"service unavailable":r.context.checkSelfPermission(SPEED_PERMISSION)==android.content.pm.PackageManager.PERMISSION_GRANTED?"granted":"not granted")+"\n"+PreciseSpeedReader.diagnostic()+"\nTrailer: "+(latest.valid?"valid":"reset/input required")+"; phi="+Math.toDegrees(latest.phi);}
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Context context;
    private final SharedPreferences prefs;
    private final TowModeReader tow;
    private final SteeringReader steering;
    private final PreciseSpeedReader speed;
    private final SteeringModel steeringModel=new SteeringModel();
    private final TrailerEstimate estimate=new TrailerEstimate(new TrailerModel(.09,2.15),
            Math.abs(steeringModel.solve(OemSteeringCurve.MAX_INPUT_DEGREES).curvaturePerMm)*1000);
    private SteeringSnapshot angle=SteeringSnapshot.EMPTY;
    private SpeedSample velocity=SpeedSample.EMPTY;
    private boolean running=true,tracking;
    private int hitch=-1,drawbar=-1;
    private final Runnable tick=new Runnable(){public void run(){if(!running)return;sample(false);main.postDelayed(this,50);}};
    public TrailerRuntime(Context context) {
        this.context=context.getApplicationContext();prefs=UiPrefs.getPrefs(context);instance=this;
        tow=new TowModeReader(context,state->{});
        steering=new SteeringReader(context,s->angle=s);
        speed=new PreciseSpeedReader(context,s->velocity=s);
        tow.start();main.post(tick);
    }
    private void reset(){if(running)sample(true);}
    private void sample(boolean reset) {
        long now=SystemClock.elapsedRealtime();
        boolean active=TowMode.active(UiPrefs.getParkingTowMode(prefs),TowModeReader.latestState());
        if(tracking!=active){tracking=active;estimate.invalidate();if(active){steering.start();speed.start();}else{steering.stop();speed.stop();}}
        int h=UiPrefs.getTrailerHitchMm(prefs),b=UiPrefs.getTrailerDrawbarMm(prefs);
        if(h!=hitch||b!=drawbar){hitch=h;drawbar=b;estimate.dimensions(new TrailerModel(h/1000.,b/1000.));}
        SteeringModel.Solution solution=steeringModel.solve(angle.rawDegrees);
        boolean steeringValid=angle.fresh(now)&&solution.valid,speedValid=velocity.fresh(now);
        double v=velocity.metresPerSecond,k=solution.curvaturePerMm*1000;
        int gear=com.drivehub.kamera.signal.SignalService.guidanceGear().gear;
        int direction=speedValid&&Math.abs(v)>.01?(v<0?-1:1):gear==4?1:-1;
        if(reset)estimate.reset(active,speedValid,v,steeringValid,k,now);
        latest=estimate.update(active,speedValid,v,steeringValid,k,direction,now);
    }
    @Override public void close(){running=false;main.removeCallbacks(tick);tow.close();steering.close();speed.close();estimate.invalidate();latest=TrailerEstimate.EMPTY;if(instance==this)instance=null;}
}
