package com.drivehub.kamera;

public final class CameraProbe {
    static {
        System.loadLibrary("cameraprobe");
    }

    private CameraProbe() {
    }

    /** Blocks every new native camera attachment and releases all preview outputs. */
    public static native void setOemCameraAccessBlocked(boolean blocked);
    public static native boolean isOemCameraAccessBlocked();
    /** Closes the external gate immediately; releasing consumers is done on a worker thread. */
    public static native void setExternalCameraAccessBlocked(boolean blocked);
    public static native void releaseCameraPreviewsForHandoff();
    /** Real open device count, in-flight open count, effective blocked flag. Never probes devices. */
    public static native int[] cameraOwnershipSnapshot();
    /** L/R/F/rear: fd open, consumers, leases, valid-frame age ms, errno, frame count. No pixels. */
    public static native long[] cameraHealth();
    public static native String drainCameraEvents();
    public static native void enableAmbientSampling(boolean enabled);
    /** Least time between two frames each camera shows; 0 = every frame. Recorders keep them all. */
    public static native void setPreviewGapMs(int gapMs);
    /** Copies the latest luma grid and returns boot-time ms, or zero for no new sample. */
    public static native long readAmbientMirror(int video, long afterMs, byte[] luma);

    /** Probes /dev/video0..maxIndex-1 and returns a human-readable summary. */
    public static native String probeAll(int maxIndex);

    /** Attaches a preview consumer to the given /dev/video index. */
    public static native boolean attachPreview(int videoIndex, android.view.Surface surface);

    /** Detaches the preview consumer from the given /dev/video index. */
    public static native void detachPreview(int videoIndex);

    /**
     * Capture age in ms of the last valid frame posted by the current main preview output.
     * Returns -1 before its first post, after detaching, or if its output worker stopped.
     * Independent of Birdseye, extra preview sinks and the camera's raw capture health.
     */
    public static native long mainPreviewFrameAgeMs(int videoIndex);

    // IPK cycles through 0..31. The activity uses its own output across camera switches.
    public static final int MAIN_ACTIVITY_SINK = 32;
    /** Normalized raw-image crop, applied only to the rear MAIN_ACTIVITY_SINK before mirroring. */
    public static native void setMainRearPreviewCrop(float left, float top, float width, float height);
    // External preview tiles never share the overlay/tile view main-preview output.
    public static final int PREVIEW_TILE_SINK = 33;
    /** Capture age of the last frame actually presented by this sink, or -1 if unavailable. */
    public static native long previewSinkCaptureAgeMs(int videoIndex, int sinkId);

    /** Additional display output; attaching/detaching it leaves the main preview intact. */
    public static native boolean attachPreviewSink(int videoIndex, int sinkId,
            android.view.Surface surface);
    public static native void detachPreviewSink(int videoIndex, int sinkId);
    public static native boolean attachIpkRearviewSink(int videoIndex,int sinkId,android.view.Surface surface);
    /** Applies only to independent IPK rearview sinks; null selects the original Wide view. */
    public static native void setIpkRearviewSession(int token);
    public static native boolean setIpkRearviewMap(int token,float[] coordinates);
    /** -1 until this output has posted a frame, otherwise its age in milliseconds. */
    public static native long previewSinkFrameAgeMs(int videoIndex, int sinkId);
    /** Age (ms), posted-frame count, capture-to-post (ms), window-post cost (ms). */
    public static native long[] previewSinkStats(int videoIndex, int sinkId);

    /**
     * What each camera device reported the last time it was opened: pixel format, size, stride
     * and field order.
     *
     * <p>The field order is the one that matters. The capture path keeps the top half of every
     * frame; whether the other half is a duplicate or the missing scan lines decides whether the
     * recording is at half the vertical resolution it could be.
     */
    public static native String describeCameraFormats();

    /**
     * Shows the composed grid live on a Surface - the same canvas that recording writes.
     *
     * <p>If a recording is running the preview rides on its composer, so what appears is the very
     * frame going into the file. If not, a composer is started with no encoder behind it.
     */
    public static native boolean attachCombinedPreview(android.view.Surface surface,
            int cellWidth, int cellHeight, int fps, String signature, boolean showSpeed,
            int cameraMask);

    public static native boolean detachCombinedPreview();

    /** The composed canvas size, so the preview can be given its shape instead of a stretch. */
    public static native int previewCanvasWidth(int cellWidth, int cellHeight);

    public static native int previewCanvasHeight(int cellWidth, int cellHeight);

    /**
     * Detaches all preview consumers managed by the native camera stream manager.
     */
    public static native void detachAllPreviews();

    /**
     * Starts MP4 recording from a specific /dev/videoX device.
     * slot: 0..3 to allow multiple concurrent recorders.
     */
    /**
     * Forces the filesystem the given path lives on to write out what it is still holding.
     *
     * <p>For deletions, which nothing else forces: see the comment on the native side. Returns
     * false if the path cannot be opened or the sync fails, and the caller is expected to carry
     * on - a medium that will not sync has larger problems than this call can fix.
     */
    public static native boolean syncFilesystem(String path);

    public static native boolean startMp4Record(int slot, int videoIndex, String outputPath,
            int width, int height, int fps, int bitrate);

    /** Stops MP4 recording for the given slot. */
    public static native boolean stopMp4Record(int slot);

    /** Starts a grid MP4 recording that combines the selected cameras. */
    public static native boolean startCombinedMp4Record(String outputPath,
            int cellWidth, int cellHeight,
            int fps, int bitrate,
            String signature,
            boolean showSpeed,
            int cameraMask);

    /**
     * Stops the currently running combined grid recording.
     *
     * @param keepCamerasWarm true only when another clip is about to start immediately. The four
     *                        video devices are then left open and streaming with nothing reading
     *                        from them, so the next clip does not pay to reopen them. Any stop
     *                        that really means it - the service stopping, the screen going off,
     *                        the factory 360 view asking for the cameras - passes false, and the
     *                        devices are released before this call returns.
     */
    public static native boolean stopCombinedMp4Record(boolean keepCamerasWarm, boolean urgent);

    public static boolean stopCombinedMp4Record() {
        return stopCombinedMp4Record(false, false);
    }

    /** Successful muxer samples in this segment, or -1 on a write failure. */
    public static native long writtenSamples();

    /**
     * Releases cameras left open by {@link #stopCombinedMp4Record(boolean, boolean)} with the hold set.
     *
     * <p>Idempotent and cheap: it does nothing if no hold is outstanding. Called wherever the
     * recording loop stops meaning to start another clip, so the devices never linger for a
     * rotation that is not coming.
     */
    public static native void releaseCombinedCameras();

    /**
     * Waits for every finished clip to be fully on the medium.
     *
     * <p>Closing a clip hands the descriptor to a detached thread that fsyncs it and syncs the
     * directory, so the next clip does not wait for up to 34 MB to land. Nobody could wait for
     * those threads, which made the shutdown path claim the stick was idle while it was not.
     *
     * @return true if everything landed, false if the timeout ran out first.
     */
    public static native boolean awaitPendingFlushes(int timeoutMs);

    /** Updates the current speed shown in the active combined recording overlay. */
    public static native void updateCombinedRecordingSpeed(int speedKmh);
}
