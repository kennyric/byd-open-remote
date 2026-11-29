package com.bydwatch.companion.model;

/**
 * Small geographic helpers shared by the vehicle model, the location store and the map.
 */
public final class LocationMath {

    private LocationMath() {
    }

    /**
     * Degrees clockwise from north, wrapped into {@code [0, 360)} and rounded to one decimal.
     * The car reports {@code direction} as an unrounded float (195.8999939…); one decimal is the
     * precision a map pin can actually show.
     */
    public static double normalizeHeading(double degrees) {
        if (!Double.isFinite(degrees)) return 0d;
        double wrapped = ((degrees % 360d) + 360d) % 360d;
        double rounded = Math.round(wrapped * 10d) / 10d;
        return rounded >= 360d ? 0d : rounded;
    }

    /** Great-circle distance in metres. */
    public static double distanceMeters(double lat1, double lng1, double lat2, double lng2) {
        double r = 6371000d;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 2 * r * Math.asin(Math.min(1d, Math.sqrt(a)));
    }

    /**
     * Signed shortest turn from {@code fromDeg} to {@code toDeg}, in {@code [-180, 180]}.
     * Deliberately not rounded: this is a camera/cone delta, not a pin label.
     */
    public static double shortestAngleDelta(double fromDeg, double toDeg) {
        if (!Double.isFinite(fromDeg) || !Double.isFinite(toDeg)) return 0d;
        double delta = ((toDeg - fromDeg) % 360d + 540d) % 360d - 180d;
        return delta;
    }

    /**
     * One damped step from {@code currentDeg} towards {@code targetDeg}: the turn is a fraction
     * {@code alpha} of the shortest arc, capped at {@code maxStepDeg} degrees per step, and the
     * result is normalized into {@code [0, 360)} so a follow-cam never spins the long way round.
     */
    public static double smoothHeading(double currentDeg, double targetDeg, double alpha,
                                       double maxStepDeg) {
        if (!Double.isFinite(targetDeg)) {
            return Double.isFinite(currentDeg) ? wrapDegrees(currentDeg) : 0d;
        }
        if (!Double.isFinite(currentDeg)) return wrapDegrees(targetDeg);
        double fraction = Math.max(0d, Math.min(1d, alpha));
        double step = shortestAngleDelta(currentDeg, targetDeg) * fraction;
        double limit = Math.abs(maxStepDeg);
        if (limit > 0d) step = Math.max(-limit, Math.min(limit, step));
        return wrapDegrees(currentDeg + step);
    }

    private static double wrapDegrees(double degrees) {
        return ((degrees % 360d) + 360d) % 360d;
    }

    /** Eight-point compass name for a heading, e.g. 195.9 → SW. */
    public static String compassPoint(double degrees) {
        String[] points = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        double wrapped = ((degrees % 360d) + 360d) % 360d;
        int index = (int) Math.round(wrapped / 45d) % 8;
        return points[index];
    }
}
