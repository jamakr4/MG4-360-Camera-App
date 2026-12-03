package com.drivehub.kamera.camera;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Pins the freshness/stall decisions. Output ownership and handoff generations are covered
 * by PreviewTileOutputTest; Binder/native paths additionally need a device.
 */
public class PreviewTilePolicyTest {

    private static final long STALL_TIMEOUT_MS = 5000;

    @Test
    public void freshFramesAreInsideTheReadyWindow() {
        assertTrue(PreviewTilePolicy.isFrameFresh(0));
        assertTrue(PreviewTilePolicy.isFrameFresh(1));
        assertTrue(PreviewTilePolicy.isFrameFresh(PreviewTileProtocol.READY_FRAME_AGE_MS));
        assertFalse(PreviewTilePolicy.isFrameFresh(PreviewTileProtocol.READY_FRAME_AGE_MS + 1));
        assertFalse(PreviewTilePolicy.isFrameFresh(-1));
    }

    @Test
    public void frozenStreamIsReleasedAfterTheStallTimeout() {
        long lastHealthy = 10_000;
        assertFalse(PreviewTilePolicy.isStalled(1_501, lastHealthy, lastHealthy + 4_999,
                STALL_TIMEOUT_MS));
        assertTrue(PreviewTilePolicy.isStalled(1_501, lastHealthy, lastHealthy + 5_000,
                STALL_TIMEOUT_MS));
        // The age keeps growing while the producer is frozen; the deadline is still measured
        // from the last healthy sample, not from "ever posted".
        assertTrue(PreviewTilePolicy.isStalled(60_000, lastHealthy, lastHealthy + 5_000,
                STALL_TIMEOUT_MS));
    }

    @Test
    public void healthyFrameKeepsThePreviewAlive() {
        // A fresh frame is progress even if the previous healthy sample is very old.
        assertFalse(PreviewTilePolicy.isStalled(250, 0, 60_000, STALL_TIMEOUT_MS));
    }

    @Test
    public void neverPostedOrStoppedWorkerIsReleasedAfterTheDeadline() {
        long lastHealthy = 1_000;
        assertFalse(PreviewTilePolicy.isStalled(-1, lastHealthy, lastHealthy + 4_999,
                STALL_TIMEOUT_MS));
        assertTrue(PreviewTilePolicy.isStalled(-1, lastHealthy, lastHealthy + 5_000,
                STALL_TIMEOUT_MS));
    }
}
