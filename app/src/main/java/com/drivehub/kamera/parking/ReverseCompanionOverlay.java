package com.drivehub.kamera.parking;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.util.Log;
import java.util.List;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import com.drivehub.kamera.birdseye.BirdseyeCarArtwork;
import com.drivehub.kamera.birdseye.BirdseyeCarColor;
import com.drivehub.kamera.settings.UiPrefs;
import com.drivehub.kamera.helper.vehiclesensors.VehicleSpeedReader;
import com.drivehub.kamera.rivela.CarFrame;
import com.drivehub.kamera.rivela.PdcBars;
import com.drivehub.kamera.steering.SteeringModel;
import com.drivehub.kamera.steering.SteeringReader;
import com.drivehub.kamera.steering.SteeringSnapshot;
import com.drivehub.kamera.steering.VehicleGeometry;

/**
 * Reverse companion drawn above the OEM rear view while Allow OEM keeps the cameras with it.
 * It needs no camera: a top view of the car with the path the steering will take it along
 * in reverse, and the PDC arcs at their distance, beside the stock image. Not touchable,
 * so the OEM controls under it keep working.
 */
public final class ReverseCompanionOverlay {
    private static final String TAG = "ReverseCompanion";
    /**
     * Top of both windows, below the vendor's top strip: an app gets w1778dp h640dp of the
     * 1920x720 panel (measured on SWI68), so anything above 80dp is drawn under that strip.
     */
    private static final int TOP_DP = 80 + 8;
    /** Panel palette: a dark slate gradient with a hairline edge, like the OEM cards around it. */
    private static final int PANEL_TOP = 0xF21C232C, PANEL_BOTTOM = 0xF20A0D11, PANEL_EDGE = 0x33FFFFFF;
    private final Context context;
    private final WindowManager windowManager;
    private CompanionView view;
    private PdcReader reader;
    private SteeringReader steering;
    /** The view's window is on screen; isAttachedToWindow lags addView by a traversal. */
    private boolean onScreen;
    /** Where the top view goes: the centre screen, or the driver's cluster (Dev switch). */
    private WindowManager viewWindows;
    private boolean onCluster;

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

    /** After entering R the MG4 rear PDC reads 0 for ~0.8-1.0 s even with an obstacle (2026-12-09). */
    static final long PDC_SETTLE_MS = 1200;

    /** True while R is younger than [PDC_SETTLE_MS] and no rear sector has reported anything yet. */
    static boolean pdcSettling(long reverseSinceMs, long nowMs, int[] rearLevels) {
        if (reverseSinceMs < 0 || nowMs - reverseSinceMs >= PDC_SETTLE_MS) return false;
        for (int level : rearLevels) if (level > 0) return false;
        return true;
    }

    private void show() {
        if (windowManager == null)
            return;
        if (view != null) {
            if (!onScreen)
                addWindows(view);
            return;
        }
        // The screen is chosen once per view: the Dev switch closes the view to move it.
        Context target = context;
        viewWindows = windowManager;
        onCluster = false;
        if (UiPrefs.isDevReverseCompanionOnCluster(UiPrefs.getPrefs(context))) {
            android.view.Display cluster = com.drivehub.kamera.camera.IpkCameraOverlay.clusterDisplay(
                    (android.hardware.display.DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE));
            if (cluster != null) {
                target = context.createDisplayContext(cluster);
                viewWindows = (WindowManager) target.getSystemService(Context.WINDOW_SERVICE);
                onCluster = viewWindows != null;
            }
            if (!onCluster) {
                Log.w(TAG, "No cluster display: companion stays on the centre screen");
                viewWindows = windowManager;
            }
        }
        CompanionView created = new CompanionView(target);
        if (!addWindows(created))
            return;
        view = created;
        reader = new PdcReader(context, created::setSnapshot);
        reader.start();
        steering = new SteeringReader(context, created::setSteering);
        steering.start();
    }

    private boolean addWindows(CompanionView created) {
        android.util.DisplayMetrics metrics = created.getResources().getDisplayMetrics();
        float density = metrics.density;
        // On the cluster: centred between the dials, never taller than the screen.
        int height = Math.round(330 * density);
        if (onCluster)
            height = Math.min(height, metrics.heightPixels - Math.round(16 * density));
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(Math.round(240 * density),
                height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        if (onCluster) {
            params.gravity = Gravity.CENTER;
        } else {
            params.gravity = Gravity.TOP | Gravity.START;
            params.x = Math.round(12 * density);
            params.y = Math.round(TOP_DP * density);
        }
        try {
            viewWindows.addView(created, params);
        } catch (RuntimeException failure) {
            Log.w(TAG, "Reverse companion unavailable", failure);
            return false;
        }
        onScreen = true;
        return true;
    }

    /** Takes the view off the screen; its readers stay alive. */
    private void removeWindows() {
        if (view != null && onScreen) {
            onScreen = false;
            try {
                viewWindows.removeView(view);
            } catch (RuntimeException failure) {
                Log.w(TAG, "Reverse companion already gone", failure);
            }
        }
    }

    private void hide() {
        removeWindows();
        if (steering != null) {
            steering.close();
            steering = null;
        }
        if (reader != null) {
            reader.close();
            reader = null;
        }
        view = null;
    }

    /**
     * Top view: the car, the path its rear corners will sweep over the next metres in reverse at the
     * current steering angle, and the PDC arcs at their measured distance. Millimetres in the car
     * frame (centre of the body, X right, Y rear) are scaled to the panel.
     */
    static final class CompanionView extends View {
        /** How far back the path is drawn. */
        static final double PATH_MM = 3000;
        private static final double FRONT_MARGIN_MM = 1400, SIDE_SPAN_MM = 3400;
        private static final VehicleGeometry CAR = VehicleGeometry.MG4;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG),
                text = new Paint(Paint.ANTI_ALIAS_FLAG), artPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final RectF rect = new RectF();
        private final Path path = new Path();
        private final CarFrame frame = new CarFrame(0, 0, CAR.lengthMm, CAR.widthMm);
        private final SteeringModel steering = new SteeringModel();
        private final ParkingScene scene = new ParkingScene();
        private PdcSnapshot snapshot = PdcSnapshot.EMPTY;
        private SteeringSnapshot wheel = SteeringSnapshot.EMPTY;
        private float scale, originX, originY;
        /** The app's MG4 top view in the chosen paint; null until decoded, or when absent. */
        private Bitmap art;
        private Shader panelShader;
        private float panelShaderHeight = -1;
        private final RectF artBody = new RectF();

        CompanionView(Context context) {
            super(context);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            text.setTextAlign(Paint.Align.CENTER);
            text.setFakeBoldText(true);
            BirdseyeCarColor colour = UiPrefs.getBirdseyeCarColor(UiPrefs.getPrefs(context));
            AssetManager assets = context.getAssets();
            new Thread(() -> {
                RectF body = new RectF();
                Bitmap decoded = BirdseyeCarArtwork.canvasTopView(assets, colour, 4, body);
                if (decoded != null)
                    post(() -> {
                        artBody.set(body);
                        art = decoded;
                        invalidate();
                    });
            }, "CompanionCar").start();
        }

        void setSnapshot(PdcSnapshot value) {
            snapshot = value;
            boolean replay = ManoeuvreReplay.active();
            float speed = replay ? ManoeuvreReplay.speedKmh() : VehicleSpeedReader.readSpeedKmhOrNaN();
            boolean wasReverse = reverse;
            reverse = replay ? ManoeuvreReplay.gear() == ManoeuvreOdometry.REVERSE_GEAR
                    : com.drivehub.kamera.signal.SignalService.isReverseActive();
            if (!reverse) reverseSinceMs = -1;
            else if (!wasReverse || reverseSinceMs < 0) reverseSinceMs = android.os.SystemClock.elapsedRealtime();
            scene.move(android.os.SystemClock.elapsedRealtime(), speed, steeringDegrees(replay), reverse);
            scene.sense(ParkingScene.pdcPoints(value.spatialLevels(), value.closestCm, false));
            scene.sense(ParkingScene.pdcPoints(value.frontSpatialLevels(), value.frontClosestCm, true));
            invalidate();
        }

        private float steeringDegrees(boolean replay) {
            return replay ? ManoeuvreReplay.steerDeg()
                    : wheel.fresh(android.os.SystemClock.elapsedRealtime()) ? wheel.rawDegrees : Float.NaN;
        }

        private boolean reverse = false;
        /** When R began, or -1 outside R: the rear sensors read 0 for about a second after. */
        private long reverseSinceMs = -1;
        void setSteering(SteeringSnapshot value) {
            wheel = value;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight(), d = getResources().getDisplayMetrics().density;
            if (panelShaderHeight != h) {
                panelShader = new LinearGradient(0, 0, 0, h, PANEL_TOP, PANEL_BOTTOM, Shader.TileMode.CLAMP);
                panelShaderHeight = h;
            }
            fill.setShader(panelShader);
            rect.set(0, 0, w, h);
            canvas.drawRoundRect(rect, 20 * d, 20 * d, fill);
            fill.setShader(null);
            stroke.setColor(PANEL_EDGE);
            stroke.setStrokeWidth(d);
            rect.inset(d / 2, d / 2);
            canvas.drawRoundRect(rect, 20 * d, 20 * d, stroke);
            scale = (float) Math.min(w / SIDE_SPAN_MM, h / (FRONT_MARGIN_MM + CAR.lengthMm + PATH_MM + 300));
            originX = w / 2;
            originY = (float) (h / 2 - scale * (PATH_MM - FRONT_MARGIN_MM + 300) / 2);
            boolean replay = ManoeuvreReplay.active();
            SteeringModel.Solution pose = steering.solve(steeringDegrees(replay));
            List<double[]> obstacles = scene.remembered();
            fill.setColor(0xFF8A939E);
            for (double[] p : obstacles)
                canvas.drawCircle(x(p[0]), y(p[1]), 2.5f * d, fill);
            double contact = pose.valid ? ParkingScene.contactMm(pose.curvaturePerMm, obstacles, PATH_MM) : Double.NaN;
            PdcSnapshot s = snapshot;
            boolean settling = pdcSettling(reverseSinceMs, android.os.SystemClock.elapsedRealtime(), s.spatialLevels());
            if (pose.valid)
                drawPath(canvas, pose.curvaturePerMm, contact, settling, d);
            drawBars(canvas, s.frontSpatialLevels(), s.frontClosestCm, true);
            drawBars(canvas, s.spatialLevels(), s.closestCm, false);
            drawCar(canvas, pose, d);
            text.setTextSize(30 * d);
            if (s.closestCm > 0) {
                int band = PdcBars.band(minLevel(s.spatialLevels()));
                text.setColor(band < 0 ? Color.WHITE : PdcBars.BAND_COLOR[band]);
                String number = Integer.toString(s.closestCm), unit = " cm";
                float numberW = text.measureText(number);
                text.setTextSize(15 * d);
                float unitW = text.measureText(unit);
                float start = w / 2 - (numberW + unitW) / 2;
                text.setTextAlign(Paint.Align.LEFT);
                canvas.drawText(unit, start + numberW, 36 * d, text);
                text.setTextSize(30 * d);
                canvas.drawText(number, start, 36 * d, text);
                text.setTextAlign(Paint.Align.CENTER);
            }
            text.setTextSize(13 * d);
            text.setColor(0xB3FFFFFF);
            if (replay)
                canvas.drawText("REPLAY", w / 2, h - 10 * d, text);
            else if (!pose.valid)
                canvas.drawText("steering unavailable", w / 2, h - 10 * d, text);
        }

        private void drawPath(Canvas canvas, double curvaturePerMm, double contactMm, boolean settling, float d) {
            int n = 24;
            double y = frame.rear(), half = CAR.widthMm / 2, axleY = CAR.rearAxleY(0);
            double[] left = reverseSweep(curvaturePerMm, -half, y, axleY, PATH_MM, n);
            double[] right = reverseSweep(curvaturePerMm, half, y, axleY, PATH_MM, n);
            path.reset();
            path.moveTo(x(left[0]), y(left[1]));
            for (int i = 1; i <= n; i++)
                path.lineTo(x(left[2 * i]), y(left[2 * i + 1]));
            for (int i = n; i >= 0; i--)
                path.lineTo(x(right[2 * i]), y(right[2 * i + 1]));
            path.close();
            boolean hit = !Double.isNaN(contactMm);
            // Not green while the sensors are still waking: 0 then means "not read yet", not "clear".
            int colour = hit ? 0xFFFF3B30 : settling ? 0xFF9AA0A6 : 0xFF34C759;
            float near = y(frame.rear()), far = y(frame.rear() + PATH_MM);
            fill.setShader(new LinearGradient(0, near, 0, far, colour & 0x66FFFFFF, colour & 0x00FFFFFF,
                    Shader.TileMode.CLAMP));
            canvas.drawPath(path, fill);
            fill.setShader(null);
            stroke.setColor(colour & 0xE6FFFFFF);
            stroke.setStrokeWidth(2.5f * d);
            for (double[] side : new double[][] { left, right }) {
                path.reset();
                path.moveTo(x(side[0]), y(side[1]));
                for (int i = 1; i <= n; i++)
                    path.lineTo(x(side[2 * i]), y(side[2 * i + 1]));
                canvas.drawPath(path, stroke);
            }
            stroke.setStrokeWidth(1.5f * d);
            stroke.setColor(0x99FFFFFF);
            for (int m = 1; m * 1000 <= PATH_MM; m++) {
                int i = (int) Math.round(n * m * 1000 / PATH_MM);
                canvas.drawLine(x(left[2 * i]), y(left[2 * i + 1]), x(right[2 * i]), y(right[2 * i + 1]), stroke);
            }
            // The nose swings to the side opposite the turn: its outer front corner's trace.
            if (curvaturePerMm != 0) {
                double[] nose = reverseSweep(curvaturePerMm, curvaturePerMm > 0 ? -half : half, frame.front(), axleY,
                        PATH_MM, n);
                path.reset();
                path.moveTo(x(nose[0]), y(nose[1]));
                for (int i = 1; i <= n; i++)
                    path.lineTo(x(nose[2 * i]), y(nose[2 * i + 1]));
                stroke.setColor(0xFFFF9F0A);
                stroke.setStrokeWidth(2 * d);
                canvas.drawPath(path, stroke);
            }
            if (hit) {
                // Where the rear bumper will be when the body first touches: a stop bar and the distance left.
                double[] l = reverseSweep(curvaturePerMm, -half, y, axleY, contactMm, 1);
                double[] r = reverseSweep(curvaturePerMm, half, y, axleY, contactMm, 1);
                stroke.setColor(0xFFFF3B30);
                stroke.setStrokeWidth(5 * d);
                canvas.drawLine(x(l[2]), y(l[3]), x(r[2]), y(r[3]), stroke);
                text.setTextSize(18 * d);
                text.setColor(0xFFFF3B30);
                canvas.drawText(String.format(java.util.Locale.ROOT, "%.1f m", contactMm / 1000), x((l[2] + r[2]) / 2),
                        y((l[3] + r[3]) / 2) + 22 * d, text);
            }
        }

        private void drawBars(Canvas canvas, int[] levels, int closestCm, boolean front) {
            double[] dmm = new double[4];
            int[] bands = new int[4];
            PdcBars.targets(levels, closestCm, PdcDistanceTable::cmForLevel, dmm, bands);
            stroke.setStrokeWidth(Math.max(3, (float) (PdcBars.BAR_WIDTH * 1.5 * scale)));
            for (PdcBars.Bar bar : PdcBars.at(frame, dmm, bands, 1.5f, front)) {
                stroke.setColor(bar.color);
                path.reset();
                path.moveTo(x(bar.xy[0]), y(bar.xy[1]));
                for (int i = 2; i < bar.xy.length; i += 2)
                    path.lineTo(x(bar.xy[i]), y(bar.xy[i + 1]));
                canvas.drawPath(path, stroke);
            }
        }

        /**
         * The app's MG4 top view, its body bounds on the car frame; without the artwork, a drawn body
         * and wheels whose front pair turns with the steering.
         */
        private void drawCar(Canvas canvas, SteeringModel.Solution pose, float d) {
            Bitmap car = art;
            if (car != null) {
                float left = x(-CAR.widthMm / 2), top = y(frame.front()), right = x(CAR.widthMm / 2),
                        bottom = y(frame.rear());
                float fullW = (right - left) / artBody.width(), fullH = (bottom - top) / artBody.height();
                rect.set(left - artBody.left * fullW, top - artBody.top * fullH, 0, 0);
                rect.right = rect.left + fullW;
                rect.bottom = rect.top + fullH;
                canvas.drawBitmap(car, null, rect, artPaint);
                return;
            }
            fill.setColor(0xFFDDE3EA);
            rect.set(x(-CAR.widthMm / 2), y(frame.front()), x(CAR.widthMm / 2), y(frame.rear()));
            canvas.drawRoundRect(rect, 10 * d, 10 * d, fill);
            fill.setColor(0xFF4A5563);
            float glassTop = y(frame.front() + 1300), glassBottom = y(frame.front() + 1900);
            rect.set(x(-CAR.widthMm / 2 + 150), glassTop, x(CAR.widthMm / 2 - 150), glassBottom);
            canvas.drawRoundRect(rect, 4 * d, 4 * d, fill);
            double rearAxle = CAR.rearAxleY(0), frontAxle = CAR.frontAxleY(0);
            float left = pose.valid ? pose.leftDegrees : 0, right = pose.valid ? pose.rightDegrees : 0;
            fill.setColor(0xFF111111);
            drawWheel(canvas, -CAR.rearTrackMm / 2, rearAxle, 0);
            drawWheel(canvas, CAR.rearTrackMm / 2, rearAxle, 0);
            drawWheel(canvas, -CAR.frontTrackMm / 2, frontAxle, left);
            drawWheel(canvas, CAR.frontTrackMm / 2, frontAxle, right);
        }

        private void drawWheel(Canvas canvas, double cx, double cy, float degrees) {
            canvas.save();
            canvas.rotate(degrees, x(cx), y(cy));
            rect.set(x(cx - 120), y(cy - 340), x(cx + 120), y(cy + 340));
            canvas.drawRect(rect, fill);
            canvas.restore();
        }

        private float x(double mm) { return originX + (float) (mm * scale); }

        private float y(double mm) { return originY + (float) (mm * scale); }

        private static int minLevel(int[] levels) {
            int min = 0;
            for (int v : levels)
                if (v > 0 && (min == 0 || v < min))
                    min = v;
            return min;
        }

        /**
         * Where a body point (x, y) will be after reversing 0..travelMm, in n steps: x0,y0,x1,y1...
         * The body turns about the point on the rear axle line at 1/k to the right (k > 0 turns
         * right when driving forward). Same frame as the car: X right, Y rear, millimetres.
         */
        static double[] reverseSweep(double curvaturePerMm, double x, double y, double axleY, double travelMm, int n) {
            double[] out = new double[2 * (n + 1)];
            for (int i = 0; i <= n; i++) {
                double t = travelMm * i / n;
                if (Math.abs(curvaturePerMm) < 1e-9) {
                    out[2 * i] = x;
                    out[2 * i + 1] = y + t;
                    continue;
                }
                double cx = 1 / curvaturePerMm, a = -curvaturePerMm * t, dx = x - cx, dy = y - axleY;
                out[2 * i] = cx + dx * Math.cos(a) - dy * Math.sin(a);
                out[2 * i + 1] = axleY + dx * Math.sin(a) + dy * Math.cos(a);
            }
            return out;
        }
    }
}
