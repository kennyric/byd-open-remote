package com.bydwatch.companion.ui;

import org.junit.Test;

import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class TimelapseDiagnosticsTest {

    @Test
    public void sessionRecordsAndSnapshotsMetrics() throws Exception {
        Class<?> sessionClass;
        try {
            sessionClass = Class.forName("com.bydwatch.companion.ui.JourneyDiagnostics$Session");
        } catch (ClassNotFoundException missing) {
            throw new AssertionError("JourneyDiagnostics.Session is missing", missing);
        }
        java.lang.reflect.Constructor<?> constructor = sessionClass.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object session = constructor.newInstance();
        invoke(session, "recordLoadMetrics", new Class<?>[]{long.class, int.class, int.class, int.class},
                123L, 45, 12, 3);
        invoke(session, "recordRouteMetrics", new Class<?>[]{long.class, int.class, int.class},
                456L, 2, 9);
        invoke(session, "recordPreviewRender", new Class<?>[]{long.class}, 7L);
        invoke(session, "recordPreviewRender", new Class<?>[]{long.class}, 11L);
        invoke(session, "recordPreviewRender", new Class<?>[]{long.class}, 3L);
        invoke(session, "recordExportFrame", new Class<?>[]{long.class}, 4L);
        invoke(session, "recordExportFrame", new Class<?>[]{long.class}, 13L);
        Object snapshot = invoke(session, "snapshot", new Class<?>[0]);
        assertTrue("Session.snapshot() must return a Map", snapshot instanceof Map);
        Map<?, ?> metrics = (Map<?, ?>) snapshot;
        assertMetric(metrics, "load_ms", 123);
        assertMetric(metrics, "ping_rows", 45);
        assertMetric(metrics, "timeline_points", 12);
        assertMetric(metrics, "timeline_legs", 3);
        assertMetric(metrics, "route_ms", 456);
        assertMetric(metrics, "joinable_legs", 2);
        assertMetric(metrics, "route_vertices", 9);
        assertMetric(metrics, "preview_render_count", 3);
        assertMetric(metrics, "preview_render_total_ms", 21);
        assertMetric(metrics, "preview_render_max_ms", 11);
        assertMetric(metrics, "export_frames", 2);
        assertMetric(metrics, "export_render_total_ms", 17);
        assertMetric(metrics, "export_render_max_ms", 13);
    }

    @Test
    public void resetExportMetricsPreservesLoadMetrics() throws Exception {
        Class<?> sessionClass;
        try {
            sessionClass = Class.forName("com.bydwatch.companion.ui.JourneyDiagnostics$Session");
        } catch (ClassNotFoundException missing) {
            throw new AssertionError("JourneyDiagnostics.Session is missing", missing);
        }
        java.lang.reflect.Constructor<?> constructor = sessionClass.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object session = constructor.newInstance();
        invoke(session, "recordLoadMetrics", new Class<?>[]{long.class, int.class, int.class, int.class},
                123L, 45, 12, 3);
        invoke(session, "recordExportFrame", new Class<?>[]{long.class}, 4L);
        invoke(session, "recordExportFrame", new Class<?>[]{long.class}, 13L);
        invoke(session, "resetExportMetrics", new Class<?>[0]);

        Object snapshot = invoke(session, "snapshot", new Class<?>[0]);
        assertTrue("Session.snapshot() must return a Map", snapshot instanceof Map);
        Map<?, ?> metrics = (Map<?, ?>) snapshot;
        assertMetric(metrics, "load_ms", 123);
        assertMetric(metrics, "export_frames", 0);
        assertMetric(metrics, "export_render_total_ms", 0);
        assertMetric(metrics, "export_render_max_ms", 0);
    }

    @Test
    public void loadingAndRoutingRecordDiagnosticsMetrics() throws Exception {
        String source = read("src/main/java/com/bydwatch/companion/ui/TimelapseActivity.java");
        String loadPings = methodBody(source, "private void loadPings");
        String resolveRoads = methodBody(source, "private void resolveRoads");
        assertTrue("missing loadPings declaration", !loadPings.isEmpty());
        assertTrue("loadPings must call recordLoadMetrics", loadPings.contains("recordLoadMetrics"));
        assertDebugGuardBeforeDiagnostics("loadPings", loadPings,
                "System.nanoTime()", "recordLoadMetrics");
        assertTrue("missing resolveRoads declaration", !resolveRoads.isEmpty());
        assertTrue("resolveRoads must call recordRouteMetrics", resolveRoads.contains("recordRouteMetrics"));
        assertDebugGuardBeforeDiagnostics("resolveRoads", resolveRoads,
                "System.nanoTime()", "recordRouteMetrics");
    }

    private static void assertDebugGuardBeforeDiagnostics(String methodName, String body,
                                                          String timingCall, String recordCall) {
        int debugGuard = body.indexOf("BuildConfig.DEBUG");
        int timing = body.indexOf(timingCall);
        int record = body.indexOf(recordCall);
        assertTrue(methodName + " must guard diagnostic timing with BuildConfig.DEBUG",
                debugGuard >= 0 && timing >= 0 && debugGuard < timing);
        assertTrue(methodName + " must guard diagnostic recording with BuildConfig.DEBUG",
                debugGuard < record);
    }


    private static Object invoke(Object target, String name, Class<?>[] parameterTypes,
                                 Object... arguments) throws Exception {
        Method method;
        try {
            method = target.getClass().getDeclaredMethod(name, parameterTypes);
        } catch (NoSuchMethodException missing) {
            throw new AssertionError("JourneyDiagnostics.Session." + name + " is missing", missing);
        }
        method.setAccessible(true);
        return method.invoke(target, arguments);
    }

    @Test
    public void previewControllerForwardsRenderDurationToDiagnostics() throws Exception {
        String source = read("src/main/java/com/bydwatch/companion/ui/TimelapseActivity.java");
        String controller = methodBody(source, "private TimelapsePreviewController createPreviewController");
        assertTrue("missing createPreviewController declaration", !controller.isEmpty());
        assertTrue("preview sink must forward onPreviewRender to diagnosticsSession.recordPreviewRender",
                controller.contains("onPreviewRender(long")
                        && controller.contains("diagnosticsSession.recordPreviewRender"));
    }

    @Test
    public void exportFrameDiagnosticsAreWiredAtRenderAndStart() throws Exception {
        String exporter = read("src/main/java/com/bydwatch/companion/ui/TimelapseExporter.java");
        String encoder = methodBody(exporter, "private static File runEncoder");
        assertTrue("missing runEncoder declaration", !encoder.isEmpty());
        int render = encoder.indexOf("renderer.render(canvas, paint, frame, progress, heading)");
        int callback = encoder.indexOf("listener.onFrameRendered");
        assertTrue("runEncoder must report onFrameRendered after renderer.render",
                render >= 0 && callback > render);

        String activity = read("src/main/java/com/bydwatch/companion/ui/TimelapseActivity.java");
        int progressStart = activity.indexOf("private final TimelapseExporter.Progress exportProgress");
        int progressEnd = progressStart < 0 ? -1 : activity.indexOf("};", progressStart);
        assertTrue("missing exportProgress declaration", progressStart >= 0 && progressEnd > progressStart);
        String progress = activity.substring(progressStart, progressEnd);
        assertTrue("exportProgress must forward rendered frame duration to diagnosticsSession.recordExportFrame",
                progress.contains("onFrameRendered") && progress.contains("diagnosticsSession.recordExportFrame"));

        String startExport = methodBodyFromLastDeclaration(activity,
                "private void startExport(int durationSeconds, boolean showBranding");
        assertTrue("missing startExport declaration", !startExport.isEmpty());
        int reset = startExport.indexOf("diagnosticsSession.resetExportMetrics");
        int export = startExport.indexOf("startFollowExport(");
        if (export < 0) export = startExport.indexOf("renderVideo(");
        assertTrue("startExport must reset export metrics before starting export",
                reset >= 0 && export >= 0 && reset < export);
    }

    @Test
    public void followZoomReportSeparatesPlannedTravelFromEndingPullback() throws Exception {
        Object session = newSession();
        invoke(session, "recordFollowZoomStats",
                new Class<?>[]{double[].class, Double.class, Double.class},
                new double[]{14, 15, 16, 17, 18}, 17.5, 13.0);
        Map<?, ?> metrics = snapshot(session);
        List<String> lines = Arrays.asList(invokeFormatReport(metrics).split("\n"));
        Map<String, Number> expected = new java.util.LinkedHashMap<>();
        expected.put("follow_travel_zoom_frame_count", 5);
        expected.put("follow_travel_zoom_min", 14);
        expected.put("follow_travel_zoom_p50", 16);
        expected.put("follow_travel_zoom_p95", 18);
        expected.put("follow_travel_zoom_max", 18);
        expected.put("follow_ending_zoom_start", 17.5);
        expected.put("follow_ending_zoom_end", 13);
        for (Map.Entry<String, Number> entry : expected.entrySet()) {
            String key = entry.getKey();
            assertTrue(key, metrics.get(key) instanceof Number);
            assertEquals(key, entry.getValue().doubleValue(),
                    ((Number) metrics.get(key)).doubleValue(), 0.0);
            assertTrue(key, lines.contains(key + ": " + metrics.get(key)));
        }
        assertTrue(lines.contains("follow_zoom_unit: MapLibre zoom levels (higher is closer)"));

        String source = read("src/main/java/com/bydwatch/companion/ui/TimelapseActivity.java")
                .replaceAll("\\s+", "");
        String render = methodBody(source, "privatevoidrenderFollowVideo");
        int record = render.indexOf("diagnosticsSession.recordFollowZoomStats(");
        assertTrue("record Follow zoom stats during export", record >= 0);
        String planning = render.substring(0, record);
        assertTrue("read planned zoom and classify ending frames at the same index",
                Pattern.compile("plan\\.frameViewports\\[(\\w+)\\]\\.zoom.*plan\\.frameEndingProgress\\[\\1\\]>0"
                        + "|plan\\.frameEndingProgress\\[(\\w+)\\]>0.*plan\\.frameViewports\\[\\2\\]\\.zoom")
                        .matcher(planning).find());
    }

    @Test
    public void exportWallTimeIsIndependentOfRenderSumAndResets() throws Exception {
        Object session = newSession();
        invoke(session, "recordExportFrame", new Class<?>[]{long.class}, 4L);
        invoke(session, "recordExportFrame", new Class<?>[]{long.class}, 6L);
        invoke(session, "recordExportWallMs", new Class<?>[]{long.class}, 7000L);
        Map<?, ?> metrics = snapshot(session);
        assertMetric(metrics, "export_render_total_ms", 10);
        assertMetric(metrics, "export_wall_ms", 7000);
        List<String> lines = Arrays.asList(invokeFormatReport(metrics).split("\n"));
        assertTrue(lines.contains("export_render_total_ms: 10"));
        assertTrue(lines.contains("export_wall_ms: 7000"));
        invoke(session, "resetExportMetrics", new Class<?>[0]);
        assertMetric(snapshot(session), "export_wall_ms", 0);
    }

    @Test
    public void activityRecordsElapsedExportTimeOnEveryTerminalPath() throws Exception {
        String source = read("src/main/java/com/bydwatch/companion/ui/TimelapseActivity.java")
                .replaceAll("\\s+", "");
        String start = methodBodyFromLastDeclaration(source, "privatevoidstartExport(");
        Matcher clock = Pattern.compile("(\\w+)=SystemClock\\.elapsedRealtime\\(\\)").matcher(start);
        assertTrue("startExport must capture SystemClock.elapsedRealtime() before export starts",
                clock.find() && clock.start() < start.indexOf("startFollowExport("));

        String elapsed = "SystemClock.elapsedRealtime()-" + clock.group(1);
        for (String terminal : Arrays.asList("finishExport", "finishExportCancelled", "abortFollowExport")) {
            String body = methodBody(source, "privatevoid" + terminal);
            StringBuilder path = new StringBuilder(body);
            Matcher calls = Pattern.compile("\\b(\\w+)\\(").matcher(body);
            while (calls.find()) {
                String declaration = "privatevoid" + calls.group(1);
                if (source.contains(declaration + "(")) {
                    path.append(methodBody(source, declaration));
                }
            }
            assertTrue(terminal + " must record elapsed export time",
                    path.indexOf(elapsed) >= 0 && path.indexOf("diagnosticsSession.recordExportWallMs(") >= 0);
        }
    }

    private static void assertMetric(Map<?, ?> metrics, String key, int expected) {
        assertTrue("snapshot missing " + key, metrics.containsKey(key));
        assertEquals("unexpected " + key, expected, ((Number) metrics.get(key)).intValue());
    }


    @Test
    public void exportContextIdentifiesRunInSnapshotAndReport() throws Exception {
        String routeFingerprint = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        Object session = newSession();
        invoke(session, "recordExportContext",
                new Class<?>[]{String.class, int.class, int.class, long.class,
                        int.class, int.class, String.class},
                "follow", 30, 60, 316405L, 1522, 69244, routeFingerprint);

        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("export_mode", "follow");
        expected.put("export_fps", 30);
        expected.put("export_duration_seconds", 60);
        expected.put("export_expected_frames", 1800);
        expected.put("active_duration_seconds", 316405L);
        expected.put("resolved_route_leg_count", 1522);
        expected.put("resolved_route_vertex_count", 69244);
        expected.put("route_fingerprint", routeFingerprint);

        Map<?, ?> metrics = snapshot(session);
        List<String> reportLines = Arrays.asList(invokeFormatReport(metrics).split("\n"));
        for (Map.Entry<String, Object> field : expected.entrySet()) {
            String key = field.getKey();
            Object value = field.getValue();
            Object actual = metrics.get(key);
            if (value instanceof Number) {
                assertTrue("snapshot must contain numeric " + key, actual instanceof Number);
                assertEquals("unexpected " + key, ((Number) value).longValue(),
                        ((Number) actual).longValue());
            } else {
                assertEquals("unexpected " + key, value, actual);
            }
            assertTrue("report missing exact value for " + key,
                    reportLines.contains(key + ": " + value));
        }
    }

    @Test
    public void sha256FileHashesExactApkBytes() throws Exception {
        Class<?> diagnostics = Class.forName("com.bydwatch.companion.ui.JourneyDiagnostics");
        Method sha256File;
        try {
            sha256File = diagnostics.getDeclaredMethod("sha256File", File.class);
        } catch (NoSuchMethodException missing) {
            throw new AssertionError("JourneyDiagnostics.sha256File(File) is missing", missing);
        }
        assertTrue("sha256File must be static", Modifier.isStatic(sha256File.getModifiers()));
        sha256File.setAccessible(true);

        File fixture = File.createTempFile("journey-diagnostics-", ".apk");
        try {
            Files.write(fixture.toPath(), "apk-fingerprint-fixture".getBytes(StandardCharsets.UTF_8));
            assertEquals("SHA-256 must be lowercase hex for the exact bytes",
                    "ea65ef6b8e39b481d3cfe8d258d553015295809bc0038b722c441ad97f492df2",
                    sha256File.invoke(null, fixture));
        } finally {
            Files.deleteIfExists(fixture.toPath());
        }
    }

    @Test
    public void startExportRecordsRequestedSettingsAndFingerprintsRenderingRoute() throws Exception {
        String source = read("src/main/java/com/bydwatch/companion/ui/TimelapseActivity.java");
        String start = methodBody(source.replaceAll("\\s+", " "),
                "private void startExport(int durationSeconds, boolean showBranding, FollowCamera.Mode exportMode)");
        assertFalse("missing startExport overload that accepts exportMode", start.isEmpty());

        Matcher context = Pattern.compile("diagnosticsSession\\.recordExportContext\\s*\\(([^;]+)\\);")
                .matcher(start);
        assertTrue("startExport must record the requested export context", context.find());
        String arguments = context.group(1);
        assertTrue("export context must use the requested mode, renderer FPS and requested duration",
                arguments.matches("\\s*[^,]*\\bexportMode\\b[^,]*,\\s*TimelapseExporter\\.FPS"
                        + "\\s*,\\s*durationSeconds\\s*,.*"));

        Matcher fingerprint = Pattern.compile("(?:(\\w+)\\s*=\\s*)?RoutedJourney\\.routeFingerprint"
                + "\\s*\\(\\s*(\\w+)(\\.resolvedLegs\\(\\))?\\s*\\)").matcher(start);
        assertTrue("startExport must fingerprint the resolved export route", fingerprint.find());
        String fingerprintValue = fingerprint.group(1) == null ? fingerprint.group() : fingerprint.group(1);
        assertTrue("export context must record the computed route fingerprint",
                arguments.matches(".*,\\s*" + Pattern.quote(fingerprintValue) + "\\s*"));

        String journey = fingerprint.group(2);
        if (fingerprint.group(3) == null) {
            Matcher legs = Pattern.compile("\\b" + Pattern.quote(journey)
                    + "\\s*=\\s*(\\w+)\\.resolvedLegs\\(\\)\\s*;").matcher(start);
            assertTrue("fingerprint input must come from the export journey's resolvedLegs()", legs.find());
            journey = legs.group(1);
        }
        String rendering = start.substring(context.end());
        for (String entryPoint : Arrays.asList("startFollowExport", "renderVideo", "captureLiveSnapshot")) {
            assertTrue(entryPoint + " must receive the fingerprinted journey",
                    Pattern.compile("\\b" + entryPoint + "\\s*\\(\\s*(?:[^;]*,\\s*)?"
                            + Pattern.quote(journey) + "\\s*[,)]").matcher(rendering).find());
        }
    }

    @Test
    public void shareJourneyDiagnosticsAddsInstalledBuildIdentityOnWorkerBeforeSharing() throws Exception {
        String source = read("src/main/java/com/bydwatch/companion/ui/TimelapseActivity.java");
        String share = methodBody(source.replaceAll("\\s+", " "), "private void shareJourneyDiagnostics()");
        assertFalse("missing shareJourneyDiagnostics declaration", share.isEmpty());

        Matcher thread = Pattern.compile("new Thread\\s*\\(\\s*\\(\\s*\\)\\s*->\\s*\\{").matcher(share);
        assertTrue("shareJourneyDiagnostics must hash the installed APK on a worker thread", thread.find());
        String worker = methodBodyAt(share, thread.start());
        String afterWorker = share.substring(thread.end() + worker.length());
        assertTrue("the APK hashing worker must be started",
                Pattern.compile("^}\\s*(?:,\\s*\"[^\"]*\")?\\s*\\)\\s*\\.start\\s*\\(")
                        .matcher(afterWorker).find());

        String workerWork = worker.split("\\brunOnUiThread\\s*\\(", 2)[0];
        Matcher hash = Pattern.compile("(?:(\\w+)\\s*=\\s*)?JourneyDiagnostics\\.sha256File\\s*\\("
                + "\\s*new File\\s*\\(\\s*getApplicationInfo\\(\\)\\.sourceDir\\s*\\)\\s*\\)").matcher(workerWork);
        assertTrue("worker must hash the installed APK at getApplicationInfo().sourceDir", hash.find());

        String hashValue = hash.group(1) == null ? hash.group() : hash.group(1);
        int format = share.indexOf("JourneyDiagnostics.formatReport");
        int provider = share.indexOf("FileProvider.getUriForFile");
        int send = share.indexOf("Intent.ACTION_SEND");
        int stream = share.indexOf("Intent.EXTRA_STREAM");
        assertTrue("diagnostics must format before sharing the report through FileProvider",
                format >= 0 && format < provider && provider < send && send < stream);
        String reportSetup = share.substring(0, format);
        assertTrue("report must include the installed APK hash before formatting",
                reportSetup.contains(".put(\"installed_apk_sha256\", " + hashValue + ")"));
        assertTrue("report must include the app version code before formatting",
                reportSetup.contains(".put(\"app_version_code\", BuildConfig.VERSION_CODE)"));
        assertTrue("report must include the app build type before formatting",
                reportSetup.contains(".put(\"app_build_type\", BuildConfig.BUILD_TYPE)"));
    }

    @Test
    public void exportRenderPercentilesUseRecordedDurations() throws Exception {
        Object session = newSession();
        recordDistribution(session);

        Map<?, ?> metrics = snapshot(session);
        assertMetric(metrics, "export_frames", 100);
        assertMetric(metrics, "export_render_p50_ms", 33);
        assertMetric(metrics, "export_render_p95_ms", 100);
        assertMetric(metrics, "export_render_p99_ms", 101);
    }

    @Test
    public void exportStageStatsSummarizePerFrameDistributions() throws Exception {
        Object session = newSession();
        long[] trailUs = {100L, 300L, 1000L};
        long[] baseMapUs = {10L, 20L};
        for (int frameIndex = 0; frameIndex < trailUs.length; frameIndex++) {
            Map<String, Long> stages = new LinkedHashMap<>();
            stages.put("trail_us", trailUs[frameIndex]);
            if (frameIndex < baseMapUs.length) {
                stages.put("base_map_us", baseMapUs[frameIndex]);
            }
            invoke(session, "recordExportFrame",
                    new Class<?>[]{long.class, int.class, float.class, Map.class},
                    4L, frameIndex, frameIndex / 2f, stages);
        }

        Map<?, ?> metrics = snapshot(session);
        assertTrue("snapshot missing export_stage_stats", metrics.containsKey("export_stage_stats"));
        Object stageStats = metrics.get("export_stage_stats");
        assertTrue("export_stage_stats must be a Map", stageStats instanceof Map);
        Map<?, ?> stages = (Map<?, ?>) stageStats;

        assertTrue("trail_us stats must be a Map", stages.get("trail_us") instanceof Map);
        Map<?, ?> trail = (Map<?, ?>) stages.get("trail_us");
        assertMetric(trail, "count", 3);
        assertMetric(trail, "total_us", 1400);
        assertMetric(trail, "p50_us", 300);
        assertMetric(trail, "p95_us", 1000);
        assertMetric(trail, "p99_us", 1000);
        assertMetric(trail, "max_us", 1000);

        assertTrue("base_map_us stats must be a Map", stages.get("base_map_us") instanceof Map);
        Map<?, ?> baseMap = (Map<?, ?>) stages.get("base_map_us");
        assertMetric(baseMap, "count", 2);
        assertMetric(baseMap, "total_us", 30);
        assertMetric(baseMap, "p50_us", 10);
        assertMetric(baseMap, "p95_us", 20);
        assertMetric(baseMap, "p99_us", 20);
        assertMetric(baseMap, "max_us", 20);

        String report = invokeFormatReport(metrics);
        assertTrue("report missing export_stage_stats summary",
                report.contains("export_stage_stats: " + stageStats + "\n"));
        assertTrue("report exceeds 12 KB", report.getBytes(StandardCharsets.UTF_8).length <= 12 * 1024);
    }

    @Test
    public void exportCountsOnlyFramesStrictlyOverThresholds() throws Exception {
        Object session = newSession();
        recordDistribution(session);

        Map<?, ?> metrics = snapshot(session);
        assertMetric(metrics, "export_frames_over_33_ms", 40);
        assertMetric(metrics, "export_frames_over_100_ms", 4);
    }

    @Test
    public void exportKeepsFiveSlowestFramesByTotalWorkWithOnlySafeDetails() throws Exception {
        Object session = newSession();
        long[] drainUs = {40_000, 90_000, 60_000, 10_000, 120_000, 20_000, 75_000};
        for (int frameIndex = 0; frameIndex < drainUs.length; frameIndex++) {
            recordDetailedFrame(session, frameIndex, drainUs[frameIndex]);
        }

        Map<?, ?> metrics = snapshot(session);
        assertMetric(metrics, "export_frames", 7);
        assertMetric(metrics, "export_render_max_ms", 36);
        List<?> slowFrames = slowFrames(metrics);
        assertEquals("only five slowest frames should be retained", 5, slowFrames.size());

        // Encoder drain changes the ranking relative to render duration alone.
        int[] expectedFrameIndices = {4, 1, 6, 2, 0};
        for (int rank = 0; rank < expectedFrameIndices.length; rank++) {
            int frameIndex = expectedFrameIndices[rank];
            assertSlowFrame(slowFrames.get(rank), frameIndex, drainUs[frameIndex]);
        }
    }

    @Test
    public void resetClearsExportPercentilesAndThresholdCounts() throws Exception {
        Object session = newSession();
        invoke(session, "recordLoadMetrics", new Class<?>[]{long.class, int.class, int.class, int.class},
                123L, 45, 12, 3);
        recordDistribution(session);
        invoke(session, "resetExportMetrics", new Class<?>[0]);

        Map<?, ?> reset = snapshot(session);
        assertMetric(reset, "load_ms", 123);
        assertMetric(reset, "export_frames", 0);
        assertMetric(reset, "export_render_p50_ms", 0);
        assertMetric(reset, "export_render_p95_ms", 0);
        assertMetric(reset, "export_render_p99_ms", 0);
        assertMetric(reset, "export_frames_over_33_ms", 0);
        assertMetric(reset, "export_frames_over_100_ms", 0);

        invoke(session, "recordExportFrame", new Class<?>[]{long.class}, 8L);
        Map<?, ?> nextExport = snapshot(session);
        assertMetric(nextExport, "export_frames", 1);
        assertMetric(nextExport, "export_render_p50_ms", 8);
        assertMetric(nextExport, "export_render_p95_ms", 8);
        assertMetric(nextExport, "export_render_p99_ms", 8);
        assertMetric(nextExport, "export_frames_over_33_ms", 0);
        assertMetric(nextExport, "export_frames_over_100_ms", 0);
    }

    @Test
    public void resetClearsSlowFrameSamplesBeforeNextExport() throws Exception {
        Object session = newSession();
        recordDetailedFrame(session, 6, 120_000);
        recordDetailedFrame(session, 4, 90_000);
        invoke(session, "resetExportMetrics", new Class<?>[0]);

        assertTrue("reset must drop slow-frame samples", slowFrames(snapshot(session)).isEmpty());

        recordDetailedFrame(session, 0, 1_000);
        List<?> nextExport = slowFrames(snapshot(session));
        assertEquals("only the new export's frame should remain", 1, nextExport.size());
        assertSlowFrame(nextExport.get(0), 0, 1_000);
    }

    @Test
    public void reportIncludesExportPercentilesAndThresholdCounts() throws Exception {
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("export_render_p50_ms", 33);
        metrics.put("export_render_p95_ms", 100);
        metrics.put("export_render_p99_ms", 101);
        metrics.put("export_frames_over_33_ms", 40);
        metrics.put("export_frames_over_100_ms", 4);

        String report = invokeFormatReport(metrics);
        for (Map.Entry<String, Object> metric : metrics.entrySet()) {
            assertTrue("report missing " + metric.getKey(),
                    report.contains(metric.getKey() + ": " + metric.getValue() + "\n"));
        }
    }

    @Test
    public void reportAllowListsSlowFrameDetailsAndRemainsBounded() throws Exception {
        Map<String, Object> metrics = new LinkedHashMap<>();
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("frame_index", 6);
        frame.put("progress", 0.75f);
        frame.putAll(stageMicros(6, 75_000));
        Map<String, String> privateDetails = new LinkedHashMap<>();
        privateDetails.put("vin", "SENTINEL_FRAME_VIN");
        privateDetails.put("gps", "SENTINEL_FRAME_GPS");
        privateDetails.put("url", "SENTINEL_FRAME_URL");
        privateDetails.put("token", "SENTINEL_FRAME_TOKEN");
        privateDetails.put("cookie", "SENTINEL_FRAME_COOKIE");
        privateDetails.put("pin", "SENTINEL_FRAME_PIN");
        privateDetails.put("password", "SENTINEL_FRAME_PASSWORD");
        privateDetails.put("stacktrace", repeat("SENTINEL_FRAME_STACKTRACE", 1_000));
        frame.putAll(privateDetails);
        metrics.put("export_slowest_frames", Arrays.asList(frame));
        metrics.putAll(privateDetails);

        String report = invokeFormatReport(metrics);
        assertTrue("report missing export_slowest_frames", report.contains("export_slowest_frames"));
        assertTrue("report missing frame index", report.contains("frame_index"));
        assertTrue("report missing relative progress", report.contains("progress"));
        assertTrue("report missing relative progress value", report.contains("0.75"));
        for (Map.Entry<String, Long> stage : stageMicros(6, 75_000).entrySet()) {
            assertTrue("report missing stage " + stage.getKey(), report.contains(stage.getKey()));
            assertTrue("report missing duration for " + stage.getKey(),
                    report.contains(String.valueOf(stage.getValue())));
        }
        for (String key : privateDetails.keySet()) {
            assertFalse("report exposes private field " + key, report.contains(key));
        }
        assertFalse("report exposes private frame data", report.contains("SENTINEL_FRAME_"));
        assertTrue("report exceeds 12 KB", report.getBytes(StandardCharsets.UTF_8).length <= 12 * 1024);
    }

    @Test
    public void elapsedPhasesIncludePausesAndResetBetweenExports() throws Exception {
        Object session = newSession();
        invoke(session, "beginTiming", new Class<?>[]{long.class, long.class}, 100L, 80L);
        invoke(session, "encoderEntered", new Class<?>[]{long.class}, 200L);
        invoke(session, "frameStarted", new Class<?>[]{int.class, long.class}, 0, 250L);
        invoke(session, "frameDrained", new Class<?>[]{long.class}, 350L);
        invoke(session, "frameStarted", new Class<?>[]{int.class, long.class}, 1, 1350L);
        invoke(session, "frameDrained", new Class<?>[]{long.class}, 1450L);
        invoke(session, "loopEnded", new Class<?>[]{long.class}, 1460L);
        invoke(session, "encoderReturned", new Class<?>[]{long.class}, 1500L);
        invoke(session, "finishTiming", new Class<?>[]{long.class, long.class}, 1520L, 1400L);
        Map<?, ?> result = snapshot(session);
        assertMetric(result, "export_prepare_ms", 100);
        assertMetric(result, "export_encoder_setup_ms", 50);
        assertMetric(result, "export_frame_work_ms", 200);
        assertMetric(result, "export_between_frames_ms", 1000);
        assertMetric(result, "export_longest_gap_before_frame", 1);
        assertMetric(result, "export_longest_gap_ms", 1000);
        assertMetric(result, "export_loop_tail_ms", 10);
        assertMetric(result, "export_encoder_finish_ms", 40);
        assertMetric(result, "export_ui_return_ms", 20);
        assertMetric(result, "export_suspend_estimate_ms", 100);
        invoke(session, "resetExportMetrics", new Class<?>[]{});
        assertFalse(snapshot(session).containsKey("export_longest_gap_ms"));
    }

    private static Object newSession() throws Exception {
        Class<?> sessionClass;
        try {
            sessionClass = Class.forName("com.bydwatch.companion.ui.JourneyDiagnostics$Session");
        } catch (ClassNotFoundException missing) {
            throw new AssertionError("JourneyDiagnostics.Session is missing", missing);
        }
        java.lang.reflect.Constructor<?> constructor = sessionClass.getDeclaredConstructor();
        constructor.setAccessible(true);
        return constructor.newInstance();
    }

    private static Map<?, ?> snapshot(Object session) throws Exception {
        Object snapshot = invoke(session, "snapshot", new Class<?>[0]);
        assertTrue("Session.snapshot() must return a Map", snapshot instanceof Map);
        return (Map<?, ?>) snapshot;
    }

    private static void recordDistribution(Object session) throws Exception {
        // Repeat values around each percentile so interpolation and nearest-rank agree.
        // Record from slowest to fastest to require percentile calculation independent of insertion order.
        long[] durations = {101, 100, 34, 33, 10};
        int[] counts = {4, 16, 20, 30, 30};
        for (int group = 0; group < durations.length; group++) {
            for (int sample = 0; sample < counts[group]; sample++) {
                invoke(session, "recordExportFrame", new Class<?>[]{long.class}, durations[group]);
            }
        }
    }

    private static void recordDetailedFrame(Object session, int frameIndex, long drainUs)
            throws Exception {
        invoke(session, "recordExportFrame",
                new Class<?>[]{long.class, int.class, float.class, Map.class},
                30L + frameIndex, frameIndex, frameIndex / 8f, stageMicros(frameIndex, drainUs));
    }

    private static Map<String, Long> stageMicros(int frameIndex, long drainUs) {
        Map<String, Long> stages = new LinkedHashMap<>();
        stages.put("lock_us", 101L);
        stages.put("base_map_us", 25_000L + 1_000L * frameIndex);
        stages.put("trail_us", 2_003L);
        stages.put("stops_us", 404L);
        stages.put("vehicle_us", 505L);
        stages.put("endpoints_us", 606L);
        stages.put("hud_us", 707L);
        stages.put("post_us", 808L);
        stages.put("encoder_drain_us", drainUs);
        stages.put("lateness_us", 909L);
        return stages;
    }

    private static List<?> slowFrames(Map<?, ?> metrics) {
        assertTrue("snapshot missing export_slowest_frames", metrics.containsKey("export_slowest_frames"));
        Object frames = metrics.get("export_slowest_frames");
        assertTrue("export_slowest_frames must be a List", frames instanceof List);
        return (List<?>) frames;
    }

    private static void assertSlowFrame(Object sample, int frameIndex, long drainUs) {
        assertTrue("slow-frame sample must be a Map", sample instanceof Map);
        Map<?, ?> frame = (Map<?, ?>) sample;
        Map<String, Long> stages = stageMicros(frameIndex, drainUs);
        LinkedHashSet<String> expectedKeys = new LinkedHashSet<>(Arrays.asList("frame_index", "progress"));
        expectedKeys.addAll(stages.keySet());
        assertEquals("slow-frame fields must be allowlisted", expectedKeys, frame.keySet());
        assertMetric(frame, "frame_index", frameIndex);
        assertTrue("progress must be numeric", frame.get("progress") instanceof Number);
        assertEquals("unexpected relative progress", frameIndex / 8.0,
                ((Number) frame.get("progress")).doubleValue(), 0.000001);
        for (Map.Entry<String, Long> stage : stages.entrySet()) {
            assertTrue("stage duration must be numeric: " + stage.getKey(),
                    frame.get(stage.getKey()) instanceof Number);
            assertEquals("unexpected stage microseconds: " + stage.getKey(),
                    stage.getValue().longValue(), ((Number) frame.get(stage.getKey())).longValue());
        }
    }

    @Test
    public void reportContainsOnlySafeMetricsAndIsBounded() throws Exception {
        Map<String, Object> metrics = new LinkedHashMap<>();
        String[] safeKeys = {
                "app_version", "device_model", "android_api", "range_days", "load_ms",
                "ping_rows", "timeline_points", "timeline_legs", "route_ms",
                "joinable_legs", "route_vertices", "preview_render_count",
                "preview_render_total_ms", "preview_render_max_ms", "export_frames",
                "export_render_total_ms", "export_render_max_ms"
        };
        for (int i = 0; i < safeKeys.length; i++) {
            metrics.put(safeKeys[i], "SAFE_VALUE_" + i);
        }
        metrics.put("vin", "SENTINEL_VIN_9X");
        metrics.put("gps", "SENTINEL_GPS_COORDINATES");
        metrics.put("url", "SENTINEL_URL_PRIVATE");
        metrics.put("token", "SENTINEL_TOKEN_ABC");
        metrics.put("cookie", "SENTINEL_COOKIE_XYZ");
        metrics.put("pin", "SENTINEL_PIN_9876");
        metrics.put("password", "SENTINEL_PASSWORD_QWE");
        metrics.put("stacktrace", "SENTINEL_STACKTRACE_LINE");

        Class<?> diagnostics;
        try {
            diagnostics = Class.forName("com.bydwatch.companion.ui.JourneyDiagnostics");
        } catch (ClassNotFoundException missing) {
            throw new AssertionError("JourneyDiagnostics class is missing", missing);
        }
        Method format;
        try {
            format = diagnostics.getDeclaredMethod("formatReport", Map.class);
        } catch (NoSuchMethodException missing) {
            throw new AssertionError("JourneyDiagnostics.formatReport(Map) is missing", missing);
        }
        assertTrue("formatReport must be static", Modifier.isStatic(format.getModifiers()));
        format.setAccessible(true);
        Object result = format.invoke(null, metrics);
        assertNotNull("formatReport returned null", result);
        assertTrue("formatReport must return String", result instanceof String);
        String report = (String) result;

        for (String key : safeKeys) {
            assertTrue("report missing safe key " + key, report.contains(key));
        }
        for (int i = 0; i < safeKeys.length; i++) {
            assertTrue("report missing safe value for " + safeKeys[i],
                    report.contains("SAFE_VALUE_" + i));
        }
        assertFalse(report.contains("SENTINEL_VIN_9X"));
        assertFalse(report.contains("SENTINEL_GPS_COORDINATES"));
        assertFalse(report.contains("SENTINEL_URL_PRIVATE"));
        assertFalse(report.contains("SENTINEL_TOKEN_ABC"));
        assertFalse(report.contains("SENTINEL_COOKIE_XYZ"));
        assertFalse(report.contains("SENTINEL_PIN_9876"));
        assertFalse(report.contains("SENTINEL_PASSWORD_QWE"));
        assertFalse(report.contains("SENTINEL_STACKTRACE_LINE"));
        assertTrue("report exceeds 12 KB", report.getBytes(StandardCharsets.UTF_8).length <= 12 * 1024);
    }

    @Test
    public void reportWithVeryLongDeviceModelIsBounded() throws Exception {
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("device_model", repeat("長い端末モデル", 10_000));
        String report = invokeFormatReport(metrics);
        assertTrue("report exceeds 12 KB with a very long device_model",
                report.getBytes(StandardCharsets.UTF_8).length <= 12 * 1024);
    }

    @Test
    public void debugOnlyShareActionUsesFileProviderAndPreservesTripExport() throws Exception {
        String source = read("src/main/java/com/bydwatch/companion/ui/TimelapseActivity.java");
        String menu = methodBody(source, "private void showTimelapseMenu");
        String diagnosticsShare = methodBody(source, "private void shareJourneyDiagnostics");
        assertTrue("missing timelapse menu", !menu.isEmpty());
        assertTrue("diagnostics menu must be debug-only", menu.contains("BuildConfig.DEBUG"));
        assertTrue("diagnostics menu label missing",
                menu.contains("R.string.timelapse_share_diagnostics"));
        assertTrue("diagnostics menu must invoke shareJourneyDiagnostics()",
                menu.contains("shareJourneyDiagnostics()"));
        assertTrue("missing diagnostics share action", !diagnosticsShare.isEmpty());
        assertTrue("diagnostics sharing must format JourneyDiagnostics report",
                diagnosticsShare.contains("JourneyDiagnostics.formatReport"));
        assertTrue("diagnostics sharing must use FileProvider",
                diagnosticsShare.contains("FileProvider.getUriForFile"));
        assertTrue("diagnostics sharing must use ACTION_SEND",
                diagnosticsShare.contains("Intent.ACTION_SEND"));
        assertTrue("diagnostics sharing must grant read permission",
                diagnosticsShare.contains("FLAG_GRANT_READ_URI_PERMISSION"));
        assertFalse("diagnostics sharing must not use the legacy share bundle",
                diagnosticsShare.contains("DebugLogStore.buildShareBundle"));
        assertTrue("trip-data export menu item must remain",
                source.contains("R.string.timelapse_export_trip_data"));
        assertTrue("trip-data export handler must remain", source.contains("exportTripData();"));
    }

    @Test
    public void travelledTrailProjectsEachVertexOnce() throws Exception {
        String exporter = read("src/main/java/com/bydwatch/companion/ui/TimelapseExporter.java");
        String trail = methodBody(exporter, "private static void drawTravelledTrail");
        String leg = methodBody(trail, "for (RoutedJourney.TrailLeg leg : trailLegs)");
        String loopToken = "for (int i = 1; i < count; i++)";
        String loop = methodBody(leg, loopToken);
        assertTrue("missing trail segment loop", !loop.isEmpty());
        assertEquals("trail segment loop must project exactly one new uncached endpoint",
                1, loop.split("projectPoint\\(", -1).length - 1);
        assertEquals("trail segment loop must project exactly one new cached endpoint",
                1, loop.split("projectMercatorPoint\\(", -1).length - 1);
        String segments = loop.replaceAll("\\s+", " ");
        assertTrue("only visible segments project into to through mutually exclusive paths",
                segments.contains("if (visible) { if (prepared != null) { "
                        + "projectMercatorPoint(unwrap ? prepared.followMercatorLatitudes[i] "
                        + ": prepared.mercatorLatitudes[i], b.lng, projection, to); "
                        + "} else { projectPoint(b.lat, b.lng, projection, to); } "
                        + "} else { to[0] = from[0]; to[1] = from[1]; }"));

        String initialization = leg.substring(0, leg.indexOf(loopToken));
        assertTrue("trail must project the first vertex before the segment loop",
                initialization.replaceAll("\\s+", " ").contains(
                        "a = leg.vertices.get(0); if (prepared != null) { "
                        + "projectMercatorPoint(unwrap ? prepared.followMercatorLatitudes[0] "
                        + ": prepared.mercatorLatitudes[0], a.lng, projection, from); "
                        + "} else { projectPoint(a.lat, a.lng, projection, from); }"));
        assertEquals("trail must project the first uncached vertex exactly once",
                1, initialization.split("projectPoint\\(", -1).length - 1);
        assertEquals("trail must project the first cached vertex exactly once",
                1, initialization.split("projectMercatorPoint\\(", -1).length - 1);
        String buffers = trail.substring(0, trail.indexOf("for (RoutedJourney.TrailLeg leg : trailLegs)"));
        assertTrue("allocate both point buffers before traversing the legs",
                buffers.contains("float[] from = new float[2];")
                        && buffers.contains("float[] to = new float[2];"));
        assertFalse("reuse point buffers throughout each leg", leg.contains("new float["));
        assertTrue("trail must swap buffers to reuse the endpoint for the next segment",
                segments.contains("float[] previous = from; from = to; to = previous;"));
    }

    @Test
    public void travelledTrailLooksUpCorePathOnlyForNewRuns() throws Exception {
        String exporter = read("src/main/java/com/bydwatch/companion/ui/TimelapseExporter.java");
        String trail = methodBody(exporter, "private static void drawTravelledTrail");
        String loop = methodBody(trail, "for (int i = 1; i < count; i++)");
        assertTrue("missing trail segment loop", !loop.isEmpty());
        String newRun = methodBody(loop, "if (newRun)");
        assertTrue("missing newRun branch", !newRun.isEmpty());
        assertTrue("core path lookup must occur inside the newRun branch",
                newRun.contains("corePaths.get(key)"));
        assertEquals("core path lookup must occur only inside the newRun branch",
                newRun.split("corePaths\\.get\\(key\\)", -1).length,
                loop.split("corePaths\\.get\\(key\\)", -1).length);
    }

    @Test
    public void exportDialogRemovesCalmerFollowToggle() throws Exception {
        String layout = read("src/main/res/layout/dialog_timelapse_export.xml");
        assertFalse("export layout must not contain @+id/rowExportCalmerFollow",
                layout.contains("@+id/rowExportCalmerFollow"));
        assertFalse("export layout must not contain @+id/switchExportCalmerFollow",
                layout.contains("@+id/switchExportCalmerFollow"));
        assertFalse("export layout must not contain @+id/dividerExportCalmerFollow",
                layout.contains("@+id/dividerExportCalmerFollow"));

        String activity = read("src/main/java/com/bydwatch/companion/ui/TimelapseActivity.java");
        String export = methodBody(activity, "private void export");
        assertTrue("missing export declaration", !export.isEmpty());
        assertFalse("export() must not read switchExportCalmerFollow",
                export.contains("switchExportCalmerFollow"));
        assertFalse("export() must not reference calmerFollowSwitch",
                export.contains("calmerFollowSwitch"));
    }

    @Test
    public void followStartAlwaysEnablesAdaptiveModeAndRetryPreservesSetting() throws Exception {
        String activity = read("src/main/java/com/bydwatch/companion/ui/TimelapseActivity.java");
        String planRetry = methodBody(activity, "static FollowPlanResolution planFollowWithAutoOverride");
        assertTrue("missing planFollowWithAutoOverride declaration", !planRetry.isEmpty());
        assertTrue("budget retry must preserve activeBudget.calmerFollow on OVERRIDE_CONFIG",
                planRetry.contains("FollowCamera.OVERRIDE_CONFIG.withCalmerFollow(activeBudget.calmerFollow)"));

        String startExport = methodBodyFromLastDeclaration(activity,
                "private void startExport(int durationSeconds, boolean showBranding");
        assertTrue("missing startExport declaration", !startExport.isEmpty());
        assertTrue("Follow start path must enable adaptive mode with FollowCamera.DEFAULT_CONFIG.withCalmerFollow(true)",
                startExport.contains("FollowCamera.DEFAULT_CONFIG.withCalmerFollow(true)"));
        assertFalse("Follow start path must not depend on calmerFollow parameter",
                startExport.contains("withCalmerFollow(calmerFollow)"));
    }


    private static String methodBody(String source, String declarationToken) {
        int declaration = source.indexOf(declarationToken.endsWith(")")
                ? declarationToken : declarationToken + "(");
        return methodBodyAt(source, declaration);
    }

    private static String methodBodyFromLastDeclaration(String source, String declarationToken) {
        return methodBodyAt(source, source.lastIndexOf(declarationToken));
    }

    private static String methodBodyAt(String source, int declaration) {
        if (declaration < 0) return "";
        int open = source.indexOf('{', declaration);
        if (open < 0) return "";
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            if (source.charAt(i) == '{') depth++;
            else if (source.charAt(i) == '}' && --depth == 0) {
                return source.substring(open + 1, i);
            }
        }
        return "";
    }

    private static String invokeFormatReport(Map<?, ?> metrics) throws Exception {
        Class<?> diagnostics;
        try {
            diagnostics = Class.forName("com.bydwatch.companion.ui.JourneyDiagnostics");
        } catch (ClassNotFoundException missing) {
            throw new AssertionError("JourneyDiagnostics class is missing", missing);
        }
        Method format;
        try {
            format = diagnostics.getDeclaredMethod("formatReport", Map.class);
        } catch (NoSuchMethodException missing) {
            throw new AssertionError("JourneyDiagnostics.formatReport(Map) is missing", missing);
        }
        assertTrue("formatReport must be static", Modifier.isStatic(format.getModifiers()));
        format.setAccessible(true);
        Object result = format.invoke(null, metrics);
        assertNotNull("formatReport returned null", result);
        assertTrue("formatReport must return String", result instanceof String);
        return (String) result;
    }

    private static String repeat(String value, int count) {
        StringBuilder repeated = new StringBuilder(value.length() * count);
        for (int i = 0; i < count; i++) repeated.append(value);
        return repeated.toString();
    }

    private static String read(String relative) throws Exception {
        File file = new File(relative);
        if (!file.isFile()) file = new File("app/" + relative);
        assertTrue("missing " + relative, file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
