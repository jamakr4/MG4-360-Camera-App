package com.drivehub.kamera.signal;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class OemDataServiceConnectionTest {
    @Test public void onlyAFirstChangedOrLateAnswerIsLogged() {
        assertTrue(OemDataServiceConnection.isNews(-1, 5000, false, true));
        assertFalse(OemDataServiceConnection.isNews(5000, 6040, true, true));
        assertTrue(OemDataServiceConnection.isNews(5000, 6040, true, false));
        assertTrue(OemDataServiceConnection.isNews(5000, 9000, true, true));
    }
}
