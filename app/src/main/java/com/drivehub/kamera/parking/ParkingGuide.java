package com.drivehub.kamera.parking;

import com.drivehub.kamera.steering.OemSteeringCurve;
import com.drivehub.kamera.steering.SteeringModel;
import com.drivehub.kamera.steering.VehicleGeometry;

/** Small pure rules of the parking guide. */
final class ParkingGuide {
    /** How close the wheel must be to the leg's curvature, as a share of full lock. */
    static final double WHEEL_TOLERANCE = 0.15;
    /** Heading left from the start below which the car counts as parallel. */
    static final double PARALLEL_DEG = 3;
    /** Closest PDC distance at which a reprise move stops and the gear changes. */
    static final int STOP_CM = 30;
    /** Below the car's length plus this, no number of moves gets it in. */
    static final double REPRISE_MIN_EXTRA_MM = 700;
    static final double MAX_K =
            Math.abs(new SteeringModel().solve(OemSteeringCurve.MAX_INPUT_DEGREES).curvaturePerMm);

    enum Space { FITS, HARDER, TOO_SHORT, UNKNOWN }

    /** One instruction while reprising: the wheel curvature to hold, and whether to change gear first. */
    static final class Move {
        final double curvaturePerMm;
        final boolean changeGear, done;

        Move(double curvaturePerMm, boolean changeGear, boolean done) {
            this.curvaturePerMm = curvaturePerMm;
            this.changeGear = changeGear;
            this.done = done;
        }
    }

    private ParkingGuide() {
    }

    static boolean wheelOnTarget(double currentK, double targetK) {
        return Math.abs(currentK - targetK) <= WHEEL_TOLERANCE * MAX_K;
    }

    /** The car's own slot length against what one pass and several moves need; UNKNOWN without one. */
    static Space space(int slotMm, double onePassMm) {
        if (slotMm <= 0)
            return Space.UNKNOWN;
        if (slotMm < VehicleGeometry.MG4.lengthMm + REPRISE_MIN_EXTRA_MM)
            return Space.TOO_SHORT;
        return slotMm < onePassMm ? Space.HARDER : Space.FITS;
    }

    /**
     * Switch to reprise moves when the space behind ends before the plan does: the contact ahead on
     * the arc being driven comes before the arc's end.
     */
    static boolean spaceEndsEarly(int leg, double leftInLegMm, double contactMm) {
        return leg >= 1 && !Double.isNaN(contactMm) && contactMm < leftInLegMm - 100;
    }

    /**
     * The next reprise move for a space on the right (right) or left. headingDeg: from the start,
     * positive left (ManoeuvreOdometry). Reverse with the wheel away from the kerb and forward with
     * it towards the kerb both take out what the first arc put in; past parallel, the other way.
     * A move ends when the PDC on the side being driven reaches STOP_CM.
     */
    static Move reprise(boolean right, double headingDeg, boolean reverse, int rearCm, int frontCm) {
        double side = right ? 1 : -1, left = headingDeg * side;
        if (Math.abs(left) <= PARALLEL_DEG)
            return new Move(0, false, true);
        boolean blocked = reverse ? rearCm > 0 && rearCm <= STOP_CM : frontCm > 0 && frontCm <= STOP_CM;
        double towardKerb = side * MAX_K;
        double k = (reverse ? -towardKerb : towardKerb) * (left > 0 ? 1 : -1);
        return new Move(k, blocked, false);
    }
}
