package com.bydwatch.companion.ui;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Safe, bounded performance metrics for journey diagnostics. */
public final class JourneyDiagnostics {
    private static final int MAX_REPORT_BYTES = 12 * 1024;
    private static final int MAX_SLOW_FRAMES = 5;
    private static final String[] STAGE_KEYS = {
            "lock_us", "base_map_us", "trail_us", "stops_us", "vehicle_us",
            "endpoints_us", "hud_us", "post_us", "encoder_drain_us", "lateness_us"
    };
    private static final String[] STAGE_STAT_KEYS = {
            "count", "total_us", "p50_us", "p95_us", "p99_us", "max_us"
    };
    private static final String[] SAFE_KEYS = {
            "app_version", "app_version_code", "app_build_type", "installed_apk_sha256",
            "device_model", "android_api", "range_days", "load_ms",
            "ping_rows", "timeline_points", "timeline_legs", "route_ms", "joinable_legs",
            "route_vertices", "preview_render_count", "preview_render_total_ms",
            "preview_render_max_ms", "export_mode", "export_fps", "export_duration_seconds",
            "export_expected_frames", "active_duration_seconds", "resolved_route_leg_count",
            "resolved_route_vertex_count", "route_fingerprint", "export_frames",
            "export_render_total_ms",
            "follow_zoom_unit", "follow_travel_zoom_frame_count", "follow_travel_zoom_min",
            "follow_travel_zoom_p50", "follow_travel_zoom_p95", "follow_travel_zoom_max",
            "follow_ending_zoom_start", "follow_ending_zoom_end",
            "export_wall_ms",
            "export_prepare_ms",
            "export_encoder_setup_ms",
            "export_frame_work_ms",
            "export_between_frames_ms",
            "export_longest_gap_before_frame",
            "export_longest_gap_ms",
            "export_loop_tail_ms",
            "export_encoder_finish_ms",
            "export_ui_return_ms",
            "export_suspend_estimate_ms",
            "export_longest_work_ms",
            "export_longest_work_frame",
            "export_render_max_ms", "export_render_p50_ms", "export_render_p95_ms",
            "export_render_p99_ms", "export_frames_over_33_ms", "export_frames_over_100_ms",
            "export_slowest_frames", "export_stage_stats"
    };

    private JourneyDiagnostics() { }

    static String sha256File(File file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 unavailable", failure);
        }
        try (InputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[8192];
            int bytesRead;
            while ((bytesRead = input.read(buffer)) != -1) {
                digest.update(buffer, 0, bytesRead);
            }
        }
        byte[] hash = digest.digest();
        StringBuilder hex = new StringBuilder(hash.length * 2);
        for (byte value : hash) {
            hex.append(Character.forDigit((value & 0xff) >>> 4, 16));
            hex.append(Character.forDigit(value & 0x0f, 16));
        }
        return hex.toString();
    }

    public static String formatReport(Map<String, ?> metrics) {
        StringBuilder out = new StringBuilder("Journey diagnostics\n");
        if (metrics != null) {
            for (String key : SAFE_KEYS) {
                if (!metrics.containsKey(key)) continue;
                Object metric = metrics.get(key);
                if ("export_slowest_frames".equals(key)) {
                    metric = safeSlowFrames(metric);
                } else if ("export_stage_stats".equals(key)) {
                    metric = safeStageStats(metric);
                } else if (metric != null && !(metric instanceof String)
                        && !(metric instanceof Number) && !(metric instanceof Boolean)) {
                    continue;
                }
                String value = sanitize(String.valueOf(metric));
                String line = key + ": " + value + "\n";
                if (utf8Length(out.toString()) + utf8Length(line) > MAX_REPORT_BYTES) break;
                out.append(line);
            }
        }
        return out.toString();
    }

    private static Map<String, Map<String, Long>> safeStageStats(Object value) {
        Map<String, Map<String, Long>> stages = new LinkedHashMap<>();
        if (!(value instanceof Map<?, ?>)) return stages;
        Map<?, ?> source = (Map<?, ?>) value;
        for (String stage : STAGE_KEYS) {
            Object entry = source.get(stage);
            if (!(entry instanceof Map<?, ?>)) continue;
            Map<?, ?> stats = (Map<?, ?>) entry;
            Map<String, Long> safeStats = new LinkedHashMap<>();
            for (String key : STAGE_STAT_KEYS) {
                Object number = stats.get(key);
                if (number instanceof Number) {
                    safeStats.put(key, Math.max(0L, ((Number) number).longValue()));
                }
            }
            if (!safeStats.isEmpty()) stages.put(stage, safeStats);
        }
        return stages;
    }

    private static List<Map<String, Object>> safeSlowFrames(Object value) {
        List<Map<String, Object>> frames = new ArrayList<>();
        if (value instanceof List<?>) {
            for (Object sample : (List<?>) value) {
                if (!(sample instanceof Map<?, ?>)) continue;
                Map<?, ?> frame = (Map<?, ?>) sample;
                Object index = frame.get("frame_index");
                Object progress = frame.get("progress");
                if (!(index instanceof Number) || !(progress instanceof Number)) continue;
                frames.add(safeFrame(((Number) index).intValue(),
                        ((Number) progress).floatValue(), frame));
                if (frames.size() == MAX_SLOW_FRAMES) break;
            }
        }
        return frames;
    }

    private static Map<String, Object> safeFrame(int frameIndex, float progress, Map<?, ?> stages) {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("frame_index", Math.max(0, frameIndex));
        frame.put("progress", Float.isNaN(progress) ? 0f : Math.max(0f, Math.min(1f, progress)));
        for (String key : STAGE_KEYS) {
            Object value = stages == null ? null : stages.get(key);
            frame.put(key, value instanceof Number ? Math.max(0L, ((Number) value).longValue()) : 0L);
        }
        return frame;
    }

    private static String sanitize(String value) {
        StringBuilder clean = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            int codePoint = value.codePointAt(i);
            if (Character.charCount(codePoint) == 2) i++;
            if (Character.isISOControl(codePoint)
                    || (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE)) {
                clean.append('?');
            } else {
                clean.appendCodePoint(codePoint);
            }
        }
        return clean.toString();
    }

    private static int utf8Length(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    public static final class Session {
        private final Map<String, Object> metrics = new LinkedHashMap<>();
        private final Map<String, Object> exportContext = new LinkedHashMap<>();
        private long previewTotal;
        private long previewMax;
        private int previewCount;
        private long exportTotal;
        private long exportMax;
        private int exportCount;
        private int exportOver33;
        private int exportOver100;
        private final List<Long> exportDurations = new ArrayList<>();
        private final Map<String, List<Long>> exportStageDurations = new LinkedHashMap<>();
        private final List<SlowFrame> slowFrames = new ArrayList<>();

        private static final class SlowFrame {
            final long totalWorkUs;
            final Map<String, Object> details;

            SlowFrame(long durationMs, Map<String, Object> details) {
                this.details = details;
                totalWorkUs = durationMs * 1_000L
                        + (Long) details.get("lock_us")
                        + (Long) details.get("post_us")
                        + (Long) details.get("encoder_drain_us");
            }
        }

        public synchronized void recordLoadMetrics(long durationMs, int pingRows,
                                                   int timelinePoints, int timelineLegs) {
            metrics.put("load_ms", Math.max(0L, durationMs));
            metrics.put("ping_rows", Math.max(0, pingRows));
            metrics.put("timeline_points", Math.max(0, timelinePoints));
            metrics.put("timeline_legs", Math.max(0, timelineLegs));
        }

        public synchronized void recordRouteMetrics(long durationMs, int joinableLegs, int routeVertices) {
            metrics.put("route_ms", Math.max(0L, durationMs));
            metrics.put("joinable_legs", Math.max(0, joinableLegs));
            metrics.put("route_vertices", Math.max(0, routeVertices));
        }

        public synchronized void recordPreviewRender(long durationMs) {
            previewCount++;
            previewTotal += Math.max(0L, durationMs);
            previewMax = Math.max(previewMax, Math.max(0L, durationMs));
            metrics.put("preview_render_count", previewCount);
            metrics.put("preview_render_total_ms", previewTotal);
            metrics.put("preview_render_max_ms", previewMax);
        }

        public synchronized void recordExportContext(String mode, int fps, int durationSeconds,
                                                     long activeDurationSeconds, int resolvedLegCount,
                                                     int resolvedVertexCount, String routeFingerprint) {
            exportContext.put("export_mode", mode);
            exportContext.put("export_fps", fps);
            exportContext.put("export_duration_seconds", durationSeconds);
            exportContext.put("export_expected_frames", Math.max(1, durationSeconds * fps));
            exportContext.put("active_duration_seconds", activeDurationSeconds);
            exportContext.put("resolved_route_leg_count", resolvedLegCount);
            exportContext.put("resolved_route_vertex_count", resolvedVertexCount);
            exportContext.put("route_fingerprint", routeFingerprint);
        }

        public synchronized void recordExportFrame(long durationMs) {
            durationMs = Math.max(0L, durationMs);
            exportCount++;
            exportTotal += durationMs;
            exportMax = Math.max(exportMax, durationMs);
            exportDurations.add(durationMs);
            if (durationMs > 33) exportOver33++;
            if (durationMs > 100) exportOver100++;
            metrics.put("export_frames", exportCount);
            metrics.put("export_render_total_ms", exportTotal);
            metrics.put("export_render_max_ms", exportMax);
        }

        public synchronized void recordExportFrame(long durationMs, int frameIndex,
                                                   float progress, Map<String, Long> stages) {
            recordExportFrame(durationMs);
            if (stages != null) {
                for (String key : STAGE_KEYS) {
                    Long sample = stages.get(key);
                    if (sample != null) {
                        exportStageDurations.computeIfAbsent(key, ignored -> new ArrayList<>())
                                .add(Math.max(0L, sample));
                    }
                }
            }
            SlowFrame frame = new SlowFrame(Math.max(0L, durationMs),
                    safeFrame(frameIndex, progress, stages));
            slowFrames.add(frame);
            slowFrames.sort((a, b) -> Long.compare(b.totalWorkUs, a.totalWorkUs));
            if (slowFrames.size() > MAX_SLOW_FRAMES) {
                slowFrames.remove(slowFrames.size() - 1);
            }
        }

        // Elapsed realtime includes suspend. Only store relative durations and frame indices.
        private long timingStart, uptimeStart, encoderStart, frameStart;
        private long lastDrain = -1L, loopEnd = -1L, returned = -1L;
        private long work, gaps, longestGap, longestWork;
        private int currentFrame;

        synchronized void beginTiming(long now, long uptime) {
            timingStart = now;
            uptimeStart = uptime;
        }

        synchronized void encoderEntered(long now) {
            encoderStart = now;
            exportContext.put("export_prepare_ms", now - timingStart);
        }

        synchronized void frameStarted(int index, long now) {
            currentFrame = index;
            frameStart = now;
            if (lastDrain < 0) {
                exportContext.put("export_encoder_setup_ms", now - encoderStart);
                return;
            }
            long gap = now - lastDrain;
            gaps += gap;
            exportContext.put("export_between_frames_ms", gaps);
            if (gap > longestGap) {
                longestGap = gap;
                exportContext.put("export_longest_gap_ms", gap);
                exportContext.put("export_longest_gap_before_frame", index);
            }
        }

        synchronized void frameDrained(long now) {
            lastDrain = now;
            long duration = now - frameStart;
            work += duration;
            exportContext.put("export_frame_work_ms", work);
            if (duration > longestWork) {
                longestWork = duration;
                exportContext.put("export_longest_work_ms", duration);
                exportContext.put("export_longest_work_frame", currentFrame);
            }
        }

        synchronized void loopEnded(long now) {
            loopEnd = now;
            if (lastDrain >= 0) exportContext.put("export_loop_tail_ms", now - lastDrain);
        }

        synchronized void encoderReturned(long now) {
            returned = now;
            if (loopEnd >= 0) exportContext.put("export_encoder_finish_ms", now - loopEnd);
        }

        synchronized void finishTiming(long now, long uptime) {
            if (returned >= 0) exportContext.put("export_ui_return_ms", now - returned);
            exportContext.put("export_suspend_estimate_ms",
                    Math.max(0L, (now - timingStart) - (uptime - uptimeStart)));
        }

        public synchronized void recordExportWallMs(long elapsedMs) {
            metrics.put("export_wall_ms", Math.max(0L, elapsedMs));
        }

        public synchronized void recordFollowZoomStats(double[] travelZooms, Double endingStartZoom,
                                                       Double endingEndZoom) {
            List<Double> sorted = new ArrayList<>();
            if (travelZooms != null) {
                for (double zoom : travelZooms) {
                    if (Double.isFinite(zoom)) sorted.add(zoom);
                }
            }
            Collections.sort(sorted);
            int count = sorted.size();
            exportContext.put("follow_zoom_unit", "MapLibre zoom levels (higher is closer)");
            exportContext.put("follow_travel_zoom_frame_count", count);
            if (count > 0) {
                exportContext.put("follow_travel_zoom_min", sorted.get(0));
                exportContext.put("follow_travel_zoom_p50", sorted.get((count - 1) / 2));
                exportContext.put("follow_travel_zoom_p95", sorted.get((int) ((count * 95L - 1) / 100)));
                exportContext.put("follow_travel_zoom_max", sorted.get(count - 1));
            }
            if (endingStartZoom != null && Double.isFinite(endingStartZoom)) {
                exportContext.put("follow_ending_zoom_start", endingStartZoom);
            }
            if (endingEndZoom != null && Double.isFinite(endingEndZoom)) {
                exportContext.put("follow_ending_zoom_end", endingEndZoom);
            }
        }

        public synchronized void resetExportMetrics() {
            exportContext.clear();
            lastDrain = loopEnd = returned = -1L;
            work = gaps = longestGap = longestWork = 0L;
            exportCount = 0;
            exportTotal = 0L;
            exportMax = 0L;
            exportOver33 = 0;
            exportOver100 = 0;
            exportDurations.clear();
            exportStageDurations.clear();
            slowFrames.clear();
            metrics.put("export_frames", 0);
            metrics.put("export_render_total_ms", 0L);
            metrics.put("export_wall_ms", 0L);
            metrics.put("export_render_max_ms", 0L);
        }

        public synchronized Map<String, Object> snapshot() {
            Map<String, Object> result = new LinkedHashMap<>(metrics);
            result.putAll(exportContext);
            List<Long> sorted = new ArrayList<>(exportDurations);
            Collections.sort(sorted);
            result.put("export_render_p50_ms", percentile(sorted, 50));
            result.put("export_render_p95_ms", percentile(sorted, 95));
            result.put("export_render_p99_ms", percentile(sorted, 99));
            result.put("export_frames_over_33_ms", exportOver33);
            result.put("export_frames_over_100_ms", exportOver100);
            List<Map<String, Object>> frames = new ArrayList<>();
            for (SlowFrame frame : slowFrames) {
                frames.add(new LinkedHashMap<>(frame.details));
            }
            result.put("export_slowest_frames", frames);
            result.put("export_stage_stats", summarizeExportStages());
            return result;
        }

        private Map<String, Map<String, Long>> summarizeExportStages() {
            Map<String, Map<String, Long>> stages = new LinkedHashMap<>();
            for (String key : STAGE_KEYS) {
                List<Long> samples = exportStageDurations.get(key);
                if (samples == null) continue;
                List<Long> sorted = new ArrayList<>(samples);
                Collections.sort(sorted);
                long total = 0L;
                for (long sample : sorted) {
                    total += Math.min(sample, Long.MAX_VALUE - total);
                }
                Map<String, Long> stats = new LinkedHashMap<>();
                stats.put("count", (long) sorted.size());
                stats.put("total_us", total);
                stats.put("p50_us", percentile(sorted, 50));
                stats.put("p95_us", percentile(sorted, 95));
                stats.put("p99_us", percentile(sorted, 99));
                stats.put("max_us", sorted.get(sorted.size() - 1));
                stages.put(key, stats);
            }
            return stages;
        }

        private static long percentile(List<Long> sorted, int percent) {
            if (sorted.isEmpty()) return 0L;
            int index = (int) ((sorted.size() * (long) percent + 99) / 100) - 1;
            return sorted.get(index);
        }
    }
}
