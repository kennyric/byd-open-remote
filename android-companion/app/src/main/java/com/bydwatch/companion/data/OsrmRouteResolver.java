package com.bydwatch.companion.data;

import android.content.Context;

import androidx.annotation.Nullable;

import com.bydwatch.companion.model.LocationMath;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * OSRM driving routes, no API key.
 *
 * <p>The public demo server is fair-use: a handful of requests per screen, never a background loop.
 * Heading, when the car reported it, is passed as an endpoint bearing so the route leaves and arrives
 * the way the car was facing instead of taking a plausible but wrong one-way street.
 */
public final class OsrmRouteResolver implements RouteResolver {

    private static final String BASE = "https://router.project-osrm.org/route/v1/driving/";
    private static final String USER_AGENT = "BYDOpenRemote/1.4 (Android; +https://github.com/kennyric/byd-open-remote)";
    private static final double BEARING_RANGE = 45d;
    private static final int MAX_CACHE_ENTRIES = 512;
    /** Retry delay for a transient OSRM failure, in milliseconds. */
    private static final long RETRY_DELAY_MS = 300L;
    /** Most waypoints in one multi-leg OSRM request; the demo server accepts 25 coordinates. */
    public static final int MAX_BATCH_WAYPOINTS = 25;
    /** Smallest gap between two network calls, so a long trip never bursts the demo server. */
    private static final long MIN_REQUEST_GAP_MS = 120L;
    /**
     * Recent successful routes keyed by request URL, so panning back over the same trip does not
     * spend the demo server's fair-use budget twice. Only usable routes are stored: a transient
     * failure must never stick in the cache.
     */
    private static final Map<String, List<double[]>> ROUTE_CACHE =
            Collections.synchronizedMap(new LinkedHashMap<String, List<double[]>>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<double[]>> eldest) {
                    return size() > MAX_CACHE_ENTRIES;
                }
            });

    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build();

    /**
     * Seven-day on-disk copy of resolved routes, so reopening a journey draws its roads without
     * spending the demo server's fair-use budget again.
     */
    @Nullable
    private final LocationStore diskCache;

    private final Object requestLock = new Object();
    private long lastNetworkRequestAtMs;

    public OsrmRouteResolver() {
        this(null);
    }

    public OsrmRouteResolver(@Nullable Context context) {
        this.diskCache = LocationStore.get(context);
    }

    @Override
    public List<double[]> route(double latA, double lngA, @Nullable Double headingA,
                                double latB, double lngB, @Nullable Double headingB) {
        String plainUrl = legCacheKey(latA, lngA, null, latB, lngB, null);
        if (headingA == null && headingB == null) {
            return fetchRoute(plainUrl);
        }

        List<double[]> bearingRoute = fetchRoute(
                legCacheKey(latA, lngA, headingA, latB, lngB, headingB));
        if (!shouldCheckUnconstrained(bearingRoute, latA, lngA, latB, lngB)) {
            return bearingRoute;
        }

        List<double[]> plainRoute = fetchRoute(plainUrl);
        return choosePreferredRoute(bearingRoute, plainRoute, latA, lngA, latB, lngB);
    }

    /** The cache key for one leg: the plain URL, plus endpoint bearings when the car reported one. */
    static String legCacheKey(double latA, double lngA, @Nullable Double headingA,
                              double latB, double lngB, @Nullable Double headingB) {
        String plainUrl = String.format(Locale.US,
                "%s%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson",
                BASE, lngA, latA, lngB, latB);
        if (headingA == null && headingB == null) {
            return plainUrl;
        }
        return plainUrl + "&bearings=" + bearing(headingA) + ";" + bearing(headingB);
    }

    /** A cached road for this URL, memory first and the seven-day disk copy second. */
    @Nullable
    private List<double[]> getCachedOnly(String url) {
        List<double[]> cached = ROUTE_CACHE.get(url);
        if (cached != null) return cached;

        if (diskCache == null) return null;
        long nowSec = System.currentTimeMillis() / 1000L;
        List<double[]> persisted = diskCache.getCachedRoute(url, nowSec);
        if (persisted == null) return null;
        List<double[]> immutable = Collections.unmodifiableList(new ArrayList<>(persisted));
        ROUTE_CACHE.put(url, immutable);
        return immutable;
    }

    private void cacheRoute(String url, List<double[]> points) {
        List<double[]> immutable = Collections.unmodifiableList(new ArrayList<>(points));
        ROUTE_CACHE.put(url, immutable);
        if (diskCache != null) {
            diskCache.putCachedRoute(url, immutable, System.currentTimeMillis() / 1000L);
        }
    }

    @Nullable
    private List<double[]> fetchRoute(String url) {
        List<double[]> cached = getCachedOnly(url);
        if (cached != null) return cached;

        String body = fetchBody(url);
        if (body == null) return null;

        List<double[]> parsed = parse(body);
        if (parsed == null) return null;

        List<double[]> immutable = Collections.unmodifiableList(new ArrayList<>(parsed));
        cacheRoute(url, immutable);
        return immutable;
    }

    /**
     * Serialises network calls so a long trip cannot fire dozens of requests at the demo server at
     * once. Callers are background threads, so sleeping here is fine.
     */
    private void paceNetworkRequest() throws InterruptedException {
        synchronized (requestLock) {
            if (lastNetworkRequestAtMs > 0L) {
                long waitMs = MIN_REQUEST_GAP_MS
                        - (System.currentTimeMillis() - lastNetworkRequestAtMs);
                if (waitMs > 0L) {
                    Thread.sleep(waitMs);
                }
            }
            lastNetworkRequestAtMs = System.currentTimeMillis();
        }
    }

    /**
     * Delay before retry {@code attempt} (1 for the first retry). A {@code Retry-After} header in
     * seconds wins, clamped to 300 ms..5 s; otherwise rate limits back off 500 ms then 1500 ms.
     */
    static long retryDelayMs(int attempt, @Nullable String retryAfterHeader) {
        if (retryAfterHeader != null) {
            try {
                double seconds = Double.parseDouble(retryAfterHeader.trim());
                if (Double.isFinite(seconds) && seconds > 0d) {
                    long millis = Math.round(seconds * 1000d);
                    return Math.max(300L, Math.min(5000L, millis));
                }
            } catch (NumberFormatException ignored) {
                // An HTTP-date Retry-After is not worth parsing here: use the plain backoff.
            }
        }
        return attempt <= 1 ? 500L : 1500L;
    }

    /**
     * One OSRM request body, with up to two retries for rate limits, server faults and dropped
     * connections. Returns null when every attempt failed.
     */
    @Nullable
    private String fetchBody(String url) {
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .build();
        long pendingDelayMs = 0L;
        for (int attempt = 0; attempt < 3; attempt++) {
            if (attempt > 0) {
                try {
                    Thread.sleep(pendingDelayMs);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
            try {
                paceNetworkRequest();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return null;
            }
            try (Response response = client.newCall(request).execute()) {
                if (response.isSuccessful() && response.body() != null) {
                    return response.body().string();
                }
                if (isRetryableStatus(response.code())) {
                    String retryAfter = response.header("Retry-After");
                    pendingDelayMs = retryDelayMs(attempt + 1, retryAfter);
                    if (attempt < 2) continue;
                    return null;
                }
                return null;
            } catch (IOException unavailable) {
                // A dropped connection or timeout is worth another try; a bad route is not.
                if (attempt < 2) {
                    pendingDelayMs = retryDelayMs(attempt + 1, null);
                    continue;
                }
                return null;
            } catch (RuntimeException unavailable) {
                return null;
            }
        }
        return null;
    }

    /** Rate limiting and server faults are worth a single retry; client errors never are. */
    static boolean isRetryableStatus(int code) {
        return code == 429 || (code >= 500 && code < 600);
    }

    /** Total length of a {@code {lat, lng}} polyline, or {@code 0} when there is nothing to measure. */
    static double polylineMeters(@Nullable List<double[]> points) {
        if (points == null || points.size() < 2) return 0d;
        double total = 0d;
        for (int i = 1; i < points.size(); i++) {
            double[] previous = points.get(i - 1);
            double[] current = points.get(i);
            total += LocationMath.distanceMeters(previous[0], previous[1], current[0], current[1]);
        }
        return total;
    }

    /**
     * How far the route's own first/last vertices sit from the requested endpoints, in metres.
     * A snapped endpoint means the routing engine could not start where the car actually was.
     */
    static double maxEndpointDriftMeters(@Nullable List<double[]> points,
                                         double latA, double lngA, double latB, double lngB) {
        if (points == null || points.size() < 2) return Double.POSITIVE_INFINITY;
        double[] first = points.get(0);
        double[] last = points.get(points.size() - 1);
        return Math.max(
                LocationMath.distanceMeters(latA, lngA, first[0], first[1]),
                LocationMath.distanceMeters(latB, lngB, last[0], last[1]));
    }

    /**
     * True when an endpoint bearing may have pushed the router into a detour, a dead-end alley
     * loop or a snapped start/end, so an unconstrained route is worth comparing.
     */
    static boolean shouldCheckUnconstrained(@Nullable List<double[]> bearingRoute,
                                            double latA, double lngA, double latB, double lngB) {
        if (bearingRoute == null || bearingRoute.size() < 2) return true;
        double straight = LocationMath.distanceMeters(latA, lngA, latB, lngB);
        double routed = polylineMeters(bearingRoute);
        return routed > Math.max(straight * 1.45d, straight + 200d)
                || maxEndpointDriftMeters(bearingRoute, latA, lngA, latB, lngB) > 120d;
    }

    /**
     * Prefers the constrained route unless the unconstrained one is clearly shorter or ends on the
     * road the car actually stopped at. {@code null} means neither route was usable.
     */
    @Nullable
    static List<double[]> choosePreferredRoute(@Nullable List<double[]> bearingRoute,
                                               @Nullable List<double[]> plainRoute,
                                               double latA, double lngA, double latB, double lngB) {
        if (bearingRoute == null || bearingRoute.size() < 2) {
            return maxEndpointDriftMeters(plainRoute, latA, lngA, latB, lngB) > 200d ? null : plainRoute;
        }
        if (plainRoute == null || plainRoute.size() < 2) {
            return bearingRoute;
        }
        double bearingDist = polylineMeters(bearingRoute);
        double plainDist = polylineMeters(plainRoute);
        double bearingDrift = maxEndpointDriftMeters(bearingRoute, latA, lngA, latB, lngB);
        double plainDrift = maxEndpointDriftMeters(plainRoute, latA, lngA, latB, lngB);
        if (plainDist < bearingDist * 0.85d
                || (bearingDrift > 120d && plainDrift + 40d < bearingDrift)) {
            return plainRoute;
        }
        return bearingRoute;
    }

    private static String bearing(@Nullable Double heading) {
        if (heading == null || !Double.isFinite(heading)) return "";
        return String.format(Locale.US, "%.0f,%.0f", ((heading % 360d) + 360d) % 360d, BEARING_RANGE);
    }

    /** OSRM answers with {@code [lng, lat]} pairs under {@code routes[0].geometry.coordinates}. */
    @Nullable
    static List<double[]> parse(String body) {
        try {
            JSONObject root = new JSONObject(body);
            JSONArray routes = root.optJSONArray("routes");
            if (routes == null || routes.length() == 0) return null;
            JSONObject geometry = routes.getJSONObject(0).optJSONObject("geometry");
            if (geometry == null) return null;
            JSONArray coordinates = geometry.optJSONArray("coordinates");
            if (coordinates == null || coordinates.length() < 2) return null;

            List<double[]> points = new ArrayList<>(coordinates.length());
            for (int i = 0; i < coordinates.length(); i++) {
                JSONArray pair = coordinates.optJSONArray(i);
                if (pair == null || pair.length() < 2) continue;
                points.add(new double[]{pair.getDouble(1), pair.getDouble(0)});
            }
            return points.size() >= 2 ? points : null;
        } catch (Exception malformed) {
            return null;
        }
    }

    /**
     * Parses a multi-leg OSRM answer ({@code overview=false&steps=true}) into one polyline per leg,
     * collapsing the shared vertex at each step boundary. Null when the answer does not have exactly
     * {@code expectedLegs} usable legs.
     */
    @Nullable
    static List<List<double[]>> parseMultiLeg(String body, int expectedLegs) {
        if (expectedLegs <= 0 || body == null) return null;
        try {
            JSONObject root = new JSONObject(body);
            JSONArray routes = root.optJSONArray("routes");
            if (routes == null || routes.length() == 0) return null;

            JSONArray legs = routes.getJSONObject(0).optJSONArray("legs");
            if (legs == null || legs.length() != expectedLegs) return null;

            List<List<double[]>> out = new ArrayList<>(expectedLegs);
            for (int l = 0; l < expectedLegs; l++) {
                JSONObject legObj = legs.optJSONObject(l);
                JSONArray steps = legObj != null ? legObj.optJSONArray("steps") : null;
                List<double[]> pts = new ArrayList<>();
                if (steps != null) {
                    for (int s = 0; s < steps.length(); s++) {
                        JSONObject stepObj = steps.optJSONObject(s);
                        JSONObject geometry = stepObj != null
                                ? stepObj.optJSONObject("geometry") : null;
                        JSONArray coordinates = geometry != null
                                ? geometry.optJSONArray("coordinates") : null;
                        if (coordinates == null) continue;
                        for (int c = 0; c < coordinates.length(); c++) {
                            JSONArray pair = coordinates.optJSONArray(c);
                            if (pair == null || pair.length() < 2) continue;
                            double lat = pair.getDouble(1);
                            double lng = pair.getDouble(0);
                            if (!pts.isEmpty()) {
                                double[] last = pts.get(pts.size() - 1);
                                if (Math.abs(last[0] - lat) < 1e-7d
                                        && Math.abs(last[1] - lng) < 1e-7d) {
                                    continue;
                                }
                            }
                            pts.add(new double[]{lat, lng});
                        }
                    }
                }
                out.add(pts.size() >= 2 ? pts : null);
            }
            return out;
        } catch (Exception malformed) {
            return null;
        }
    }

    /**
     * Resolves a whole chain of waypoints, reusing cached legs and batching the rest into multi-leg
     * OSRM requests. Falls back per leg to {@link #route} when a batch answer is unusable.
     */
    @Override
    public List<List<double[]>> routeChain(List<Waypoint> waypoints) {
        if (waypoints == null || waypoints.size() < 2) {
            return Collections.emptyList();
        }
        int legCount = waypoints.size() - 1;
        List<List<double[]>> results = new ArrayList<>(Collections.nCopies(legCount, null));

        for (int k = 0; k < legCount; k++) {
            Waypoint a = waypoints.get(k);
            Waypoint b = waypoints.get(k + 1);
            List<double[]> hit = getCachedOnly(
                    legCacheKey(a.lat, a.lng, a.heading, b.lat, b.lng, b.heading));
            if (hit == null && (a.heading != null || b.heading != null)) {
                hit = getCachedOnly(legCacheKey(a.lat, a.lng, null, b.lat, b.lng, null));
            }
            if (hit != null) results.set(k, hit);
        }

        int k = 0;
        while (k < legCount) {
            if (results.get(k) != null) {
                k++;
                continue;
            }
            int runStart = k;
            int runEnd = k;
            while (runEnd + 1 < legCount && results.get(runEnd + 1) == null) {
                runEnd++;
            }

            int chunkLegStart = runStart;
            while (chunkLegStart <= runEnd) {
                int chunkLegEnd = Math.min(runEnd,
                        chunkLegStart + (MAX_BATCH_WAYPOINTS - 1) - 1);
                int chunkLegs = chunkLegEnd - chunkLegStart + 1;
                if (chunkLegs == 1) {
                    Waypoint a = waypoints.get(chunkLegStart);
                    Waypoint b = waypoints.get(chunkLegStart + 1);
                    results.set(chunkLegStart,
                            route(a.lat, a.lng, a.heading, b.lat, b.lng, b.heading));
                } else {
                    StringBuilder coords = new StringBuilder();
                    for (int w = chunkLegStart; w <= chunkLegEnd + 1; w++) {
                        if (w > chunkLegStart) coords.append(';');
                        Waypoint p = waypoints.get(w);
                        coords.append(String.format(Locale.US, "%.6f,%.6f", p.lng, p.lat));
                    }

                    boolean anyHeading = false;
                    for (int w = chunkLegStart; w <= chunkLegEnd + 1; w++) {
                        Waypoint p = waypoints.get(w);
                        if (p.heading != null && Double.isFinite(p.heading)) {
                            anyHeading = true;
                            break;
                        }
                    }

                    String batchUrl = BASE + coords
                            + "?overview=false&steps=true&geometries=geojson";
                    if (anyHeading) {
                        StringBuilder bearings = new StringBuilder();
                        for (int w = chunkLegStart; w <= chunkLegEnd + 1; w++) {
                            if (w > chunkLegStart) bearings.append(';');
                            bearings.append(bearing(waypoints.get(w).heading));
                        }
                        batchUrl = batchUrl + "&bearings=" + bearings;
                    }

                    @Nullable String body = fetchBody(batchUrl);
                    @Nullable List<List<double[]>> parsed = parseMultiLeg(body, chunkLegs);
                    for (int j = 0; j < chunkLegs; j++) {
                        int legIdx = chunkLegStart + j;
                        Waypoint a = waypoints.get(legIdx);
                        Waypoint b = waypoints.get(legIdx + 1);
                        List<double[]> candidate = parsed != null ? parsed.get(j) : null;
                        if (candidate != null && candidate.size() >= 2
                                && !shouldCheckUnconstrained(candidate,
                                        a.lat, a.lng, b.lat, b.lng)) {
                            cacheRoute(legCacheKey(a.lat, a.lng, a.heading,
                                    b.lat, b.lng, b.heading), candidate);
                            results.set(legIdx, Collections.unmodifiableList(candidate));
                        } else {
                            results.set(legIdx,
                                    route(a.lat, a.lng, a.heading, b.lat, b.lng, b.heading));
                        }
                    }
                }
                chunkLegStart = chunkLegEnd + 1;
            }
            k = runEnd + 1;
        }
        return results;
    }
}
