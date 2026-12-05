package com.bydwatch.companion.data;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Daily debug log files: append, tail read, three-day compression and thirty-day pruning. */
public class DebugLogStoreTest {

    private static final long DAY_MS = 24L * 60L * 60L * 1000L;

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    private File logDir;

    @Before
    public void setUp() throws Exception {
        logDir = folder.newFolder("debug-logs");
        DebugLogStore.initForTesting(logDir);
    }

    @After
    public void tearDown() {
        DebugLogStore.resetForTesting();
    }

    @Test
    public void appendsEntriesIntoDailyLogFileAndReadsTail() throws Exception {
        DebugLogStore.append("first widget sync");
        DebugLogStore.append("second widget sync");
        DebugLogStore.awaitIoForTesting();

        File daily = new File(logDir, fileNameFor(0) + ".log");
        assertTrue("daily log file exists", daily.isFile());

        String contents = readText(daily);
        assertTrue(contents.contains("first widget sync"));
        assertTrue(contents.contains("second widget sync"));
        assertTrue("entries are timestamped", contents.startsWith("["));

        String tail = DebugLogStore.readRecentTail(4000);
        assertTrue(tail.contains("first widget sync"));
        assertTrue(tail.contains("second widget sync"));
        assertTrue(tail.endsWith("\n"));
    }

    @Test
    public void compressesLogsOlderThanThreeDaysAndKeepsRecentDaysUncompressed() throws Exception {
        for (int daysOld : new int[]{0, 1, 2, 3, 5}) {
            File log = new File(logDir, fileNameFor(daysOld) + ".log");
            try (FileWriter writer = new FileWriter(log)) {
                writer.write("entry-" + daysOld);
            }
        }

        DebugLogStore.rotateAndCompress(logDir, System.currentTimeMillis());

        for (int daysOld : new int[]{0, 1, 2}) {
            File log = new File(logDir, fileNameFor(daysOld) + ".log");
            assertTrue("day " + daysOld + " stays uncompressed", log.isFile());
            assertFalse("day " + daysOld + " has no archive",
                    new File(logDir, fileNameFor(daysOld) + ".log.gz").exists());
        }

        for (int daysOld : new int[]{3, 5}) {
            File log = new File(logDir, fileNameFor(daysOld) + ".log");
            File gz = new File(logDir, fileNameFor(daysOld) + ".log.gz");
            assertTrue("day " + daysOld + " is compressed", gz.isFile());
            assertFalse("day " + daysOld + " original is removed", log.exists());
            assertTrue("day " + daysOld + " contents survive",
                    readGzip(gz).contains("entry-" + daysOld));
        }
    }

    @Test
    public void prunesCompressedLogsOlderThanThirtyDays() throws Exception {
        writeGzip(new File(logDir, fileNameFor(35) + ".log.gz"), "old");
        writeGzip(new File(logDir, fileNameFor(5) + ".log.gz"), "recent");

        DebugLogStore.rotateAndCompress(logDir, System.currentTimeMillis());

        assertFalse("35-day archive is deleted",
                new File(logDir, fileNameFor(35) + ".log.gz").exists());
        assertTrue("5-day archive is kept",
                new File(logDir, fileNameFor(5) + ".log.gz").isFile());
    }

    @Test
    public void buildShareBundleReturnsSingleLogOrZipsMultipleLogs() throws Exception {
        File shareCacheDir = folder.newFolder("shared-logs");
        File first = new File(logDir, fileNameFor(0) + ".log");
        try (FileWriter writer = new FileWriter(first)) {
            writer.write("first-entry");
        }

        assertEquals("a single plain log is shared directly",
                first, DebugLogStore.buildShareBundle(shareCacheDir));

        File second = new File(logDir, fileNameFor(1) + ".log");
        try (FileWriter writer = new FileWriter(second)) {
            writer.write("second-entry");
        }
        File archive = new File(logDir, fileNameFor(2) + ".log.gz");
        writeGzip(archive, "third-entry");

        File bundle = DebugLogStore.buildShareBundle(shareCacheDir);
        assertTrue("multiple logs are zipped",
                bundle != null && bundle.getName().endsWith(".zip"));

        java.util.Map<String, byte[]> entries = new java.util.HashMap<>();
        try (java.util.zip.ZipInputStream in =
                     new java.util.zip.ZipInputStream(new FileInputStream(bundle))) {
            java.util.zip.ZipEntry entry;
            byte[] buffer = new byte[4096];
            while ((entry = in.getNextEntry()) != null) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                int read;
                while ((read = in.read(buffer)) > 0) {
                    out.write(buffer, 0, read);
                }
                entries.put(entry.getName(), out.toByteArray());
            }
        }

        assertEquals("all three log files are bundled", 3, entries.size());
        assertEquals("first-entry",
                new String(entries.get(first.getName()), StandardCharsets.UTF_8));
        assertEquals("second-entry",
                new String(entries.get(second.getName()), StandardCharsets.UTF_8));
        assertArrayEquals("archived log bytes survive the round trip",
                Files.readAllBytes(archive.toPath()), entries.get(archive.getName()));
    }

    private static String fileNameFor(int daysOld) {
        Calendar day = Calendar.getInstance();
        day.setTimeInMillis(System.currentTimeMillis() - daysOld * DAY_MS);
        return "byd-" + new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(day.getTimeInMillis()));
    }

    private static String readText(File file) throws Exception {
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String readGzip(File file) throws Exception {
        try (GZIPInputStream in = new GZIPInputStream(new FileInputStream(file))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void writeGzip(File file, String contents) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file);
             GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(contents.getBytes(StandardCharsets.UTF_8));
        }
    }
}
