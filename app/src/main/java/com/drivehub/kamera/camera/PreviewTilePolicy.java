package com.drivehub.kamera.camera;

/**
 * Pure liveness and ownership decisions of {@link PreviewTileService}.
 *
 * <p>Kept free of Android dependencies so plain JVM tests can pin the M1/M3 policy. The
 * service passes in the observations and timestamps it already tracks; there is no hidden
 * state and no native call here.
 */
final class PreviewTilePolicy {

    private PreviewTilePolicy() {
    }

    /** True when a frame age counts as a healthy sample (same window as {@code isReady()}). */
    static boolean isFrameFresh(long frameAgeMs) {
        return frameAgeMs >= 0 && frameAgeMs <= PreviewTileProtocol.READY_FRAME_AGE_MS;
    }

    /**
     * True when no fresh frame arrived for the whole stall timeout. A preview that posted one
     * frame and then froze (a blocked native window post, a Surface that stopped consuming)
     * keeps a finite frame age, so the deadline is measured from the last healthy sample, not
     * from "ever posted"; {@code frameAgeMs < 0} covers "never posted / worker stopped".
     */
    static boolean isStalled(long frameAgeMs, long lastHealthyFrameMs, long nowMs,
            long stallTimeoutMs) {
        return !isFrameFresh(frameAgeMs) && nowMs - lastHealthyFrameMs >= stallTimeoutMs;
    }

    /**
     * The main-preview output is shared with the app's own tile view and turn-signal overlay.
     * Releasing the external consumer must not tear those down, so the service only calls
     * {@code CameraProbe.detachPreview} while no own preview is visible. The residual 500 ms
     * race and the long-term ownership fix are documented in {@code docs/PREVIEW_TILE_API.md}.
     */
    static boolean shouldDetachSharedPreview(boolean appPreviewVisible) {
        return !appPreviewVisible;
    }
}
