package com.drivehub.kamera.camera;

/**
 * Wire constants shared by the service and its clients. Parcel layout, transaction codes and
 * status values are documented in docs/PREVIEW_TILE_API.md.
 */
public final class PreviewTileProtocol {

    public static final int API_VERSION = 1;

    public static final String PERMISSION = "com.drivehub.kamera.permission.PREVIEW_TILE";

    public static final String ACTION_BIND = "com.drivehub.kamera.action.BIND_PREVIEW_TILE";

    public static final String DESCRIPTOR = "com.drivehub.kamera.camera.PreviewTileService";

    public static final int TRANSACTION_ATTACH = 1;
    public static final int TRANSACTION_DETACH = 2;
    public static final int TRANSACTION_FRAME_AGE_MS = 3;
    public static final int TRANSACTION_IS_READY = 4;
    public static final int TRANSACTION_GET_API_VERSION = 5;

    public static final int STATUS_OK = 0;
    public static final int STATUS_INVALID_ARGUMENT = -1;
    public static final int STATUS_BUSY = -2;
    public static final int STATUS_BLOCKED = -3;
    public static final int STATUS_CAMERA_UNAVAILABLE = -4;
    public static final int STATUS_NOT_OWNER = -5;
    public static final int STATUS_PERMISSION_DENIED = -6;
    public static final int STATUS_INTERNAL_ERROR = -7;

    public static final int CAMERA_RIGHT = 14;
    public static final int CAMERA_LEFT = 16;

    public static final int MIN_TILE_DIMENSION = 1;
    public static final int MAX_TILE_DIMENSION = 4096;

    public static final long READY_FRAME_AGE_MS = 1500;

    private PreviewTileProtocol() {
    }

    public static boolean isSupportedCamera(int videoIndex) {
        return videoIndex == CAMERA_LEFT || videoIndex == CAMERA_RIGHT;
    }

    public static boolean isSupportedTileSize(int width, int height) {
        return width >= MIN_TILE_DIMENSION && width <= MAX_TILE_DIMENSION
                && height >= MIN_TILE_DIMENSION && height <= MAX_TILE_DIMENSION;
    }

    public static String demandKey(int videoIndex) {
        return "preview-tile-" + videoIndex;
    }
}
