package com.drivehub.kamera.dashcam;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Locale;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ParkingSnapshotStoreTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void fiftySlotsRotateIndependentlyOnEachVolumeAndSurviveFailedWrites() throws Exception {
        File base = temp.newFolder("usb");
        File first = null;
        for (int i = 1; i <= 50; i++) {
            int value = i;
            File saved = ParkingSnapshotStore.save(base, out -> out.write(value));
            if (i == 1) first = saved;
        }
        try {
            ParkingSnapshotStore.save(base, out -> {
                out.write(99);
                throw new IOException("out of space");
            });
            fail("Incomplete snapshot published");
        } catch (IOException expected) {
            assertEquals("out of space", expected.getMessage());
        }
        assertArrayEquals(new byte[]{1}, Files.readAllBytes(first.toPath()));
        File internal = temp.newFolder("internal");
        assertEquals(first.getName(), ParkingSnapshotStore.save(internal, out -> out.write(7)).getName());
        assertEquals(first, ParkingSnapshotStore.save(base, out -> out.write(51)));
        File dir = first.getParentFile();
        assertEquals(50, dir.list((folder, name) -> name.endsWith(".jpg")).length);
        for (int i = 1; i <= 50; i++) {
            File slot = new File(dir, String.format(Locale.ROOT, "parking-%02d.jpg", i));
            assertArrayEquals(new byte[]{(byte) (i == 1 ? 51 : i)}, Files.readAllBytes(slot.toPath()));
        }
        assertFalse(new File(dir, ".writing").exists());
    }

    @Test public void interruptedCommitReplaysOnceWithOldOrNewCursor() throws Exception {
        for (int cursor : new int[]{1, 2}) {
            File base = temp.newFolder();
            File dir = ParkingSnapshotStore.save(base, out -> out.write(10)).getParentFile();
            Files.write(new File(dir, ".ready-2").toPath(), new byte[]{20});
            Files.write(new File(dir, ".last-slot").toPath(), new byte[]{(byte) cursor});
            File third = ParkingSnapshotStore.save(base, out -> out.write(30));
            assertEquals("parking-03.jpg", third.getName());
            assertArrayEquals(new byte[]{20}, Files.readAllBytes(new File(dir, "parking-02.jpg").toPath()));
            assertFalse(new File(dir, ".ready-2").exists());
        }
    }
}
