package com.drivehub.kamera.dashcam;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/** Per-volume ring. A ready file can finish an interrupted commit after a restart or USB remount. */
final class ParkingSnapshotStore {
    static final int LIMIT = 50;
    static final String DIRECTORY = "Parking snapshot";

    interface Encoder {
        void write(OutputStream out) throws IOException;
    }

    static synchronized File save(File baseDir, Encoder encoder) throws IOException {
        File dir = new File(baseDir, DIRECTORY);
        Files.createDirectories(dir.toPath());
        File cursor = new File(dir, ".last-slot");
        File[] ready = dir.listFiles((parent, name) -> name.matches("\\.ready-(?:[1-9]|[1-4][0-9]|50)"));
        if (ready == null) throw new IOException("Cannot read " + dir);
        if (ready.length > 1) throw new IOException("Multiple pending parking snapshots");
        if (ready.length == 1) {
            int slot = Integer.parseInt(ready[0].getName().substring(".ready-".length()));
            publish(dir, cursor, ready[0], slot);
        }

        int last = 0;
        if (cursor.exists()) {
            try (FileInputStream in = new FileInputStream(cursor)) {
                last = in.read();
                if (last < 1 || last > LIMIT || in.read() != -1)
                    throw new IOException("Invalid parking snapshot slot");
            }
        }

        int slot = last % LIMIT + 1;
        File staging = new File(dir, ".writing");
        File pending = new File(dir, ".ready-" + slot);
        try {
            try (FileOutputStream out = new FileOutputStream(staging)) {
                encoder.write(out);
                out.getFD().sync();
            }
            move(staging, pending);
            return publish(dir, cursor, pending, slot);
        } finally {
            Files.deleteIfExists(staging.toPath());
        }
    }

    private static File publish(File dir, File cursor, File pending, int slot) throws IOException {
        // Keep the complete pending JPEG until both the cursor and its final slot are published.
        // Replaying these two operations selects the same slot even after a clock change.
        File nextCursor = new File(dir, ".last-slot.tmp");
        try (FileOutputStream out = new FileOutputStream(nextCursor)) {
            out.write(slot);
            out.getFD().sync();
        }
        move(nextCursor, cursor);
        File target = new File(dir, String.format(Locale.ROOT, "parking-%02d.jpg", slot));
        move(pending, target);
        return target;
    }

    private static void move(File source, File target) throws IOException {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }

    private ParkingSnapshotStore() {}
}
