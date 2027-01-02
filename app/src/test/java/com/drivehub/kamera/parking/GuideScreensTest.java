package com.drivehub.kamera.parking;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;

public class GuideScreensTest {
    /** A 2x1 screen, its pixels being 1 to 8. */
    private static ByteArrayInputStream screen(boolean colourSpace, int pixels) {
        ByteBuffer b = ByteBuffer.allocate((colourSpace ? 16 : 12) + pixels).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(2).putInt(1).putInt(1);
        if (colourSpace)
            b.putInt(99);
        for (int i = 1; i <= pixels; i++)
            b.put((byte) i);
        return new ByteArrayInputStream(b.array());
    }

    @Test public void thePixelsAreFoundWithAndWithoutAColourSpace() throws IOException {
        for (boolean colourSpace : new boolean[] { false, true }) {
            GuideScreens.Screen s = GuideScreens.read(screen(colourSpace, 8));
            assertEquals(2, s.width);
            assertEquals(1, s.height);
            assertEquals(8, s.pixels.remaining());
            assertEquals(1, s.pixels.get(0));
        }
    }

    @Test public void aCutOrRefusedCaptureIsAnError() {
        assertThrows(IOException.class, () -> GuideScreens.read(screen(false, 5)));
        assertThrows(IOException.class, () -> GuideScreens.read(new ByteArrayInputStream(new byte[0])));
    }
}
