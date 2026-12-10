package com.drivehub.kamera.camera;

import com.drivehub.kamera.CameraProbe;

/** Owns only the external tile's native sink and remembers which handoff opened it. */
final class PreviewTileOutput<S> {
    interface Backend<S> {
        boolean attach(int videoIndex, int sinkId, S surface);
        void detach(int videoIndex, int sinkId);
        long frameAgeMs(int videoIndex, int sinkId);
    }

    private final Backend<S> backend;
    private volatile long handoffGeneration = -1;

    PreviewTileOutput(Backend<S> backend) {
        this.backend = backend;
    }

    boolean attach(int videoIndex, S surface, long generation) {
        // Native sink IDs cannot be attached twice. Replace only our own output, including
        // a still-registered sink from an older handoff generation.
        detach(videoIndex);
        if (!backend.attach(videoIndex, CameraProbe.PREVIEW_TILE_SINK, surface)) return false;
        handoffGeneration = generation;
        return true;
    }

    void detach(int videoIndex) {
        handoffGeneration = -1;
        backend.detach(videoIndex, CameraProbe.PREVIEW_TILE_SINK);
    }

    boolean needsReattach(long generation) {
        return handoffGeneration != generation;
    }

    long frameAgeMs(int videoIndex, long generation) {
        if (needsReattach(generation)) return -1;
        return backend.frameAgeMs(videoIndex, CameraProbe.PREVIEW_TILE_SINK);
    }
}
