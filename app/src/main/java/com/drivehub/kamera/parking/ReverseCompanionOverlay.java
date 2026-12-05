package com.drivehub.kamera.parking;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.util.Log;
import java.util.ArrayList;
import java.util.List;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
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
    private final Context context;
    private final WindowManager windowManager;
    private CompanionView view;
    private PdcReader reader;
    private SteeringReader steering;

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
        steering = new SteeringReader(context, created::setSteering);
        steering.start();
        // Each reverse refreshes the read-only parking survey that goes into the OEM export.
        ParkingSignalProbe.refresh(context);
    }

    private void hide() {
        if (steering != null) {
            steering.close();
            steering = null;
        }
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
                text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Path path = new Path();
        private final CarFrame frame = new CarFrame(0, 0, CAR.lengthMm, CAR.widthMm);
        private final SteeringModel steering = new SteeringModel();
        private final ParkingScene scene = new ParkingScene();
        private PdcSnapshot snapshot = PdcSnapshot.EMPTY;
        private SteeringSnapshot wheel = SteeringSnapshot.EMPTY;
        private float scale, originX, originY;

        CompanionView(Context context) {
            super(context);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            text.setTextAlign(Paint.Align.CENTER);
            text.setFakeBoldText(true);
        }

        void setSnapshot(PdcSnapshot value) {
            snapshot = value;
            boolean replay = ManoeuvreReplay.active();
            float speed = replay ? ManoeuvreReplay.speedKmh() : VehicleSpeedReader.readSpeedKmhOrNaN();
            scene.move(android.os.SystemClock.elapsedRealtime(), speed, steeringDegrees(replay));
            scene.sense(obstaclePoints(value.spatialLevels(), value.closestCm, false));
            scene.sense(obstaclePoints(value.frontSpatialLevels(), value.frontClosestCm, true));
            invalidate();
        }

        private float steeringDegrees(boolean replay) {
            return replay ? ManoeuvreReplay.steerDeg()
                    : wheel.fresh(android.os.SystemClock.elapsedRealtime()) ? wheel.rawDegrees : Float.NaN;
        }

        /** The PDC arcs at their exact distance (zero thickness), as obstacle points in the car frame. */
        private List<double[]> obstaclePoints(int[] levels, int closestCm, boolean front) {
            double[] dmm = new double[4];
            int[] bands = new int[4];
            PdcBars.targets(levels, closestCm, PdcDistanceTable::cmForLevel, dmm, bands);
            List<double[]> out = new ArrayList<>();
            // The whole arc: a sensor gives a distance, not where along its sector the obstacle is, so the
            // contact is taken at the arc's nearest point. Travel to contact can read below the PDC distance.
            for (PdcBars.Bar bar : PdcBars.at(frame, dmm, bands, 0f, front))
                for (int i = 0; i < bar.xy.length; i += 4)
                    out.add(new double[] { bar.xy[i], bar.xy[i + 1] });
            return out;
        }

        void setSteering(SteeringSnapshot value) {
            wheel = value;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight(), d = getResources().getDisplayMetrics().density;
            fill.setColor(0xE6101418);
            rect.set(0, 0, w, h);
            canvas.drawRoundRect(rect, 16 * d, 16 * d, fill);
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
            if (pose.valid)
                drawPath(canvas, pose.curvaturePerMm, contact, d);
            PdcSnapshot s = snapshot;
            drawBars(canvas, s.frontSpatialLevels(), s.frontClosestCm, true);
            drawBars(canvas, s.spatialLevels(), s.closestCm, false);
            drawCar(canvas, pose, d);
            text.setTextSize(28 * d);
            if (s.closestCm > 0) {
                int band = PdcBars.band(minLevel(s.spatialLevels()));
                text.setColor(band < 0 ? Color.WHITE : PdcBars.BAND_COLOR[band]);
                canvas.drawText(s.closestCm + " cm", w / 2, 34 * d, text);
            }
            text.setTextSize(13 * d);
            text.setColor(0xB3FFFFFF);
            if (replay)
                canvas.drawText("REPLAY", w / 2, h - 10 * d, text);
            else if (!pose.valid)
                canvas.drawText("steering unavailable", w / 2, h - 10 * d, text);
        }

        /** The corridor swept by the rear bumper corners, with a mark every metre. */
        private void drawPath(Canvas canvas, double curvaturePerMm, double contactMm, float d) {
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
            int colour = hit ? 0xFFFF3B30 : 0xFF34C759;
            fill.setColor(colour & 0x33FFFFFF);
            canvas.drawPath(path, fill);
            stroke.setColor(colour);
            stroke.setStrokeWidth(3 * d);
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

        /** Body and wheels; the front wheels turn with the steering. */
        private void drawCar(Canvas canvas, SteeringModel.Solution pose, float d) {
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
