package com.drivehub.kamera.birdseye;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.opengl.GLSurfaceView;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.Button;
import android.widget.ImageButton;
import androidx.constraintlayout.widget.ConstraintLayout;
import com.drivehub.kamera.R;
import com.drivehub.kamera.parking.GuidedParkingView;
import com.drivehub.kamera.parking.PdcOverlayView;
import com.drivehub.kamera.parking.SpotPickerView;
import com.drivehub.kamera.settings.UiPrefs;
import com.drivehub.kamera.side.SideCameraPanel;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 540px wheelcam + 930px single camera + 450px birdseye, uniformly fitted. RHD swaps the outer panels.
 *  A double tap on a panel enlarges it over the whole window; another restores all three.
 *  While enlarged, two fingers zoom the image and one finger then moves it (not the 3D view,
 *  which has its own pinch, nor an active parking guide, which owns its touches).
 *  With guided parking, a double tap on a side camera tile opens that side's space picker
 *  instead ({@link #onSidePick}), which enlarges the main camera panel. */
public final class MainCameraLayout extends ViewGroup {
    /** Panel filling the box, or -1 when all three are shown. */
    private int expanded = -1;
    private final GestureDetector doubleTap;
    private final ScaleGestureDetector pinch;
    private final PanelZoom zoom = new PanelZoom();
    private final int touchSlop;
    private float downX, downY, lastX = Float.NaN, lastY = Float.NaN;
    private boolean panning;
    /** Unzoomed frame each zoomed view had from its own parent, and the zoomed one set here. */
    private final Map<View, int[]> baseFrames = new HashMap<>(), zoomedFrames = new HashMap<>();
    private final Map<ViewGroup, Boolean> clipping = new HashMap<>();
    /** Left (true) or right tile double-tapped; returns true when it took the tap (picker opened or refused). */
    public java.util.function.Predicate<Boolean> onSidePick;

    private final SharedPreferences prefs;
    private boolean rhd;
    private final SharedPreferences.OnSharedPreferenceChangeListener preferencesListener = (p, key) -> {
        if (UiPrefs.KEY_RHD_MODE.equals(key)) post(this::updateRhdMode);
    };

    public MainCameraLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        prefs = UiPrefs.getPrefs(context);
        rhd = UiPrefs.isRhdModeEnabled(prefs);
        doubleTap = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDoubleTap(MotionEvent e) { toggle(e.getX(), e.getY()); return true; }
        });
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector d) { return zoomable(); }
            @Override public boolean onScale(ScaleGestureDetector d) {
                zoom.scaleBy(d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                layoutZoom();
                return true;
            }
        });
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
    }
    // Watches every touch without consuming it: panels keep their swipes, drags and buttons.
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        doubleTap.onTouchEvent(event);
        if (zoomable()) { pinch.onTouchEvent(event); pan(event); }
        return super.dispatchTouchEvent(event);
    }
    /** A pinch, or a drag of a zoomed image, is taken from the panel: a swipe would switch camera. */
    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        return zoomable() && (event.getPointerCount() > 1 || panning);
    }
    private void pan(MotionEvent event) {
        float x = event.getX(), y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = x; downY = lastY = y; panning = false;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                panning = true; // fall through: the anchor changes with the finger count
            case MotionEvent.ACTION_POINTER_UP:
                lastX = lastY = Float.NaN;
                break;
            case MotionEvent.ACTION_MOVE:
                if (event.getPointerCount() != 1 || pinch.isInProgress()) break;
                if (Float.isNaN(lastX)) { lastX = x; lastY = y; break; }
                if (zoom.zoomed() && !panning && Math.hypot(x - downX, y - downY) > touchSlop) panning = true;
                if (panning && zoom.zoomed()) { zoom.panBy(x - lastX, y - lastY); layoutZoom(); }
                lastX = x; lastY = y;
                break;
            default:
                break;
        }
    }
    // Reached only when no panel took the touch (wheel cameras, 2D top view). Keeping it is what
    // delivers the rest of the gesture here: without the first tap's UP, no double tap is seen.
    @Override public boolean onTouchEvent(MotionEvent event) { return true; }
    private void toggle(float x, float y) {
        View target = hit(this, x, y);
        if (target == null || ownsTaps(target, x - target.getLeft(), y - target.getTop())) return;
        // The side panel's two tiles split at its middle (SideCameraPanel: 12-266 and 274-528 of 540).
        if (expanded < 0 && panel(target) == 0 && onSidePick != null
                && onSidePick.test(x - target.getLeft() < target.getWidth() / 2f)) return;
        show(expanded >= 0 ? -1 : panel(target));
    }
    /** Enlarges the panel with this id over the whole window. */
    public void enlarge(int id) {
        for (int i = 0; i < getChildCount(); i++) if (getChildAt(i).getId() == id) show(panel(getChildAt(i)));
    }
    /** All three panels again. */
    public void restore() { if (expanded >= 0) show(-1); }
    private void show(int panel) {
        expanded = panel;
        zoom.reset();
        // Hidden panels lose their surfaces, which stops their camera previews until restored.
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            int visibility = expanded < 0 || panel(child) == expanded ? VISIBLE : INVISIBLE;
            child.setVisibility(visibility);
            showSurfaces(child, visibility);
        }
        requestLayout();
    }
    /** On API 28 a SurfaceView follows only its own visibility, not its parent's: a hidden panel
     *  kept its camera surface on screen, and the rear image showed through the enlarged panel. */
    private static void showSurfaces(View view, int visibility) {
        if (view instanceof SurfaceView) { view.setVisibility(visibility); return; }
        if (!(view instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) showSurfaces(group.getChildAt(i), visibility);
    }
    /** Buttons and an active parking guide keep their own taps. */
    private static boolean ownsTaps(View view, float x, float y) {
        if (view.isClickable() || view instanceof GuidedParkingView && ((GuidedParkingView) view).isGuiding()
                || view instanceof SpotPickerView && ((SpotPickerView) view).isOpen()
                || view instanceof BirdseyeView && ((BirdseyeView) view).ownsDoubleTap()) return true;
        if (!(view instanceof ViewGroup)) return false;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (contains(child, x, y) && ownsTaps(child, x - child.getLeft(), y - child.getTop())) return true;
        }
        return false;
    }
    private static View hit(ViewGroup group, float x, float y) {
        for (int i = group.getChildCount() - 1; i >= 0; i--) if (contains(group.getChildAt(i), x, y)) return group.getChildAt(i);
        return null;
    }
    private static boolean contains(View v, float x, float y) {
        return v.getVisibility() == VISIBLE && x >= v.getLeft() && x < v.getRight() && y >= v.getTop() && y < v.getBottom();
    }
    @Override protected void onFinishInflate() {
        super.onFinishInflate();
        mirrorControls();
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        prefs.registerOnSharedPreferenceChangeListener(preferencesListener);
        updateRhdMode();
    }
    @Override protected void onDetachedFromWindow() {
        prefs.unregisterOnSharedPreferenceChangeListener(preferencesListener);
        super.onDetachedFromWindow();
    }
    private void updateRhdMode() {
        boolean enabled = UiPrefs.isRhdModeEnabled(prefs);
        if (rhd == enabled) return;
        rhd = enabled;
        mirrorControls();
        requestLayout();
    }
    /** Keeps the outer panels' buttons on the outside edges in both layouts. */
    private void mirrorControls() {
        View side = findViewById(R.id.sideCameraPanel), birdseye = findViewById(R.id.birdseyeView);
        if (side instanceof SideCameraPanel) ((SideCameraPanel) side).setControlsMirrored(rhd);
        if (birdseye instanceof BirdseyeView) ((BirdseyeView) birdseye).setControlsMirrored(rhd);
    }
    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
        setMeasuredDimension(width, height);
        MainCameraGeometry g = geometry(width, height);
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i); int[] p = rect(g, child);
            if (child.getId() == R.id.mainCameraPanel) sizeActionButtons(child, p[2]-p[0], p[3]-p[1]);
            child.measure(MeasureSpec.makeMeasureSpec(p[2]-p[0], MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(p[3]-p[1], MeasureSpec.EXACTLY));
        }
    }
    private void sizeActionButtons(View center, int width, int height) {
        Button dashcam = center.findViewById(R.id.btnTriggerEventSave);
        Button test = center.findViewById(R.id.btnRecordTestClip);
        if (dashcam == null || test == null) return;
        // Match the side panel's 640px canvas, 64px buttons and 26px text, independent of density.
        float scale = Math.min(width / 930f, height / 640f);
        ImageButton tow=center.findViewById(R.id.btnTowZoom);
        if(tow!=null) {
            float density=getResources().getDisplayMetrics().density;
            // Same height and corner style as the dashcam button row below.
            int size=Math.max(Math.round(64*scale),Math.round(48*density));
            int icon=Math.min(size,Math.max(Math.round(36*scale),Math.round(24*density)));
            int padding=(size-icon)/2;
            tow.setPadding(padding,padding,padding,padding);
            ConstraintLayout.LayoutParams lp=(ConstraintLayout.LayoutParams)tow.getLayoutParams();
            lp.width=lp.height=size;
            lp.setMarginEnd(Math.round(16*scale));lp.bottomMargin=Math.round(16*scale);
        }
        for (Button button : new Button[]{dashcam, test}) {
            button.setTextSize(TypedValue.COMPLEX_UNIT_PX, 26 * scale);
            int padding = Math.round(22 * scale);
            button.setPadding(padding, 0, padding, 0);
            ConstraintLayout.LayoutParams lp = (ConstraintLayout.LayoutParams) button.getLayoutParams();
            int textWidth = (int) Math.ceil(button.getPaint().measureText(button.getText().toString())) + padding * 2;
            lp.width = Math.min(Math.round(441 * scale), Math.max(Math.round(300 * scale), textWidth));
            lp.height = Math.round(64 * scale);
            lp.setMarginStart(Math.round((button == dashcam ? 16 : 8) * scale));
            lp.setMarginEnd(Math.round((button == dashcam ? 8 : 16) * scale));
            if (button == dashcam) {
                lp.bottomMargin = Math.round(16 * scale);
                lp.goneEndMargin = Math.round(16 * scale);
            }
        }
        sizeTrailerReset(center, dashcam, scale);
    }
    /** Flush above the dashcam button: same left edge, width, height and text size. */
    private void sizeTrailerReset(View center, Button dashcam, float scale) {
        Button reset = center.findViewById(R.id.btnTrailerReset);
        if (reset == null) return;
        ConstraintLayout.LayoutParams dash = (ConstraintLayout.LayoutParams) dashcam.getLayoutParams();
        int padding = Math.round(22 * scale);
        reset.setPadding(padding, 0, padding, 0);
        float text = 26 * scale, min = 20 * scale;
        reset.setTextSize(TypedValue.COMPLEX_UNIT_PX, text);
        String label = reset.getText().toString();
        while (text > min && reset.getPaint().measureText(label) + padding * 2 > dash.width) {
            text -= scale;
            reset.setTextSize(TypedValue.COMPLEX_UNIT_PX, text);
        }
        ConstraintLayout.LayoutParams lp = (ConstraintLayout.LayoutParams) reset.getLayoutParams();
        lp.width = dash.width;
        lp.height = dash.height;
        lp.setMarginStart(dash.getMarginStart());
        lp.bottomMargin = Math.round(16 * scale);
    }
    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        MainCameraGeometry g = geometry(r-l, b-t);
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i); int[] p = rect(g, child);
            child.layout(getPaddingLeft()+p[0], getPaddingTop()+p[1], getPaddingLeft()+p[2], getPaddingTop()+p[3]);
        }
        layoutZoom();
    }
    private View expandedChild() {
        if (expanded < 0) return null;
        for (int i = 0; i < getChildCount(); i++) if (panel(getChildAt(i)) == expanded) return getChildAt(i);
        return null;
    }
    private boolean zoomable() {
        View child = expandedChild();
        return child != null && !(child instanceof BirdseyeView && (((BirdseyeView) child).isThreeD() || ((BirdseyeView) child).isWide())) && !guiding(child);
    }
    private static boolean guiding(View view) {
        if (view instanceof GuidedParkingView) return ((GuidedParkingView) view).isGuiding();
        if (view instanceof SpotPickerView) return ((SpotPickerView) view).isOpen();
        if (!(view instanceof ViewGroup)) return false;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) if (guiding(group.getChildAt(i))) return true;
        return false;
    }
    /** The image surfaces and the PDC drawing that must stay on them; buttons and texts keep their place. */
    private static void zoomTargets(View view, List<View> out) {
        if (view instanceof SurfaceView || view instanceof PdcOverlayView) { out.add(view); return; }
        if (!(view instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) zoomTargets(group.getChildAt(i), out);
    }
    /** Lays the zoomed views out larger, or back at their own frame. A surface is scaled by the
     *  compositor from its unchanged buffer, so the camera stream is never reconfigured. */
    private void layoutZoom() {
        View panel = expandedChild();
        List<View> targets = new ArrayList<>();
        if (panel != null) {
            zoom.box(panel.getLeft(), panel.getTop(), panel.getRight(), panel.getBottom());
            if (!zoomable()) zoom.reset();
            zoomTargets(panel, targets);
        }
        boolean on = panel != null && zoom.zoomed();
        for (Map.Entry<View, int[]> entry : new ArrayList<>(baseFrames.entrySet())) {
            if (on && targets.contains(entry.getKey())) continue;
            restoreFrame(entry.getKey(), entry.getValue());
        }
        if (!on) {
            for (Map.Entry<ViewGroup, Boolean> entry : clipping.entrySet()) entry.getKey().setClipChildren(entry.getValue());
            clipping.clear();
            return;
        }
        for (View target : targets) {
            int[] current = {target.getLeft(), target.getTop(), target.getRight(), target.getBottom()};
            int[] base = baseFrames.get(target);
            // A frame other than the one set here comes from the view's own parent: it is the new base.
            if (base == null || !java.util.Arrays.equals(current, zoomedFrames.get(target))) {
                base = current;
                baseFrames.put(target, base);
                if (fixesBuffer(target)) ((SurfaceView) target).getHolder().setFixedSize(base[2] - base[0], base[3] - base[1]);
            }
            int ox = 0, oy = 0;
            for (ViewParent p = target.getParent(); p instanceof View && p != this; p = p.getParent()) {
                ox += ((View) p).getLeft(); oy += ((View) p).getTop();
                if (p instanceof ViewGroup && !clipping.containsKey(p)) {
                    clipping.put((ViewGroup) p, ((ViewGroup) p).getClipChildren());
                    ((ViewGroup) p).setClipChildren(false);
                }
            }
            if (!clipping.containsKey(this)) { clipping.put(this, getClipChildren()); setClipChildren(false); }
            int[] frame = {
                    Math.round(zoom.mapX(ox + base[0])) - ox, Math.round(zoom.mapY(oy + base[1])) - oy,
                    Math.round(zoom.mapX(ox + base[2])) - ox, Math.round(zoom.mapY(oy + base[3])) - oy};
            zoomedFrames.put(target, frame);
            target.layout(frame[0], frame[1], frame[2], frame[3]);
        }
    }
    private void restoreFrame(View view, int[] base) {
        int[] current = {view.getLeft(), view.getTop(), view.getRight(), view.getBottom()};
        if (java.util.Arrays.equals(current, zoomedFrames.get(view))) view.layout(base[0], base[1], base[2], base[3]);
        if (fixesBuffer(view)) ((SurfaceView) view).getHolder().setSizeFromLayout();
        baseFrames.remove(view);
        zoomedFrames.remove(view);
    }
    /** These buffers follow the layout, so a zoom would resize them; the side cameras fix their own. */
    private static boolean fixesBuffer(View view) {
        return view instanceof GLSurfaceView || view.getId() == R.id.surfaceView;
    }
    private MainCameraGeometry geometry(int width, int height) {
        return new MainCameraGeometry(width-getPaddingLeft()-getPaddingRight(), height-getPaddingTop()-getPaddingBottom(), rhd);
    }
    private static final int[] REFERENCE_WIDTH = {540, 930, 450};
    /** The enlarged panel keeps its 640-high reference shape, centred: camera images would otherwise
     *  stretch. The top view projects any shape (3D, and 2D with a ground grid of the view's shape), so it takes it all. */
    private int[] rect(MainCameraGeometry g, View child) {
        int panel = panel(child);
        if (panel != expanded) return g.panels[panel];
        int w = getMeasuredWidth() - getPaddingLeft() - getPaddingRight(), h = getMeasuredHeight() - getPaddingTop() - getPaddingBottom();
        if (child instanceof BirdseyeView) return new int[]{0, 0, w, h};
        // The space picker keeps the image's shape (the surface's own ratio) and puts its buttons beside it.
        if (child.getId() == R.id.mainCameraPanel && guiding(child)) return new int[]{0, 0, w, h};
        double s = Math.min(w / (double) REFERENCE_WIDTH[panel], h / 640.0);
        int pw = (int) Math.round(REFERENCE_WIDTH[panel] * s), ph = (int) Math.round(640 * s);
        return new int[]{(w - pw) / 2, (h - ph) / 2, (w - pw) / 2 + pw, (h - ph) / 2 + ph};
    }
    private int panel(View child) {
        return child.getId() == R.id.sideCameraPanel ? 0 : child.getId() == R.id.birdseyeView ? 2 : 1;
    }
}
