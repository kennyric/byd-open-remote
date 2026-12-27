package com.bydwatch.companion.ui;

import com.bydwatch.companion.data.Ping;
import com.bydwatch.companion.model.JourneyTimeline;
import com.bydwatch.companion.model.RoutedJourney;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * The diagnostic trip file: sections present, HUD samples taken from RoutedJourney.socAt, and the
 * anomaly detector firing on a synthetic 37 -> 52 step.
 */
public class TripDataExporterTest {

    @Test
    public void tripJsonContainsMetaPingsPointsLegsAndSamples() throws Exception {
        List<Ping> pings = Arrays.asList(
                new Ping(1_000L, 1_000L, 0d, 0d, null, 1, 71, 71),
                new Ping(2_000L, 2_000L, 0d, 0.01d, null, 1, 65, 65));
        JourneyTimeline timeline = JourneyTimeline.fromPings(
                pings, 0L, Long.MAX_VALUE, JourneyTimeline.DEFAULT_GAP_SECONDS);
        RoutedJourney journey = RoutedJourney.of(timeline, null);
        JSONArray rawPings = new JSONArray()
                .put(new JSONObject()
                        .put("id", 1)
                        .put("firstTs", 1_000L)
                        .put("lastTs", 1_000L)
                        .put("samples", 1)
                        .put("lat", 0d)
                        .put("lng", 0d)
                        .put("heading", JSONObject.NULL)
                        .put("soc", 71)
                        .put("socFirst", 71)
                        .put("charging", 0)
                        .put("odoKm", 25_398));

        JSONObject json = TripDataExporter.build(
                "TESTVIN", 0L, 3_000L, 15, timeline, journey, rawPings);

        JSONObject meta = json.getJSONObject("meta");
        assertEquals("TESTVIN", meta.getString("vin"));
        assertEquals(15, meta.getInt("exportDurationSeconds"));
        assertEquals(JourneyTimeline.DEFAULT_GAP_SECONDS, meta.getLong("gapSeconds"));
        assertEquals(1, json.getJSONArray("pings").length());
        assertEquals(2, json.getJSONArray("points").length());
        assertEquals(1, json.getJSONArray("legs").length());
        assertEquals(TripDataExporter.SAMPLE_STEPS + 1,
                json.getJSONArray("samples").length());

        JSONObject leg = json.getJSONArray("legs").getJSONObject(0);
        assertEquals(1_000L, leg.getLong("t0"));
        assertEquals(2_000L, leg.getLong("t1"));
        assertEquals(71, leg.getInt("startSoc"));
        assertEquals(65, leg.getInt("endSoc"));

        JSONObject middle = sampleAt(json.getJSONArray("samples"), 0.5d);
        assertEquals("the sample must be RoutedJourney.socAt at the HUD timestamp",
                68, middle.getInt("soc"));
    }

    @Test
    public void tripJsonContainsExactResolvedRouteForReplay() throws Exception {
        double[] start = {-6.200123456789012d, 106.80012345678901d};
        double[] middle = {-6.201234567890123d, 106.80523456789012d};
        double[] end = {-6.200345678901234d, 106.81034567890123d};
        List<double[]> vertices = Arrays.asList(start, middle, end);
        JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(1_000L, start[0], start[1]),
                new JourneyTimeline.Point(2_000L, end[0], end[1])),
                JourneyTimeline.DEFAULT_GAP_SECONDS);
        RoutedJourney journey = RoutedJourney.of(timeline, Arrays.asList(vertices));

        JSONObject json = new JSONObject(TripDataExporter.build(
                "TESTVIN", 0L, 3_000L, 15, timeline, journey, null).toString());

        JSONArray resolvedRoute = json.optJSONArray("resolvedRoute");
        assertNotNull("trip JSON must contain resolvedRoute geometry for exact replay", resolvedRoute);
        assertEquals(1, resolvedRoute.length());
        JSONObject leg = resolvedRoute.getJSONObject(0);
        assertEquals(1_000L, leg.getLong("t0"));
        assertEquals(2_000L, leg.getLong("t1"));
        assertEquals(0, leg.getInt("tripIndex"));

        JSONArray exportedVertices = leg.getJSONArray("vertices");
        assertEquals(vertices.size(), exportedVertices.length());
        for (int i = 0; i < vertices.size(); i++) {
            JSONArray vertex = exportedVertices.getJSONArray(i);
            assertEquals(2, vertex.length());
            assertEquals(vertices.get(i)[0], vertex.getDouble(0), 0d);
            assertEquals(vertices.get(i)[1], vertex.getDouble(1), 0d);
        }

        JSONObject meta = json.getJSONObject("meta");
        assertEquals(3, meta.getInt("resolvedVertexCount"));
        String fingerprint = meta.getString("routeFingerprint");
        assertTrue("route fingerprint must be a lowercase SHA-256 hex digest",
                fingerprint.matches("[0-9a-f]{64}"));

        RoutedJourney repeatedJourney = RoutedJourney.of(timeline, Arrays.asList(vertices));
        JSONObject repeatedMeta = TripDataExporter.build(
                "TESTVIN", 0L, 3_000L, 15, timeline, repeatedJourney, null).getJSONObject("meta");
        assertEquals("identical resolved geometry must have the same fingerprint",
                fingerprint, repeatedMeta.getString("routeFingerprint"));

        List<double[]> changedVertices = Arrays.asList(
                start, new double[]{-6.202234567890123d, middle[1]}, end);
        RoutedJourney changedJourney = RoutedJourney.of(timeline, Arrays.asList(changedVertices));
        JSONObject changedMeta = TripDataExporter.build(
                "TESTVIN", 0L, 3_000L, 15, timeline, changedJourney, null).getJSONObject("meta");
        assertEquals(3, changedMeta.getInt("resolvedVertexCount"));
        String changedFingerprint = changedMeta.getString("routeFingerprint");
        assertTrue(changedFingerprint.matches("[0-9a-f]{64}"));
        assertFalse("changing only the middle vertex must change the route fingerprint",
                fingerprint.equals(changedFingerprint));
    }

    @Test
    public void anomalyDetectorFiresOnThreePointJump() throws Exception {
        JSONArray samples = new JSONArray()
                .put(sample(0.0d, 1_000L, 37))
                .put(sample(0.5d, 1_500L, 52));

        JSONArray anomalies = TripDataExporter.detectAnomalies(samples);

        assertEquals(1, anomalies.length());
        JSONObject anomaly = anomalies.getJSONObject(0);
        assertEquals(37, anomaly.getInt("fromSoc"));
        assertEquals(52, anomaly.getInt("toSoc"));
        assertEquals(0.0d, anomaly.getDouble("fromFraction"), 1e-9);
        assertEquals(0.5d, anomaly.getDouble("toFraction"), 1e-9);
        assertEquals(1_500L, anomaly.getLong("atTs"));
        assertTrue("anomaly atTs must serialise as an integer", anomaly.get("atTs") instanceof Long);
    }

    @Test
    public void anomalyDetectorIgnoresSmallChanges() throws Exception {
        JSONArray samples = new JSONArray()
                .put(sample(0.0d, 1_000L, 37))
                .put(sample(0.5d, 1_500L, 39));
        assertEquals(0, TripDataExporter.detectAnomalies(samples).length());
    }

    @Test
    public void realWorldShapeHasOnlyOneUnknownArrivalAndNoLateJump() throws Exception {
        List<Ping> pings = realShapedPings();
        JourneyTimeline timeline = JourneyTimeline.fromPings(
                pings, 0L, Long.MAX_VALUE, JourneyTimeline.DEFAULT_GAP_SECONDS);
        RoutedJourney journey = RoutedJourney.of(timeline, null);

        JSONArray samples = TripDataExporter.samplesFor(journey);
        int nullSamples = 0;
        for (int i = 0; i < samples.length(); i++) {
            JSONObject sample = samples.getJSONObject(i);
            if (sample.isNull("soc")) {
                nullSamples++;
            } else if (sample.getDouble("fraction") > 0.9d) {
                assertTrue("late sample must not jump above 40: "
                                + sample.getInt("soc") + " at " + sample.getDouble("fraction"),
                        sample.getInt("soc") <= 40);
            }
        }
        assertEquals("the real shape must not blink to em dash", 0, nullSamples);
        assertEquals(0, TripDataExporter.detectAnomalies(samples).length());

        int nullArrivals = 0;
        for (JourneyTimeline.Point point : timeline.points()) {
            if (point.soc == null) nullArrivals++;
        }
        assertEquals("only the genuinely long final stay remains unknown", 1, nullArrivals);
    }

    @Test
    public void exportedSampleTimestampsAreIntegersNotDoubles() throws Exception {
        List<Ping> pings = Arrays.asList(
                new Ping(1_000L, 1_000L, 0d, 0d, null, 1, 71, 71),
                new Ping(2_000L, 2_000L, 0d, 0.01d, null, 1, 65, 65));
        JourneyTimeline timeline = JourneyTimeline.fromPings(
                pings, 0L, Long.MAX_VALUE, JourneyTimeline.DEFAULT_GAP_SECONDS);
        RoutedJourney journey = RoutedJourney.of(timeline, null);

        JSONObject sample = TripDataExporter.samplesFor(journey).getJSONObject(0);
        assertTrue(sample.get("ts") instanceof Long);
        Object roundTripped = new JSONObject(sample.toString()).get("ts");
        assertFalse("timestamps must not serialise as 1796525088.225",
                roundTripped instanceof Double);
        assertEquals(sample.getLong("ts"), ((Number) roundTripped).longValue());
    }

    @Test
    public void sampleArrayUsesTheHudZoomPathAtBothEnds() throws Exception {
        List<Ping> pings = Arrays.asList(
                new Ping(1_000L, 1_000L, 0d, 0d, null, 1, 71, 71),
                new Ping(2_000L, 2_000L, 0d, 0.01d, null, 1, 65, 65));
        JourneyTimeline timeline = JourneyTimeline.fromPings(
                pings, 0L, Long.MAX_VALUE, JourneyTimeline.DEFAULT_GAP_SECONDS);
        RoutedJourney journey = RoutedJourney.of(timeline, null);

        JSONArray samples = TripDataExporter.samplesFor(journey);

        assertEquals(71, samples.getJSONObject(0).getInt("soc"));
        assertEquals(65, samples.getJSONObject(samples.length() - 1).getInt("soc"));
        assertTrue(samples.getJSONObject(0).getDouble("fraction") == 0.0d);
    }

    private static JSONObject sample(double fraction, long ts, int soc) throws Exception {
        return new JSONObject()
                .put("fraction", fraction)
                .put("ts", ts)
                .put("soc", soc);
    }

    private static List<Ping> realShapedPings() {
        List<Ping> pings = new ArrayList<>();
        long t = 1_000L;
        int[] movingSoc = {38, 37, 36, 35, 34, 35, 36};
        for (int i = 0; i < movingSoc.length; i++) {
            pings.add(new Ping(t, t, -6.2d, 106.8d + i * 0.001d,
                    null, 1, movingSoc[i], movingSoc[i]));
            t += 600L;
        }
        pings.add(new Ping(t, t + 8L, -6.19d, 106.81d, null, 2, 36, null));
        t += 90L;
        pings.add(new Ping(t, t, -6.18d, 106.82d, null, 1, 36, 36));
        pings.add(new Ping(t + 100L, t + 284L, -6.17d, 106.83d, null, 2, 35, null));
        t += 300L;
        pings.add(new Ping(t, t, -6.16d, 106.84d, null, 1, 36, 36));
        pings.add(new Ping(t + 60L, t + 60L + 8_810L, -6.15d, 106.85d,
                null, 18, 52, null));
        return pings;
    }

    private static JSONObject sampleAt(JSONArray samples, double fraction) throws Exception {
        for (int i = 0; i < samples.length(); i++) {
            JSONObject sample = samples.getJSONObject(i);
            if (Math.abs(sample.getDouble("fraction") - fraction) < 1e-9) {
                return sample;
            }
        }
        throw new AssertionError("No sample at " + fraction);
    }
}
