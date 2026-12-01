package com.drivehub.kamera.dashcam;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.drivehub.kamera.birdseye.CameraSnapshotCapture;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ParkingSnapshotInstrumentedTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder(
            InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir());

    @Test public void jpegContainsFrontRearLeftRightAtFullResolution() throws Exception {
        int[] luma = {16, 76, 150, 235};
        CameraSnapshotCapture.Frame[] frames = new CameraSnapshotCapture.Frame[4];
        for (int i = 0; i < frames.length; i++) {
            byte[] raw = new byte[CameraSnapshotCapture.BYTES];
            for (int j = 0; j < raw.length; j += 2) {
                raw[j] = (byte) 128;
                raw[j + 1] = (byte) luma[i];
            }
            frames[i] = new CameraSnapshotCapture.Frame(raw, 10 + i, 1, 5, 1440);
        }
        CameraSnapshotCapture.Set captured = new CameraSnapshotCapture.Set(frames, 10);
        File file = ParkingSnapshotStore.save(temp.getRoot(), out -> ParkingSnapshot.writeJpeg(captured, out));
        assertEquals("Parking snapshot", file.getParentFile().getName());
        assertEquals("parking-01.jpg", file.getName());
        BitmapFactory.Options info = new BitmapFactory.Options();
        Bitmap image = BitmapFactory.decodeFile(file.getAbsolutePath(), info);
        assertEquals("image/jpeg", info.outMimeType);
        assertEquals(1440, image.getWidth());
        assertEquals(960, image.getHeight());
        try {
            assertEquals(156, Color.red(image.getPixel(360, 240)), 2);
            assertEquals(255, Color.red(image.getPixel(1080, 240)), 2);
            assertEquals(0, Color.red(image.getPixel(360, 720)), 2);
            assertEquals(70, Color.red(image.getPixel(1080, 720)), 2);
        } finally {
            image.recycle();
        }
    }
}
