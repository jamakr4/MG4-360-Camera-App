package com.drivehub.kamera.birdseye;

/** Pinch zoom of the enlarged panel: the unzoomed point {@code focus} is shown at the box centre,
 *  {@code scale} times larger. The zoomed panel always covers the whole box. No Android types. */
final class PanelZoom {
    static final float MAX_SCALE = 4;
    float scale = 1, focusX, focusY;
    private float left, top, right, bottom;

    void box(float left, float top, float right, float bottom) {
        this.left = left; this.top = top; this.right = right; this.bottom = bottom;
        clamp();
    }
    void reset() { scale = 1; clamp(); }
    boolean zoomed() { return scale > 1.001f; }

    /** Two-finger scale about the screen point (x, y), which stays under the fingers. */
    void scaleBy(float factor, float x, float y) {
        if (!(factor > 0) || Float.isInfinite(factor)) return;
        float cx = (left + right) / 2, cy = (top + bottom) / 2;
        float px = focusX + (x - cx) / scale, py = focusY + (y - cy) / scale;
        scale = Math.max(1, Math.min(MAX_SCALE, scale * factor));
        focusX = px - (x - cx) / scale; focusY = py - (y - cy) / scale;
        clamp();
    }
    /** One-finger drag by (dx, dy) screen pixels: the image follows the finger. */
    void panBy(float dx, float dy) {
        focusX -= dx / scale; focusY -= dy / scale;
        clamp();
    }
    float mapX(float x) { return (left + right) / 2 + (x - focusX) * scale; }
    float mapY(float y) { return (top + bottom) / 2 + (y - focusY) * scale; }

    private void clamp() {
        float hw = (right - left) / (2 * scale), hh = (bottom - top) / (2 * scale);
        focusX = Math.max(left + hw, Math.min(right - hw, focusX));
        focusY = Math.max(top + hh, Math.min(bottom - hh, focusY));
    }
}
