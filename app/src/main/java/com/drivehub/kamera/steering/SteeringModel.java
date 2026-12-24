package com.drivehub.kamera.steering;

/** Shared rear-axle curvature and ideal Ackermann angles using the MG4 manual's dimensions. */
public final class SteeringModel {
    public static final String PROVENANCE = "OEM radius / MG4 manual dimensions; ideal Ackermann model";
    public static final class Solution {
        public final boolean valid;
        /** Positive right, inverse millimetres. Zero is exactly straight. */
        public final double curvaturePerMm;
        public final float leftDegrees, rightDegrees;
        private Solution(boolean valid, double curvature, float left, float right) {
            this.valid = valid; curvaturePerMm = curvature; leftDegrees = left; rightDegrees = right;
        }
    }
    public static final Solution INVALID = new Solution(false, Double.NaN, Float.NaN, Float.NaN);
    public final VehicleGeometry geometry = VehicleGeometry.MG4;
    private final double maxCurvature = curvature(OemSteeringCurve.MAX_INPUT_DEGREES);

    public Solution solve(float sensorDegrees) {
        sensorDegrees=OemSteeringCurve.clampSensorDegrees(sensorDegrees);
        if (!Float.isFinite(sensorDegrees)) return INVALID;
        double k = curvature(Math.abs(sensorDegrees));
        // SAIC input positive left; our wheels/curvature positive right.
        return fromCurvature(sensorDegrees == 0 ? 0 : Math.copySign(k, -sensorDegrees));
    }

    private double curvature(float magnitude) {
        double tangent = Math.tan(Math.toRadians(OemSteeringCurve.magnitudeDegrees(magnitude)));
        // R = L/tan(a) + width/2 + 150; avoids division by zero/cancellation near straight.
        return tangent / (geometry.wheelbaseMm + geometry.oemRadiusOffsetMm() * tangent);
    }

    /**
     * How the car itself turns, for dead reckoning and path planning; positive right, per mm, NaN
     * when the input is unusable. {@link #solve} keeps the OEM guideline convention (rear-axle
     * radius L/tan(a) + width/2 + 150 mm, 4.18 m at full lock), which draws like the native lines
     * but is not the car: MG publishes a 10.6 m kerb-to-kerb turning circle, a rear-axle radius of
     * about 3.8 m. Reading the curve's angle as the inner front wheel (Ackermann) gives
     * L/tan(a) + front track/2: 3.88 m at full lock, a 10.77 m circle at the outer front wheel.
     */
    public double motionCurvature(float sensorDegrees) {
        sensorDegrees = OemSteeringCurve.clampSensorDegrees(sensorDegrees);
        if (!Float.isFinite(sensorDegrees)) return Double.NaN;
        if (sensorDegrees == 0) return 0;
        double tangent = Math.tan(Math.toRadians(OemSteeringCurve.magnitudeDegrees(Math.abs(sensorDegrees))));
        // SAIC input positive left; curvature positive right, as solve().
        return Math.copySign(tangent / (geometry.wheelbaseMm + geometry.frontTrackMm / 2 * tangent), -sensorDegrees);
    }
    /** Also used by the common display filter; no independent wheel-angle smoothing. */
    public Solution fromCurvature(double k) {
        if (!Double.isFinite(k) || Math.abs(k) > maxCurvature + 1e-15) return INVALID;
        if (k == 0) return new Solution(true, 0, 0, 0);
        double halfTrack = geometry.frontTrackMm / 2;
        float left = (float) Math.toDegrees(Math.atan2(geometry.wheelbaseMm * k, 1 + halfTrack * k));
        float right = (float) Math.toDegrees(Math.atan2(geometry.wheelbaseMm * k, 1 - halfTrack * k));
        return new Solution(true, k, left, right);
    }
}
