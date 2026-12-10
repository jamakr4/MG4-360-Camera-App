package com.drivehub.kamera.camera;

/** Pure frame freshness/stall policy extracted from the service so it is unit-testable. */
final class PreviewTilePolicy {

    private PreviewTilePolicy() {
    }

    static boolean isFrameFresh(long frameAgeMs) {
        return frameAgeMs >= 0 && frameAgeMs <= PreviewTileProtocol.READY_FRAME_AGE_MS;
    }

    static boolean isStalled(long frameAgeMs, long lastHealthyFrameMs, long nowMs,
            long stallTimeoutMs) {
        return !isFrameFresh(frameAgeMs) && nowMs - lastHealthyFrameMs >= stallTimeoutMs;
    }
}
