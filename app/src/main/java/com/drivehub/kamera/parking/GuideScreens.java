package com.drivehub.kamera.parking;

import android.graphics.Bitmap;
import android.os.Process;
import android.util.Log;
import com.drivehub.kamera.dev.DevRuntimeLog;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Dev: what the driver saw each time the guide's words changed, the whole screen with the cameras,
 * the path and the space on it. Half size, next to the guide trace, named after the same clock
 * (guide-STAMP-ELAPSEDMS-screen.jpg). Planning thread only, the work is done on its own one.
 *
 * <p>The system's screencap does it, which the system user may run: the cameras are separate
 * surfaces that drawing the views would leave out.
 */
final class GuideScreens {
    private static final String TAG = "GuideScreens";
    static final String SUFFIX = "-screen.jpg";
    static final int KEEP_FILES = 120;
    /** The new words need this long to reach the screen. */
    private static final long DRAWN_MS = 300;
    /** Same four bytes, the last one unused in the second. */
    private static final int RGBA_8888 = 1, RGBX_8888 = 2;
    /** Why there is no picture: the last reason, for the export. */
    static final String ERROR_FILE = "screen-error.txt";

    /** One screen as screencap writes it. */
    static final class Screen {
        int width, height;
        ByteBuffer pixels;
    }

    private final AtomicBoolean waiting = new AtomicBoolean();
    private ScheduledExecutorService io;
    private File dir;
    private String stamp;
    private long startMs;

    void open(File dir, String stamp, long nowMs) {
        close();
        this.dir = dir;
        this.stamp = stamp;
        startMs = nowMs;
        waiting.set(false);
        io = Executors.newSingleThreadScheduledExecutor(job -> new Thread(() -> {
            // screencap inherits it: the head unit comes first.
            Process.setThreadPriority(Process.THREAD_PRIORITY_LOWEST);
            job.run();
        }, TAG));
    }

    /** The words changed. One still waiting to be taken shows these as well. */
    void take(long nowMs) {
        if (io == null || !waiting.compareAndSet(false, true))
            return;
        File file = new File(dir, String.format(java.util.Locale.US, "%s%s-%07d%s", GuideTrace.PREFIX, stamp,
                nowMs - startMs + DRAWN_MS, SUFFIX));
        io.schedule(() -> save(file), DRAWN_MS, TimeUnit.MILLISECONDS);
    }

    /** What was asked for is still taken. */
    void close() {
        if (io != null)
            io.shutdown();
        io = null;
    }

    private void save(File file) {
        waiting.set(false);
        java.lang.Process process = null;
        try {
            process = new ProcessBuilder("/system/bin/screencap").start();
            Screen screen = read(process.getInputStream());
            Bitmap full = Bitmap.createBitmap(screen.width, screen.height, Bitmap.Config.ARGB_8888);
            full.copyPixelsFromBuffer(screen.pixels);
            Bitmap half = Bitmap.createScaledBitmap(full, screen.width / 2, screen.height / 2, true);
            try (FileOutputStream out = new FileOutputStream(file)) {
                half.compress(Bitmap.CompressFormat.JPEG, 80, out);
            }
            prune(file.getParentFile());
        } catch (IOException | RuntimeException | OutOfMemoryError failure) {
            Log.w(TAG, "No picture of the screen", failure);
            DevRuntimeLog.add("Guide", "no picture of the screen: " + failure);
            tell(new File(file.getParentFile(), ERROR_FILE), file.getName() + ": " + failure, process);
        } finally {
            if (process != null)
                process.destroy();
        }
    }

    private static void tell(File file, String what, java.lang.Process process) {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write((what + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            // Closed first: a screencap still writing its picture would never end.
            if (process != null) {
                process.getInputStream().close();
                InputStream said = process.getErrorStream();
                byte[] some = new byte[2000];
                int n = said.read(some);
                if (n > 0)
                    out.write(some, 0, n);
            }
        } catch (IOException ignored) {
            // The runtime log has the reason too.
        }
    }

    /** Width, height and format, a colour space on some versions, then the pixels. */
    static Screen read(InputStream in) throws IOException {
        DataInputStream data = new DataInputStream(in);
        Screen screen = new Screen();
        // Little-endian, as the head unit's processor.
        screen.width = Integer.reverseBytes(data.readInt());
        screen.height = Integer.reverseBytes(data.readInt());
        int format = Integer.reverseBytes(data.readInt());
        if (format != RGBA_8888 && format != RGBX_8888 || screen.width <= 0 || screen.height <= 0 || screen.width > 8192 || screen.height > 8192)
            throw new IOException("Screen of " + screen.width + "x" + screen.height + ", format " + format);
        int size = screen.width * screen.height * 4, length = 0, n;
        byte[] bytes = new byte[size + 4];
        while (length < bytes.length && (n = data.read(bytes, length, bytes.length - length)) > 0)
            length += n;
        if (length != size && length != size + 4)
            throw new EOFException(length + " bytes of " + size);
        screen.pixels = ByteBuffer.wrap(bytes, length - size, size).slice();
        return screen;
    }

    private static void prune(File dir) {
        File[] files = dir.listFiles((d, name) -> name.endsWith(SUFFIX));
        if (files == null)
            return;
        Arrays.sort(files, Comparator.comparing(File::getName).reversed());
        for (int i = KEEP_FILES; i < files.length; i++)
            if (!files[i].delete())
                Log.w(TAG, "Cannot delete " + files[i]);
    }
}
