package com.bydwatch.companion.data;

import android.content.Context;

import com.bydwatch.companion.BuildConfig;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Debug-build persistence for diagnostic, UI and widget logs.
 *
 * <p>Entries land in one file per local day under {@code files/debug-logs}. Files older than
 * {@link #COMPRESS_AFTER_DAYS} days are gzipped, and archives older than {@link #MAX_RETAIN_DAYS}
 * are deleted. Everything here is a no-op in release builds.
 */
public final class DebugLogStore {

    static final int COMPRESS_AFTER_DAYS = 3;
    static final int MAX_RETAIN_DAYS = 30;

    private static final String DIR_NAME = "debug-logs";
    private static final String FILE_PREFIX = "byd-";
    private static final String LOG_SUFFIX = ".log";
    private static final String GZ_SUFFIX = ".log.gz";
    private static final String DATE_PATTERN = "yyyy-MM-dd";

    private static volatile File logDir;
    private static volatile String lastDay;
    private static volatile ExecutorService io;

    private DebugLogStore() {
    }

    /** Starts the debug log store. No-op in release builds, without a context, or under Robolectric. */
    public static void init(Context context) {
        if (!BuildConfig.DEBUG || context == null) return;
        if ("robolectric".equalsIgnoreCase(android.os.Build.FINGERPRINT)
                || "robolectric".equalsIgnoreCase(android.os.Build.BRAND)) {
            return;
        }
        File dir = new File(context.getFilesDir(), DIR_NAME);
        logDir = dir;
        lastDay = null;
        ExecutorService executor = ensureExecutor();
        executor.execute(() -> rotateAndCompress(dir, System.currentTimeMillis()));
    }

    /** Appends one formatted entry to today's file, creating it lazily. */
    public static void append(String message) {
        if (!BuildConfig.DEBUG || message == null) return;
        final File dir = logDir;
        final ExecutorService executor = io;
        if (dir == null || executor == null) return;

        final long nowMs = System.currentTimeMillis();
        final String day = dayString(nowMs, TimeZone.getDefault());
        final String line = "[" + new SimpleDateFormat("HH:mm:ss", Locale.US)
                .format(new Date(nowMs)) + "] " + message + "\n";

        try {
            executor.execute(() -> {
                String previous = lastDay;
                if (!dir.exists() && !dir.mkdirs()) return;
                File target = new File(dir, FILE_PREFIX + day + LOG_SUFFIX);
                try (FileWriter writer = new FileWriter(target, true)) {
                    writer.write(line);
                } catch (IOException ignored) {
                    return;
                }
                if (!day.equals(previous)) {
                    lastDay = day;
                    rotateAndCompress(dir, nowMs);
                }
            });
        } catch (RuntimeException ignored) {
            // The executor may have been shut down by a test; logging must never break the caller.
        }
    }

    /** Last {@code maxChars} characters of today's file, trimmed to a complete first line. */
    public static String readRecentTail(int maxChars) {
        if (!BuildConfig.DEBUG || maxChars <= 0) return "";
        final File dir = logDir;
        if (dir == null) return "";
        File file = new File(dir,
                FILE_PREFIX + dayString(System.currentTimeMillis(), TimeZone.getDefault()) + LOG_SUFFIX);
        if (!file.isFile()) return "";
        try (RandomAccessFile reader = new RandomAccessFile(file, "r")) {
            long length = reader.length();
            if (length <= 0L) return "";
            long start = Math.max(0L, length - maxChars);
            byte[] bytes = new byte[(int) (length - start)];
            reader.seek(start);
            reader.readFully(bytes);
            String text = new String(bytes, StandardCharsets.UTF_8);
            if (start > 0L) {
                int newline = text.indexOf('\n');
                if (newline < 0) return "";
                text = text.substring(newline + 1);
            }
            return text;
        } catch (IOException | RuntimeException ignored) {
            return "";
        }
    }

    /** The debug log directory, or {@code null} until {@link #init(Context)} ran. */
    public static File getLogDir() {
        return logDir;
    }

    /** Every daily log and archive, newest first. Empty in release builds or before init. */
    public static List<File> listLogFiles() {
        if (!BuildConfig.DEBUG) return Collections.emptyList();
        File dir = logDir;
        if (dir == null) return Collections.emptyList();
        File[] files = dir.listFiles();
        if (files == null) return Collections.emptyList();
        List<File> out = new ArrayList<>();
        for (File file : files) {
            if (file == null || !file.isFile()) continue;
            String name = file.getName();
            if (!name.startsWith(FILE_PREFIX)) continue;
            if (!name.endsWith(LOG_SUFFIX) && !name.endsWith(GZ_SUFFIX)) continue;
            out.add(file);
        }
        out.sort((a, b) -> b.getName().compareTo(a.getName()));
        return out;
    }

    /**
     * A file the Share Sheet can expose: the single plain log when there is only one, otherwise a
     * zip of every log and archive. {@code null} in release builds or when nothing is logged yet.
     */
    public static File buildShareBundle(Context context) {
        if (!BuildConfig.DEBUG || context == null) return null;
        return buildShareBundle(new File(context.getCacheDir(), "shared-logs"));
    }

    static File buildShareBundle(File shareCacheDir) {
        if (!BuildConfig.DEBUG || shareCacheDir == null) return null;
        ExecutorService executor = io;
        if (executor != null && !executor.isShutdown()) {
            try {
                executor.submit(() -> {}).get(1, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // A failed barrier must not block sharing what is already on disk.
            }
        }

        List<File> files = listLogFiles();
        if (files.isEmpty()) return null;
        if (files.size() == 1 && files.get(0).getName().endsWith(LOG_SUFFIX)) {
            return files.get(0);
        }

        if (!shareCacheDir.exists() && !shareCacheDir.mkdirs()) return null;
        File[] stale = shareCacheDir.listFiles(
                (dir, name) -> name.startsWith("byd-debug-logs-") && name.endsWith(".zip"));
        if (stale != null) {
            for (File old : stale) {
                //noinspection ResultOfMethodCallIgnored
                old.delete();
            }
        }

        File zip = new File(shareCacheDir,
                "byd-debug-logs-"
                        + dayString(System.currentTimeMillis(), TimeZone.getDefault())
                        + ".zip");
        try (FileOutputStream out = new FileOutputStream(zip);
             ZipOutputStream zos = new ZipOutputStream(out)) {
            byte[] buffer = new byte[8192];
            for (File file : files) {
                zos.putNextEntry(new ZipEntry(file.getName()));
                try (FileInputStream in = new FileInputStream(file)) {
                    int read;
                    while ((read = in.read(buffer)) > 0) {
                        zos.write(buffer, 0, read);
                    }
                }
                zos.closeEntry();
            }
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            zip.delete();
            return null;
        }
        return zip;
    }

    /**
     * Compresses daily logs older than {@link #COMPRESS_AFTER_DAYS} days and prunes archives older
     * than {@link #MAX_RETAIN_DAYS} days. Never throws.
     */
    static void rotateAndCompress(File dir, long nowMs) {
        if (dir == null) return;
        File[] files = dir.listFiles();
        if (files == null) return;

        Calendar compressCutoff = midnight(nowMs, TimeZone.getDefault());
        compressCutoff.add(Calendar.DAY_OF_YEAR, -COMPRESS_AFTER_DAYS);
        Calendar pruneCutoff = midnight(nowMs, TimeZone.getDefault());
        pruneCutoff.add(Calendar.DAY_OF_YEAR, -MAX_RETAIN_DAYS);

        for (File file : files) {
            if (file == null || !file.isFile()) continue;
            String name = file.getName();
            if (!name.startsWith(FILE_PREFIX)) continue;

            if (name.endsWith(GZ_SUFFIX)) {
                Calendar day = parseDay(name, GZ_SUFFIX);
                if (day != null && day.before(pruneCutoff)) {
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                }
            } else if (name.endsWith(LOG_SUFFIX)) {
                Calendar day = parseDay(name, LOG_SUFFIX);
                if (day != null && !day.after(compressCutoff)) {
                    compress(file);
                }
            }
        }
    }

    private static void compress(File source) {
        File target = new File(source.getParentFile(), source.getName() + ".gz");
        File tmp = new File(source.getParentFile(), target.getName() + ".tmp");
        boolean written = false;
        try (FileInputStream in = new FileInputStream(source);
             FileOutputStream out = new FileOutputStream(tmp);
             GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) {
                gzip.write(buffer, 0, read);
            }
            written = true;
        } catch (IOException ignored) {
            written = false;
        }
        if (!written) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return;
        }
        try {
            try {
                Files.move(tmp.toPath(), target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            //noinspection ResultOfMethodCallIgnored
            source.delete();
        } catch (IOException ignored) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    private static Calendar parseDay(String name, String suffix) {
        int end = name.length() - suffix.length();
        if (end <= FILE_PREFIX.length()) return null;
        String date = name.substring(FILE_PREFIX.length(), end);
        SimpleDateFormat format = new SimpleDateFormat(DATE_PATTERN, Locale.US);
        format.setLenient(false);
        try {
            Date parsed = format.parse(date);
            if (parsed == null) return null;
            Calendar day = Calendar.getInstance();
            day.setTime(parsed);
            day.set(Calendar.HOUR_OF_DAY, 0);
            day.set(Calendar.MINUTE, 0);
            day.set(Calendar.SECOND, 0);
            day.set(Calendar.MILLISECOND, 0);
            return day;
        } catch (ParseException ignored) {
            return null;
        }
    }

    private static Calendar midnight(long nowMs, TimeZone zone) {
        Calendar day = Calendar.getInstance(zone, Locale.US);
        day.setTimeInMillis(nowMs);
        day.set(Calendar.HOUR_OF_DAY, 0);
        day.set(Calendar.MINUTE, 0);
        day.set(Calendar.SECOND, 0);
        day.set(Calendar.MILLISECOND, 0);
        return day;
    }

    private static String dayString(long nowMs, TimeZone zone) {
        SimpleDateFormat format = new SimpleDateFormat(DATE_PATTERN, Locale.US);
        format.setTimeZone(zone);
        return format.format(new Date(nowMs));
    }

    private static ExecutorService ensureExecutor() {
        ExecutorService current = io;
        if (current == null || current.isShutdown()) {
            synchronized (DebugLogStore.class) {
                current = io;
                if (current == null || current.isShutdown()) {
                    current = Executors.newSingleThreadExecutor(r -> {
                        Thread thread = new Thread(r, "byd-debug-log");
                        thread.setDaemon(true);
                        return thread;
                    });
                    io = current;
                }
            }
        }
        return current;
    }

    static void initForTesting(File dir) {
        logDir = dir;
        lastDay = null;
        ensureExecutor();
    }

    static void resetForTesting() {
        logDir = null;
        lastDay = null;
        ExecutorService current = io;
        io = null;
        if (current != null) {
            current.shutdownNow();
        }
    }

    static void awaitIoForTesting() {
        ExecutorService current = io;
        if (current == null) return;
        try {
            current.submit(() -> {}).get(5, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // A failed barrier still returns control to the test.
        }
    }
}
