package com.bydwatch.companion.ui;

import android.content.Context;

import com.bydwatch.companion.BuildConfig;
import com.bydwatch.companion.model.JourneyTimeline;
import com.bydwatch.companion.model.RoutedJourney;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

/**
 * Builds the diagnostic trip JSON for one timelapse window. The SOC sample array is produced by
 * the same route the HUD uses: {@code timestampAtPlaybackProgress(fraction)} followed by
 * {@code RoutedJourney.socAt(ts)}, never a second implementation of the interpolation.
 * The diagnostic contains precise route-location data, including the full resolved geometry.
 */
final class TripDataExporter {

    /** Even playback positions across [0, 1]; 201 samples including both ends. */
    static final int SAMPLE_STEPS = 200;
    private static final String DIR = "shared-trips";

    private TripDataExporter() {
    }

    static JSONObject build(String vin, long sinceTs, long untilTs, int exportDurationSeconds,
                            JourneyTimeline timeline, RoutedJourney journey, JSONArray rawPings)
            throws JSONException {
        JSONObject root = new JSONObject();

        JSONObject meta = new JSONObject();
        meta.put("appVersionName", BuildConfig.VERSION_NAME);
        meta.put("appVersionCode", BuildConfig.VERSION_CODE);
        meta.put("exportedAt", System.currentTimeMillis());
        meta.put("vin", vin != null ? vin : "");
        meta.put("sinceTs", sinceTs);
        meta.put("untilTs", untilTs);
        meta.put("gapSeconds", JourneyTimeline.DEFAULT_GAP_SECONDS);
        meta.put("startTs", journey != null ? journey.startTs() : 0L);
        meta.put("endTs", journey != null ? journey.endTs() : 0L);
        meta.put("activeDurationSeconds", journey != null ? journey.activeDurationSeconds() : 0L);
        meta.put("exportDurationSeconds", exportDurationSeconds);
        root.put("meta", meta);

        root.put("pings", rawPings != null ? rawPings : new JSONArray());

        JSONArray points = new JSONArray();
        if (timeline != null) {
            for (JourneyTimeline.Point point : timeline.points()) {
                JSONObject out = new JSONObject();
                out.put("ts", point.ts);
                out.put("lat", point.lat);
                out.put("lng", point.lng);
                out.put("soc", point.soc != null ? point.soc : JSONObject.NULL);
                points.put(out);
            }
        }
        root.put("points", points);

        JSONArray legs = new JSONArray();
        if (journey != null) {
            for (RoutedJourney.LegInfo leg : journey.legs()) {
                JSONObject out = new JSONObject();
                out.put("t0", leg.t0);
                out.put("t1", leg.t1);
                out.put("startSoc", leg.startSoc != null ? leg.startSoc : JSONObject.NULL);
                out.put("endSoc", leg.endSoc != null ? leg.endSoc : JSONObject.NULL);
                out.put("vertexCount", leg.vertexCount);
                out.put("tripIndex", leg.tripIndex);
                legs.put(out);
            }
        }
        root.put("legs", legs);

        List<RoutedJourney.ResolvedLeg> resolvedLegs = journey != null
                ? journey.resolvedLegs() : Collections.emptyList();
        JSONArray resolvedRoute = new JSONArray();
        long resolvedVertexCount = 0;
        for (RoutedJourney.ResolvedLeg leg : resolvedLegs) {
            JSONObject out = new JSONObject();
            out.put("t0", leg.t0);
            out.put("t1", leg.t1);
            out.put("tripIndex", leg.tripIndex);
            JSONArray vertices = new JSONArray();
            for (RoutedJourney.Vertex vertex : leg.vertices) {
                vertices.put(new JSONArray().put(vertex.lat).put(vertex.lng));
            }
            out.put("vertices", vertices);
            resolvedRoute.put(out);
            resolvedVertexCount += leg.vertices.size();
        }
        root.put("resolvedRoute", resolvedRoute);
        meta.put("routeFingerprint", RoutedJourney.routeFingerprint(resolvedLegs));
        meta.put("resolvedVertexCount", resolvedVertexCount);

        JSONArray samples = samplesFor(journey);
        root.put("samples", samples);
        root.put("anomalies", detectAnomalies(samples));
        return root;
    }

    /** Exactly the HUD's data path, sampled at evenly spaced playback fractions. */
    static JSONArray samplesFor(RoutedJourney journey) throws JSONException {
        JSONArray samples = new JSONArray();
        if (journey == null) return samples;
        for (int i = 0; i <= SAMPLE_STEPS; i++) {
            double fraction = i / (double) SAMPLE_STEPS;
            double ts = journey.timestampAtPlaybackProgress(fraction);
            Integer soc = journey.socAt(ts);
            JSONObject sample = new JSONObject();
            sample.put("fraction", fraction);
            sample.put("ts", Math.round(ts));
            sample.put("soc", soc != null ? soc : JSONObject.NULL);
            samples.put(sample);
        }
        return samples;
    }

    /** Consecutive samples whose SOC jumps by at least 3 points. */
    static JSONArray detectAnomalies(JSONArray samples) throws JSONException {
        JSONArray anomalies = new JSONArray();
        if (samples == null) return anomalies;
        for (int i = 1; i < samples.length(); i++) {
            JSONObject previous = samples.optJSONObject(i - 1);
            JSONObject current = samples.optJSONObject(i);
            if (previous == null || current == null) continue;
            if (previous.isNull("soc") || current.isNull("soc")) continue;
            int from = previous.optInt("soc");
            int to = current.optInt("soc");
            if (Math.abs(to - from) < 3) continue;
            JSONObject anomaly = new JSONObject();
            anomaly.put("fromFraction", previous.optDouble("fraction"));
            anomaly.put("toFraction", current.optDouble("fraction"));
            anomaly.put("fromSoc", from);
            anomaly.put("toSoc", to);
            anomaly.put("atTs", current.optLong("ts"));
            anomalies.put(anomaly);
        }
        return anomalies;
    }

    static File write(Context context, JSONObject json, long startTs)
            throws IOException, JSONException {
        File dir = new File(context.getCacheDir(), DIR);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Cannot create " + dir);
        }
        File file = new File(dir, "trip-" + startTs + ".json");
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(json.toString(2).getBytes(StandardCharsets.UTF_8));
        }
        return file;
    }
}
