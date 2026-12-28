package com.bydwatch.companion.automation;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Forward geocoding via OpenStreetMap Nominatim (no API key, works on Huawei / de-Googled phones)
 * plus a geodesic circle-polygon helper for rendering geofence radii on MapLibre.
 */
public final class GeofenceGeocoder {

    public static final class PlaceResult {
        public final String title;
        public final String subtitle;
        public final double latitude;
        public final double longitude;

        public PlaceResult(String title, String subtitle, double latitude, double longitude) {
            this.title = title != null ? title : "";
            this.subtitle = subtitle != null ? subtitle : "";
            this.latitude = latitude;
            this.longitude = longitude;
        }
    }

    private static final String USER_AGENT =
            "BYDOpenRemote/2.0 (Android; +https://github.com/kennyric/byd-open-remote)";
    private static final int TIMEOUT_MS = 4500;
    private static final double EARTH_RADIUS_M = 6_371_000d;

    private GeofenceGeocoder() {}

    public static List<PlaceResult> search(String query, String langCode) {
        if (query == null || query.trim().length() < 2) {
            return Collections.emptyList();
        }
        HttpURLConnection conn = null;
        try {
            String encoded = URLEncoder.encode(query.trim(), "UTF-8");
            String lang = (langCode != null && !langCode.trim().isEmpty())
                    ? langCode.trim() : Locale.getDefault().getLanguage();
            String urlStr = "https://nominatim.openstreetmap.org/search?format=jsonv2&addressdetails=0&limit=5&q="
                    + encoded + "&accept-language=" + URLEncoder.encode(lang, "UTF-8");
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                return Collections.emptyList();
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line);
                }
            }
            return parseResults(sb.toString());
        } catch (Exception ignored) {
            return Collections.emptyList();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    static List<PlaceResult> parseResults(String jsonBody) {
        if (jsonBody == null || jsonBody.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<PlaceResult> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(jsonBody);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj == null) continue;
                double lat = obj.optDouble("lat", Double.NaN);
                double lng = obj.optDouble("lon", Double.NaN);
                if (!Double.isFinite(lat) || !Double.isFinite(lng)) continue;
                String display = obj.optString("display_name", "").trim();
                String name = obj.optString("name", "").trim();
                if (name.isEmpty()) {
                    int comma = display.indexOf(',');
                    name = comma > 0 ? display.substring(0, comma).trim() : display;
                }
                String subtitle = display;
                if (display.startsWith(name + ",")) {
                    subtitle = display.substring(name.length() + 1).trim();
                } else if (display.equals(name)) {
                    subtitle = "";
                }
                if (!name.isEmpty()) {
                    out.add(new PlaceResult(name, subtitle, lat, lng));
                }
            }
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
        return out;
    }

    /**
     * Generates a closed ring of {@code [lng, lat]} pairs approximating a circle of
     * {@code radiusMeters} around {@code (centerLat, centerLng)} for GeoJSON Polygon rendering.
     */
    public static double[][] circleLngLatRing(double centerLat, double centerLng,
                                              double radiusMeters, int segments) {
        int n = Math.max(16, segments);
        double[][] ring = new double[n + 1][2];
        double angDist = radiusMeters / EARTH_RADIUS_M;
        double latRad = Math.toRadians(centerLat);
        double lngRad = Math.toRadians(centerLng);
        double sinLat = Math.sin(latRad);
        double cosLat = Math.cos(latRad);
        double sinAng = Math.sin(angDist);
        double cosAng = Math.cos(angDist);

        for (int i = 0; i <= n; i++) {
            double bearing = (2.0 * Math.PI * i) / n;
            double destLat = Math.asin(sinLat * cosAng + cosLat * sinAng * Math.cos(bearing));
            double destLng = lngRad + Math.atan2(
                    Math.sin(bearing) * sinAng * cosLat,
                    cosAng - sinLat * Math.sin(destLat));
            ring[i][0] = Math.toDegrees(destLng);
            ring[i][1] = Math.toDegrees(destLat);
        }
        return ring;
    }
}
