package com.bydwatch.companion.data;

/** One breadcrumb row: a place, the time it was first and last seen, and how many fixes it holds. */
public final class Ping {

    public final long firstTs;
    public final long lastTs;
    public final double lat;
    public final double lng;
    public final Double heading;
    public final int samples;
    /** Battery percentage when known; null for legacy rows and the 0 unknown sentinel. */
    public final Integer soc;
    /** Battery percentage at arrival (first_ts); null when legacy/unknown. */
    public final Integer socFirst;

    public Ping(long firstTs, long lastTs, double lat, double lng, Double heading, int samples) {
        this(firstTs, lastTs, lat, lng, heading, samples, null, null);
    }

    public Ping(long firstTs, long lastTs, double lat, double lng, Double heading, int samples,
                Integer soc) {
        this(firstTs, lastTs, lat, lng, heading, samples, soc, null);
    }

    public Ping(long firstTs, long lastTs, double lat, double lng, Double heading, int samples,
                Integer soc, Integer socFirst) {
        this.firstTs = firstTs;
        this.lastTs = lastTs;
        this.lat = lat;
        this.lng = lng;
        this.heading = heading;
        this.samples = samples;
        this.soc = normalizeSoc(soc);
        this.socFirst = normalizeSoc(socFirst);
    }

    private static Integer normalizeSoc(Integer value) {
        return value != null && value > 0 ? value : null;
    }
}
