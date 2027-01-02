package com.drivehub.kamera.side;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.core.view.ViewCompat;

import com.drivehub.kamera.R;
import com.drivehub.kamera.settings.UiPrefs;
import java.util.function.Consumer;

/** The 540 x 640 reference module, scaled uniformly in physical pixels. */
public final class SideCameraPanel extends ViewGroup {
    private final SharedPreferences prefs;
    private final SideCameraView cameraView;
    private final SideGuideOverlay guides;
    private final TextView leftFailure, rightFailure;
    private final Button wheelsButton, sidesButton;
    private boolean wheels;
    private boolean displaying;
    private boolean closing;
    private boolean controlsMirrored;
    private AdvancedWheelProjection advanced;
    private final SharedPreferences.OnSharedPreferenceChangeListener preferencesListener = (p, key) -> {
        if (UiPrefs.KEY_MAIN_SIDE_CAMERA_WHEELS.equals(key) || UiPrefs.KEY_ACCENT_COLOR.equals(key)) {
            updateMode();
        } else if (UiPrefs.KEY_PARKING_FRONT_WHEEL_ALIGNMENT.equals(key)
                || UiPrefs.KEY_PARKING_REAR_WHEEL_ALIGNMENT.equals(key)
                || UiPrefs.KEY_PARKING_FRONT_WHEEL_MODE.equals(key)
                || UiPrefs.KEY_PARKING_REAR_WHEEL_MODE.equals(key)
                || UiPrefs.KEY_PARKING_SIDE_CORRECTION.equals(key)
                || UiPrefs.KEY_PARKING_HIGHLIGHT_MISSING_AREAS.equals(key)
                || UiPrefs.KEY_DEV_PARKING_FRONT_WHEEL_ANGLE.equals(key)
                || UiPrefs.KEY_DEV_PARKING_REAR_WHEEL_ANGLE.equals(key)) {
            updateWheelAlignment();
        } else if (UiPrefs.KEY_OEM_AVM_ACTIVE.equals(key) || UiPrefs.KEY_OEM_AVM_COEXIST.equals(key) || UiPrefs.KEY_OEM_MANUAL_VISIT.equals(key) || UiPrefs.KEY_EXTERNAL_CAMERA_PAUSED.equals(key)
                || UiPrefs.KEY_OEM_CAMERA_ACCESS_BLOCKED.equals(key)) {
            updateOemState();
        }
    };

    public SideCameraPanel(Context context, AttributeSet attrs) {
        super(context, attrs);
        setBackgroundColor(Color.BLACK);
        LayoutInflater.from(context).inflate(R.layout.view_side_cameras, this, true);
        prefs = UiPrefs.getPrefs(context);
        createProjectionLoader();
        cameraView = findViewById(R.id.sideCameraView);
        guides = findViewById(R.id.sideGuides);
        leftFailure = findViewById(R.id.leftCameraFailure);
        rightFailure = findViewById(R.id.rightCameraFailure);
        wheelsButton = findViewById(R.id.modeWheels);
        sidesButton = findViewById(R.id.modeSides);
        cameraView.setListener(mask -> {
            if (closing) return;
            leftFailure.setVisibility((mask & 1) != 0 ? VISIBLE : GONE);
            rightFailure.setVisibility((mask & 2) != 0 ? VISIBLE : GONE);
        });
        wheelsButton.setOnClickListener(v -> selectMode(true));
        sidesButton.setOnClickListener(v -> selectMode(false));
        updateMode();
        updateWheelAlignment();
    }

    /** Mirrors the buttons only; the left and right camera images keep their places. */
    public void setControlsMirrored(boolean mirrored) {
        if (controlsMirrored == mirrored) return;
        controlsMirrored = mirrored;
        requestLayout();
    }

    public void resumeDisplay() {
        closing = false;
        displaying=true;if(advanced==null)createProjectionLoader();
        prefs.registerOnSharedPreferenceChangeListener(preferencesListener);
        updateMode();
        updateWheelAlignment();
        updateOemState();
        cameraView.resumeDisplay();
        guides.resumeDisplay();
    }

    public void prepareForClose(Consumer<SurfaceView> capture) {
        closing = true;
        cameraView.captureVisibleSides(capture);
    }

    public void pauseDisplay() {
        displaying=false;if(advanced!=null)advanced.setActive(false);
        prefs.unregisterOnSharedPreferenceChangeListener(preferencesListener);
        cameraView.pauseDisplay();
        guides.pauseDisplay();
    }

    /** The mirror-width path in D over the side tiles, while they show the corrected ground strip. */
    public void bindGuides(java.util.function.Supplier<com.drivehub.kamera.birdseye.RivelaScene> scene,
            java.util.function.LongFunction<com.drivehub.kamera.steering.SteeringGuidance.Frame> guidance) {
        guides.bind(scene,guidance,()->!wheels&&UiPrefs.isParkingSideCorrectionEnabled(prefs)&&advanced!=null&&advanced.ready());
    }

    private void selectMode(boolean value) {
        prefs.edit().putBoolean(UiPrefs.KEY_MAIN_SIDE_CAMERA_WHEELS, value).apply();
        updateMode();
    }

    private void updateMode() {
        wheels = prefs.getBoolean(UiPrefs.KEY_MAIN_SIDE_CAMERA_WHEELS, false);
        cameraView.setWheelsMode(wheels);
        styleButton(wheelsButton, wheels);
        styleButton(sidesButton, !wheels);
        updateProjectionState();
    }

    private void updateOemState() {
        boolean yielded = UiPrefs.isOemCameraAccessBlocked(prefs);
        leftFailure.setText(yielded ? R.string.side_camera_oem_paused : R.string.side_camera_left_missing);
        rightFailure.setText(yielded ? R.string.side_camera_oem_paused : R.string.side_camera_right_missing);
        cameraView.yieldToOem(yielded);
        updateProjectionState();
    }

    private void updateWheelAlignment() {
        SideCameraNative.setWheelRendering(UiPrefs.getParkingWheelMode(prefs,true).code,
                UiPrefs.getParkingWheelMode(prefs,false).code,
                UiPrefs.getDevParkingFrontWheelAngle(prefs), UiPrefs.getDevParkingRearWheelAngle(prefs));
        SideCameraNative.setSideCorrection(UiPrefs.isParkingSideCorrectionEnabled(prefs));
        SideCameraNative.setHighlightMissingAreas(UiPrefs.isParkingHighlightMissingAreasEnabled(prefs));
        updateProjectionState();
    }

    private void createProjectionLoader(){
        advanced = AdvancedWheelProjection.forView(getContext());
    }
    private void updateProjectionState(){
        if(advanced!=null)advanced.setActive(displaying&&!UiPrefs.isOemCameraAccessBlocked(prefs)
                &&AdvancedWheelProjection.requested(prefs));
    }
    @Override protected void onDetachedFromWindow(){if(advanced!=null){advanced.close();advanced=null;}super.onDetachedFromWindow();}

    private void styleButton(Button button, boolean selected) {
        int accent = UiPrefs.getAccentColorInt(prefs);
        GradientDrawable background = new GradientDrawable();
        background.setColor(selected ? accent : Color.TRANSPARENT);
        background.setCornerRadius(8 * getResources().getDisplayMetrics().density);
        background.setStroke(Math.max(1, Math.round(getResources().getDisplayMetrics().density)), accent);
        button.setBackgroundTintList(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), background, null));
        button.setTextColor(selected ? (UiPrefs.isLightColor(accent) ? 0xFF111111 : Color.WHITE) : accent);
        button.setSelected(selected);
        ViewCompat.setStateDescription(button,
                getContext().getString(selected ? R.string.side_camera_selected : R.string.side_camera_not_selected));
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
        setMeasuredDimension(width, height);
        float scale = Math.min(width / 540f, height / 640f);
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            int[] rect = bounds(child.getId());
            child.measure(MeasureSpec.makeMeasureSpec(Math.round(rect[2] * scale), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(Math.round(rect[3] * scale), MeasureSpec.EXACTLY));
            if (child instanceof TextView) {
                ((TextView) child).setTextSize(TypedValue.COMPLEX_UNIT_PX, 26 * scale);
            } else if (child.getId() == R.id.btnClose || child.getId() == R.id.btnSettings || child.getId() == R.id.btnDashcamReview) {
                int padding = Math.round((child.getId() == R.id.btnClose ? 8 : 12) * scale);
                child.setPadding(padding, padding, padding, padding);
            }
        }
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        float scale = Math.min((r - l) / 540f, (b - t) / 640f);
        int offsetX = Math.round(((r - l) - 540 * scale) / 2);
        int offsetY = Math.round(((b - t) - 640 * scale) / 2);
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            int[] rect = bounds(child.getId());
            boolean mirror = controlsMirrored && (child instanceof Button || child instanceof ImageButton);
            int x = offsetX + Math.round((mirror ? 540 - rect[0] - rect[2] : rect[0]) * scale);
            int y = offsetY + Math.round(rect[1] * scale);
            child.layout(x, y, x + child.getMeasuredWidth(), y + child.getMeasuredHeight());
        }
    }

    private int[] bounds(int id) {
        // Keep the close hit target inside the header, above the first camera tile at y=76.
        if (id == R.id.btnClose) return new int[]{12, 0, 64, 64};
        if (id == R.id.btnDashcamReview) return new int[]{88, 0, 64, 64};
        // The settings icon shares the mode buttons' top/bottom edges and has a wide hit area.
        if (id == R.id.btnSettings) return new int[]{12, 560, 112, 64};
        if (id == R.id.modeWheels) return new int[]{140, 560, 188, 64};
        if (id == R.id.modeSides) return new int[]{336, 560, 188, 64};
        if (id == R.id.leftCameraFailure) return new int[]{12, 76, 254, 456};
        if (id == R.id.rightCameraFailure) return new int[]{274, 76, 254, 456};
        if (id == R.id.sideGuides) return new int[]{12, 76, 516, 456};
        return new int[]{0, 0, 540, 640};
    }
}
