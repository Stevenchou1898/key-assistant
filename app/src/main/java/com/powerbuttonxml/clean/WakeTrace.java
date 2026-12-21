package com.powerbuttonxml.clean;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Small persistent trace of wake-related events.
 *
 * The system log buffer rotates within minutes on this phone, which made an
 * incoming-call failure impossible to diagnose afterwards: the RINGING line was
 * already gone when the log was pulled. This file lives in the app's external
 * files directory (no storage permission needed, readable with adb pull) and is
 * capped so it never grows without bound. It contains only service and screen
 * events, never call numbers or message content.
 */
final class WakeTrace {
    private static final String TAG = "PowerButtonClean";
    private static final String NAME = "wake-trace.log";
    private static final long MAX_BYTES = 96 * 1024L;
    private static final long KEEP_BYTES = 32 * 1024L;
    private static final SimpleDateFormat FORMAT =
            new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);

    private WakeTrace() { }

    static void log(Context context, String message) {
        if (context == null) {
            return;
        }
        String line = FORMAT.format(new Date()) + " " + message + "\n";
        Log.i(TAG, message);
        try {
            File dir = context.getExternalFilesDir(null);
            if (dir == null) {
                return;
            }
            File file = new File(dir, NAME);
            synchronized (WakeTrace.class) {
                if (file.length() > MAX_BYTES) {
                    trim(file);
                }
                try (FileOutputStream out = new FileOutputStream(file, true)) {
                    out.write(line.getBytes("UTF-8"));
                }
            }
        } catch (Exception ignored) {
            // Diagnostics must never break the wake path.
        }
    }

    private static void trim(File file) throws Exception {
        long length = file.length();
        long start = Math.max(0L, length - KEEP_BYTES);
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            in.seek(start);
            byte[] buffer = new byte[(int) (length - start)];
            in.readFully(buffer);
            try (FileOutputStream out = new FileOutputStream(file, false)) {
                out.write(buffer);
            }
        }
    }
}
