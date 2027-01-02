package com.drivehub.kamera.birdseye;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.SurfaceView;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.Toast;
import android.view.GestureDetector;
import android.view.ScaleGestureDetector;
import android.view.MotionEvent;
import com.drivehub.kamera.parking.PdcGeometry;
import com.drivehub.kamera.parking.PdcSnapshot;
import com.drivehub.kamera.steering.SteeringSnapshot;
import com.drivehub.kamera.steering.SteeringGuidance;
import com.drivehub.kamera.steering.GearSnapshot;

import com.drivehub.kamera.CameraProbe;
import com.drivehub.kamera.camera.CameraHandoffController;
import com.drivehub.kamera.R;
import com.drivehub.kamera.settings.UiPrefs;

import java.nio.ByteBuffer;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Independent live output. Device attachment and calibration IO never run on the UI/GL threads. */
public final class BirdseyeView extends FrameLayout {
    interface CalibrationLoader { BirdseyeCalibration load() throws java.io.IOException; }
    private static final ScheduledThreadPoolExecutor IO = new ScheduledThreadPoolExecutor(1);
    static { IO.setRemoveOnCancelPolicy(true); }
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private final CalibrationLoader calibrationLoader;
    private final CalibrationStore calibrationStore;
    private final BirdseyeSurface gl;
    private final TextView message, cameraWarning;
    private final Source source = new Source(BirdseyeOwnerIds.next());
    private final BirdseyeRenderer renderer;
    private final com.drivehub.kamera.parking.GuidedParkingView guide;
    private ScheduledFuture<?> task;
    private volatile int generation;
    private long handoffGeneration;
    private boolean resumed, surfaceReady, blocked, renderFailed, closing;
    private int lastContext;
    private int lastMask = -1;
    private boolean calibrationRetrying;
    // Startup trace (issue #152): ms from resumeDisplay() to each phase, once per open.
    private volatile long traceStart=-1;
    private void trace(String phase) {
        long start=traceStart;
        if(start<0)return;
        long now=SystemClock.elapsedRealtime();
        String line="+"+(now-start)+" ms "+phase+" (boot+"+(now/1000)+" s)";
        Log.i("BirdseyeStartup",line);com.drivehub.kamera.dev.DevRuntimeLog.add("2D startup",line);
    }
    private final PdcGeometry pdc=new PdcGeometry();
    private SteeringSnapshot steeringSnapshot=SteeringSnapshot.EMPTY;
    private final SteeringGuidance steeringGuidance=new SteeringGuidance();
    private volatile RivelaScene scene;
    private Button modeToggle,wideToggle;
    private ImageButton guidesToggle;
    private boolean controlsMirrored;
    private boolean trailerWide;
    private boolean guidesEnabled=true,guideSpeedLimitEnabled;
    private boolean wideZoomDirty;
    private int guideSpeedKmh=com.drivehub.kamera.steering.GuidelinePolicy.DEFAULT_SPEED_KMH;
    private final java.util.concurrent.atomic.AtomicBoolean preparing3d=new java.util.concurrent.atomic.AtomicBoolean();
    public PdcGeometry pdcGeometry() { return pdc; }
    public RivelaScene scene() { return scene; }
    /** The parking guide on the 2D view: the side-camera spot picker hands it the space. */
    public com.drivehub.kamera.parking.GuidedParkingView guide() { return guide; }
    public void setPdcSnapshot(PdcSnapshot snapshot) { pdc.set(snapshot); guide.setPdcSnapshot(snapshot); }
    public void setSteeringSnapshot(SteeringSnapshot snapshot) { steeringSnapshot=snapshot; guide.setSteering(snapshot); }
    /** UI thread: share the filtered pose, but gate on the displayed main output in its overlay.
     * A failed surround renderer must not disable guidance over a healthy main camera. */
    public SteeringGuidance.Frame cameraGuidanceFrame(long nowMs) {
        return cameraGuidanceFrame(com.drivehub.kamera.signal.SignalService.guidanceGear(),
                com.drivehub.kamera.signal.SignalService.vehicleMotion(),nowMs);
    }
    SteeringGuidance.Frame cameraGuidanceFrame(GearSnapshot gear,
            com.drivehub.kamera.steering.VehicleMotionSnapshot motion,long nowMs) {
        boolean visible=com.drivehub.kamera.steering.GuidelinePolicy.visible(
                guidesEnabled,guideSpeedLimitEnabled,guideSpeedKmh,motion,nowMs);
        return steeringGuidance.update(steeringSnapshot,gear,resumed&&!blocked&&visible,nowMs);
    }
    private void updateSteeringFrame() {
        updateSteeringFrame(com.drivehub.kamera.signal.SignalService.guidanceGear(),
                com.drivehub.kamera.signal.SignalService.vehicleMotion(),SystemClock.elapsedRealtime());
    }
    void updateSteeringFrame(GearSnapshot gear,long nowMs) {
        updateSteeringFrame(gear,com.drivehub.kamera.steering.VehicleMotionSnapshot.EMPTY,nowMs);
    }
    void updateSteeringFrame(GearSnapshot gear,com.drivehub.kamera.steering.VehicleMotionSnapshot motion,long nowMs) {
        com.drivehub.kamera.tow.TrailerEstimate.Frame trailer=com.drivehub.kamera.tow.TrailerRuntime.snapshot();
        boolean nextTrailerWide=trailer.active&&trailer.fresh(nowMs);
        if(trailerWide!=nextTrailerWide){trailerWide=nextTrailerWide;applyMode();}
        SteeringGuidance.Frame frame=steeringGuidance.update(steeringSnapshot,gear,resumed&&!blocked&&!renderFailed,nowMs);
        renderer.steering.setSolution(frame.wheels,frame.guidanceAvailable,frame.direction);
        updateGuideVisibility(motion,nowMs);
    }
    public boolean rearFrameFresh() { return resumed&&!blocked&&source.ready&&(renderer.freshMask&8)!=0
            &&SystemClock.elapsedRealtime()-renderer.lastDrawElapsedMs<=500; }
    private void applyBlackBox() {
        renderer.setBlackBoxEnabled(UiPrefs.isBirdseyeBlackBoxEnabled(prefs));
        gl.requestRender();
    }
    boolean isThreeD() { return renderer.threeDRequested; }
    /** The wide 2D view owns the pinch (its persisted zoom); MainCameraLayout leaves it alone. */
    public boolean isWide() { return !renderer.threeDRequested&&renderer.wideRequested; }
    /** A zoomed wide view takes a double tap to reset its zoom instead of enlarging the panel. */
    public boolean ownsDoubleTap() { return isWide()&&renderer.wideZoom()!=1; }
    private void applyMode() {
        saveWideZoom();
        renderer.setWideZoom(prefs.getFloat(UiPrefs.KEY_PARKING_SURROUND_WIDE_ZOOM,1));
        boolean mode=prefs.getBoolean(UiPrefs.KEY_PARKING_SURROUND_3D,false);
        renderer.setThreeD(mode);
        guide.setAvailable(!mode);
        boolean wide=prefs.getBoolean(UiPrefs.KEY_PARKING_SURROUND_WIDE,true);
        renderer.setWide(wide);
        if(wideToggle!=null){
            wideToggle.setVisibility(mode?GONE:VISIBLE);wideToggle.setSelected(wide||trailerWide);wideToggle.setEnabled(!trailerWide);
            wideToggle.setText(!trailerWide&&wide?R.string.surround_label_normal:R.string.surround_label_wide);
            wideToggle.setContentDescription(getContext().getString(wide?R.string.surround_mode_normal:R.string.surround_mode_wide));
        }
        if (modeToggle != null) {
            modeToggle.setText(mode ? R.string.surround_label_2d : R.string.surround_label_3d);
            modeToggle.setContentDescription(getContext().getString(mode ? R.string.surround_mode_2d : R.string.surround_mode_3d));
            styleModeToggle();
        }
        placeToggles(mode);
        applyGuides();
        if(mode)prepareThreeD();
        fitGround();
    }
    /** The parking guide wants room around the car: a higher view while it is on. */
    private void guideActive(boolean on) {
        renderer.setHigh(on);
        if(on&&!renderer.hasHighMesh())buildHighMesh();
        else fitHigh();
        gl.requestRender();
    }

    /** Shape of the high view's ground: the view's own when wider than a panel (full screen), else the panel's. */
    private float highAspect() {
        int w=getWidth(),h=getHeight();
        return w>0&&h>0&&w>h*BirdseyeMesh.PANEL_ASPECT*1.02f?w/(float)h:BirdseyeMesh.PANEL_ASPECT;
    }
    private float highBuiltAspect;

    /** A high view of another shape is rebuilt while the guide is on, dropped otherwise (rebuilt when it comes on). */
    private void fitHigh() {
        if(!renderer.hasHighMesh()||Math.abs(highAspect()/highBuiltAspect-1)<=0.02f)return;
        if(renderer.highRequested)buildHighMesh();else renderer.setHighMesh(null);
    }

    private final java.util.concurrent.atomic.AtomicBoolean highBuilding=new java.util.concurrent.atomic.AtomicBoolean();

    /** Built once per calibration, off the UI thread, from the same bowl as the wide view. */
    private void buildHighMesh() {
        RivelaScene s=scene;
        if(s==null||renderer.wideError!=null||!highBuilding.compareAndSet(false,true))return;
        int token=generation;
        // Full screen: the high view fills the window with more ground beside the car instead of a letterboxed panel.
        float aspect=highAspect();
        Thread t=new Thread(()->{
            boolean built=false;
            try {
                BirdseyeMesh high=BirdseyeMesh.widened(s.calibration,s,BirdseyeMesh.HIGH_SCALE,0,aspect);
                main.post(()->{if(generation==token&&scene==s){renderer.setHighMesh(high);highBuiltAspect=aspect;gl.requestRender();}});
                BirdseyeMesh rear=BirdseyeMesh.widened(s.calibration,s,BirdseyeMesh.HIGH_SCALE,BirdseyeMesh.REAR_SHIFT,aspect);
                main.post(()->{if(generation==token&&scene==s){renderer.setHighMesh(high,rear);highBuiltAspect=aspect;gl.requestRender();}});
                built=true;
            } catch (RuntimeException failure) {
                com.drivehub.kamera.dev.DevRuntimeLog.add("Birdseye","high view unavailable: "+failure.getMessage());
            } finally {
                highBuilding.set(false);
            }
            // The shape may have changed during this build.
            if(built)main.post(()->{if(generation==token&&scene==s)fitHigh();});
        },"BirdseyeHighMesh");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh){super.onSizeChanged(w,h,oldw,oldh);fitGround();fitHigh();}

    private final java.util.concurrent.atomic.AtomicBoolean fullBuilding=new java.util.concurrent.atomic.AtomicBoolean();

    /** A view wider than the panel (full screen) gets its own ground grid of the same height, so it shows more
     *  ground beside the car rather than a stretched or letterboxed panel. Built off the UI thread, rebuilt when
     *  the shape or the normal/wide choice changes; the renderer letterboxes the panel's grid meanwhile. */
    private void fitGround() {
        RivelaScene s=scene;int w=getWidth(),h=getHeight();
        if(s==null||w<=0||h<=0||w<=h*BirdseyeMesh.PANEL_ASPECT*1.02f){renderer.setFullMesh(null);return;}
        boolean wide=renderer.wideRequested&&renderer.wideError==null;
        float aspect=w/(float)h,height=BirdseyeMesh.GROUND_HEIGHT*(wide?BirdseyeMesh.WIDE_SCALE:1);
        BirdseyeMesh current=fullMesh;
        if(current!=null&&current.groundHeight==height&&Math.abs(current.groundWidth/current.groundHeight/aspect-1)<=0.02f){
            renderer.setFullMesh(current);return;
        }
        if(!fullBuilding.compareAndSet(false,true))return;
        int token=generation;
        Thread t=new Thread(()->{
            BirdseyeMesh built=null;
            try {
                long start=SystemClock.elapsedRealtime();
                built=BirdseyeMesh.widened(s.calibration,wide?s:null,wide?BirdseyeMesh.WIDE_SCALE:1,aspect);
                com.drivehub.kamera.dev.DevRuntimeLog.add("Birdseye","full-screen ground "+built.cols+"x"+BirdseyeMesh.ROWS
                        +(wide?" wide":" normal")+" built in "+(SystemClock.elapsedRealtime()-start)+" ms");
            } catch (RuntimeException failure) {
                com.drivehub.kamera.dev.DevRuntimeLog.add("Birdseye","full-screen ground unavailable: "+failure.getMessage());
            } finally {
                fullBuilding.set(false);
            }
            BirdseyeMesh full=built;
            // fitGround again: it hands the mesh over, or rebuilds if the shape changed during this build.
            if(full!=null)main.post(()->{if(generation==token&&scene==s){fullMesh=full;fitGround();gl.requestRender();}});
        },"BirdseyeFullMesh");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }
    private BirdseyeMesh fullMesh;

    /** Moves the toggle row to the left edge, in mirrored order, for the RHD layout. */
    public void setControlsMirrored(boolean mirrored) {
        if(controlsMirrored==mirrored)return;
        controlsMirrored=mirrored;
        placeToggles(prefs.getBoolean(UiPrefs.KEY_PARKING_SURROUND_3D,false));
    }
    /** Mode, wide (2D only) and guides, from the panel's outer edge inwards. */
    private void placeToggles(boolean threeD) {
        int gap=Math.round(8*getResources().getDisplayMetrics().density),edge=gap;
        for(View toggle:new View[]{modeToggle,wideToggle,guidesToggle}) {
            if(toggle==null||(toggle==wideToggle&&threeD))continue;
            LayoutParams params=(LayoutParams)toggle.getLayoutParams();
            params.gravity=Gravity.TOP|(controlsMirrored?Gravity.LEFT:Gravity.RIGHT);
            params.leftMargin=controlsMirrored?edge:0;
            params.rightMargin=controlsMirrored?0:edge;
            toggle.setLayoutParams(params);
            edge+=params.width+gap;
        }
    }
    private void applyGuides() {
        boolean enabled=prefs.getBoolean(UiPrefs.KEY_PARKING_SURROUND_GUIDES,true);
        guidesEnabled=enabled;
        guideSpeedLimitEnabled=UiPrefs.isParkingGuideSpeedLimitEnabled(prefs);
        guideSpeedKmh=UiPrefs.getParkingGuideSpeedKmh(prefs);
        renderer.setGuideStyle(UiPrefs.getParkingGuideStyle(prefs));
        renderer.setGuideWidthMm(UiPrefs.getParkingGuideWidthMm(prefs));
        renderer.setGuideGeometry(UiPrefs.getParkingGuideGeometry(prefs));
        updateGuideVisibility(com.drivehub.kamera.signal.SignalService.vehicleMotion(),SystemClock.elapsedRealtime());
        if(guidesToggle!=null) {
            guidesToggle.setSelected(enabled);
            String action=getContext().getString(enabled?R.string.surround_guides_hide:R.string.surround_guides_show);
            guidesToggle.setContentDescription(action);guidesToggle.setTooltipText(action);
            styleGuidesToggle();
        }
        gl.requestRender();
    }
    private void updateGuideVisibility(com.drivehub.kamera.steering.VehicleMotionSnapshot motion,long nowMs) {
        renderer.setWheelGuidePreview(com.drivehub.kamera.steering.GuidelinePolicy.visible(
                guidesEnabled,guideSpeedLimitEnabled,guideSpeedKmh,motion,nowMs));
    }
    private void styleModeToggle() {
        styleToggle(modeToggle);if(wideToggle!=null)styleToggle(wideToggle);
        if(guidesToggle!=null)styleGuidesToggle();
    }
    private void styleToggle(Button button) {
        int accent = UiPrefs.getAccentColorInt(prefs);
        GradientDrawable background = new GradientDrawable();
        background.setColor(accent);
        background.setCornerRadius(8 * getResources().getDisplayMetrics().density);
        button.setBackgroundTintList(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), background, null));
        button.setTextColor(UiPrefs.isLightColor(accent) ? 0xFF111111 : Color.WHITE);
    }
    private void styleGuidesToggle() {
        int accent=UiPrefs.getAccentColorInt(prefs);
        boolean on=guidesToggle.isSelected();
        GradientDrawable background=new GradientDrawable();
        background.setColor(on?accent:0xE610151C);
        background.setCornerRadius(8*getResources().getDisplayMetrics().density);
        if(!on)background.setStroke(Math.round(2*getResources().getDisplayMetrics().density),accent);
        guidesToggle.setBackgroundTintList(null);
        guidesToggle.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40FFFFFF),background,null));
        guidesToggle.setImageTintList(ColorStateList.valueOf(on?(UiPrefs.isLightColor(accent)?0xFF111111:Color.WHITE):accent));
    }
    private void prepareThreeD() {
        RivelaScene requested=scene;
        if(!resumed||!renderer.threeDRequested||requested==null||!preparing3d.compareAndSet(false,true))return;
        RivelaAssets.prepare(requested,getContext(),(model,error)->{
            preparing3d.set(false);
            if(!resumed||!renderer.threeDRequested)return;
            if(scene!=requested){prepareThreeD();return;}
            if(error!=null)renderer.failThreeD(ThreeDFailure.at(ThreeDFailure.Kind.MODEL,error));else renderer.setModel(model);
        });
    }
    private void showThreeDFailure(ThreeDFailure failure) {
        failure.report(getContext());
        Toast.makeText(getContext(),failure.userMessage(getContext()),Toast.LENGTH_LONG).show();
    }
    private final SharedPreferences.OnSharedPreferenceChangeListener preferences = this::onPreferenceChanged;
    private void onPreferenceChanged(SharedPreferences p, String key) {
        if(UiPrefs.KEY_PARKING_SURROUND_3D.equals(key)||UiPrefs.KEY_PARKING_SURROUND_WIDE.equals(key)
                ||UiPrefs.KEY_DEV_GUIDED_PARKING.equals(key)||UiPrefs.KEY_DEV_REVERSING_AIDS.equals(key))applyMode();
        if(UiPrefs.KEY_PARKING_SURROUND_WIDE_ZOOM.equals(key)) {
            renderer.setWideZoom(p.getFloat(key,1));gl.requestRender();
        }
        if(UiPrefs.KEY_PARKING_SURROUND_GUIDES.equals(key)||UiPrefs.KEY_PARKING_GUIDE_SPEED_LIMIT.equals(key)
                ||UiPrefs.KEY_PARKING_GUIDE_SPEED_KMH.equals(key)||UiPrefs.KEY_PARKING_GUIDE_STYLE.equals(key)
                ||UiPrefs.KEY_PARKING_GUIDE_WIDTH_MODE.equals(key)||UiPrefs.KEY_PARKING_GUIDE_CUSTOM_WIDTH_MM.equals(key)
                ||UiPrefs.KEY_PARKING_GUIDE_GEOMETRY.equals(key))applyGuides();
        if (UiPrefs.KEY_ACCENT_COLOR.equals(key)) styleModeToggle();
        if (UiPrefs.KEY_PARKING_BIRDSEYE_CAR_COLOR.equals(key)) {
            renderer.setCarColor(UiPrefs.getBirdseyeCarColor(p));
        }
        if (UiPrefs.KEY_PARKING_BIRDSEYE_BLACK_BOX.equals(key)) {
            applyBlackBox();
        }
        if (UiPrefs.KEY_OEM_CAMERA_ACCESS_BLOCKED.equals(key) || UiPrefs.KEY_OEM_AVM_ACTIVE.equals(key)
                || UiPrefs.KEY_OEM_AVM_COEXIST.equals(key) || UiPrefs.KEY_OEM_MANUAL_VISIT.equals(key) || UiPrefs.KEY_EXTERNAL_CAMERA_PAUSED.equals(key)) updateOemState();
    }
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            if(!com.drivehub.kamera.parking.PdcReader.pdcWindow())pdc.set(PdcSnapshot.EMPTY);
            if(renderer.threeDError!=null&&prefs.getBoolean(UiPrefs.KEY_PARKING_SURROUND_3D,false)) {
                ThreeDFailure failure=renderer.threeDFailure;
                prefs.edit().putBoolean(UiPrefs.KEY_PARKING_SURROUND_3D,false).apply();
                if(failure!=null)showThreeDFailure(failure);
            }
            if(renderer.wideError!=null&&prefs.getBoolean(UiPrefs.KEY_PARKING_SURROUND_WIDE,true)) {
                prefs.edit().putBoolean(UiPrefs.KEY_PARKING_SURROUND_WIDE,false).apply();
                Toast.makeText(getContext(),R.string.surround_wide_failed,Toast.LENGTH_LONG).show();
            }
            if (lastContext != renderer.contextGeneration) {
                lastContext = renderer.contextGeneration;
                if (renderFailed && renderer.error == null) {
                    renderFailed = false;
                    if (surfaceReady && !blocked) startSource();
                }
            }
            if (renderer.error != null && !renderFailed) {
                renderFailed = true;
                Log.e("Birdseye", "Renderer failed: " + renderer.error);
                stopSource(); showMessage(R.string.birdseye_render_failed);
            }
            // Scheduled executors suppress all later polls after an uncaught worker failure.
            if (surfaceReady && !blocked && !renderFailed) startSource();
            gl.setContinuousRendering(!blocked && source.ready && !renderFailed);
            long drawAgeMs = SystemClock.elapsedRealtime()-renderer.lastDrawElapsedMs;
            int fresh = drawAgeMs > 500 ? 0 : renderer.freshMask;
            CameraHandoffController.ready("birdseye", !blocked && source.ready && !renderFailed && fresh != 0,
                    handoffGeneration);
            updateCameraMessage();
            main.postDelayed(this, 50);
        }
    };

    private void updateCameraMessage() {
        if (closing || !resumed || blocked || !source.ready || renderFailed || renderer.error != null) return;
        // Retain the camera image through short gaps; predictions and handoff still require fresh data.
        int mask = gl.presentedMask();
        int displayState=mask|(calibrationRetrying?16:0);
        if (displayState != lastMask) {
            lastMask = displayState;
            message.setVisibility(mask == 0 ? VISIBLE : GONE);
            if(mask!=0&&traceStart>=0 && (!renderer.threeDRequested || renderer.threeDActive)) {
                trace("first camera image, overlay hidden (mask="+mask+", frame observed to UI "+gl.presentationDelayMs()+" ms)");
                traceStart=-1;
            }
            message.setText(R.string.birdseye_waiting);
            cameraWarning.setVisibility(mask != 0 && (mask != 15 || calibrationRetrying) ? VISIBLE : GONE);
            if(mask==15&&calibrationRetrying)cameraWarning.setText(R.string.birdseye_calibration_rechecking);
            if (mask != 0 && mask != 15) {
                int[] labels = {R.string.main_camera_label_left, R.string.main_camera_label_right,
                        R.string.main_camera_label_front, R.string.main_camera_label_rear};
                StringBuilder missing = new StringBuilder();
                for (int i = 0; i < 4; i++) if ((mask & (1 << i)) == 0) {
                    if (missing.length() > 0) missing.append(", ");
                    missing.append(getContext().getString(labels[i]));
                }
                cameraWarning.setText(getContext().getString(R.string.birdseye_partial, missing.toString()));
            }
        }
        if(renderer.threeDRequested&&!renderer.threeDActive) {
            message.setText(R.string.surround_3d_loading);message.setVisibility(VISIBLE);lastMask=-1;
        }
    }

    public BirdseyeView(Context context, AttributeSet attrs) {
        this(context,attrs,CalibrationStore.get(context));
    }
    private BirdseyeView(Context context, AttributeSet attrs, CalibrationStore store) {
        this(context,attrs,store::loadVehicle,store,null);
        ProjectionAssets.useDiskCache(CalibrationStore.directory(context));
    }
    BirdseyeView(Context context, AttributeSet attrs, CalibrationLoader calibrationLoader) {
        this(context,attrs,calibrationLoader,null,null);
    }

    BirdseyeView(Context context, CalibrationLoader loader, BirdseyeRenderer.Frames frames) {
        this(context, null, loader, null, frames);
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private BirdseyeView(Context context, AttributeSet attrs, CalibrationLoader calibrationLoader, CalibrationStore store,
                         BirdseyeRenderer.Frames frames) {
        super(context, attrs);
        renderer = new BirdseyeRenderer(frames == null ? source : frames, context.getAssets());
        this.calibrationLoader=calibrationLoader;this.calibrationStore=store;
        setBackgroundColor(Color.BLACK);
        prefs = UiPrefs.getPrefs(context);
        renderer.setPdcGeometry(pdc);
        gl = new BirdseyeSurface(context, renderer, ready -> {
            surfaceReady = ready;if(ready)trace("surface available");
            if (!ready) stopSource();
            else if (resumed && !blocked && !renderFailed) startSource();
        });
        gl.setOnImageChanged(this::updateCameraMessage);
        gl.setPoseUpdate(this::updateSteeringFrame);
        gl.setContinuousRendering(false);
        addView(gl, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        cameraWarning = text(context, 12);
        cameraWarning.setBackgroundColor(0xCC10151C);
        cameraWarning.setVisibility(GONE);
        addView(cameraWarning, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        message = text(context, 17);
        message.setBackgroundColor(0xFF10151C);
        message.setText(R.string.birdseye_loading);
        message.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        addView(message, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        // After the warning and the message: child indices 0 (surface) and 1 (warning) stay as tests expect.
        guide = new com.drivehub.kamera.parking.GuidedParkingView(context, renderer::groundSpan);
        addView(guide, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        renderer.frameTap = guide::frame;
        guide.onActiveChanged = this::guideActive;
        modeToggle = new Button(context);
        modeToggle.setId(R.id.surroundModeToggle);
        modeToggle.setAllCaps(false);
        modeToggle.setSingleLine(true);
        modeToggle.setTextSize(18);
        modeToggle.setTypeface(modeToggle.getTypeface(), Typeface.BOLD);
        modeToggle.setMinWidth(0);
        modeToggle.setMinHeight(0);
        modeToggle.setPadding(0, 0, 0, 0);
        int size=Math.round(48*getResources().getDisplayMetrics().density);
        LayoutParams toggleParams = new LayoutParams(size*3/2, size, Gravity.TOP|Gravity.END);
        toggleParams.topMargin = Math.round(8*getResources().getDisplayMetrics().density);
        addView(modeToggle, toggleParams);
        modeToggle.setOnClickListener(v -> {
            boolean enable=!prefs.getBoolean(UiPrefs.KEY_PARKING_SURROUND_3D,false);
            prefs.edit().putBoolean(UiPrefs.KEY_PARKING_SURROUND_3D,enable).apply();
        });
        wideToggle=new Button(context);wideToggle.setId(R.id.surroundWideToggle);
        wideToggle.setAllCaps(false);wideToggle.setSingleLine(true);wideToggle.setTextSize(18);
        wideToggle.setTypeface(wideToggle.getTypeface(),Typeface.BOLD);
        wideToggle.setMinWidth(0);wideToggle.setMinHeight(0);wideToggle.setPadding(0,0,0,0);
        LayoutParams wideParams=new LayoutParams(size*2,size,Gravity.TOP|Gravity.END);
        wideParams.topMargin=toggleParams.topMargin;
        addView(wideToggle,wideParams);
        wideToggle.setOnClickListener(v->prefs.edit().putBoolean(UiPrefs.KEY_PARKING_SURROUND_WIDE,
                !prefs.getBoolean(UiPrefs.KEY_PARKING_SURROUND_WIDE,true)).apply());
        guidesToggle=new ImageButton(context);guidesToggle.setId(R.id.surroundGuidesToggle);
        guidesToggle.setImageResource(R.drawable.ic_horizontal_distribute);
        int iconPadding=Math.round(12*getResources().getDisplayMetrics().density);
        guidesToggle.setPadding(iconPadding,iconPadding,iconPadding,iconPadding);
        LayoutParams guidesParams=new LayoutParams(size,size,Gravity.TOP|Gravity.END);
        guidesParams.topMargin=toggleParams.topMargin;
        addView(guidesToggle,guidesParams);
        guidesToggle.setOnClickListener(v->prefs.edit().putBoolean(UiPrefs.KEY_PARKING_SURROUND_GUIDES,
                !prefs.getBoolean(UiPrefs.KEY_PARKING_SURROUND_GUIDES,true)).apply());
        ScaleGestureDetector scale=new ScaleGestureDetector(context,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector detector){
                float factor=detector.getScaleFactor();
                if(renderer.threeDRequested)renderer.orbit.zoom(factor);
                else if(renderer.wideRequested&&Float.isFinite(factor)&&factor>0){
                    renderer.setWideZoom(renderer.wideZoom()*factor);wideZoomDirty=true;
                }
                gl.requestRender();return true;
            }
            @Override public void onScaleEnd(ScaleGestureDetector detector){saveWideZoom();}
        });
        GestureDetector gestures=new GestureDetector(context,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent e){return true;}
            // A double tap resets a zoomed wide view; otherwise MainCameraLayout uses it to enlarge
            // the panel (see ownsDoubleTap). A long press resets the 3D view.
            @Override public boolean onDoubleTap(MotionEvent e){
                if(!renderer.threeDRequested&&renderer.wideRequested&&renderer.wideZoom()!=1){
                    renderer.setWideZoom(1);wideZoomDirty=true;saveWideZoom();gl.requestRender();
                }
                return true;
            }
            @Override public void onLongPress(MotionEvent e){if(renderer.threeDRequested){renderer.orbit.reset();gl.requestRender();}}
            @Override public boolean onScroll(MotionEvent a,MotionEvent b,float dx,float dy){
                if(renderer.threeDRequested&&!scale.isInProgress()&&b.getPointerCount()==1)renderer.orbit.rotate(-dx,-dy);return true;
            }
        });
        gl.setOnTouchListener((v,event)->{
            if(!renderer.threeDRequested&&!renderer.wideRequested)return false;
            if(event.getActionMasked()==MotionEvent.ACTION_DOWN)scale.setQuickScaleEnabled(renderer.threeDRequested);
            v.getParent().requestDisallowInterceptTouchEvent(true);
            scale.onTouchEvent(event);
            // Deliver the complete stream so a pinch cannot become a double tap or a 3D drag.
            gestures.onTouchEvent(event);
            int action=event.getActionMasked();
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
                saveWideZoom();v.getParent().requestDisallowInterceptTouchEvent(false);
            }
            return true;
        });
        applyMode();
    }

    private void saveWideZoom() {
        if(!wideZoomDirty)return;
        wideZoomDirty=false;
        prefs.edit().putFloat(UiPrefs.KEY_PARKING_SURROUND_WIDE_ZOOM,renderer.wideZoom()).apply();
    }

    private TextView text(Context context, int size) {
        TextView v = new TextView(context);
        v.setTextColor(Color.WHITE); v.setTextSize(size); v.setGravity(Gravity.CENTER);
        int padding = Math.round(8*getResources().getDisplayMetrics().density);
        v.setPadding(padding, padding, padding, padding);
        return v;
    }

    public void resumeDisplay() {
        if (resumed) return;
        closing = false;
        resumed = true; renderFailed = false; renderer.error = null;
        traceStart=SystemClock.elapsedRealtime();trace("resume");
        CameraHandoffController.demand("birdseye", true);
        prefs.registerOnSharedPreferenceChangeListener(preferences);
        renderer.setCarColor(UiPrefs.getBirdseyeCarColor(prefs));
        applyBlackBox();applyMode();guide.resume();
        gl.onResume(); updateOemState();
        main.removeCallbacks(tick); main.post(tick);
    }

    public void prepareForClose(Consumer<SurfaceView> capture) {
        if (!resumed || blocked || !surfaceReady) return;
        closing = true;
        main.removeCallbacks(tick);
        gl.setContinuousRendering(false);
        if (gl.presentedMask() != 0 && message.getVisibility() != VISIBLE) capture.accept(gl);
    }

    public void pauseDisplay() {
        if (!resumed) return;
        saveWideZoom();
        resumed = false;
        guide.pause();
        CameraHandoffController.demand("birdseye", false);
        steeringSnapshot=SteeringSnapshot.EMPTY;steeringGuidance.reset();
        updateSteeringFrame(GearSnapshot.EMPTY,SystemClock.elapsedRealtime());
        prefs.unregisterOnSharedPreferenceChangeListener(preferences);
        main.removeCallbacks(tick);
        // Stop swaps before invalidating textures, or the last swap can show only the mask.
        gl.onPause();
        stopSource();
    }

    private void updateOemState() {
        blocked = UiPrefs.isOemCameraAccessBlocked(prefs) || CameraProbe.isOemCameraAccessBlocked();
        if (blocked) { stopSource(); showMessage(R.string.side_camera_oem_paused); }
        else if (resumed && surfaceReady && !renderFailed) startSource();
    }

    private void startSource() {
        if (task != null && !task.isDone()) return;
        boolean restarting=task!=null;
        if(restarting&&!task.isCancelled()) {
            try {task.get();} // Already done: this never waits on the UI thread.
            catch(ExecutionException error) {
                Log.e("Birdseye","Calibration worker stopped; restarting in 2 seconds",error.getCause());
            }catch(InterruptedException error) {
                Thread.currentThread().interrupt();return;
            }
        }
        handoffGeneration=CameraHandoffController.generation();
        final int token = ++generation;
        source.active = true; source.ready = false; lastMask = -1;
        final String[] calibrationHash = {null};
        final CalibrationReadState reads=new CalibrationReadState();
        final boolean[] attachTraced={false};
        calibrationRetrying=false;
        renderer.invalidateFrames(); showMessage(restarting?R.string.birdseye_calibration_rechecking:R.string.birdseye_loading);
        task = IO.scheduleWithFixedDelay(() -> {
            if (generation != token || !source.active) return;
            trace("worker started");
            try {
                reads.success(calibrationLoader.load());trace("calibration read");
            }catch(java.io.IOException error) {
                reads.ioFailure(SystemClock.elapsedRealtime());
                Log.w("Birdseye","Calibration read IO failure; retrying="+reads.retrying()+": "+error.getMessage());
            }catch(RuntimeException error) {
                reads.invalid();Log.w("Birdseye","Invalid vehicle calibration: "+error.getMessage());
            }
            BirdseyeCalibration c=reads.current();
            // A stored copy renders at once; keep the warning until the vehicle file confirms it.
            boolean retrying=reads.retrying()||(calibrationStore!=null&&calibrationStore.isFallback(c));
            main.post(()->{if(generation==token)calibrationRetrying=retrying;});
            if(c==null) {
                BirdseyeNative.detach(source.owner);calibrationHash[0]=null;
                main.post(()->{
                    if(generation!=token)return;
                    source.ready=false;renderer.invalidateFrames();showMessage(R.string.birdseye_calibration_missing);
                });
                return;
            }
            try {
                if (!c.sha256.equals(calibrationHash[0])) {
                    ProjectionAssets projection=ProjectionAssets.get(c);trace("projection ready");
                    main.post(() -> {
                        if (generation != token) return;
                        scene=projection.scene;renderer.setScene(projection.scene);guide.setCalibration(c);
                        renderer.setHighMesh(null);fullMesh=null;renderer.setFullMesh(null);
                        renderer.setMesh(projection.mesh);renderer.setWideMesh(projection.wideMesh,projection.wideError); source.ready = true; lastMask = -1;
                        if(renderer.highRequested)buildHighMesh();
                        fitGround();
                        gl.setContinuousRendering(true);
                        gl.requestRender();
                        if(renderer.threeDRequested)prepareThreeD();
                        showMessage(R.string.birdseye_waiting);trace("mesh set, waiting for cameras");
                        Log.i("Birdseye", "Vehicle calibration SHA-256="+c.sha256);
                    });
                    calibrationHash[0] = c.sha256;
                }
            }catch(Exception error) {
                calibrationHash[0]=null;
                main.post(()->{if(generation==token){source.ready=false;renderer.invalidateFrames();showMessage(R.string.birdseye_render_failed);}});
                Log.e("Birdseye","Projection preparation failed",error);return;
            }
            // A failed camera attachment must not erase a valid calibration or detach other cameras.
            for (int i = 0; i < 4 && generation == token && source.active; i++) {
                try {BirdseyeNative.attach(source.owner,i);}
                catch(RuntimeException error){Log.w("Birdseye","Camera "+i+" attach failed",error);}
                if(traceStart>=0&&!attachTraced[0])trace("camera "+i+" attach returned");
            }
            attachTraced[0]=true;
        }, restarting?2:0, 2, TimeUnit.SECONDS);
    }

    private void stopSource() {
        gl.setContinuousRendering(false);
        generation++; source.active = false; source.ready = false;calibrationRetrying=false;
        renderer.invalidateFrames(); lastMask = -1;
        if (task != null) { task.cancel(false); task = null; }
        IO.execute(() -> BirdseyeNative.detach(source.owner));
    }

    private void showMessage(int id) { message.setText(id); message.setVisibility(VISIBLE); }

    private static final class Source implements BirdseyeRenderer.Frames {
        final int owner;
        volatile boolean active, ready;
        Source(int owner) { this.owner = owner; }
        @Override public long copy(int camera, ByteBuffer output, long afterUs) {
            return allowed() ? BirdseyeNative.copy(owner, camera, output, afterUs) : 0;
        }
        @Override public long clockUs() { return BirdseyeNative.clockUs(); }
        @Override public boolean latest(long[] latestUs) { return allowed() && BirdseyeNative.latest(owner, latestUs); }
        @Override public boolean allowed() { return active && ready && !CameraProbe.isOemCameraAccessBlocked(); }
    }
}
