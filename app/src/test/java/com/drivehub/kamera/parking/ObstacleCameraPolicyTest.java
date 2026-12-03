package com.drivehub.kamera.parking;

import static org.junit.Assert.assertEquals;

import com.drivehub.kamera.camera.CameraIndex;
import org.junit.Test;

public class ObstacleCameraPolicyTest {
    private static final int NONE = ObstacleCameraPolicy.NONE;
    private static final int REAR = CameraIndex.REAR.getVideoIndex(), LEFT = CameraIndex.LEFT.getVideoIndex(),
            RIGHT = CameraIndex.RIGHT.getVideoIndex(), FRONT = CameraIndex.FRONT.getVideoIndex();

    private static PdcSnapshot rear(long t, int... levels) {
        return new PdcSnapshot(levels, -1, -1, t);
    }

    private static PdcSnapshot front(long t, int... levels) {
        return new PdcSnapshot(new int[] { 0, 0, 0, 0 }, -1, levels, -1, -1, t);
    }

    @Test public void aRearLeftObstacleShowsTheLeftCameraAfterTheHoldThenGoesBack() {
        ObstacleCameraPolicy p = new ObstacleCameraPolicy();
        assertEquals(NONE, p.decide(rear(1000, 4, 7, 0, 0), 1000, REAR));
        assertEquals(NONE, p.decide(rear(1200, 4, 7, 0, 0), 1200, REAR));
        assertEquals(LEFT, p.decide(rear(1300, 4, 7, 0, 0), 1300, REAR));
        assertEquals(NONE, p.decide(rear(1400, 4, 7, 0, 0), 1400, LEFT));
        assertEquals(NONE, p.decide(rear(2000, 0, 0, 0, 0), 2000, LEFT));
        assertEquals(REAR, p.decide(rear(2300, 0, 0, 0, 0), 2300, LEFT));
        assertEquals(NONE, p.decide(rear(2400, 0, 0, 0, 0), 2400, REAR));
    }

    @Test public void anObstacleBehindKeepsTheRearViewUntouched() {
        ObstacleCameraPolicy p = new ObstacleCameraPolicy();
        for (long t = 0; t <= 1000; t += 100)
            assertEquals(NONE, p.decide(rear(t, 0, 3, 5, 0), t, REAR));
    }

    @Test public void sectorsAlternatingFasterThanTheHoldNeverSwitch() {
        ObstacleCameraPolicy p = new ObstacleCameraPolicy();
        for (long t = 0; t <= 2000; t += 100) {
            PdcSnapshot s = (t / 100) % 2 == 0 ? rear(t, 3, 0, 0, 5) : rear(t, 5, 0, 0, 3);
            assertEquals(NONE, p.decide(s, t, REAR));
        }
    }

    @Test public void aSwipeWinsUntilTheSectorsClear() {
        ObstacleCameraPolicy p = new ObstacleCameraPolicy();
        p.decide(rear(10000, 0, 0, 0, 2), 10000, REAR);
        assertEquals(RIGHT, p.decide(rear(10300, 0, 0, 0, 2), 10300, REAR));
        // The driver swipes to the front camera: no switch back, no restore.
        assertEquals(NONE, p.decide(rear(10400, 2, 0, 0, 0), 10400, FRONT));
        assertEquals(NONE, p.decide(rear(10800, 2, 0, 0, 0), 10800, FRONT));
        assertEquals(NONE, p.decide(rear(10900, 0, 0, 0, 0), 10900, FRONT));
        assertEquals(NONE, p.decide(rear(11300, 0, 0, 0, 0), 11300, FRONT));
        // Re-armed once clear.
        p.decide(rear(11400, 2, 0, 0, 0), 11400, FRONT);
        assertEquals(LEFT, p.decide(rear(11700, 2, 0, 0, 0), 11700, FRONT));
    }

    @Test public void aStaleSnapshotCountsAsClear() {
        ObstacleCameraPolicy p = new ObstacleCameraPolicy();
        p.decide(rear(10000, 1, 0, 0, 0), 10000, REAR);
        assertEquals(LEFT, p.decide(rear(10300, 1, 0, 0, 0), 10300, REAR));
        PdcSnapshot old = rear(10300, 1, 0, 0, 0);
        assertEquals(NONE, p.decide(old, 11000, LEFT));
        assertEquals(REAR, p.decide(old, 11300, LEFT));
    }

    @Test public void theNearestFrontObstacleShowsTheFrontCameraAndTiesKeepTheShownOne() {
        ObstacleCameraPolicy p = new ObstacleCameraPolicy();
        p.decide(front(10000, 0, 2, 0, 0), 10000, REAR);
        assertEquals(FRONT, p.decide(front(10300, 0, 2, 0, 0), 10300, REAR));
        assertEquals(FRONT, ObstacleCameraPolicy.nearestCamera(front(0, 2, 2, 0, 0), FRONT));
        assertEquals(LEFT, ObstacleCameraPolicy.nearestCamera(front(0, 2, 2, 0, 0), NONE));
        assertEquals(NONE, ObstacleCameraPolicy.nearestCamera(rear(0, 0, -1, 0, 0), NONE));
    }
}
