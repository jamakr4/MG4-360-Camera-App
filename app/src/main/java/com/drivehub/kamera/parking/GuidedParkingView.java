package com.drivehub.kamera.parking;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Debug;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.SystemClock;
import com.drivehub.kamera.settings.UiPrefs;
import android.view.Gravity;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.drivehub.kamera.R;
import com.drivehub.kamera.birdseye.BirdseyeCalibration;
import com.drivehub.kamera.dev.DevRuntimeLog;
import com.drivehub.kamera.helper.vehiclesensors.VehicleSpeedReader;
import com.drivehub.kamera.rivela.PdcBars;
import com.drivehub.kamera.steering.OemSteeringCurve;
import com.drivehub.kamera.steering.SteeringSnapshot;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Guided parking on the app's own 2D top view, with the real camera image under it.
 * The driver picks a manoeuvre, then taps where the rear goes, or draws the space from its
 * front to its back. The target settles on the kerb or line the cameras see next to it and
 * slides out of the obstacles seen so far (the magnet), then locks on the ground as soon as the
 * car moves. A path from the car to the target (the snake) is replanned four times a second
 * from the car's live pose, and the first move is spelled out: gear, wheel, distance.
 *
 * <p>Head unit first: all work runs on one lowest-priority thread; camera vision is paced by
 * {@link GuideBudget} and skipped when the head unit is busy. The GL thread only copies one luma
 * byte per ground cell, and only when a vision cycle asked for it. Nothing runs while the guide
 * is off.
 */
public final class GuidedParkingView extends FrameLayout {
    private static final long PLAN_MS = 250, MAX_PLAN_MS = 2000, LOG_MS = 10_000, CAPTURE_TIMEOUT_MS = 400;
    /** The worker's whole cycle (plan + vision) stays under this share of one core, by spacing cycles. */
    private static final double MAX_WORKER_SHARE = 0.10;
    /** Below this ground distance, a touch is a tap; above, a drawn space. */
    private static final double TAP_MM = 400;
    /** One colour, one meaning, on every view: green is the path to follow, blue the space, white the wheels now. */
    static final int PATH_COLOUR = 0xFF00E676, BLOCKED_COLOUR = 0xFFFF5252, SPACE_COLOUR = 0xFF2962FF, CASING_COLOUR = 0xC0000000;

    private final Supplier<float[]> span;
    private final ParkingScene scene = new ParkingScene();
    private final GuideBudget budget = new GuideBudget();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG),
            text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final DashPathEffect dashes;
    private final float d;
    private final TextView pickLeft, pickRight, stop;
    private final LinearLayout picks;
    /** Guided parking on in the options and the 2D view shown: the pick buttons are offered. */
    private boolean offered;

    // Main thread.
    private boolean active, aids;
    public boolean isGuiding() { return active; }
    private double[] downCar, moveCar;
    private boolean dragging;
    /** The last gear driven in was R: in N the car still rolls that way. */
    private boolean backwards;
    /** Off the screen since this time: the target and the dead reckoning are kept, the worker rests. */
    private long hiddenMs;
    /** Off the screen this long, the manoeuvre was given up. */
    private static final long HIDDEN_MAX_MS = 5 * 60_000;

    // Shared between the main, worker and GL threads.
    private volatile GuideTarget.Manoeuvre manoeuvre = GuideTarget.Manoeuvre.PARALLEL;
    private volatile SteeringSnapshot wheel = SteeringSnapshot.EMPTY;
    /** The driver's target: rear axle and a point 1 m ahead of it, start frame. Null = none. */
    private volatile double[][] target;
    private volatile boolean locked, hidden;
    /** The magnet held the target on a line when it locked: the line keeps holding it (worker). */
    private volatile boolean lastOnKerb, anchored;
    /** Live parking-sensor points, car frame, and when they came (main thread writes). */
    private volatile List<double[]> livePdc = new ArrayList<>();
    private volatile long livePdcMs;
    private static final long LIVE_PDC_MS = 1000;
    /** The locked target's end gaps at the lock, GuideTarget.endGaps (worker). */
    private double[] pdcGaps;
    private volatile Result result;
    private volatile BirdseyeCalibration calibration;
    private volatile GroundGrid grid;
    private volatile boolean wantFrame;
    private volatile Capture ready;

    // Worker thread.
    private HandlerThread thread;
    private Handler work;
    private RaisedObstacleFinder raised;
    private GroundGrid raisedGrid;
    /** Camera odometry (worker): the car's motion between ground grids, so the target stays put. */
    private VisualOdometry vo;
    /** The pose of the last grid, corrected by the cameras when they could tell (worker). */
    private double[] voPose;
    private long voMs, voHits, voMisses, anchorHits, pdcHits;
    /** How far the last camera odometry hit moved the pose, mm; NaN when none since the last row (worker). */
    private double lastCorrectionMm = Double.NaN;
    /** Dev: per-cycle CSV of pose and target, exported with the diagnostic (worker). */
    private final GuideTrace trace = new GuideTrace();
    /** The scene pose when the driver placed the target: moving off it locks the target. */
    private volatile double[] targetSetPose;
    private List<double[]> raisedStart = new ArrayList<>();
    private double[][] kerbStart;
    private long nextVisionMs, nextLogMs, requestedMs;
    /** CPU use, read only where the load average is unreadable (worker thread). */
    private com.drivehub.kamera.dev.SystemPerformanceSampler cpu;
    private double cpuPercent = Double.NaN;
    private long nextCpuMs;
    private static final long CPU_MS = 2000;
    /** How far off the locked target may be (worker), and the last camera measurement of the motion. */
    private final TargetConfidence confidence = new TargetConfidence();
    private long confidenceMs, lastSeenMs;
    /** A camera measurement this recent counts as having checked a 0 km/h reading. */
    private static final long SEEN_MS = 3000;
    private long cycleNs, cycles, visionCycles;
    private double planMs;

    // GL thread.
    private short[] filling;
    private int filledMask;
    private long sampleNs, fillingFor;

    private static final class Capture {
        final short[] luma;
        final double[] pose;
        final long sampleNs;

        Capture(short[] luma, double[] pose, long sampleNs) {
            this.luma = luma;
            this.pose = pose;
            this.sampleNs = sampleNs;
        }
    }

    /** What the worker found, all in the car frame at the time of the cycle. */
    static final class Result {
        /** The scene pose the car-frame points below were computed at. */
        double[] pose;
        double[][] corners;
        boolean fits, onKerb, clear, arrived, hasTarget;
        /** The target can no longer be placed on the ground (TargetConfidence): nothing is drawn for it. */
        boolean lost;
        List<double[]> axle = new ArrayList<>(), dirs = new ArrayList<>();
        /** Each wheel's path, as REAR_LEFT, REAR_RIGHT, FRONT_LEFT, FRONT_RIGHT in {@link #WHEELS}. */
        List<List<double[]>> wheels = new ArrayList<>();
        /** The four tyres where the car ends, each a quadrilateral, same order. */
        double[][][] parked;
        GuidePlanner.Instruction instruction;
        int moves;
        double[][] kerb;
        /** Edges held by the magnet: {edge, gap mm}, edge as in GuideTarget.heldEdges. */
        List<double[]> held = new ArrayList<>();
        List<double[]> memory = new ArrayList<>(), raised = new ArrayList<>();
    }

    /** span: the ground width and height (mm) the 2D view shows, and how far its centre sits behind the car's. */
    public GuidedParkingView(Context context, Supplier<float[]> span) {
        super(context);
        this.span = span;
        setWillNotDraw(false);
        d = getResources().getDisplayMetrics().density;
        dashes = new DashPathEffect(new float[] { 10 * d, 8 * d }, 0);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        text.setColor(Color.WHITE);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        text.setTextAlign(Paint.Align.CENTER);
        // The side cameras are where the space is picked; the top view follows the manoeuvre.
        // Driver-sized: two half-width buttons at the bottom, one stop button while guiding.
        pickLeft = button(context.getString(R.string.guide_pick_left));
        pickRight = button(context.getString(R.string.guide_pick_right));
        pickLeft.setContentDescription(context.getString(R.string.guide_pick_left_description));
        pickRight.setContentDescription(context.getString(R.string.guide_pick_right_description));
        pickLeft.setOnClickListener(v -> pickSide(true));
        pickRight.setOnClickListener(v -> pickSide(false));
        picks = new LinearLayout(context);
        for (TextView b : new TextView[] { pickLeft, pickRight }) {
            LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1);
            half.leftMargin = half.rightMargin = Math.round(4 * d);
            picks.addView(b, half);
        }
        LayoutParams picksParams = new LayoutParams(LayoutParams.MATCH_PARENT, Math.round(80 * d), Gravity.BOTTOM);
        picksParams.leftMargin = picksParams.rightMargin = picksParams.bottomMargin = Math.round(4 * d);
        addView(picks, picksParams);
        picks.setVisibility(GONE);
        stop = button(context.getString(R.string.guide_stop));
        stop.setOnClickListener(v -> setActive(false));
        LayoutParams stopParams = new LayoutParams(Math.round(240 * d), Math.round(72 * d), Gravity.TOP | Gravity.START);
        stopParams.leftMargin = stopParams.topMargin = Math.round(8 * d);
        addView(stop, stopParams);
        stop.setVisibility(GONE);
        styleButtons();
    }

    private TextView button(String label) {
        TextView b = new TextView(getContext());
        b.setText(label);
        b.setGravity(Gravity.CENTER);
        b.setTextColor(Color.WHITE);
        b.setTextSize(20);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setSingleLine(true);
        return b;
    }

    private void styleButtons() {
        style(pickLeft, false);
        style(pickRight, false);
        style(stop, false);
    }

    /** The pick buttons before a manoeuvre, the stop button during one. */
    private void showButtons() {
        picks.setVisibility(offered && !active ? VISIBLE : GONE);
        stop.setVisibility(offered && active ? VISIBLE : GONE);
    }

    private void style(TextView b, boolean selected) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(selected ? 0xF02E7D32 : 0xE01C232C);
        g.setCornerRadius(12 * d);
        g.setStroke(Math.round(d), 0x55FFFFFF);
        b.setBackground(g);
        b.setSelected(selected);
    }

    // --- inputs, any thread -------------------------------------------------------------------

    public void setSteering(SteeringSnapshot value) {
        wheel = value;
        if (aids && reverse())
            postInvalidate();
    }

    /**
     * Main thread, from the PDC reader. In R the scene also runs without the guide: it feeds the
     * reversing aids (the remembered PDC arcs); the guide's worker moves it while the guide is on.
     */
    public void setPdcSnapshot(PdcSnapshot s) {
        boolean r = reverse();
        if (!active) {
            long now = SystemClock.elapsedRealtime();
            if (r && !wasReverse)
                scene.reset();
            if (r)
                scene.move(now, VehicleSpeedReader.readSpeedKmhOrNaN(), steeringDegrees(now), true);
        }
        wasReverse = r;
        if (!active && !r)
            return;
        List<double[]> rear = ParkingScene.pdcPoints(s.spatialLevels(), s.closestCm, false),
                front = ParkingScene.pdcPoints(s.frontSpatialLevels(), s.frontClosestCm, true);
        scene.sense(rear);
        scene.sense(front);
        List<double[]> live = new ArrayList<>(rear);
        live.addAll(front);
        livePdc = live;
        livePdcMs = SystemClock.elapsedRealtime();
        if (r)
            invalidate();
    }

    private boolean wasReverse;
    private final com.drivehub.kamera.steering.SteeringModel steeringModel = new com.drivehub.kamera.steering.SteeringModel();
    private static final com.drivehub.kamera.rivela.CarFrame BODY = new com.drivehub.kamera.rivela.CarFrame(0, 0,
            GuidePlanner.CAR.lengthMm, GuidePlanner.CAR.widthMm);

    /** The calibration the 2D view is drawn with; the ground lookup is built from it off the UI thread. */
    public void setCalibration(BirdseyeCalibration value) {
        // Read again each time the view comes back: the same one keeps the ground anchors of the manoeuvre.
        if (calibration != null && calibration.sha256.equals(value.sha256))
            return;
        calibration = value;
        grid = null;
        Handler h = work;
        if (h != null)
            h.post(this::buildGrid);
    }

    /** The 2D view is shown (not 3D): the guide can be used. */
    public void setAvailable(boolean available) {
        setVisibility(available ? VISIBLE : GONE);
        android.content.SharedPreferences prefs = UiPrefs.getPrefs(getContext());
        aids = UiPrefs.isDevReversingAidsEnabled(prefs);
        invalidate();
        boolean guide = available && UiPrefs.isDevGuidedParkingEnabled(prefs);
        offered = guide;
        if (!guide)
            setActive(false);
        showButtons();
    }

    /** The view leaves the screen: cameras and planning rest, the space and the manoeuvre are kept. */
    public void pause() {
        if (!active || hidden)
            return;
        hidden = true;
        hiddenMs = SystemClock.elapsedRealtime();
        Handler h = work;
        if (h != null)
            h.removeCallbacks(cycle);
        wantFrame = false;
        DevRuntimeLog.add("Guide", "off the screen, target kept");
    }

    /** Back on the screen: the guide carries on with the same space. */
    public void resume() {
        if (!active || !hidden)
            return;
        hidden = false;
        Handler h = work;
        if (h != null) {
            // The time spent off the screen is not time the car crept unseen: only its motion counts.
            h.post(() -> confidenceMs = 0);
            h.removeCallbacks(cycle);
            h.post(cycle);
        }
        DevRuntimeLog.add("Guide", "back on the screen, target " + (target != null ? "kept" : "none"));
    }

    /** Told when the guide ends while off the screen (main thread): its steering reads can stop. */
    public Runnable onHiddenEnd;

    @Override protected void onDetachedFromWindow() {
        setActive(false);
        super.onDetachedFromWindow();
    }

    /** Told which side's camera the driver wants to pick a space on (true: left), main thread. */
    public java.util.function.Consumer<Boolean> onPickSide;

    private void pickSide(boolean left) {
        if (onPickSide != null)
            onPickSide.accept(left);
    }

    /** The calibration the ground is read with, or null before it loaded. */
    public BirdseyeCalibration calibration() {
        return calibration;
    }

    /** The space being guided to, for the picker to start from; null when none is held on that side. */
    SpotGesture heldSpot(boolean left) {
        double[] pose = active ? targetPose() : null;
        return pose == null || GuideTarget.centre(pose)[1] > 0 != left ? null : SpotGesture.held(pose, manoeuvre, left);
    }

    /**
     * A space picked elsewhere (the side cameras), in the plan frame of the car now: the guide comes
     * on with it, unlocked, so the magnet settles it and the first move locks it on the ground.
     */
    void startWithTarget(GuideTarget.Manoeuvre m, double[] planPose) {
        setActive(true);
        choose(m);
        setTarget(planPose, true);
        invalidate();
    }

    // --- GL thread ----------------------------------------------------------------------------

    /** Renderer frame tap: a few microseconds when idle, one byte per ground cell when asked. */
    public void frame(int camera, ByteBuffer uyvy) {
        GroundGrid g = grid;
        if (!wantFrame || g == null)
            return;
        long t = System.nanoTime();
        // A request dropped half way (the view left the screen) must not mix its images with the next one's.
        if (filling == null || fillingFor != requestedMs) {
            filling = GroundGrid.empty();
            fillingFor = requestedMs;
            filledMask = 0;
            sampleNs = 0;
        }
        g.sample(camera, uyvy, filling);
        filledMask |= 1 << camera;
        sampleNs += System.nanoTime() - t;
        // A camera that stopped delivering must not hold vision back for ever.
        boolean late = SystemClock.elapsedRealtime() - requestedMs > CAPTURE_TIMEOUT_MS;
        if (filledMask == 15 || late) {
            wantFrame = false;
            ready = new Capture(filling, scene.pose(), sampleNs);
            filling = null;
        }
    }

    // --- main thread: controls and touch ---------------------------------------------------------

    /** Told when the guide is switched on or off (main thread): the owner shows a higher view. */
    public java.util.function.Consumer<Boolean> onActiveChanged;

    private void setActive(boolean value) {
        if (active == value)
            return;
        active = value;
        if (onActiveChanged != null)
            onActiveChanged.accept(value);
        showButtons();
        if (value)
            start();
        else
            stop();
        if (!value && hidden) {
            hidden = false;
            if (onHiddenEnd != null)
                onHiddenEnd.run();
        }
        invalidate();
    }

    private void choose(GuideTarget.Manoeuvre m) {
        manoeuvre = m;
        target = null;
        locked = false;
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!active)
            return false;
        double[] car = toCar(e.getX(), e.getY());
        if (car == null)
            return true;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downCar = moveCar = car;
                dragging = target != null && insideTarget(car);
                break;
            case MotionEvent.ACTION_MOVE:
                if (downCar == null)
                    break;
                if (dragging) {
                    double[] pose = targetPose();
                    if (pose != null) {
                        double[] a = GuidePlanner.toPlan(moveCar[0], moveCar[1]), b = GuidePlanner.toPlan(car[0], car[1]);
                        setTarget(new double[] { pose[0] + b[0] - a[0], pose[1] + b[1] - a[1], pose[2] });
                    }
                }
                moveCar = car;
                invalidate();
                break;
            case MotionEvent.ACTION_UP:
                if (downCar != null && !dragging) {
                    double[] a = GuidePlanner.toPlan(downCar[0], downCar[1]), b = GuidePlanner.toPlan(car[0], car[1]);
                    setTarget(Math.hypot(b[0] - a[0], b[1] - a[1]) < TAP_MM ? GuideTarget.fromTap(manoeuvre, b[0], b[1])
                            : GuideTarget.fromStroke(a[0], a[1], b[0], b[1]));
                }
                downCar = moveCar = null;
                dragging = false;
                invalidate();
                break;
            case MotionEvent.ACTION_CANCEL:
                downCar = moveCar = null;
                dragging = false;
                break;
            default:
        }
        return true;
    }

    /** A new driver target (plan frame of the car now): unlocked, so the magnet works on it again. */
    /** The target was drawn on a side camera: the magnet keeps it near that place. */
    private volatile boolean picked;

    private void setTarget(double[] planPose) {
        setTarget(planPose, false);
    }

    private void setTarget(double[] planPose, boolean onCamera) {
        picked = onCamera;
        lastSnapped = null;
        target = startPoints(planPose);
        targetSetPose = scene.pose();
        locked = false;
    }

    /** Moved off where the target was placed: the speed reads 0 when creeping, the cameras do not. */
    private boolean movedSinceTarget() {
        double[] a = targetSetPose, b = scene.pose();
        return a != null && (Math.hypot(b[0] - a[0], b[1] - a[1]) > LOCK_MOVE_MM || Math.abs(b[2] - a[2]) > Math.toRadians(2));
    }

    static final double LOCK_MOVE_MM = 100;

    private double[][] startPoints(double[] planPose) {
        double[] a = GuidePlanner.toCar(planPose[0], planPose[1]);
        double[] b = GuidePlanner.toCar(planPose[0] + 1000 * Math.cos(planPose[2]), planPose[1] + 1000 * Math.sin(planPose[2]));
        return new double[][] { scene.carToStart(a), scene.carToStart(b) };
    }

    /** The driver's target in the plan frame of the car now, or null. */
    private double[] targetPose() {
        double[][] t = target;
        if (t == null)
            return null;
        double[] a = scene.startToCar(t[0]), b = scene.startToCar(t[1]);
        double[] pa = GuidePlanner.toPlan(a[0], a[1]), pb = GuidePlanner.toPlan(b[0], b[1]);
        return new double[] { pa[0], pa[1], Math.atan2(pb[1] - pa[1], pb[0] - pa[0]) };
    }

    private boolean insideTarget(double[] car) {
        Result r = result;
        if (r == null || r.corners == null)
            return false;
        // Point in the (convex) target box, car frame.
        boolean pos = false, neg = false;
        for (int i = 0; i < 4; i++) {
            double[] p = r.corners[i], q = r.corners[(i + 1) % 4];
            double cross = (q[0] - p[0]) * (car[1] - p[1]) - (q[1] - p[1]) * (car[0] - p[0]);
            pos |= cross > 0;
            neg |= cross < 0;
        }
        return !(pos && neg);
    }

    // --- worker thread --------------------------------------------------------------------------

    private void start() {
        scene.reset();
        target = null;
        locked = false;
        result = null;
        thread = new HandlerThread("GuidedParking", Process.THREAD_PRIORITY_LOWEST);
        thread.start();
        work = new Handler(thread.getLooper());
        long now = SystemClock.elapsedRealtime();
        work.post(() -> {
            nextVisionMs = now;
            cpu = null;
            cpuPercent = Double.NaN;
            nextCpuMs = 0;
            nextLogMs = now + LOG_MS;
            kerbStart = null;
            raisedStart = new ArrayList<>();
            voPose = null;
            voHits = voMisses = anchorHits = pdcHits = 0;
            if (vo != null)
                vo.reset();
            lastCorrectionMm = Double.NaN;
            trace.open(ManoeuvreRecorder.directory(getContext()), now);
            buildGrid();
        });
        work.post(cycle);
        guideGear = 0;
        backwards = false;
        post(motion);
        DevRuntimeLog.add("Guide", "on");
    }

    /**
     * Dead reckoning on the main thread: the worker spaces its cycles to spare the head unit
     * (2 s apart on the car, 2026-12-10), and the odometry drops steps longer than 500 ms, so
     * moving the scene from there left the pose, and the target with it, glued to the car.
     */
    private final Runnable motion = new Runnable() {
        @Override public void run() {
            if (!active)
                return;
            long now = SystemClock.elapsedRealtime();
            float speed = VehicleSpeedReader.readSpeedKmhOrNaN();
            // The manoeuvre is over: the target, path and remembered obstacles leave the top view.
            int gear = com.drivehub.kamera.signal.SignalService.guidanceGear().gear;
            boolean over = finished(guideGear, gear, speed) || hidden && now - hiddenMs > HIDDEN_MAX_MS;
            if (gear != 0)
                guideGear = gear;
            if (over) {
                DevRuntimeLog.add("Guide", "off: manoeuvre finished, gear=" + gear);
                setActive(false);
                return;
            }
            backwards = backwards(backwards, gear, reverse());
            scene.move(now, speed, steeringDegrees(now), backwards);
            invalidate();
            postDelayed(this, MOTION_MS);
        }
    };
    private static final long MOTION_MS = 100;
    /** Above this in D the car is driving off, not making a reprise move. */
    static final float DRIVE_OFF_KMH = 15;

    /** The last gear read while the guide is on, 0 before any: the guide may start in P. */
    private int guideGear;

    /**
     * A shift into P ends a manoeuvre, and so does driving off in D. Already in P is not an end:
     * the guide may be switched on there. An unread gear (0) or speed (NaN) ends nothing.
     */
    static boolean finished(int lastGear, int gear, float speedKmh) {
        return gear == 1 && lastGear > 1 || gear == 4 && speedKmh > DRIVE_OFF_KMH;
    }

    /** Which way the car moves: in N, or with no gear read, the way of the last gear driven in. */
    static boolean backwards(boolean last, int gear, boolean reverse) {
        return reverse || last && gear != 4;
    }

    private void stop() {
        removeCallbacks(motion);
        wantFrame = false;
        ready = null;
        HandlerThread t = thread;
        Handler h = work;
        thread = null;
        work = null;
        if (h != null)
            h.post(trace::close);
        if (t != null)
            t.quitSafely();
        target = null;
        result = null;
        DevRuntimeLog.add("Guide", "off");
    }

    private void buildGrid() {
        BirdseyeCalibration c = calibration;
        if (c == null || grid != null)
            return;
        long t = SystemClock.elapsedRealtime();
        GroundGrid g = new GroundGrid((camera, x, y) -> {
            BirdseyeCalibration.Projection p = c.project(camera, c.centerX + x, c.centerY + y);
            return new double[] { p.u, p.v, p.weight };
        });
        if (calibration == c) {
            grid = g;
            DevRuntimeLog.add("Guide", "ground lookup " + (SystemClock.elapsedRealtime() - t) + " ms");
        }
    }

    private final Runnable cycle = this::cycle;

    private void cycle() {
        Handler h = work;
        if (h == null || hidden)
            return;
        long cpu0 = Debug.threadCpuTimeNanos();
        long now = SystemClock.elapsedRealtime();
        float speed = VehicleSpeedReader.readSpeedKmhOrNaN();
        double[] driver = targetPose();
        // Moving with a target: it locks on the ground where the magnet put it.
        double[][] snapped = lastSnapped;
        if (!locked && driver != null && (speed >= 1 || movedSinceTarget()) && snapped != null) {
            target = snapped;
            locked = true;
            anchored = lastOnKerb;
            driver = targetPose();
        }
        if (!locked)
            pdcGaps = null;
        long seen0 = voHits + anchorHits, anchors0 = anchorHits;
        vision(now, driver);
        // After the camera correction: everything below is in the car frame of this pose.
        double[] pose = scene.pose();
        driver = targetPose();
        if (voHits + anchorHits > seen0)
            lastSeenMs = now;
        if (locked) {
            confidence.move(pose, speed, now - lastSeenMs <= SEEN_MS, confidenceMs == 0 ? 0 : now - confidenceMs);
            if (anchorHits > anchors0)
                confidence.fix(TargetConfidence.ANCHOR_MM);
        } else {
            confidence.reset();
        }
        confidenceMs = now;
        trace.row(now, reverse(), speed, steeringDegrees(now), locked, pose, driver, voHits, voMisses,
                lastCorrectionMm, kerbStart != null);
        lastCorrectionMm = Double.NaN;
        List<double[]> obstacles = scene.remembered();
        List<double[]> raisedNow = new ArrayList<>();
        for (double[] p : raisedStart)
            raisedNow.add(scene.startToCar(p));
        obstacles.addAll(raisedNow);
        Result r = new Result();
        r.pose = pose;
        r.memory = scene.remembered();
        r.raised = raisedNow;
        GuideTarget.Line kerb = null;
        if (kerbStart != null) {
            double[] a = scene.startToCar(kerbStart[0]), b = scene.startToCar(kerbStart[1]);
            r.kerb = new double[][] { a, b };
            double[] pa = GuidePlanner.toPlan(a[0], a[1]), pb = GuidePlanner.toPlan(b[0], b[1]);
            kerb = new GuideTarget.Line(pa[0], pa[1], pb[0] - pa[0], pb[1] - pa[1]);
        }
        if (driver != null) {
            List<double[]> planObstacles = new ArrayList<>(obstacles.size());
            for (double[] p : obstacles)
                planObstacles.add(GuidePlanner.toPlan(p[0], p[1]));
            double[] goal = driver;
            if (!locked) {
                GuideTarget.Snapped s = GuideTarget.snap(manoeuvre, driver, kerb, planObstacles,
                        picked ? GuideTarget.PICKED_SNAP_MM : Double.POSITIVE_INFINITY);
                goal = s.pose;
                r.fits = s.fits;
                r.onKerb = s.onKerb;
                lastOnKerb = s.onKerb;
            } else {
                r.fits = true;
                double[] held = anchored ? GuideTarget.reanchor(manoeuvre, driver, kerb) : null;
                if (held != null) {
                    goal = held;
                    confidence.fix(TargetConfidence.LINE_MM);
                }
                r.onKerb = held != null;
                // The sensors' gap to the obstacle at the target's end, taken once at the lock.
                List<double[]> memory = new ArrayList<>();
                for (double[] p : scene.remembered())
                    memory.add(GuidePlanner.toPlan(p[0], p[1]));
                if (pdcGaps == null)
                    pdcGaps = GuideTarget.endGaps(goal, memory);
                List<double[]> live = new ArrayList<>();
                if (now - livePdcMs <= LIVE_PDC_MS)
                    for (double[] p : livePdc)
                        live.add(GuidePlanner.toPlan(p[0], p[1]));
                double[] sensed = GuideTarget.holdGaps(goal, pdcGaps, live);
                if (sensed != null) {
                    goal = sensed;
                    pdcHits++;
                    confidence.fix(TargetConfidence.SENSORS_MM);
                }
                if ((held != null || sensed != null) && locked)
                    target = startPoints(goal);
            }
            lastSnapped = startPoints(goal);
            long t = System.nanoTime();
            GuidePlanner.Plan plan = GuidePlanner.plan(goal[0], goal[1], goal[2], obstacles);
            planMs = (System.nanoTime() - t) / 1e6;
            r.hasTarget = true;
            r.lost = locked && confidence.lost();
            r.held = GuideTarget.heldEdges(goal, kerb, planObstacles);
            r.corners = new double[4][];
            double[][] corners = GuideTarget.corners(goal);
            for (int i = 0; i < 4; i++)
                r.corners[i] = GuidePlanner.toCar(corners[i][0], corners[i][1]);
            r.clear = plan.clear;
            r.arrived = plan.arrived;
            r.instruction = plan.instruction();
            r.moves = plan.path == null ? 0 : plan.path.cusps() + 1;
            for (int w = 0; w < WHEELS.length; w++)
                r.wheels.add(new ArrayList<>());
            for (double[] p : plan.poses) {
                r.axle.add(GuidePlanner.toCar(p[0], p[1]));
                r.dirs.add(new double[] { p[3] });
                for (int w = 0; w < WHEELS.length; w++)
                    r.wheels.get(w).add(wheelPoint(p, WHEELS[w][0], WHEELS[w][1]));
            }
            r.parked = new double[WHEELS.length][][];
            for (int w = 0; w < WHEELS.length; w++) {
                double a = WHEELS[w][0], b = WHEELS[w][1];
                r.parked[w] = new double[][] { wheelPoint(goal, a - TYRE_HALF_LENGTH_MM, b - TYRE_HALF_WIDTH_MM),
                        wheelPoint(goal, a + TYRE_HALF_LENGTH_MM, b - TYRE_HALF_WIDTH_MM),
                        wheelPoint(goal, a + TYRE_HALF_LENGTH_MM, b + TYRE_HALF_WIDTH_MM),
                        wheelPoint(goal, a - TYRE_HALF_LENGTH_MM, b + TYRE_HALF_WIDTH_MM) };
            }
        }
        result = r;
        postInvalidate();
        long spent = Debug.threadCpuTimeNanos() - cpu0;
        cycleNs += spent;
        cycles++;
        if (now >= nextLogMs) {
            DevRuntimeLog.add("Guide", String.format(Locale.US,
                    "cpu %.1f%% of a core (worker %.1f ms/cycle), vision every %d ms, stereo %s, cycles %d/%d, "
                            + "plan %.1f ms, kerb %s, raised %d, memory %d, load %.2f, cpu %.0f%%, pose %.0f,%.0f, camera odometry %d/%d, anchor %d (%d grids), sensors %d, target ±%.0f mm%s",
                    budget.share() * 100, cycleNs / 1e6 / Math.max(1, cycles), budget.periodMs(),
                    budget.stereoAllowed() ? "on" : "off", visionCycles, cycles, planMs, kerbStart != null ? "yes" : "no",
                    raisedNow.size(), r.memory.size(), GuideBudget.loadAverage(), cpuPercent, pose[0], pose[1], voHits,
                    voHits + voMisses, anchorHits, vo == null ? 0 : vo.anchorCount(), pdcHits, confidence.mm(),
                    r.lost ? " (lost)" : ""));
            nextLogMs = now + LOG_MS;
            cycleNs = 0;
            cycles = 0;
            visionCycles = 0;
        }
        // A dear cycle (many reprises, a slow core) spaces the next one: the head unit comes first.
        // A resume may have posted one meanwhile: never two chains.
        h.removeCallbacks(cycle);
        if (hidden)
            return;
        h.postDelayed(cycle, Math.max(PLAN_MS, Math.min(MAX_PLAN_MS, (long) (spent / 1e6 / MAX_WORKER_SHARE))));
    }

    /** The target the magnet produced last cycle, start frame as {@link #target} (worker thread). */
    private volatile double[][] lastSnapped;

    private void vision(long now, double[] driver) {
        GroundGrid g = grid;
        if (g == null)
            return;
        if (raisedGrid != g) {
            raisedGrid = g;
            raised = new RaisedObstacleFinder(g);
            vo = new VisualOdometry(g);
            voPose = null;
        }
        Capture c = ready;
        if (c != null) {
            ready = null;
            long cpu0 = Debug.threadCpuTimeNanos();
            c = track(c, now);
            if (driver != null && (!locked || anchored))
                findKerb(g, c, driver);
            if (budget.stereoAllowed()) {
                double[] start = c.pose;
                raised.add(c.luma, start);
                raisedStart = new ArrayList<>();
                double ch = Math.cos(start[2]), sh = Math.sin(start[2]);
                for (double[] p : raised.obstacles(start))
                    raisedStart.add(new double[] { start[0] + p[0] * ch - p[1] * sh, start[1] + p[0] * sh + p[1] * ch });
            }
            budget.spent(Debug.threadCpuTimeNanos() - cpu0 + c.sampleNs);
            visionCycles++;
        }
        if (now >= nextVisionMs && !wantFrame && headUnitFree(now)) {
            requestedMs = now;
            wantFrame = true;
            nextVisionMs = now + budget.periodMs();
        }
    }

    /** Whether the head unit has room for camera work now. */
    private boolean headUnitFree(long now) {
        double load = GuideBudget.loadAverage();
        if (Double.isNaN(load) && now >= nextCpuMs) {
            if (cpu == null)
                cpu = new com.drivehub.kamera.dev.SystemPerformanceSampler(getContext());
            cpuPercent = cpu.cpuPercent();
            nextCpuMs = now + CPU_MS;
        }
        return GuideBudget.visionAllowed(load, cpuPercent);
    }

    /**
     * Camera odometry on a new grid: when the images tell how far the car moved since the last
     * grid, the scene is corrected to it and the grid carries the corrected pose; otherwise the
     * odometry's pose stands.
     */
    private Capture track(Capture c, long now) {
        Capture out = step(c, now);
        // A locked target: the ground seen at the lock holds the pose, and the target with it.
        if (!locked) {
            vo.dropAnchor();
            return out;
        }
        double[] pose = out.pose, fixed = vo.fromAnchor(out.luma, out.pose);
        if (fixed != null) {
            // Odometry (speed, steering, grid to grid) and the anchor's fit, weighted by how clear the fit is.
            pose = VisualOdometry.blend(out.pose, fixed, fixed[3]);
            double[] before = scene.pose();
            scene.correct(out.pose, pose);
            double[] after = scene.pose();
            double moved = Math.hypot(after[0] - before[0], after[1] - before[1]);
            lastCorrectionMm = Double.isNaN(lastCorrectionMm) ? moved : lastCorrectionMm + moved;
            voPose = pose;
            anchorHits++;
        }
        vo.anchor(out.luma, pose, targetBox());
        return pose == out.pose ? out : new Capture(out.luma, pose, out.sampleNs);
    }

    /** The target's box in the car frame now, or null (worker). */
    private double[][] targetBox() {
        double[] t = targetPose();
        if (t == null)
            return null;
        double[][] corners = GuideTarget.corners(t);
        for (int i = 0; i < 4; i++)
            corners[i] = GuidePlanner.toCar(corners[i][0], corners[i][1]);
        return corners;
    }

    /** Grid to grid: the motion since the previous grid. */
    private Capture step(Capture c, long now) {
        double[] last = voPose;
        double[] prior = last == null ? new double[] { 0, 0, 0 } : VisualOdometry.between(last, c.pose);
        double[] m = vo.measure(c.luma, prior, last == null ? 0 : now - voMs);
        voMs = now;
        if (m == null || last == null) {
            if (last != null)
                voMisses++;
            voPose = c.pose;
            return c;
        }
        double[] measured = VisualOdometry.compose(last, m);
        double[] before = scene.pose();
        scene.correct(c.pose, measured);
        double[] after = scene.pose();
        lastCorrectionMm = Math.hypot(after[0] - before[0], after[1] - before[1]);
        voPose = measured;
        voHits++;
        return new Capture(c.luma, measured, c.sampleNs);
    }

    /** Looks for the kerb or line next to the target, along the edge the manoeuvre expects. */
    private void findKerb(GroundGrid g, Capture c, double[] driver) {
        // Capture pose and the car pose now differ by at most a cycle; the search window absorbs it.
        double[] centre = GuideTarget.centre(driver);
        double[] carCentre = GuidePlanner.toCar(centre[0], centre[1]);
        // Car frame angle of the target's forward direction (plan (cos h, sin h) is car (-sin h, -cos h)).
        double forward = Math.toDegrees(Math.atan2(-Math.cos(driver[2]), -Math.sin(driver[2])));
        double direction = manoeuvre == GuideTarget.Manoeuvre.PARALLEL ? forward : forward + 90;
        double dev = manoeuvre == GuideTarget.Manoeuvre.ANGLED ? 35 : GuideTarget.SNAP_DEG;
        KerbFinder.Edge e = KerbFinder.find(g, c.luma, carCentre[0], carCentre[1], 2500, direction, dev);
        if (e == null) {
            kerbStart = null;
            return;
        }
        double half = Math.min(e.supportMm, 4000) / 2;
        kerbStart = new double[][] { scene.carToStart(new double[] { e.x - e.dx * half, e.y - e.dy * half }),
                scene.carToStart(new double[] { e.x + e.dx * half, e.y + e.dy * half }) };
    }

    private float steeringDegrees(long now) {
        SteeringSnapshot w = wheel;
        return w.fresh(now) ? w.rawDegrees : Float.NaN;
    }

    /** R engaged; the 2D renderer reads it too, so its view and these overlays agree. */
    public static boolean reverse() {
        com.drivehub.kamera.steering.GearSnapshot g = com.drivehub.kamera.signal.SignalService.guidanceGear();
        return g.gear == 2 || g.gear == 0 && com.drivehub.kamera.signal.SignalService.isReverseActive();
    }

    // --- drawing --------------------------------------------------------------------------------

    private float px(double x, float[] s) {
        return (float) ((0.5 + x / s[0]) * getWidth());
    }

    private float py(double y, float[] s) {
        return (float) ((0.5 + (y - s[2]) / s[1]) * getHeight());
    }

    private double[] toCar(float x, float y) {
        float[] s = span.get();
        if (s == null || getWidth() == 0 || getHeight() == 0)
            return null;
        return new double[] { (x / getWidth() - 0.5) * s[0], (y / getHeight() - 0.5) * s[1] + s[2] };
    }

    @Override protected void onDraw(Canvas canvas) {
        float[] s = span.get();
        if (s == null)
            return;
        // In R, with or without the guide, when the Dev switch asks for it: where the wheels take the car.
        if (aids && reverse())
            drawReverseAids(canvas, s, !active);
        if (!active)
            return;
        Result r = result;
        if (r != null) {
            canvas.save();
            followGround(canvas, r, s);
            // Remembered, not live: hollow rings, so they do not read as what the cameras show now.
            line.setPathEffect(null);
            line.setColor(0xFFB0B8C2);
            line.setStrokeWidth(1.5f * d);
            for (double[] p : r.memory)
                canvas.drawCircle(px(p[0], s), py(p[1], s), 3.5f * d, line);
            fill.setColor(0xFFE040FB);
            for (double[] p : r.raised)
                canvas.drawCircle(px(p[0], s), py(p[1], s), 4 * d, fill);
            if (r.kerb != null) {
                line.setPathEffect(null);
                line.setColor(0xFFFFD54F);
                line.setStrokeWidth(4 * d);
                canvas.drawLine(px(r.kerb[0][0], s), py(r.kerb[0][1], s), px(r.kerb[1][0], s), py(r.kerb[1][1], s), line);
            }
            if (r.hasTarget && !r.lost)
                drawTarget(canvas, r, s);
            canvas.restore();
            if (r.hasTarget && !r.lost)
                drawAway(canvas, r, s);
        }
        if (downCar != null && moveCar != null && !dragging) {
            line.setPathEffect(null);
            line.setColor(Color.WHITE);
            line.setStrokeWidth(3 * d);
            canvas.drawLine(px(downCar[0], s), py(downCar[1], s), px(moveCar[0], s), py(moveCar[1], s), line);
            canvas.drawCircle(px(moveCar[0], s), py(moveCar[1], s), 6 * d, line);
        }
        drawInstruction(canvas, r);
    }

    private final Matrix sinceCycle = new Matrix();
    private final float[] away = new float[2];

    /**
     * The target out of the view (the car drove past it): an arrow on the view's edge toward it and
     * how far its middle is, so the driver knows it is still held where it was placed.
     */
    private void drawAway(Canvas canvas, Result r, float[] s) {
        double x = 0, y = 0;
        for (double[] c : r.corners) {
            x += c[0] / 4;
            y += c[1] / 4;
        }
        away[0] = px(x, s);
        away[1] = py(y, s);
        sinceCycle.mapPoints(away);
        float w = getWidth(), h = getHeight(), m = 28 * d, bottom = h - 100 * d; // above the instruction box
        if (away[0] >= 0 && away[0] <= w && away[1] >= 0 && away[1] <= h)
            return;
        double[] car = toCar(away[0], away[1]);
        float cx = w / 2, cy = (m + bottom) / 2, dx = away[0] - cx, dy = away[1] - cy;
        // Along the ray from the middle of the free area to the target, stopped at its margin.
        float k = Math.min(Math.abs((w / 2 - m) / (dx == 0 ? 1e-3f : dx)), Math.abs((bottom - cy) / (dy == 0 ? 1e-3f : dy)));
        float ex = cx + dx * k, ey = cy + dy * k, n = (float) Math.hypot(dx, dy), ux = dx / n, uy = dy / n;
        Path arrow = new Path();
        arrow.moveTo(ex + ux * 18 * d, ey + uy * 18 * d);
        arrow.lineTo(ex - uy * 12 * d, ey + ux * 12 * d);
        arrow.lineTo(ex + uy * 12 * d, ey - ux * 12 * d);
        arrow.close();
        fill.setColor(SPACE_COLOUR);
        canvas.drawPath(arrow, fill);
        if (car == null)
            return;
        String label = getContext().getString(R.string.guide_target_away,
                String.format(Locale.getDefault(), "%.1f", Math.hypot(car[0], car[1]) / 1000));
        text.setTextSize(14 * d);
        float tw = text.measureText(label) / 2 + 8 * d;
        float lx = Math.max(tw + 4 * d, Math.min(w - tw - 4 * d, ex - ux * 40 * d)), ly = Math.max(24 * d,
                Math.min(bottom, ey - uy * 40 * d));
        fill.setColor(0xE010151C);
        canvas.drawRoundRect(lx - tw, ly - 16 * d, lx + tw, ly + 8 * d, 8 * d, 8 * d, fill);
        canvas.drawText(label, lx, ly, text);
    }

    /**
     * The worker's points are in the car frame of its last cycle, up to 2 s old: the canvas moves
     * them by the car's motion since, so what lies on the ground stays there between cycles.
     */
    private void followGround(Canvas canvas, Result r, float[] s) {
        // The last cycle's car frame seen from the car now: p_now = (m0, m1) + rot(m2) p_then.
        double[] m = VisualOdometry.between(scene.pose(), r.pose);
        float w = getWidth(), h = getHeight();
        sinceCycle.setTranslate(-w / 2, -h / 2); // pixels to car mm, as toCar
        sinceCycle.postScale(s[0] / w, s[1] / h);
        sinceCycle.postTranslate(0, s[2]);
        sinceCycle.postRotate((float) Math.toDegrees(m[2]));
        sinceCycle.postTranslate((float) m[0], (float) m[1]);
        sinceCycle.postTranslate(0, -s[2]); // back to pixels, as px/py
        sinceCycle.postScale(w / s[0], h / s[1]);
        sinceCycle.postTranslate(w / 2, h / 2);
        canvas.concat(sinceCycle);
    }

    /**
     * The corridor the rear corners sweep in reverse at the current wheel angle (white, not the wheel
     * guides' green, so the two sets of lines stay apart; red once it
     * meets a remembered obstacle, with a stop bar and the distance left), a mark every metre, and
     * the outer front corner's swing. memory: also draw the remembered PDC points (the guide draws
     * its own when it is on).
     */
    private void drawReverseAids(Canvas canvas, float[] s, boolean memory) {
        List<double[]> obstacles = scene.remembered();
        // With the guide on, what the cameras found standing counts too.
        Result found = result;
        if (active && found != null)
            obstacles.addAll(found.raised);
        if (memory) {
            fill.setColor(0xFFB0B8C2);
            for (double[] p : obstacles)
                canvas.drawCircle(px(p[0], s), py(p[1], s), 3 * d, fill);
        }
        com.drivehub.kamera.steering.SteeringModel.Solution pose =
                steeringModel.solve(steeringDegrees(SystemClock.elapsedRealtime()));
        if (!pose.valid)
            return;
        double k = pose.curvaturePerMm, travel = ReverseCompanionOverlay.CompanionView.PATH_MM;
        double rear = BODY.rear(), half = GuidePlanner.CAR.widthMm / 2, axle = GuidePlanner.CAR.rearAxleY(0);
        int n = 24;
        double[] l = ReverseCompanionOverlay.CompanionView.reverseSweep(k, -half, rear, axle, travel, n);
        double[] rt = ReverseCompanionOverlay.CompanionView.reverseSweep(k, half, rear, axle, travel, n);
        double[] touch = ParkingScene.contact(k, obstacles, travel);
        boolean hit = touch != null, nose = hit && touch[3] == 1;
        double contact = hit ? touch[0] : Double.NaN;
        int colour = hit ? 0xFFFF3B30 : Color.WHITE;
        Path corridor = new Path();
        corridor.moveTo(px(l[0], s), py(l[1], s));
        for (int i = 1; i <= n; i++)
            corridor.lineTo(px(l[2 * i], s), py(l[2 * i + 1], s));
        for (int i = n; i >= 0; i--)
            corridor.lineTo(px(rt[2 * i], s), py(rt[2 * i + 1], s));
        corridor.close();
        fill.setColor(colour & 0x33FFFFFF);
        canvas.drawPath(corridor, fill);
        line.setPathEffect(null);
        line.setColor(colour);
        line.setStrokeWidth(3 * d);
        for (double[] side : new double[][] { l, rt })
            for (int i = 1; i <= n; i++)
                canvas.drawLine(px(side[2 * i - 2], s), py(side[2 * i - 1], s), px(side[2 * i], s), py(side[2 * i + 1], s), line);
        line.setColor(0x99FFFFFF);
        line.setStrokeWidth(1.5f * d);
        for (int m = 1; m * 1000 <= travel; m++) {
            int i = (int) Math.round(n * m * 1000 / travel);
            canvas.drawLine(px(l[2 * i], s), py(l[2 * i + 1], s), px(rt[2 * i], s), py(rt[2 * i + 1], s), line);
        }
        if (k != 0) {
            // The nose swings to the side opposite the turn: its outer front corner's trace, red
            // when that is what meets the obstacle first.
            double[] swing = ReverseCompanionOverlay.CompanionView.reverseSweep(k, k > 0 ? -half : half, BODY.front(), axle, travel, n);
            line.setColor(nose ? 0xFFFF3B30 : 0xFFFF9F0A);
            line.setStrokeWidth((nose ? 4 : 2.5f) * d);
            for (int i = 1; i <= n; i++)
                canvas.drawLine(px(swing[2 * i - 2], s), py(swing[2 * i - 1], s), px(swing[2 * i], s), py(swing[2 * i + 1], s), line);
        }
        if (nose) {
            // The obstacle the front meets, ringed, and the distance the car can still reverse.
            line.setColor(0xFFFF3B30);
            line.setStrokeWidth(3 * d);
            canvas.drawCircle(px(touch[1], s), py(touch[2], s), 9 * d, line);
            text.setTextSize(18 * d);
            text.setColor(0xFFFF3B30);
            canvas.drawText(getContext().getString(R.string.guide_nose_contact,
                    String.format(Locale.getDefault(), "%.1f", contact / 1000)), px(touch[1], s), py(touch[2], s) - 14 * d, text);
            text.setColor(Color.WHITE);
        } else if (hit) {
            double[] a = ReverseCompanionOverlay.CompanionView.reverseSweep(k, -half, rear, axle, contact, 1);
            double[] b = ReverseCompanionOverlay.CompanionView.reverseSweep(k, half, rear, axle, contact, 1);
            line.setColor(0xFFFF3B30);
            line.setStrokeWidth(5 * d);
            canvas.drawLine(px(a[2], s), py(a[3], s), px(b[2], s), py(b[3], s), line);
            text.setTextSize(18 * d);
            text.setColor(0xFFFF3B30);
            canvas.drawText(String.format(Locale.ROOT, "%.1f m", contact / 1000), px((a[2] + b[2]) / 2, s),
                    py((a[3] + b[3]) / 2, s) + 22 * d, text);
            text.setColor(Color.WHITE);
        }
    }

    private void drawTarget(Canvas canvas, Result r, float[] s) {
        int colour = r.arrived ? 0xFF66BB6A : r.fits ? SPACE_COLOUR : 0xFFFF9800;
        Path box = new Path();
        for (int i = 0; i < 4; i++) {
            float x = px(r.corners[i][0], s), y = py(r.corners[i][1], s);
            if (i == 0)
                box.moveTo(x, y);
            else
                box.lineTo(x, y);
        }
        box.close();
        // Faint: the target is where to end, the snake is what to do; a bold box read as the path.
        fill.setColor(colour & 0x30FFFFFF);
        canvas.drawPath(box, fill);
        line.setPathEffect(locked ? null : dashes);
        line.setColor(colour);
        line.setStrokeWidth(2 * d);
        canvas.drawPath(box, line);
        // The rear edge: where the driver put the rear.
        line.setPathEffect(null);
        line.setStrokeWidth(4 * d);
        canvas.drawLine(px(r.corners[0][0], s), py(r.corners[0][1], s), px(r.corners[1][0], s), py(r.corners[1][1], s), line);
        drawHeld(canvas, r, s);
        if (r.axle.size() < 2)
            return;
        // The snake: each tyre's path, solid in R, dashed in D; rear tyres bold, front ones thin.
        // Only the move the instruction asks for: the next ones are planned again at the cusp, and
        // drawn all at once their four traces cross each other over the whole view.
        int snake = r.clear ? PATH_COLOUR : BLOCKED_COLOUR;
        boolean ahead = r.instruction != null && r.instruction.gear > 0;
        // A dark edge under each trace: the green reads on light ground, and as nothing else on the view.
        for (boolean casing : new boolean[] { true, false })
            for (int w = 0; w < r.wheels.size(); w++) {
                boolean rearWheel = w < 2;
                Path trace = new Path();
                List<double[]> points = leg(r, w);
                for (int i = 0; i < points.size(); i++) {
                    float x = px(points.get(i)[0], s), y = py(points.get(i)[1], s);
                    if (i == 0)
                        trace.moveTo(x, y);
                    else
                        trace.lineTo(x, y);
                }
                line.setPathEffect(ahead && !casing ? dashes : null);
                line.setColor(casing ? CASING_COLOUR : rearWheel ? snake : snake & 0xB0FFFFFF);
                line.setStrokeWidth(((rearWheel ? 4.5f : 2.5f) + (casing ? 3 : 0)) * d);
                canvas.drawPath(trace, line);
            }
        line.setPathEffect(null);
        // Where each tyre ends: what the snake is aiming at, inside the box.
        if (r.parked != null) {
            fill.setColor(0x80FFFFFF);
            for (double[][] tyre : r.parked) {
                Path t = new Path();
                for (int i = 0; i < tyre.length; i++) {
                    if (i == 0)
                        t.moveTo(px(tyre[i][0], s), py(tyre[i][1], s));
                    else
                        t.lineTo(px(tyre[i][0], s), py(tyre[i][1], s));
                }
                t.close();
                canvas.drawPath(t, fill);
            }
        }
    }

    /** One wheel's trace over the move under way, car frame of the cycle. */
    private static List<double[]> leg(Result r, int wheel) {
        int end = r.instruction == null ? r.dirs.size() - 1 : legEnd(r.dirs, r.instruction.gear);
        List<double[]> trace = r.wheels.get(wheel);
        return trace.subList(0, Math.min(end + 1, trace.size()));
    }

    private List<PdcBars.Bar> ground = new ArrayList<>();
    private Result groundResult;
    private double[] groundKey;

    /**
     * The space and the path of the move under way, as ground lines for the front and rear cameras
     * (main thread). centre: the car's body centre in the cameras' ground frame. The same list comes
     * back until the plan or the car moves.
     */
    List<PdcBars.Bar> groundLines(double centreX, double centreY) {
        Result r = active ? result : null;
        double[] pose = scene.pose(), key = { pose[0], pose[1], pose[2], centreX, centreY };
        if (r != groundResult || !Arrays.equals(key, groundKey)) {
            groundResult = r;
            groundKey = key;
            ground = r == null ? new ArrayList<>() : groundLines(r, VisualOdometry.between(pose, r.pose), centreX, centreY);
        }
        return ground;
    }

    static final float SPACE_LINE_MM = 110, PATH_LINE_MM = 90, PATH_CASING_MM = 150;

    /** moved: the cycle's car frame seen from the car now, as in {@link #followGround}. */
    static List<PdcBars.Bar> groundLines(Result r, double[] moved, double centreX, double centreY) {
        List<PdcBars.Bar> out = new ArrayList<>();
        if (!r.hasTarget || r.lost)
            return out;
        List<double[]> box = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            double[] a = r.corners[i], b = r.corners[(i + 1) % 4];
            for (int k = i == 0 ? 0 : 1; k <= BOX_SAMPLES; k++)
                box.add(new double[] { a[0] + (b[0] - a[0]) * k / BOX_SAMPLES, a[1] + (b[1] - a[1]) * k / BOX_SAMPLES });
        }
        addGround(out, box, moved, centreX, centreY, r.fits ? SPACE_COLOUR : 0xFFFF9800, SPACE_LINE_MM);
        if (r.axle.size() < 2 || r.instruction == null)
            return out;
        // The two tyres that lead the move, rear ones in R, front ones in D: a pair of rails to follow.
        int first = r.instruction.gear < 0 ? 0 : 2;
        for (int w = first; w < first + 2; w++)
            addGround(out, leg(r, w), moved, centreX, centreY, CASING_COLOUR, PATH_CASING_MM);
        for (int w = first; w < first + 2; w++)
            addGround(out, leg(r, w), moved, centreX, centreY, r.clear ? PATH_COLOUR : BLOCKED_COLOUR, PATH_LINE_MM);
        return out;
    }

    private static final int BOX_SAMPLES = 20;
    /** Lines start this far from the bumpers, as the cameras' steering lines do. */
    private static final double BUMPER_GAP_MM = com.drivehub.kamera.steering.CameraGuidelines.BUMPER_GAP_MM;

    /** The line's parts that are not under the car, which hides them from its cameras. */
    private static void addGround(List<PdcBars.Bar> out, List<double[]> points, double[] moved, double centreX,
            double centreY, int colour, float widthMm) {
        double c = Math.cos(moved[2]), s = Math.sin(moved[2]);
        double[] xy = new double[2 * points.size()];
        int n = 0;
        for (int i = 0; i <= points.size(); i++) {
            boolean outside = false;
            if (i < points.size()) {
                double[] p = points.get(i);
                double x = moved[0] + p[0] * c - p[1] * s, y = moved[1] + p[0] * s + p[1] * c;
                outside = Math.abs(x) > GuidePlanner.CAR.widthMm / 2 || Math.abs(y) > GuidePlanner.CAR.lengthMm / 2 + BUMPER_GAP_MM;
                if (outside) {
                    xy[n++] = centreX + x;
                    xy[n++] = centreY + y;
                }
            }
            if (!outside) {
                if (n >= 4)
                    out.add(new PdcBars.Bar(colour, widthMm, Arrays.copyOf(xy, n)));
                n = 0;
            }
        }
    }

    /**
     * The last pose of the move under way: the short moves the instruction skips, then the poses in
     * its gear (+1 D, -1 R) up to the next change of gear. dirs: per pose, the gear that reaches it.
     */
    static int legEnd(List<double[]> dirs, int gear) {
        boolean in = false;
        for (int i = 1; i < dirs.size(); i++) {
            boolean same = dirs.get(i)[0] == gear;
            if (in && !same)
                return i - 1;
            in |= same;
        }
        return dirs.size() - 1;
    }

    /**
     * Wheel centres in the plan frame of a rear-axle pose: {forward of the rear axle, left}. The
     * snake follows the tyres, so its rear traces end on the rear wheels near the rear edge the
     * driver placed and its front traces on the front wheels near the far end of the box.
     */
    static final double[][] WHEELS = {
            { 0, GuidePlanner.CAR.rearTrackMm / 2 }, { 0, -GuidePlanner.CAR.rearTrackMm / 2 },
            { GuidePlanner.CAR.wheelbaseMm, GuidePlanner.CAR.frontTrackMm / 2 },
            { GuidePlanner.CAR.wheelbaseMm, -GuidePlanner.CAR.frontTrackMm / 2 } };
    static final double TYRE_HALF_LENGTH_MM = 340, TYRE_HALF_WIDTH_MM = 115;

    /** A point {forward, left} of a plan-frame rear-axle pose {x, y, heading}, in the car frame. */
    static double[] wheelPoint(double[] pose, double forward, double left) {
        double c = Math.cos(pose[2]), s = Math.sin(pose[2]);
        return GuidePlanner.toCar(pose[0] + forward * c - left * s, pose[1] + forward * s + left * c);
    }

    /** The magnet at work: each held edge in solid yellow, its gap written just inside the box. */
    private void drawHeld(Canvas canvas, Result r, float[] s) {
        float cx = 0, cy = 0;
        for (double[] c : r.corners) {
            cx += px(c[0], s) / 4;
            cy += py(c[1], s) / 4;
        }
        for (double[] h : r.held) {
            int e = (int) h[0];
            double[] a = r.corners[e], b = r.corners[(e + 1) % 4];
            float ax = px(a[0], s), ay = py(a[1], s), bx = px(b[0], s), by = py(b[1], s);
            line.setColor(0xFFFFD54F);
            line.setStrokeWidth(6 * d);
            canvas.drawLine(ax, ay, bx, by, line);
            // Label: from the edge midpoint, 16 dp towards the box centre.
            float mx = (ax + bx) / 2, my = (ay + by) / 2, dx = cx - mx, dy = cy - my, n = (float) Math.hypot(dx, dy);
            float lx = mx + dx / n * 16 * d, ly = my + dy / n * 16 * d;
            String label = Math.round(h[1] / 10) + " cm";
            text.setTextSize(12 * d);
            float w = text.measureText(label) / 2 + 5 * d;
            fill.setColor(0xE0FFD54F);
            canvas.drawRoundRect(lx - w, ly - 9 * d, lx + w, ly + 9 * d, 9 * d, 9 * d, fill);
            text.setColor(0xFF10151C);
            canvas.drawText(label, lx, ly + 4 * d, text);
        }
    }

    private void drawInstruction(Canvas canvas, Result r) {
        String main, detail = null;
        int colour = Color.WHITE;
        if (r == null || !r.hasTarget) {
            main = getContext().getString(R.string.guide_place_hint);
            detail = getContext().getString(R.string.guide_place_hint_draw);
        } else if (r.lost) {
            main = getContext().getString(R.string.guide_unavailable);
            detail = getContext().getString(R.string.guide_unavailable_detail);
            colour = 0xFFFF9800;
        } else if (r.arrived) {
            main = getContext().getString(R.string.guide_arrived);
            colour = 0xFF66BB6A;
        } else if (!r.fits) {
            main = getContext().getString(R.string.guide_too_small);
            colour = 0xFFFF9800;
        } else if (!r.clear || r.instruction == null) {
            main = getContext().getString(R.string.guide_blocked);
            colour = 0xFFFF5252;
        } else {
            GuidePlanner.Instruction i = r.instruction;
            main = (i.gear < 0 ? "R  " : "D  ") + getContext().getString(i.wheel == 'L' ? R.string.guide_left
                    : i.wheel == 'R' ? R.string.guide_right : R.string.guide_straight);
            detail = String.format(Locale.getDefault(), "%.1f m", i.distanceMm / 1000) + "   " + wheelCue(i);
            if (r.moves > 1)
                detail += "   " + getContext().getString(R.string.guide_moves, r.moves);
        }
        float h = (detail == null ? 48 : 76) * d, top = getHeight() - h - 8 * d;
        fill.setColor(0xE010151C);
        canvas.drawRoundRect(8 * d, top, getWidth() - 8 * d, getHeight() - 8 * d, 14 * d, 14 * d, fill);
        boolean hint = r == null || !r.hasTarget;
        text.setColor(colour);
        text.setTextSize((hint ? 16 : 20) * d);
        canvas.drawText(main, getWidth() / 2f, top + 32 * d, text);
        if (detail != null) {
            text.setColor(Color.WHITE);
            text.setTextSize((hint ? 15 : 18) * d);
            canvas.drawText(detail, getWidth() / 2f, top + 62 * d, text);
        }
    }

    /** Is the wheel where the move needs it? Full lock for a turn, near centre for straight. */
    private String wheelCue(GuidePlanner.Instruction i) {
        float deg = steeringDegrees(SystemClock.elapsedRealtime());
        if (Float.isNaN(deg))
            return "";
        float lock = 0.85f * OemSteeringCurve.MAX_INPUT_DEGREES;
        // SAIC steering degrees are positive left.
        if (i.wheel == 'L' ? deg >= lock : i.wheel == 'R' ? deg <= -lock : Math.abs(deg) <= 30)
            return getContext().getString(R.string.guide_wheel_ok);
        boolean wantLeft = i.wheel == 'L' || i.wheel == 'S' && deg < 0;
        return getContext().getString(wantLeft ? R.string.guide_wheel_more_left : R.string.guide_wheel_more_right);
    }
}
