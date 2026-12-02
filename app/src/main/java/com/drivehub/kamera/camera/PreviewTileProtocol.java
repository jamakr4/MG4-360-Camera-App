package com.drivehub.kamera.camera;

/**
 * Wire contract of {@link PreviewTileService}: the transaction codes, status values, camera
 * indices and binder interface descriptor that other platform-signed apps use.
 *
 * <p>This class is deliberately free of Android dependencies so the numeric contract can be
 * covered by a plain JVM unit test; see {@code PreviewTileProtocolTest}. External clients
 * cannot link against this class and copy the values from {@code docs/PREVIEW_TILE_API.md}
 * instead. Keep the two in sync.
 */
public final class PreviewTileProtocol {

    /**
     * Version of the cross-process API. Bump it only for a change that breaks the documented
     * parcel layout; additive transactions/status values keep the version. Clients read it
     * with {@link #TRANSACTION_GET_API_VERSION}.
     */
    public static final int API_VERSION = 1;

    /** Signature-level permission the client must declare; see the manifest patch. */
    public static final String PERMISSION = "com.drivehub.kamera.permission.PREVIEW_TILE";

    /**
     * Conventional bind action. The service declares no intent filter, so binding is by
     * explicit component; the action is informational and can be set on the Intent.
     */
    public static final String ACTION_BIND = "com.drivehub.kamera.action.BIND_PREVIEW_TILE";

    /** First value written into every request parcel before {@code transact()} is called. */
    public static final String DESCRIPTOR = "com.drivehub.kamera.camera.PreviewTileService";

    // Transaction codes passed to IBinder.transact(). Unknown codes fall back to Binder.
    /**
     * attach(int videoIndex, int width, int height, Surface surface, IBinder deathToken).
     * The death token may be replaced by a later same-camera attach; the service moves the
     * death link to the token of the newest call.
     */
    public static final int TRANSACTION_ATTACH = 1;
    /** detach(): releases the currently attached camera and Surface. */
    public static final int TRANSACTION_DETACH = 2;
    /** frameAgeMs(int videoIndex): age of the newest frame in ms, or -1. */
    public static final int TRANSACTION_FRAME_AGE_MS = 3;
    /** isReady(): 1 while a fresh frame is being produced for the attached Surface. */
    public static final int TRANSACTION_IS_READY = 4;
    /** getApiVersion(): API version as int, or -1 when the caller is not permitted. */
    public static final int TRANSACTION_GET_API_VERSION = 5;

    // attach()/detach() results. Zero means success, every failure is a distinct negative code.
    public static final int STATUS_OK = 0;
    public static final int STATUS_INVALID_ARGUMENT = -1;
    public static final int STATUS_BUSY = -2;
    public static final int STATUS_BLOCKED = -3;
    public static final int STATUS_CAMERA_UNAVAILABLE = -4;
    public static final int STATUS_NOT_OWNER = -5;
    public static final int STATUS_PERMISSION_DENIED = -6;
    public static final int STATUS_INTERNAL_ERROR = -7;

    /** Right-hand side camera, {@code /dev/video14}; keep in sync with CameraIndex.RIGHT. */
    public static final int CAMERA_RIGHT = 14;
    /** Left-hand side camera, {@code /dev/video16}; keep in sync with CameraIndex.LEFT. */
    public static final int CAMERA_LEFT = 16;

    /**
     * Advisory Surface size supplied by the client. The producer keeps the native preview
     * geometry (720x240 RGBA, one field), so the client scales; these bounds only reject
     * nonsense values and are kept for forward compatibility.
     */
    public static final int MIN_TILE_DIMENSION = 1;
    public static final int MAX_TILE_DIMENSION = 4096;

    /** Older frames are reported as not ready by isReady(). Matches the app's own freshness. */
    public static final long READY_FRAME_AGE_MS = 1500;

    private PreviewTileProtocol() {
    }

    /** Only the two side cameras are exposed; front (15) and rear (17) are not. */
    public static boolean isSupportedCamera(int videoIndex) {
        return videoIndex == CAMERA_LEFT || videoIndex == CAMERA_RIGHT;
    }

    /** The dimensions are layout hints, so only absurd values are rejected. */
    public static boolean isSupportedTileSize(int width, int height) {
        return width >= MIN_TILE_DIMENSION && width <= MAX_TILE_DIMENSION
                && height >= MIN_TILE_DIMENSION && height <= MAX_TILE_DIMENSION;
    }

    /** Handoff demand key shared with {@link CameraHandoffController}; one per camera. */
    public static String demandKey(int videoIndex) {
        return "preview-tile-" + videoIndex;
    }
}
