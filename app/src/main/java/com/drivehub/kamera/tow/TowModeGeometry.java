package com.drivehub.kamera.tow;

/** Normalized unmirrored input rectangle, shared by native output and the PDC projection. */
public final class TowModeGeometry {
    public static final TowModeGeometry FULL = new TowModeGeometry(0, 0, 1, 1);
    public static final TowModeGeometry FOCUSED = new TowModeGeometry(.25f, .5f, .5f, .5f);
    public final float left, top, width, height;

    private TowModeGeometry(float left, float top, float width, float height) {
        this.left = left; this.top = top; this.width = width; this.height = height;
    }

    /** Crop first, then mirror horizontally, matching the native rear output. */
    public float[] imageToView(float u, float v, int viewWidth, int viewHeight) {
        return new float[]{((719 - u) / 720f - (1 - left - width)) * viewWidth / width,
                (v / 480f - top) * viewHeight / height};
    }
}
