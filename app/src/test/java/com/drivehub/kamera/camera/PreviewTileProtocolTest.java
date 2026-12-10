package com.drivehub.kamera.camera;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Pins the documented wire contract. The Binder transactions themselves need an Android
 * runtime (Parcel/Surface), so they are covered by instrumentation or on-vehicle checks; this
 * test keeps the numeric API and the side-camera whitelist from drifting silently.
 */
public class PreviewTileProtocolTest {

    @Test
    public void pinsWireConstantsClientsCopyFromTheDocs() {
        assertEquals("com.drivehub.kamera.camera.PreviewTileService",
                PreviewTileProtocol.DESCRIPTOR);
        assertEquals("com.drivehub.kamera.action.BIND_PREVIEW_TILE",
                PreviewTileProtocol.ACTION_BIND);
        assertEquals("com.drivehub.kamera.permission.PREVIEW_TILE",
                PreviewTileProtocol.PERMISSION);
        assertEquals(1, PreviewTileProtocol.API_VERSION);
        assertEquals(1500, PreviewTileProtocol.READY_FRAME_AGE_MS);
        assertEquals(1, PreviewTileProtocol.MIN_TILE_DIMENSION);
        assertEquals(4096, PreviewTileProtocol.MAX_TILE_DIMENSION);
    }

    @Test
    public void acceptsOnlyTheTwoSideCameras() {
        assertTrue(PreviewTileProtocol.isSupportedCamera(PreviewTileProtocol.CAMERA_LEFT));
        assertTrue(PreviewTileProtocol.isSupportedCamera(PreviewTileProtocol.CAMERA_RIGHT));
        for (int other : new int[]{-1, 0, 13, 15, 17, 18}) {
            assertFalse("camera " + other + " must not be exposed",
                    PreviewTileProtocol.isSupportedCamera(other));
        }
    }

    @Test
    public void cameraConstantsMatchCameraIndexMapping() {
        assertEquals(CameraIndex.LEFT.getVideoIndex(), PreviewTileProtocol.CAMERA_LEFT);
        assertEquals(CameraIndex.RIGHT.getVideoIndex(), PreviewTileProtocol.CAMERA_RIGHT);
        assertTrue(PreviewTileProtocol.isSupportedCamera(CameraIndex.LEFT.getVideoIndex()));
        assertTrue(PreviewTileProtocol.isSupportedCamera(CameraIndex.RIGHT.getVideoIndex()));
        assertFalse(PreviewTileProtocol.isSupportedCamera(CameraIndex.FRONT.getVideoIndex()));
        assertFalse(PreviewTileProtocol.isSupportedCamera(CameraIndex.REAR.getVideoIndex()));
    }

    @Test
    public void transactionCodesAndStatusValuesAreStableAndDistinct() {
        int[] transactions = {
                PreviewTileProtocol.TRANSACTION_ATTACH,
                PreviewTileProtocol.TRANSACTION_DETACH,
                PreviewTileProtocol.TRANSACTION_FRAME_AGE_MS,
                PreviewTileProtocol.TRANSACTION_IS_READY,
                PreviewTileProtocol.TRANSACTION_GET_API_VERSION,
        };
        for (int i = 0; i < transactions.length; i++) {
            assertEquals("transaction " + i + " was renumbered", i + 1, transactions[i]);
        }
        assertEquals(0, PreviewTileProtocol.STATUS_OK);
        int[] failures = {
                PreviewTileProtocol.STATUS_INVALID_ARGUMENT,
                PreviewTileProtocol.STATUS_BUSY,
                PreviewTileProtocol.STATUS_BLOCKED,
                PreviewTileProtocol.STATUS_CAMERA_UNAVAILABLE,
                PreviewTileProtocol.STATUS_NOT_OWNER,
                PreviewTileProtocol.STATUS_PERMISSION_DENIED,
                PreviewTileProtocol.STATUS_INTERNAL_ERROR,
        };
        for (int i = 0; i < failures.length; i++) {
            assertEquals("status " + i + " changed", -1 - i, failures[i]);
        }
    }

    @Test
    public void rejectsAbsurdTileSizesOnly() {
        assertTrue(PreviewTileProtocol.isSupportedTileSize(1, 1));
        assertTrue(PreviewTileProtocol.isSupportedTileSize(720, 480));
        assertTrue(PreviewTileProtocol.isSupportedTileSize(
                PreviewTileProtocol.MAX_TILE_DIMENSION, PreviewTileProtocol.MAX_TILE_DIMENSION));
        assertFalse(PreviewTileProtocol.isSupportedTileSize(0, 480));
        assertFalse(PreviewTileProtocol.isSupportedTileSize(720, 0));
        assertFalse(PreviewTileProtocol.isSupportedTileSize(
                PreviewTileProtocol.MAX_TILE_DIMENSION + 1, 480));
    }

    @Test
    public void demandKeyIsPerCameraAndDistinctFromEveryAppKey() {
        assertEquals("preview-tile-" + PreviewTileProtocol.CAMERA_LEFT,
                PreviewTileProtocol.demandKey(PreviewTileProtocol.CAMERA_LEFT));
        assertEquals("preview-tile-" + PreviewTileProtocol.CAMERA_RIGHT,
                PreviewTileProtocol.demandKey(PreviewTileProtocol.CAMERA_RIGHT));
        assertFalse(PreviewTileProtocol.demandKey(PreviewTileProtocol.CAMERA_LEFT)
                .equals(PreviewTileProtocol.demandKey(PreviewTileProtocol.CAMERA_RIGHT)));
        // Every CameraHandoffController key the app itself uses; the external tile must never
        // share one (a colliding key could be removed by the other owner).
        String[] appKeys = {
                "tile-", "side-", "overlay", "main", "ipk", "ipk-policy", "recording",
                "signal-policy", "birdseye", "lease-",
        };
        String key = PreviewTileProtocol.demandKey(PreviewTileProtocol.CAMERA_LEFT);
        for (String appKey : appKeys) {
            assertFalse("demand key collides with app key " + appKey, key.equals(appKey));
            assertFalse("demand key uses app prefix " + appKey, key.startsWith(appKey));
        }
    }
}
