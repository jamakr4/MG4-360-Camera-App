package com.drivehub.kamera.birdseye;

import org.junit.Test;
import static org.junit.Assert.*;

public class PanelZoomTest {
    private static PanelZoom box() {
        PanelZoom z = new PanelZoom();
        z.box(424, 0, 1354, 640);
        return z;
    }

    @Test public void unzoomedIsTheIdentity() {
        PanelZoom z = box();
        assertFalse(z.zoomed());
        assertEquals(500, z.mapX(500), 1e-3);
        assertEquals(100, z.mapY(100), 1e-3);
    }

    @Test public void thePinchFocusStaysUnderTheFingers() {
        PanelZoom z = box();
        z.scaleBy(2, 700, 400);
        assertTrue(z.zoomed());
        assertEquals(700, z.mapX(700), 1e-3);
        assertEquals(400, z.mapY(400), 1e-3);
    }

    @Test public void theZoomedImageAlwaysCoversTheBox() {
        PanelZoom z = box();
        z.scaleBy(3, 424, 0);
        z.panBy(10_000, 10_000);
        assertTrue(z.mapX(424) <= 424 + 1e-3);
        assertTrue(z.mapY(0) <= 1e-3);
        z.panBy(-50_000, -50_000);
        assertTrue(z.mapX(1354) >= 1354 - 1e-3);
        assertTrue(z.mapY(640) >= 640 - 1e-3);
    }

    @Test public void scaleIsBoundedAndResetRestoresTheIdentity() {
        PanelZoom z = box();
        z.scaleBy(100, 900, 300);
        assertEquals(PanelZoom.MAX_SCALE, z.scale, 0);
        z.scaleBy(0.001f, 900, 300);
        assertEquals(1, z.scale, 0);
        z.scaleBy(Float.NaN, 900, 300);
        assertEquals(1, z.scale, 0);
        z.scaleBy(2, 500, 100);
        z.reset();
        assertEquals(800, z.mapX(800), 1e-3);
    }

    @Test public void aDragMovesTheImageWithTheFinger() {
        PanelZoom z = box();
        z.scaleBy(2, 889, 320);
        float before = z.mapX(889);
        z.panBy(40, 0);
        assertEquals(before + 40, z.mapX(889), 1e-3);
    }
}
