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
    private static final int MAX_CACHE_ENTRIES = 256;
    /** Retry delay for a transient OSRM failure, in milliseconds. */
    private static final long RETRY_DELAY_MS = 300L;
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

    public OsrmRouteResolver() {
        this(null);
    }

    public OsrmRouteResolver(@Nullable Context context) {
        this.diskCache = LocationStore.get(context);
    }

    @Override
    public List<double[]> route(double latA, double lngA, @Nullable Double headingA,
                                double latB, double lngB, @Nullable Double headingB) {
        String plainUrl = String.format(Locale.US,
                "%s%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson",
                BASE, lngA, latA, lngB, latB);
        if (headingA == null && headingB == null) {
            return fetchRoute(plainUrl);
        }

        List<double[]> bearingRoute = fetchRoute(
                plainUrl + "&bearings=" + bearing(headingA) + ";" + bearing(headingB));
        if (!shouldCheckUnconstrained(bearingRoute, latA, lngA, latB, lngB)) {
            return bearingRoute;
        }

        List<double[]> plainRoute = fetchRoute(plainUrl);
        return choosePreferredRoute(bearingRoute, plainRoute, latA, lngA, latB, lngB);
    }

    private List<double[]> fetchRoute(String url) {
        List<double[]> cached = ROUTE_CACHE.get(url);
        if (cached != null) return cached;

        long nowSec = System.currentTimeMillis() / 1000L;
        if (diskCache != null) {
            List<double[]> persisted = diskCache.getCachedRoute(url, nowSec);
            if (persisted != null) {
                List<double[]> immutable = Collections.unmodifiableList(persisted);
                ROUTE_CACHE.put(url, immutable);
                return immutable;
            }
        }

        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .build();
        for (int attempt = 0; attempt < 2; attempt++) {
            if (attempt == 1) {
                try {
                    Thread.sleep(RETRY_DELAY_MS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
            try (Response response = client.newCall(request).execute()) {
                if (response.isSuccessful() && response.body() != null) {
                    List<double[]> parsed = parse(response.body().string());
                    if (parsed != null) {
                        List<double[]> cachedRoute = Collections.unmodifiableList(parsed);
                        ROUTE_CACHE.put(url, cachedRoute);
                        if (diskCache != null) {
                            diskCache.putCachedRoute(url, cachedRoute,
                                    System.currentTimeMillis() / 1000L);
                        }
                        return cachedRoute;
                    }
                } else if (!isRetryableStatus(response.code())) {
                    return null;
                }
            } catch (IOException unavailable) {
                // A dropped connection or timeout is worth one more try; a bad route is not.
                if (attempt == 1) return null;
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
}
