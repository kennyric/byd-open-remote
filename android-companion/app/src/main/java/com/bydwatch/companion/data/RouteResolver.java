package com.bydwatch.companion.data;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Fills the gap between two breadcrumbs with the road a car most likely took.
 *
 * <p>Returns a polyline of {@code [lat, lng]} pairs, or null when no route could be found — callers
 * must always be able to fall back to a straight line.
 */
public interface RouteResolver {

    List<double[]> route(double latA, double lngA, Double headingA,
                         double latB, double lngB, Double headingB);

    final class Waypoint {
        public final double lat;
        public final double lng;
        @Nullable
        public final Double heading;

        public Waypoint(double lat, double lng, @Nullable Double heading) {
            this.lat = lat;
            this.lng = lng;
            this.heading = heading;
        }
    }

    default List<List<double[]>> routeChain(List<Waypoint> waypoints) {
        if (waypoints == null || waypoints.size() < 2) {
            return Collections.emptyList();
        }
        List<List<double[]>> out = new ArrayList<>(waypoints.size() - 1);
        for (int i = 1; i < waypoints.size(); i++) {
            Waypoint a = waypoints.get(i - 1);
            Waypoint b = waypoints.get(i);
            out.add(route(a.lat, a.lng, a.heading, b.lat, b.lng, b.heading));
        }
        return out;
    }
}
