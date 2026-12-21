package com.drivehub.kamera.parking;

import com.drivehub.kamera.camera.CameraIndex;

/**
 * #156: points the main view at the camera facing the nearest PDC obstacle, and back to the
 * view the driver had once every sector clears. The wanted camera must hold for HOLD_MS before
 * anything changes, so the view does not flicker between sectors. A view changed by anyone else
 * (a swipe, the gear routing) wins until the sectors clear. Pure; main thread only.
 */
public final class ObstacleCameraPolicy {
    static final long HOLD_MS = 300;
    public static final int NONE = -1;
    /** Sector 0..3 = left, mid-left, mid-right, right, as PdcSnapshot reads them. */
    private static final CameraIndex[] REAR = { CameraIndex.LEFT, CameraIndex.REAR, CameraIndex.REAR, CameraIndex.RIGHT };
    private static final CameraIndex[] FRONT = { CameraIndex.LEFT, CameraIndex.FRONT, CameraIndex.FRONT, CameraIndex.RIGHT };

    private int candidate = NONE, shown = NONE, restore = NONE;
    private long candidateSinceMs;
    private boolean yielded;

    /** Video index to route the main view to now, or NONE to leave it as it is. */
    public int decide(PdcSnapshot snapshot, long nowMs, int currentIndex) {
        if (shown != NONE && currentIndex != shown) {
            yielded = true;
            shown = restore = NONE;
        }
        int wanted = snapshot.fresh(nowMs) ? nearestCamera(snapshot, shown) : NONE;
        if (wanted != candidate) {
            candidate = wanted;
            candidateSinceMs = nowMs;
        }
        if (nowMs - candidateSinceMs < HOLD_MS)
            return NONE;
        if (candidate == NONE) {
            yielded = false;
            int back = restore;
            shown = restore = NONE;
            return back != currentIndex ? back : NONE;
        }
        if (yielded || candidate == currentIndex)
            return NONE;
        if (restore == NONE)
            restore = currentIndex;
        shown = candidate;
        return candidate;
    }

    /** Camera of the lowest (nearest) level 1..9, rear and front; ties keep the camera shown. */
    static int nearestCamera(PdcSnapshot s, int prefer) {
        int best = 10, camera = NONE;
        int[] frontLevels = s.frontSpatialLevels();
        for (int pass = 0; pass < 2; pass++) {
            boolean front = pass == 1;
            if (front && !s.hasFrontSectors())
                break;
            for (int sector = 0; sector < 4; sector++) {
                int level = front ? frontLevels[sector] : s.level(sector);
                if (level < 1)
                    continue;
                int index = (front ? FRONT : REAR)[sector].getVideoIndex();
                if (level < best || level == best && index == prefer) {
                    best = level;
                    camera = index;
                }
            }
        }
        return camera;
    }
}
