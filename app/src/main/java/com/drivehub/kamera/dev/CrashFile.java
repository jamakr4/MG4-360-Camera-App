package com.drivehub.kamera.dev;

import android.content.Context;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Date;

/**
 * Dev: why the app stopped, and the runtime log that dies with it. Written next to the manoeuvre
 * recordings, so the diagnostic export takes it along.
 */
public final class CrashFile {
    private static final int MAX_BYTES = 200_000;

    /** Keeps the system's own handling: the app still stops. */
    public static void install(Context context) {
        Thread.UncaughtExceptionHandler system = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, failure) -> {
            write(context, "app stopped on " + thread.getName(), failure);
            if (system != null)
                system.uncaughtException(thread, failure);
        });
    }

    public static synchronized void write(Context context, String what, Throwable failure) {
        try {
            File dir = new File(context.getFilesDir(), "manoeuvres");
            if (!dir.isDirectory() && !dir.mkdirs())
                return;
            File file = new File(dir, "crash.txt");
            try (FileOutputStream out = new FileOutputStream(file, file.length() < MAX_BYTES)) {
                out.write(("=== " + new Date() + " " + com.drivehub.kamera.BuildConfig.VERSION_NAME + " " + what + "\n"
                        + Log.getStackTraceString(failure) + "\n" + DevRuntimeLog.snapshot() + "\n\n").getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
        } catch (IOException | RuntimeException | OutOfMemoryError ignored) {
            // Nothing left to tell it to.
        }
    }

    private CrashFile() {}
}
