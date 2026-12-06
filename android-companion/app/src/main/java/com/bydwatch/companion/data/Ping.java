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

    public Ping(long firstTs, long lastTs, double lat, double lng, Double heading, int samples) {
        this(firstTs, lastTs, lat, lng, heading, samples, null);
    }

    public Ping(long firstTs, long lastTs, double lat, double lng, Double heading, int samples,
                Integer soc) {
        this.firstTs = firstTs;
        this.lastTs = lastTs;
        this.lat = lat;
        this.lng = lng;
        this.heading = heading;
        this.samples = samples;
        this.soc = soc != null && soc > 0 ? soc : null;
    }
}
