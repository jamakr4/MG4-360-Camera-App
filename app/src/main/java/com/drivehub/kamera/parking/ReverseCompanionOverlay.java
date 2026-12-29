package com.drivehub.kamera.parking;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import com.drivehub.kamera.rivela.PdcBars;

/**
 * Test companion drawn above the OEM rear view while Allow OEM keeps the cameras with it.
 * It needs no camera: like an EVS client adding virtual elements to the stock image, it
 * only shows what this app reads (front and rear PDC) so new parking features can be
 * checked against the OEM screen in the same reverse manoeuvre. Not touchable, so the
 * OEM controls under it keep working.
 */
public final class ReverseCompanionOverlay {
    private static final String TAG = "ReverseCompanion";
    private final Context context;
    private final WindowManager windowManager;
    private CompanionView view;
    private PdcReader reader;

    public ReverseCompanionOverlay(Context context) {
        this.context = context.getApplicationContext();
        windowManager = (WindowManager) this.context.getSystemService(Context.WINDOW_SERVICE);
    }

    /** Main thread. Safe to call on every gear sample. */
    public void update(boolean show) {
        if (show)
            show();
        else
            hide();
    }

    private void show() {
        if (view != null || windowManager == null)
            return;
        CompanionView created = new CompanionView(context);
        float density = context.getResources().getDisplayMetrics().density;
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(Math.round(240 * density),
                Math.round(330 * density), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        params.x = Math.round(12 * density);
        params.y = Math.round(12 * density);
        try {
            windowManager.addView(created, params);
        } catch (RuntimeException failure) {
            Log.w(TAG, "Reverse companion unavailable", failure);
            return;
        }
        view = created;
        reader = new PdcReader(context, created::setSnapshot);
        reader.start();
    }

    private void hide() {
        if (reader != null) {
            reader.close();
            reader = null;
        }
        if (view != null) {
            try {
                windowManager.removeView(view);
            } catch (RuntimeException failure) {
                Log.w(TAG, "Reverse companion already gone", failure);
            }
            view = null;
        }
    }

    /** Top-down car with four front and four rear sectors, coloured like PdcBars. */
    static final class CompanionView extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private PdcSnapshot snapshot = PdcSnapshot.EMPTY;

        CompanionView(Context context) {
            super(context);
            text.setColor(Color.WHITE);
            text.setTextAlign(Paint.Align.CENTER);
            text.setTextSize(16 * getResources().getDisplayMetrics().scaledDensity);
        }

        void setSnapshot(PdcSnapshot value) {
            snapshot = value;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight(), d = getResources().getDisplayMetrics().density;
            fill.setColor(0xC0000000);
            rect.set(0, 0, w, h);
            canvas.drawRoundRect(rect, 12 * d, 12 * d, fill);
            float carW = w * 0.34f, carH = h * 0.42f, cx = w / 2, cy = h / 2;
            fill.setColor(0xFF5A6068);
            rect.set(cx - carW / 2, cy - carH / 2, cx + carW / 2, cy + carH / 2);
            canvas.drawRoundRect(rect, 14 * d, 14 * d, fill);
            PdcSnapshot s = snapshot;
            float bandH = 14 * d, gap = 8 * d, sector = (w - 16 * d) / 4;
            for (int i = 0; i < 4; i++) {
                float left = 8 * d + i * sector + 2 * d, right = left + sector - 4 * d;
                drawSector(canvas, s.frontSpatialLevels()[i], left, cy - carH / 2 - gap - bandH, right, bandH);
                drawSector(canvas, s.spatialLevels()[i], left, cy + carH / 2 + gap, right, bandH);
            }
            float line = text.getTextSize() * 1.2f;
            canvas.drawText(label("F", s.frontClosestCm, s.hasFrontSectors()), cx, line, text);
            canvas.drawText(label("R", s.closestCm, s.hasSectors()), cx, h - line / 2, text);
            boolean replay = ManoeuvreReplay.active();
            canvas.drawText(replay ? "REPLAY" : "EVSuite test", cx, cy - text.getTextSize() / 2, text);
            canvas.drawText(ManoeuvreRecorder.odometry().summary(), cx, cy + text.getTextSize(), text);
        }

        private void drawSector(Canvas canvas, int level, float left, float top, float right, float height) {
            int band = PdcBars.band(level);
            fill.setColor(band < 0 ? 0x40FFFFFF : PdcBars.BAND_COLOR[band]);
            canvas.drawRect(left, top, right, top + height, fill);
        }

        static String label(String side, int cm, boolean available) {
            if (!available)
                return side + ": no data";
            return cm > 0 ? side + ": " + cm + " cm" : side + ": --";
        }
    }
}
