package com.drivehub.kamera.birdseye;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageButton;
import androidx.constraintlayout.widget.ConstraintLayout;
import com.drivehub.kamera.R;
import com.drivehub.kamera.settings.UiPrefs;
import com.drivehub.kamera.side.SideCameraPanel;

/** 540px wheelcam + 930px single camera + 450px birdseye, uniformly fitted. RHD swaps the outer panels. */
public final class MainCameraLayout extends ViewGroup {
    private final SharedPreferences prefs;
    private boolean rhd;
    private final SharedPreferences.OnSharedPreferenceChangeListener preferencesListener = (p, key) -> {
        if (UiPrefs.KEY_RHD_MODE.equals(key)) post(this::updateRhdMode);
    };
    public MainCameraLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        prefs = UiPrefs.getPrefs(context);
        rhd = UiPrefs.isRhdModeEnabled(prefs);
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
            View child = getChildAt(i); int[] p = g.panels[panel(child)];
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
            View child = getChildAt(i); int[] p = g.panels[panel(child)];
            child.layout(getPaddingLeft()+p[0], getPaddingTop()+p[1], getPaddingLeft()+p[2], getPaddingTop()+p[3]);
        }
    }
    private MainCameraGeometry geometry(int width, int height) {
        return new MainCameraGeometry(width-getPaddingLeft()-getPaddingRight(), height-getPaddingTop()-getPaddingBottom(), rhd);
    }
    private int panel(View child) {
        return child.getId() == R.id.sideCameraPanel ? 0 : child.getId() == R.id.birdseyeView ? 2 : 1;
    }
}
