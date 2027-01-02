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
 * car moves. {@link GuideCoach} looks at the car four times a second and gives one action at a
 * time; the ground the body sweeps in it is drawn up to where the car has to stop. A tap next to
 * the target marks an obstacle to go around, a tap on the mark takes it away.
 *
 * <p>Head unit first: camera vision runs on its own lowest-priority thread, paced by
 * {@link GuideBudget} and skipped when the head unit is busy. The guide's words come from another
 * thread, so they never wait for the cameras; a kept plan costs next to nothing. The GL thread only
 * copies one luma byte per ground cell, and only when a vision cycle asked for it. Nothing runs
 * while the guide is off.
 */
public final class GuidedParkingView extends FrameLayout {
    private static final long PLAN_MS = 250, MAX_PLAN_MS = 2000, LOG_MS = 10_000, CAPTURE_TIMEOUT_MS = 400;
    /** The camera thread stays under this share of one core, by spacing its cycles. */
    private static final double MAX_WORKER_SHARE = 0.10;
    /** And the planning one, whose dear cycles (a new plan in a tight space) are rare. */
    private static final double MAX_PLAN_SHARE = 0.5;
    /** Below this ground distance, a touch is a tap; above, a drawn space. */
    private static final double TAP_MM = 400;
    /** One colour, one meaning, on every view: green is the path to follow, blue the space, white the wheels now, amber the ground the body sweeps, red where to stop. */
    static final int PATH_COLOUR = 0xFF00E676, BLOCKED_COLOUR = 0xFFFF5252, SPACE_COLOUR = 0xFF2962FF, CASING_COLOUR = 0xC0000000,
            SWEPT_COLOUR = 0x50FFB300, STOP_COLOUR = 0xFFFF3B30;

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

    /** Obstacles the driver marked by touch, start frame (main thread replaces the list). */
    private volatile List<double[]> marks = new ArrayList<>();
    /** Changed with every target placed by the driver, and with every mark. */
    private volatile int placed, marked;
    /** A mark's size, how near a tap takes it away, and how many there may be. */
    private static final double MARK_MM = 150, MARK_TAP_MM = 600;
    private static final int MAX_MARKS = 10;

    // Planning thread.
    private HandlerThread thread;
    private Handler work;
    private final GuideCoach coach = new GuideCoach();
    private int placedSeen, markedSeen;
    private long hitsSeen, anchorsSeen;
    /** Where the middle parking sensors saw something: straight behind or ahead, {x, y} in the plan frame of the start, and when. */
    private final List<double[]> sensed = new ArrayList<>();
    private static final int MAX_SENSED = 100;
    /** Not seen again for this long, it is forgotten: someone walking past must not close the way for good. A knob. */
    static final long SENSED_MS = 15_000;
    private String said = "";
    /** What the driver saw each time the words changed, for the diagnostic. */
    private final GuideScreens screens = new GuideScreens();
    private final GuideVoice voice = new GuideVoice(getContext());

    // Camera thread.
    private HandlerThread eyesThread;
    private Handler eyes;
    /** The ground pictures the odometry works on, for the diagnostic (camera thread). */
    private final GroundRecorder film = new GroundRecorder();
    private RaisedObstacleFinder raised;
    private GroundGrid raisedGrid;
    /** Camera odometry: the car's motion between ground grids, so the target stays put. */
    private VisualOdometry vo;
    /** The pose of the last grid, corrected by the cameras when they could tell. */
    private double[] voPose;
    private long voMs;
    // Written by the camera thread, read by the planning one.
    private volatile long voHits, voMisses, anchorHits, visionCycles;
    private volatile double visionMs;
    /** How far the last camera odometry hit moved the pose, mm; NaN when none since the last row. */
    private volatile double lastCorrectionMm = Double.NaN;
    private volatile List<double[]> raisedStart = new ArrayList<>();
    private volatile double[][] kerbStart;
    /** CPU use, read only where the load average is unreadable. */
    private volatile double cpuPercent = Double.NaN;
    private com.drivehub.kamera.dev.SystemPerformanceSampler cpu;
    private long nextVisionMs, requestedMs, nextCpuMs;
    private static final long CPU_MS = 2000;

    // Planning thread again.
    private long pdcHits, nextLogMs;
    /** Dev: per-cycle CSV of pose and target, exported with the diagnostic. */
    private final GuideTrace trace = new GuideTrace();
    /** The scene pose when the driver placed the target: moving off it locks the target. */
    private volatile double[] targetSetPose;
    /** How far off the locked target may be (worker), and the last camera measurement of the motion. */
    private final TargetConfidence confidence = new TargetConfidence();
    private long confidenceMs, lastSeenMs;
    /** A camera measurement this recent counts as having checked a 0 km/h reading. */
    private static final long SEEN_MS = 3000;
    private long cycleNs, cycles;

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
        List<double[]> axle = new ArrayList<>();
        /** Each wheel's path, as REAR_LEFT, REAR_RIGHT, FRONT_LEFT, FRONT_RIGHT in {@link #WHEELS}. */
        List<List<double[]>> wheels = new ArrayList<>();
        /** The four tyres where the car ends, each a quadrilateral, same order. */
        double[][][] parked;
        /** What the driver is told to do. */
        GuideCoach.Step step;
        /** The index in the lists above of the pose where the move under way ends. */
        int leg;
        /** The body at poses along that move, and the bar where it has to stop. */
        List<double[][]> swept = new ArrayList<>();
        double[][] stop;
        /** The cars taken to stand next to the space, and the obstacles the driver marked. */
        List<double[][]> beside = new ArrayList<>();
        List<double[]> marks = new ArrayList<>();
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
                scene.move(now, VehicleSpeedReader.readSpeedKmhOrNaN(), steeringDegrees(), true);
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
        Handler h = eyes;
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
        Handler h = work, e = eyes;
        if (h != null)
            h.removeCallbacks(cycle);
        if (e != null)
            e.removeCallbacks(look);
        wantFrame = false;
        DevRuntimeLog.add("Guide", "off the screen, target kept");
    }

    /** Back on the screen: the guide carries on with the same space. */
    public void resume() {
        if (!active || !hidden)
            return;
        hidden = false;
        Handler h = work, e = eyes;
        if (e != null) {
            e.removeCallbacks(look);
            e.post(look);
        }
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
        marks = new ArrayList<>();
        placed++;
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
                    boolean tap = Math.hypot(b[0] - a[0], b[1] - a[1]) < TAP_MM;
                    if (tap && target != null)
                        mark(car);
                    else
                        setTarget(tap ? GuideTarget.fromTap(manoeuvre, b[0], b[1]) : GuideTarget.fromStroke(a[0], a[1], b[0], b[1]));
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

    /** An obstacle the driver sees and the car does not know: there from now on, or gone when tapped again. */
    private void mark(double[] car) {
        double[] p = scene.carToStart(car);
        List<double[]> next = new ArrayList<>(marks);
        if (!next.removeIf(m -> Math.hypot(m[0] - p[0], m[1] - p[1]) < MARK_TAP_MM) && next.size() < MAX_MARKS)
            next.add(p);
        marks = next;
        marked++;
        DevRuntimeLog.add("Guide", next.size() + " obstacles marked");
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
        placed++;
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
        marks = new ArrayList<>();
        kerbStart = null;
        raisedStart = new ArrayList<>();
        voHits = voMisses = anchorHits = visionCycles = 0;
        lastCorrectionMm = cpuPercent = Double.NaN;
        thread = new HandlerThread("GuidePlan", Process.THREAD_PRIORITY_DEFAULT);
        thread.start();
        work = new Handler(thread.getLooper());
        eyesThread = new HandlerThread("GuidedParking", Process.THREAD_PRIORITY_LOWEST);
        eyesThread.start();
        eyes = new Handler(eyesThread.getLooper());
        long now = SystemClock.elapsedRealtime();
        java.io.File dir = ManoeuvreRecorder.directory(getContext());
        String stamp = GuideTrace.stamp();
        if (UiPrefs.isDevGuideVoiceEnabled(UiPrefs.getPrefs(getContext())))
            voice.start();
        work.post(() -> {
            voice.reset();
            hitsSeen = anchorsSeen = pdcHits = 0;
            sensed.clear();
            said = "";
            nextLogMs = now + LOG_MS;
            trace.open(dir, stamp, now);
            screens.open(dir, stamp, now);
        });
        work.post(cycle);
        eyes.post(() -> {
            nextVisionMs = now;
            cpu = null;
            nextCpuMs = 0;
            voPose = null;
            if (vo != null)
                vo.reset();
            film.open(dir, stamp, now);
            buildGrid();
        });
        eyes.post(look);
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
            scene.move(now, speed, steeringDegrees(), backwards);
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
        voice.stop();
        wantFrame = false;
        ready = null;
        HandlerThread t = thread, et = eyesThread;
        Handler h = work, e = eyes;
        thread = eyesThread = null;
        work = eyes = null;
        if (h != null)
            h.post(() -> {
                trace.close();
                screens.close();
            });
        if (e != null)
            e.post(film::close);
        if (t != null)
            t.quitSafely();
        if (et != null)
            et.quitSafely();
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

    private final Runnable cycle = () -> safely(this::cycle, work, this.cycle);

    /**
     * A fault in the guide ends neither the app nor the cameras with it (2027-01-02: the rear view
     * went with the guide). It shows as unavailable, and the next look tries again.
     */
    private void safely(Runnable body, Handler h, Runnable again) {
        try {
            body.run();
        } catch (RuntimeException failure) {
            com.drivehub.kamera.dev.CrashFile.write(getContext(), "guide fault", failure);
            DevRuntimeLog.add("Guide", "fault: " + failure);
            if (h == null)
                return;
            if (h == work) {
                coach.replan("fault");
                Result r = new Result();
                r.pose = scene.pose();
                r.hasTarget = r.lost = true;
                result = r;
                say(r);
                postInvalidate();
            }
            h.removeCallbacks(again);
            h.postDelayed(again, FAULT_MS);
        }
    }

    private static final long FAULT_MS = 1000;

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
        // Everything below is in the car frame of this pose.
        double[] pose = scene.pose();
        driver = targetPose();
        long hits = voHits + anchorHits, anchors = anchorHits;
        if (hits > hitsSeen)
            lastSeenMs = now;
        if (locked) {
            confidence.move(pose, speed, now - lastSeenMs <= SEEN_MS, confidenceMs == 0 ? 0 : now - confidenceMs);
            if (anchors > anchorsSeen)
                confidence.fix(TargetConfidence.ANCHOR_MM);
        } else {
            confidence.reset();
        }
        hitsSeen = hits;
        anchorsSeen = anchors;
        confidenceMs = now;
        int gear = com.drivehub.kamera.signal.SignalService.guidanceGear().gear;
        float steer = steeringDegrees();
        List<double[]> obstacles = scene.remembered();
        List<double[]> raisedNow = new ArrayList<>();
        for (double[] p : raisedStart)
            raisedNow.add(scene.startToCar(p));
        obstacles.addAll(raisedNow);
        Result r = new Result();
        r.pose = pose;
        r.memory = scene.remembered();
        r.raised = raisedNow;
        for (double[] m : marks)
            r.marks.add(scene.startToCar(m));
        GuideTarget.Line kerb = null;
        double[][] seenKerb = kerbStart;
        if (seenKerb != null) {
            double[] a = scene.startToCar(seenKerb[0]), b = scene.startToCar(seenKerb[1]);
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
            GuideCoach.Step step = coach(now, pose, goal, gear, speed, steer);
            r.step = step;
            r.hasTarget = true;
            r.lost = locked && confidence.lost();
            r.held = GuideTarget.heldEdges(goal, kerb, planObstacles);
            r.corners = new double[4][];
            double[][] corners = GuideTarget.corners(goal);
            for (int i = 0; i < 4; i++)
                r.corners[i] = GuidePlanner.toCar(corners[i][0], corners[i][1]);
            r.clear = step.action != GuideCoach.Action.BLOCKED;
            r.arrived = step.action == GuideCoach.Action.ARRIVED;
            double[] car = ground(pose, new double[3]);
            for (double[] p : step.beside)
                r.beside.add(body(GuidePlanner.relative(car, p)));
            follow(r, car, step);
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
        say(r);
        postInvalidate();
        trace.row(now, reverse(), speed, steer, locked, pose, driver, voHits, voMisses, lastCorrectionMm, kerbStart != null,
                gear, r.step, manoeuvre.name(), coach.radiusMm(), coach.reactionS(), sensed.size(), r.raised.size(),
                r.marks.size(), budget.periodMs(), visionMs, cpuPercent, confidence.mm());
        lastCorrectionMm = Double.NaN;
        long spent = Debug.threadCpuTimeNanos() - cpu0;
        cycleNs += spent;
        cycles++;
        if (now >= nextLogMs) {
            DevRuntimeLog.add("Guide", String.format(Locale.US,
                    "cpu %.1f%% of a core, plan thread %.1f ms/cycle, vision every %d ms, %.1f ms, stereo %s, cycles %d/%d, "
                            + "plan %.1f ms, kerb %s, raised %d, memory %d, load %.2f, cpu %.0f%%, pose %.0f,%.0f, camera odometry %d/%d, anchor %d (%d grids), sensors %d, target ±%.0f mm%s",
                    budget.share() * 100, cycleNs / 1e6 / Math.max(1, cycles), budget.periodMs(), visionMs,
                    budget.stereoAllowed() ? "on" : "off", visionCycles, cycles, r.step == null ? 0 : r.step.planMs, kerbStart != null ? "yes" : "no",
                    raisedNow.size(), r.memory.size(), GuideBudget.loadAverage(), cpuPercent, pose[0], pose[1], voHits,
                    voHits + voMisses, anchorHits, vo == null ? 0 : vo.anchorCount(), pdcHits, confidence.mm(),
                    r.lost ? " (lost)" : ""));
            nextLogMs = now + LOG_MS;
            cycleNs = 0;
            cycles = 0;
        }
        // A dear cycle (a new plan in a tight space, a slow core) spaces the next one: the head unit comes first.
        // A resume may have posted one meanwhile: never two chains.
        h.removeCallbacks(cycle);
        if (hidden)
            return;
        h.postDelayed(cycle, Math.max(PLAN_MS, Math.min(MAX_PLAN_MS, (long) (spent / 1e6 / MAX_PLAN_SHARE))));
    }

    /** Aloud, what {@link #drawInstruction} shows. */
    private void say(Result r) {
        if (!r.hasTarget)
            return;
        GuideCoach.Step s = r.step;
        int words = r.lost ? R.string.guide_unavailable : r.arrived ? R.string.guide_arrived
                : !r.fits ? R.string.guide_too_small : s.action == GuideCoach.Action.STOP ? R.string.guide_stop_now
                : !r.clear || s.leg == null ? R.string.guide_blocked
                : s.action == GuideCoach.Action.SHIFT ? R.string.guide_shift
                : s.action == GuideCoach.Action.TURN ? (s.leg.wheel == GuidePlanner.L ? R.string.guide_left
                        : s.leg.wheel == GuidePlanner.R ? R.string.guide_right : R.string.guide_straight)
                : s.leg.gear < 0 ? R.string.guide_back : R.string.guide_ahead;
        String text = words == R.string.guide_shift ? getContext().getString(words, s.leg.gear < 0 ? "R" : "D")
                : getContext().getString(words);
        String what = text;
        if (words == R.string.guide_back || words == R.string.guide_ahead)
            text = getContext().getString(R.string.guide_say_metres, text,
                    String.format(Locale.getDefault(), "%.1f", s.remainingMm / 1000));
        voice.say(what, text);
    }

    /** One look of the coach, in the ground plan frame: the plan frame of the car where the guide came on. */
    private GuideCoach.Step coach(long now, double[] pose, double[] goal, int gear, float speed, float steer) {
        if (placedSeen != placed) {
            placedSeen = placed;
            coach.reset(manoeuvre);
        }
        if (markedSeen != marked) {
            markedSeen = marked;
            coach.replan("obstacle marked");
        }
        // The arc of a corner sensor lies ahead of the car while what it saw stands beside it: the
        // middle sensors only. What the cameras found standing is traced, not yet trusted.
        if (now - livePdcMs <= LIVE_PDC_MS)
            for (double[] p : livePdc)
                if (Math.abs(p[0]) <= GuidePlanner.CAR.widthMm / 4)
                    sense(sensed, groundPoint(pose, p), now);
        sensed.removeIf(p -> now - p[2] > SENSED_MS);
        while (sensed.size() > MAX_SENSED)
            sensed.remove(0);
        double[] spot = ground(pose, goal);
        List<double[]> points = new ArrayList<>();
        // The driver chose the space: something sensed inside it does not close it.
        for (double[] p : sensed)
            if (!GuideCoach.inside(spot, java.util.Collections.singletonList(p), -GuidePlanner.MARGIN_MM))
                points.add(new double[] { p[0], p[1] });
        for (double[] m : marks)
            for (int i = 0; i < 8; i++)
                points.add(GuidePlanner.toPlan(m[0] + MARK_MM * Math.cos(i * Math.PI / 4), m[1] + MARK_MM * Math.sin(i * Math.PI / 4)));
        double[] car = ground(pose, new double[3]);
        GuideCoach.Step step = coach.update(now, car, spot, points, gear, speed, steer);
        String words = step.action + (step.leg == null ? "" : " " + step.leg.wheel + (step.leg.gear < 0 ? " R" : " D"));
        if (!words.equals(said)) {
            said = words;
            screens.take(now);
            DevRuntimeLog.add("Guide", String.format(Locale.US, "%s, %.1f m left, plan %d (%s, %.0f ms): %s", words,
                    step.remainingMm / 1000, step.plans, step.reason, step.planMs, step.ahead));
            // Enough to make the same plan again at a desk.
            trace.scene(now, "car", java.util.Collections.singletonList(car));
            trace.scene(now, "goal", java.util.Collections.singletonList(spot));
            trace.scene(now, "obstacles", points);
            trace.scene(now, "neighbours", step.beside);
            List<double[]> stood = new ArrayList<>();
            for (double[] p : raisedStart)
                stood.add(GuidePlanner.toPlan(p[0], p[1]));
            trace.scene(now, "raised", stood);
        }
        return step;
    }

    /** Something seen at q: known already, it is only seen again. */
    static void sense(List<double[]> sensed, double[] q, long now) {
        for (double[] p : sensed)
            if (Math.hypot(p[0] - q[0], p[1] - q[1]) < ParkingScene.GRID_MM) {
                p[2] = now;
                return;
            }
        sensed.add(new double[] { q[0], q[1], now });
    }

    /** A pose in the plan frame of the car at that scene pose, in the ground plan frame. */
    static double[] ground(double[] at, double[] planPose) {
        double[] p = groundPoint(at, GuidePlanner.toCar(planPose[0], planPose[1]));
        return new double[] { p[0], p[1], GuidePlanner.wrap(planPose[2] - at[2]) };
    }

    /** A point in the car frame at that scene pose, in the ground plan frame. */
    static double[] groundPoint(double[] at, double[] car) {
        double c = Math.cos(at[2]), s = Math.sin(at[2]);
        return GuidePlanner.toPlan(at[0] + car[0] * c - car[1] * s, at[1] + car[0] * s + car[1] * c);
    }

    /** The body's corners at a plan-frame pose, in the car frame. */
    private static double[][] body(double[] planPose) {
        double[][] corners = GuideTarget.corners(planPose);
        for (int i = 0; i < 4; i++)
            corners[i] = GuidePlanner.toCar(corners[i][0], corners[i][1]);
        return corners;
    }

    /** The way ahead of the step, car being the car's pose in the frame of its poses. */
    static void follow(Result r, double[] car, GuideCoach.Step step) {
        r.step = step;
        for (int w = 0; w < WHEELS.length; w++)
            r.wheels.add(new ArrayList<>());
        if (step.ahead == null || step.ahead.legs.isEmpty())
            return;
        r.leg = step.ahead.ends[0];
        for (int k = 0; k < step.ahead.poses.size(); k++) {
            double[] p = GuidePlanner.relative(car, step.ahead.poses.get(k));
            r.axle.add(GuidePlanner.toCar(p[0], p[1]));
            for (int w = 0; w < WHEELS.length; w++)
                r.wheels.get(w).add(wheelPoint(p, WHEELS[w][0], WHEELS[w][1]));
            if (k <= r.leg && (k % SWEPT_EVERY == 0 || k == r.leg))
                r.swept.add(body(p));
        }
        // Rear corners are 0 and 1, front ones 2 and 3: the edge that leads the move.
        double[][] last = r.swept.get(r.swept.size() - 1);
        r.stop = step.leg.gear < 0 ? new double[][] { last[0], last[1] } : new double[][] { last[2], last[3] };
    }

    /** One pose out of these draws the ground the body sweeps. */
    private static final int SWEPT_EVERY = 2;

    /** The target the magnet produced last cycle, start frame as {@link #target} (worker thread). */
    private volatile double[][] lastSnapped;

    private final Runnable look = () -> safely(this::look, eyes, this.look);

    /** The camera thread's cycle. */
    private void look() {
        Handler h = eyes;
        if (h == null || hidden)
            return;
        long cpu0 = Debug.threadCpuTimeNanos();
        vision(SystemClock.elapsedRealtime(), targetPose());
        double spent = (Debug.threadCpuTimeNanos() - cpu0) / 1e6;
        // A resume may have posted one meanwhile: never two chains.
        h.removeCallbacks(look);
        if (hidden)
            return;
        h.postDelayed(look, Math.max(PLAN_MS, Math.min(MAX_PLAN_MS, (long) (spent / MAX_WORKER_SHARE))));
    }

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
                List<double[]> found = new ArrayList<>();
                double ch = Math.cos(start[2]), sh = Math.sin(start[2]);
                for (double[] p : raised.obstacles(start))
                    found.add(new double[] { start[0] + p[0] * ch - p[1] * sh, start[1] + p[0] * sh + p[1] * ch });
                raisedStart = found;
            }
            film.add(now, c.pose, c.luma);
            long spent = Debug.threadCpuTimeNanos() - cpu0 + c.sampleNs;
            budget.spent(spent);
            visionMs = spent / 1e6;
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

    /** The clock is read after the snapshot: one read since an earlier "now" would pass for a stale one. */
    private float steeringDegrees() {
        SteeringSnapshot w = wheel;
        return w.fresh(SystemClock.elapsedRealtime()) ? w.rawDegrees : Float.NaN;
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
            for (double[] p : r.marks) {
                fill.setColor(STOP_COLOUR);
                canvas.drawCircle(px(p[0], s), py(p[1], s), 8 * d, fill);
                line.setPathEffect(null);
                line.setColor(Color.WHITE);
                line.setStrokeWidth(2 * d);
                canvas.drawCircle(px(p[0], s), py(p[1], s), 8 * d, line);
            }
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
                steeringModel.solve(steeringDegrees());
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

    private Path outline(double[][] corners, float[] s) {
        Path box = new Path();
        for (int i = 0; i < corners.length; i++) {
            float x = px(corners[i][0], s), y = py(corners[i][1], s);
            if (i == 0)
                box.moveTo(x, y);
            else
                box.lineTo(x, y);
        }
        box.close();
        return box;
    }

    /** The ground the body sweeps until the next stop, as one patch, and the bar where it stops. */
    private void drawSwept(Canvas canvas, Result r, float[] s) {
        line.setPathEffect(dashes);
        line.setColor(0x90B0B8C2);
        line.setStrokeWidth(1.5f * d);
        for (double[][] car : r.beside)
            canvas.drawPath(outline(car, s), line);
        if (r.stop == null)
            return;
        // All wound the same way: overlapping bodies do not add up.
        Path patch = new Path();
        for (double[][] body : r.swept)
            patch.addPath(outline(body, s));
        patch.setFillType(Path.FillType.WINDING);
        fill.setColor(SWEPT_COLOUR);
        canvas.drawPath(patch, fill);
        line.setPathEffect(null);
        line.setColor(STOP_COLOUR);
        line.setStrokeWidth(6 * d);
        canvas.drawLine(px(r.stop[0][0], s), py(r.stop[0][1], s), px(r.stop[1][0], s), py(r.stop[1][1], s), line);
    }

    private void drawTarget(Canvas canvas, Result r, float[] s) {
        drawSwept(canvas, r, s);
        int colour = r.arrived ? 0xFF66BB6A : r.fits ? SPACE_COLOUR : 0xFFFF9800;
        Path box = outline(r.corners, s);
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
        // Only the move under way: drawn all at once, the traces of all moves cross each other over
        // the whole view.
        int snake = r.clear ? PATH_COLOUR : BLOCKED_COLOUR;
        boolean ahead = r.step.leg.gear > 0;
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
            for (double[][] tyre : r.parked)
                canvas.drawPath(outline(tyre, s), fill);
        }
    }

    /** One wheel's trace over the move under way, car frame of the cycle. */
    private static List<double[]> leg(Result r, int wheel) {
        return r.wheels.get(wheel).subList(0, r.leg + 1);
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
        if (r.axle.size() < 2)
            return out;
        // The two tyres that lead the move, rear ones in R, front ones in D: a pair of rails to follow.
        int first = r.step.leg.gear < 0 ? 0 : 2;
        for (int w = first; w < first + 2; w++)
            addGround(out, leg(r, w), moved, centreX, centreY, CASING_COLOUR, PATH_CASING_MM);
        for (int w = first; w < first + 2; w++)
            addGround(out, leg(r, w), moved, centreX, centreY, r.clear ? PATH_COLOUR : BLOCKED_COLOUR, PATH_LINE_MM);
        addGround(out, Arrays.asList(r.stop), moved, centreX, centreY, STOP_COLOUR, PATH_CASING_MM);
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

    /** One action at a time, large enough to read at a glance, with how far it is done. */
    private void drawInstruction(Canvas canvas, Result r) {
        String main, detail = null;
        int colour = Color.WHITE;
        double done = -1;
        float size = 20;
        boolean hint = r == null || !r.hasTarget;
        if (hint) {
            size = 16;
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
        } else if (r.step.action == GuideCoach.Action.STOP) {
            size = 26;
            main = getContext().getString(R.string.guide_stop_now);
            colour = 0xFFFF5252;
        } else if (!r.clear || r.step.leg == null) {
            main = getContext().getString(R.string.guide_blocked);
            colour = 0xFFFF5252;
        } else if (r.step.action == GuideCoach.Action.SHIFT) {
            size = 26;
            main = getContext().getString(R.string.guide_shift, r.step.leg.gear < 0 ? "R" : "D");
        } else if (r.step.action == GuideCoach.Action.TURN) {
            size = 26;
            char side = r.step.leg.wheel;
            main = getContext().getString(side == GuidePlanner.L ? R.string.guide_left
                    : side == GuidePlanner.R ? R.string.guide_right : R.string.guide_straight);
            // SAIC steering degrees are positive left.
            double lock = steeringDegrees() / OemSteeringCurve.MAX_INPUT_DEGREES;
            done = Double.isNaN(lock) ? -1 : side == GuidePlanner.L ? lock : side == GuidePlanner.R ? -lock : 1 - Math.abs(lock);
        } else {
            size = 26;
            // The metres count down between two looks of the coach too.
            double[] since = VisualOdometry.between(r.pose, scene.pose());
            double left = Math.max(0, r.step.remainingMm - Math.hypot(since[0], since[1]));
            main = getContext().getString(r.step.leg.gear < 0 ? R.string.guide_back : R.string.guide_ahead);
            detail = getContext().getString(R.string.guide_stop_in, String.format(Locale.getDefault(), "%.1f", left / 1000));
            done = 1 - left / r.step.legMm;
        }
        // Until the car moves there is time to read how to mark what the car cannot know.
        String more = hint || locked || r.arrived || !r.marks.isEmpty() ? null : getContext().getString(R.string.guide_mark_hint);
        float h = ((detail == null ? 56 : 80) + (more == null ? 0 : 20)) * d, top = getHeight() - h - 8 * d, right = getWidth() - 8 * d;
        fill.setColor(0xE010151C);
        canvas.drawRoundRect(8 * d, top, right, getHeight() - 8 * d, 14 * d, 14 * d, fill);
        if (done >= 0) {
            fill.setColor(0x33FFFFFF);
            canvas.drawRect(22 * d, top + 4 * d, right - 14 * d, top + 9 * d, fill);
            fill.setColor(PATH_COLOUR);
            canvas.drawRect(22 * d, top + 4 * d, 22 * d + (float) Math.min(1, done) * (right - 36 * d), top + 9 * d, fill);
        }
        text.setColor(colour);
        text.setTextSize(size * d);
        canvas.drawText(main, getWidth() / 2f, top + 38 * d, text);
        text.setColor(Color.WHITE);
        if (detail != null) {
            text.setTextSize((hint ? 15 : 22) * d);
            canvas.drawText(detail, getWidth() / 2f, top + 66 * d, text);
        }
        if (more != null) {
            text.setTextSize(13 * d);
            canvas.drawText(more, getWidth() / 2f, top + h - 8 * d, text);
        }
    }
}
