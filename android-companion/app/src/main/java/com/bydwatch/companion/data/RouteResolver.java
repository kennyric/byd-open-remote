package com.bydwatch.companion.data;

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
}
