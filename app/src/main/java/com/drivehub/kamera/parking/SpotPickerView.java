package com.drivehub.kamera.parking;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.drivehub.kamera.R;
import com.drivehub.kamera.birdseye.BirdseyeCalibration;
import java.util.function.Consumer;

/**
 * The parking space picked on a side camera, over the main preview: one stroke along the middle
 * of the space, the box it gives drawn at once on the live image with the manoeuvre its axis
 * suggests, then one Confirm. Stroke again to correct it; a manoeuvre button changes the type.
 *
 * <p>The main preview shows a side camera's 720x480 image unmirrored over the surface (as
 * {@link CameraGuidelineView} assumes for the front camera), so a touch maps to an image pixel and
 * the calibration's inverse fisheye ray to the ground.
 *
 * <p>Open, the picker covers the whole window ({@code MainCameraLayout} gives the main panel all
 * of it) while the surface keeps its shape in the middle: the buttons sit in the free strips
 * beside the image, types on the left, rotate / Cancel / Confirm on the right. In one bar under
 * the image they needed 1140 dp in a 930 dp panel, and Confirm fell off the screen (2026-12-25).
 */
public final class SpotPickerView extends FrameLayout {
    private static final double ROTATE_STEP = Math.toRadians(5);
    private static final int EDGE_SAMPLES = 12;
    private final float d;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG),
            text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextView[] manoeuvreButtons = new TextView[GuideTarget.Manoeuvre.values().length];
    private final TextView confirm;
    private GuidedParkingView guide;
    private BirdseyeCalibration calibration;
    private Consumer<Boolean> onClose;
    private boolean left;
    private SpotGesture spot;
    private GuideTarget.Manoeuvre chosen;
    /** The manoeuvre last confirmed, proposed again the next time; kept as long as the app runs. */
    private static GuideTarget.Manoeuvre lastConfirmed;
    private float downX = Float.NaN, downY, moveX, moveY;
    /** Where the camera surface is, in this view's pixels: left, top, width, height. */
    private float camX, camY, camW = 1, camH = 1;
    private final LinearLayout types, actions;

    public SpotPickerView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setWillNotDraw(false);
        setVisibility(GONE);
        d = getResources().getDisplayMetrics().density;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        text.setTextAlign(Paint.Align.CENTER);
        types = column(context);
        actions = column(context);
        int[] labels = { R.string.guide_parallel, R.string.guide_perpendicular, R.string.guide_angled,
                R.string.guide_u_turn };
        for (GuideTarget.Manoeuvre m : GuideTarget.Manoeuvre.values()) {
            TextView b = button(context.getString(labels[m.ordinal()]));
            b.setOnClickListener(v -> choose(m));
            manoeuvreButtons[m.ordinal()] = b;
            types.addView(b, item());
        }
        TextView turnLeft = button("⟲"), turnRight = button("⟳");
        turnLeft.setContentDescription(context.getString(R.string.guide_rotate_left));
        turnRight.setContentDescription(context.getString(R.string.guide_rotate_right));
        turnLeft.setOnClickListener(v -> rotate(ROTATE_STEP));
        turnRight.setOnClickListener(v -> rotate(-ROTATE_STEP));
        LinearLayout turns = new LinearLayout(context);
        turns.addView(turnLeft, new LinearLayout.LayoutParams(0, Math.round(80 * d), 1));
        turns.addView(new View(context), new LinearLayout.LayoutParams(Math.round(6 * d), 1));
        turns.addView(turnRight, new LinearLayout.LayoutParams(0, Math.round(80 * d), 1));
        actions.addView(turns, item());
        TextView cancel = button(context.getString(R.string.guide_pick_cancel));
        cancel.setOnClickListener(v -> close(false));
        actions.addView(cancel, item());
        confirm = button(context.getString(R.string.guide_pick_confirm));
        confirm.setOnClickListener(v -> confirm());
        actions.addView(confirm, item());
        addView(types, new LayoutParams(0, LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.CENTER_VERTICAL));
        addView(actions, new LayoutParams(0, LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL));
        style();
    }

    private static LinearLayout column(Context context) {
        LinearLayout c = new LinearLayout(context);
        c.setOrientation(LinearLayout.VERTICAL);
        return c;
    }

    private LinearLayout.LayoutParams item() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.round(80 * d));
        p.topMargin = p.bottomMargin = Math.round(4 * d);
        return p;
    }

    /** The two columns fill the strips beside the image, never narrower than a readable button
     *  (a screen with no strip then lays them over the image's edges). */
    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
        float imageW = Math.min(w, h * SURFACE_WIDTH / SURFACE_HEIGHT);
        int margin = Math.round(16 * d);
        int column = Math.max(Math.round((w - imageW) / 2) - 2 * margin, Math.round(200 * d));
        for (LinearLayout c : new LinearLayout[] { types, actions }) {
            LayoutParams p = (LayoutParams) c.getLayoutParams();
            p.width = column;
            p.leftMargin = p.rightMargin = margin;
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    /** The main panel's surface shape (MainCameraLayout's 930x640 reference). */
    private static final float SURFACE_WIDTH = 930, SURFACE_HEIGHT = 640;

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        View surface = getParent() instanceof View ? ((View) getParent()).findViewById(R.id.surfaceView) : null;
        if (surface != null && surface.getWidth() > 0 && surface.getHeight() > 0) {
            camX = surface.getLeft() - getLeft();
            camY = surface.getTop() - getTop();
            camW = surface.getWidth();
            camH = surface.getHeight();
        } else {
            camX = camY = 0;
            camW = Math.max(1, getWidth());
            camH = Math.max(1, getHeight());
        }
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

    private void style() {
        for (GuideTarget.Manoeuvre m : GuideTarget.Manoeuvre.values())
            style(manoeuvreButtons[m.ordinal()], m == chosen ? 0xF02E7D32 : 0xE01C232C);
        boolean ready = spot != null && chosen != null;
        style(confirm, ready ? 0xF01565C0 : 0x801C232C);
        confirm.setEnabled(ready);
        confirm.setAlpha(ready ? 1 : 0.5f);
    }

    private void style(TextView b, int colour) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(colour);
        g.setCornerRadius(12 * d);
        g.setStroke(Math.round(d), 0x55FFFFFF);
        b.setBackground(g);
    }

    public boolean isOpen() {
        return getVisibility() == VISIBLE;
    }

    public boolean isLeft() {
        return left;
    }

    /**
     * Opens the picker for one side. False when it cannot place a space: no calibration yet.
     * onClose: told true once the guide has the space, false when the driver cancelled.
     */
    public boolean open(boolean leftSide, GuidedParkingView guide, Consumer<Boolean> onClose) {
        BirdseyeCalibration c = guide.calibration();
        if (c == null)
            return false;
        this.guide = guide;
        this.calibration = c;
        this.onClose = onClose;
        if (!isOpen() || left != leftSide) {
            spot = guide.heldSpot(leftSide);
            chosen = spot != null ? spot.proposed : lastConfirmed;
        }
        left = leftSide;
        downX = Float.NaN;
        if (!isOpen())
            hideDashcamButtons(true);
        setVisibility(VISIBLE);
        style();
        invalidate();
        return true;
    }

    /** confirmed: the guide took the space. */
    public void close(boolean confirmed) {
        if (!isOpen())
            return;
        setVisibility(GONE);
        hideDashcamButtons(false);
        spot = null;
        chosen = null;
        downX = Float.NaN;
        Consumer<Boolean> done = onClose;
        onClose = null;
        if (done != null)
            done.accept(confirmed);
    }

    private static final int[] DASHCAM_BUTTONS = { R.id.btnTriggerEventSave, R.id.btnRecordTestClip };
    private final int[] dashcamVisibility = new int[DASHCAM_BUTTONS.length];

    /** The panel's dashcam buttons sat under the picker's own and showed through the image
     *  ("Épi" over "Dashcam", 2026-12-25): hidden while it is open. */
    private void hideDashcamButtons(boolean hide) {
        if (!(getParent() instanceof View))
            return;
        for (int i = 0; i < DASHCAM_BUTTONS.length; i++) {
            View b = ((View) getParent()).findViewById(DASHCAM_BUTTONS[i]);
            if (b == null)
                continue;
            if (hide) {
                dashcamVisibility[i] = b.getVisibility();
                b.setVisibility(INVISIBLE);
            } else {
                b.setVisibility(dashcamVisibility[i]);
            }
        }
    }

    private void choose(GuideTarget.Manoeuvre m) {
        chosen = m;
        if (spot != null)
            spot = spot.with(m);
        style();
        invalidate();
    }

    private void rotate(double by) {
        if (spot == null)
            return;
        spot = spot.rotated(by);
        invalidate();
    }

    private void confirm() {
        if (spot == null || chosen == null || guide == null)
            return;
        lastConfirmed = chosen;
        guide.startWithTarget(chosen, spot.pose);
        close(true);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!isOpen())
            return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = moveX = e.getX();
                downY = moveY = e.getY();
                break;
            case MotionEvent.ACTION_MOVE:
                moveX = e.getX();
                moveY = e.getY();
                break;
            case MotionEvent.ACTION_UP:
                if (!Float.isNaN(downX))
                    place(downX, downY, e.getX(), e.getY());
                downX = Float.NaN;
                break;
            case MotionEvent.ACTION_CANCEL:
                downX = Float.NaN;
                break;
            default:
        }
        invalidate();
        return true;
    }

    private void place(float x0, float y0, float x1, float y1) {
        double[] a = toPlan(x0, y0), b = toPlan(x1, y1);
        if (a == null || b == null)
            return;
        SpotGesture s = SpotGesture.read(a[0], a[1], b[0], b[1], left);
        if (s == null)
            return;
        // A new stroke proposes again; the driver's own choice stays when the stroke has no opinion.
        chosen = s.proposed != null ? s.proposed : chosen;
        spot = chosen != null && chosen != s.proposed ? s.with(chosen) : s;
        style();
    }

    private int camera() {
        return left ? 0 : 1; // calibration order: left, right, front, rear
    }

    /** View pixel to the plan frame of the car now, or null above the horizon. */
    private double[] toPlan(float x, float y) {
        x -= camX;
        y -= camY;
        if (x < 0 || y < 0 || x > camW || y > camH)
            return null;
        double[] g = calibration.groundPoint(camera(), x * BirdseyeCalibration.WIDTH / (double) camW,
                y * BirdseyeCalibration.HEIGHT / (double) camH);
        return g == null ? null : GuidePlanner.toPlan(g[0] - calibration.centerX, g[1] - calibration.centerY);
    }

    /** Plan frame to view pixels, or null where this camera does not see the ground. */
    private float[] toView(double planX, double planY) {
        double[] car = GuidePlanner.toCar(planX, planY);
        BirdseyeCalibration.Projection p = calibration.project(camera(), calibration.centerX + car[0],
                calibration.centerY + car[1]);
        if (p.weight <= 0)
            return null;
        return new float[] { camX + (float) (p.u * camW / BirdseyeCalibration.WIDTH),
                camY + (float) (p.v * camH / BirdseyeCalibration.HEIGHT) };
    }

    @Override protected void onDraw(Canvas canvas) {
        if (!isOpen())
            return;
        // The strips beside the image: black, over the dashcam buttons the main panel keeps there.
        fill.setColor(Color.BLACK);
        canvas.drawRect(0, 0, camX, getHeight(), fill);
        canvas.drawRect(camX + camW, 0, getWidth(), getHeight(), fill);
        SpotGesture s = spot;
        if (s != null) {
            int colour = chosen != null ? GuidedParkingView.SPACE_COLOUR : 0xFFFF9800;
            double[][] corners = GuideTarget.corners(s.pose);
            for (int i = 0; i < 4; i++) {
                double[] a = corners[i], b = corners[(i + 1) % 4];
                line.setColor(colour);
                // The rear edge bold, as on the top view: where the rear goes.
                line.setStrokeWidth((i == 0 ? 7 : 4) * d);
                float[] last = null;
                for (int k = 0; k <= EDGE_SAMPLES; k++) {
                    double t = k / (double) EDGE_SAMPLES;
                    float[] p = toView(a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t);
                    if (p != null && last != null)
                        canvas.drawLine(last[0], last[1], p[0], p[1], line);
                    last = p;
                }
            }
            double[] c = GuideTarget.centre(s.pose);
            float[] label = toView(c[0], c[1]);
            if (label != null)
                drawLabel(canvas, chosen == null ? getContext().getString(R.string.guide_pick_choose)
                        : manoeuvreButtons[chosen.ordinal()].getText().toString(), label[0], label[1], chosen == null ? colour : Color.WHITE);
        }
        if (!Float.isNaN(downX)) {
            line.setColor(Color.WHITE);
            line.setStrokeWidth(4 * d);
            canvas.drawLine(downX, downY, moveX, moveY, line);
            canvas.drawCircle(moveX, moveY, 8 * d, line);
        }
        String hint = getContext().getString(s == null
                ? left ? R.string.guide_pick_hint_left : R.string.guide_pick_hint_right
                : R.string.guide_pick_correct);
        // Under the image's top edge sits the panel's safety banner: the hint goes to the bottom.
        drawLabel(canvas, hint, camX + camW / 2f, camY + camH - 24 * d, Color.WHITE);
    }

    private void drawLabel(Canvas canvas, String label, float x, float y, int colour) {
        text.setTextSize(18 * d);
        float w = text.measureText(label) / 2 + 12 * d;
        fill.setColor(0xE010151C);
        canvas.drawRoundRect(x - w, y - 20 * d, x + w, y + 12 * d, 12 * d, 12 * d, fill);
        text.setColor(colour);
        canvas.drawText(label, x, y + 2 * d, text);
    }
}
