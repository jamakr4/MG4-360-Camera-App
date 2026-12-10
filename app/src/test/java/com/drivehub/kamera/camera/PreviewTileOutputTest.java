package com.drivehub.kamera.camera;

import com.drivehub.kamera.CameraProbe;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Exercises real output ownership and generation tracking against a fake native backend. */
public class PreviewTileOutputTest {
    private static final int CAMERA = PreviewTileProtocol.CAMERA_LEFT;

    private static final class Cameras implements PreviewTileOutput.Backend<String> {
        final Map<Integer, String> sinks = new HashMap<>();
        String mainPreview = "overlay";
        Runnable duringAttach;
        boolean attachSucceeds = true;
        long frameAge = 25;

        @Override public boolean attach(int videoIndex, int sinkId, String surface) {
            assertEquals(CAMERA, videoIndex);
            if (duringAttach != null) duringAttach.run();
            if (!attachSucceeds || sinks.containsKey(sinkId)) return false;
            sinks.put(sinkId, surface);
            return true;
        }
        @Override public void detach(int videoIndex, int sinkId) {
            sinks.remove(sinkId);
        }
        @Override public long frameAgeMs(int videoIndex, int sinkId) {
            return sinks.containsKey(sinkId) ? frameAge : -1;
        }
    }

    @Test
    public void yieldingAfterOverlayStartsDuringAttachLeavesOverlayAndActivityIntact() {
        Cameras cameras = new Cameras();
        cameras.sinks.put(CameraProbe.MAIN_ACTIVITY_SINK, "main activity");
        cameras.duringAttach = () -> cameras.mainPreview = "new signal overlay";
        PreviewTileOutput<String> output = new PreviewTileOutput<>(cameras);

        assertTrue(output.attach(CAMERA, "launcher", 0));
        output.detach(CAMERA); // Service detects the overlay after attach and yields.

        assertEquals("new signal overlay", cameras.mainPreview);
        assertEquals("main activity", cameras.sinks.get(CameraProbe.MAIN_ACTIVITY_SINK));
        assertFalse(cameras.sinks.containsKey(CameraProbe.PREVIEW_TILE_SINK));
    }

    @Test
    public void releaseResumeBetweenRefreshesReopensTheRemovedOutputAndClaimsDemand() {
        Cameras cameras = new Cameras();
        CameraHandoffState handoff = new CameraHandoffState();
        PreviewTileOutput<String> output = new PreviewTileOutput<>(cameras);
        String key = PreviewTileProtocol.demandKey(CAMERA);
        handoff.require(key, true);
        assertTrue(output.attach(CAMERA, "launcher", handoff.generation()));
        handoff.ready(key, true, handoff.generation());

        handoff.transition(true);
        cameras.sinks.clear(); // Native RELEASE removes all preview sinks.
        handoff.transition(false); // Both transitions precede the service's next refresh.
        long generation = handoff.generation();

        assertTrue(output.needsReattach(generation));
        assertEquals(-1, output.frameAgeMs(CAMERA, generation));
        assertTrue(output.attach(CAMERA, "launcher", generation));
        handoff.ready(key, true, generation);

        assertFalse(output.needsReattach(generation));
        assertEquals(25, output.frameAgeMs(CAMERA, generation));
        assertEquals("claimed", handoff.evaluate(false, generation, 1, 0, false, true, false));
    }

    @Test
    public void handoffDuringAttachDoesNotMakeOldOutputReadyInNewGeneration() {
        Cameras cameras = new Cameras();
        CameraHandoffState handoff = new CameraHandoffState();
        cameras.duringAttach = () -> {
            handoff.transition(true);
            handoff.transition(false);
        };
        PreviewTileOutput<String> output = new PreviewTileOutput<>(cameras);
        assertTrue(output.attach(CAMERA, "launcher", handoff.generation()));

        assertTrue(output.needsReattach(handoff.generation()));
        assertEquals(-1, output.frameAgeMs(CAMERA, handoff.generation()));
    }

    @Test
    public void aFreshOverlayCannotMaskAStalledExternalOutput() {
        Cameras cameras = new Cameras();
        PreviewTileOutput<String> output = new PreviewTileOutput<>(cameras);
        assertTrue(output.attach(CAMERA, "launcher", 0));
        cameras.frameAge = 6000;

        assertEquals(6000, output.frameAgeMs(CAMERA, 0));
        output.detach(CAMERA);
        assertEquals(-1, output.frameAgeMs(CAMERA, 0));
        assertEquals("overlay", cameras.mainPreview);
    }

    @Test
    public void replacingSurfaceReleasesTheOldSinkBeforeAttachingTheNewOne() {
        Cameras cameras = new Cameras();
        PreviewTileOutput<String> output = new PreviewTileOutput<>(cameras);
        assertTrue(output.attach(CAMERA, "first surface", 0));
        assertTrue(output.attach(CAMERA, "replacement", 0));

        assertEquals("replacement", cameras.sinks.get(CameraProbe.PREVIEW_TILE_SINK));
        assertEquals("overlay", cameras.mainPreview);
        assertFalse(output.needsReattach(0));
    }

    @Test
    public void failedReplacementCannotRetainReadinessFromThePreviousOutput() {
        Cameras cameras = new Cameras();
        PreviewTileOutput<String> output = new PreviewTileOutput<>(cameras);
        assertTrue(output.attach(CAMERA, "first surface", 0));
        cameras.attachSucceeds = false;

        assertFalse(output.attach(CAMERA, "replacement", 0));
        assertTrue(output.needsReattach(0));
        assertEquals(-1, output.frameAgeMs(CAMERA, 0));
        assertFalse(cameras.sinks.containsKey(CameraProbe.PREVIEW_TILE_SINK));
    }
}
