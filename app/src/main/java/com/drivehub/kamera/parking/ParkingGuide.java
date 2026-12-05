package com.drivehub.kamera.parking;

import com.drivehub.kamera.steering.OemSteeringCurve;
import com.drivehub.kamera.steering.SteeringModel;

/** Small pure rules of the parking guide. */
final class ParkingGuide {
    /** How close the wheel must be to the leg's curvature, as a share of full lock. */
    static final double WHEEL_TOLERANCE = 0.15;
    private static final double MAX_K =
            Math.abs(new SteeringModel().solve(OemSteeringCurve.MAX_INPUT_DEGREES).curvaturePerMm);

    private ParkingGuide() {
    }

    static boolean wheelOnTarget(double currentK, double targetK) {
        return Math.abs(currentK - targetK) <= WHEEL_TOLERANCE * MAX_K;
    }
}
