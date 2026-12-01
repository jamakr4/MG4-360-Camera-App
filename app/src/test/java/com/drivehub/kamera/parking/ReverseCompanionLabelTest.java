package com.drivehub.kamera.parking;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class ReverseCompanionLabelTest {
    @Test public void labelsSayWhetherDataArrivedBeforeGivingADistance() {
        assertEquals("F: no data", ReverseCompanionOverlay.CompanionView.label("F", 40, false));
        assertEquals("F: 40 cm", ReverseCompanionOverlay.CompanionView.label("F", 40, true));
        assertEquals("R: --", ReverseCompanionOverlay.CompanionView.label("R", -1, true));
    }
}
