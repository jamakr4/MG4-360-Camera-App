package com.drivehub.kamera.birdseye;

import android.content.Context;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import androidx.constraintlayout.widget.ConstraintLayout;
import com.drivehub.kamera.R;
import com.drivehub.kamera.parking.GuidedParkingView;

/** 540px wheelcam + 930px single camera + 450px birdseye, uniformly fitted.
 *  A double tap on a panel enlarges it over the whole window; another restores all three. */
public final class MainCameraLayout extends ViewGroup {
    /** Panel filling the box, or -1 when all three are shown. */
    private int expanded = -1;
    private final GestureDetector doubleTap;

    public MainCameraLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        doubleTap = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDoubleTap(MotionEvent e) { toggle(e.getX(), e.getY()); return true; }
        });
    }
    // Watches every touch without consuming it: panels keep their swipes, drags and buttons.
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        doubleTap.onTouchEvent(event);
        return super.dispatchTouchEvent(event);
    }
    // Reached only when no panel took the touch (wheel cameras, 2D top view). Keeping it is what
    // delivers the rest of the gesture here: without the first tap's UP, no double tap is seen.
    @Override public boolean onTouchEvent(MotionEvent event) { return true; }
    private void toggle(float x, float y) {
        View target = hit(this, x, y);
        if (target == null || ownsTaps(target, x - target.getLeft(), y - target.getTop())) return;
        expanded = expanded >= 0 ? -1 : panel(target);
        // Hidden panels lose their surfaces, which stops their camera previews until restored.
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            child.setVisibility(expanded < 0 || panel(child) == expanded ? VISIBLE : INVISIBLE);
        }
        requestLayout();
    }
    /** Buttons and an active parking guide keep their own taps. */
    private static boolean ownsTaps(View view, float x, float y) {
        if (view.isClickable() || view instanceof GuidedParkingView && ((GuidedParkingView) view).isGuiding()) return true;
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
    }
    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        MainCameraGeometry g = geometry(r-l, b-t);
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i); int[] p = rect(g, child);
            child.layout(getPaddingLeft()+p[0], getPaddingTop()+p[1], getPaddingLeft()+p[2], getPaddingTop()+p[3]);
        }
    }
    private MainCameraGeometry geometry(int width, int height) {
        return new MainCameraGeometry(width-getPaddingLeft()-getPaddingRight(), height-getPaddingTop()-getPaddingBottom());
    }
    private static final int[] REFERENCE_WIDTH = {540, 930, 450};
    /** The enlarged panel keeps its 640-high reference shape, centred: camera images and the 2D
     *  ground mesh would otherwise stretch. The 3D view projects any shape, so it takes it all. */
    private int[] rect(MainCameraGeometry g, View child) {
        int panel = panel(child);
        if (panel != expanded) return g.panels[panel];
        int w = getMeasuredWidth() - getPaddingLeft() - getPaddingRight(), h = getMeasuredHeight() - getPaddingTop() - getPaddingBottom();
        if (child instanceof BirdseyeView && ((BirdseyeView) child).isThreeD()) return new int[]{0, 0, w, h};
        double s = Math.min(w / (double) REFERENCE_WIDTH[panel], h / 640.0);
        int pw = (int) Math.round(REFERENCE_WIDTH[panel] * s), ph = (int) Math.round(640 * s);
        return new int[]{(w - pw) / 2, (h - ph) / 2, (w - pw) / 2 + pw, (h - ph) / 2 + ph};
    }
    private int panel(View child) {
        return child.getId() == R.id.sideCameraPanel ? 0 : child.getId() == R.id.birdseyeView ? 2 : 1;
    }
}
