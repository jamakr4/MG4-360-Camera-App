package com.drivehub.kamera.camera;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * Regression test for the handoff side effect of a bound, yielded preview tile (M6 of the API
 * review): a registered but not-ready external demand must not turn an external
 * {@code RESUME_CAMERAS} into {@code timeout}; the service removes the demand while it yields
 * and re-registers it before the resume attach.
 */
public class PreviewTileHandoffTest {

    @Test
    public void yieldedPreviewDemandNoLongerBlocksResumeClaim() {
        CameraHandoffState state = new CameraHandoffState();
        long token = state.generation();

        state.require("recording", true);
        state.ready("recording", true, token);

        // While the tile demand is registered with ready=0, the resume cannot be claimed.
        state.require(PreviewTileProtocol.demandKey(PreviewTileProtocol.CAMERA_RIGHT), true);
        state.ready(PreviewTileProtocol.demandKey(PreviewTileProtocol.CAMERA_RIGHT), false, token);
        assertNull(state.evaluate(false, token, 1, 0, false, true, false));
        assertEquals("timeout", state.evaluate(false, token, 1, 0, false, true, true));

        // Yielded as "not needed": same behavior as PreviewTileService.yieldLocked().
        state.require(PreviewTileProtocol.demandKey(PreviewTileProtocol.CAMERA_RIGHT), false);
        assertEquals("claimed", state.evaluate(false, token, 1, 0, false, true, false));
    }

    @Test
    public void tileDemandKeyDoesNotReplaceAnAppOutputDemand() {
        CameraHandoffState state = new CameraHandoffState();
        long token = state.generation();
        state.require("overlay", true);
        state.require(PreviewTileProtocol.demandKey(PreviewTileProtocol.CAMERA_LEFT), true);
        state.ready("overlay", true, token);
        state.ready(PreviewTileProtocol.demandKey(PreviewTileProtocol.CAMERA_LEFT), false, token);

        // Removing the external tile demand must not touch the app's own output demand.
        state.require(PreviewTileProtocol.demandKey(PreviewTileProtocol.CAMERA_LEFT), false);
        assertEquals("claimed", state.evaluate(false, token, 1, 0, false, true, false));
    }
}
