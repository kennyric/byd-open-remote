package com.bydwatch.companion.model;

import com.bydwatch.companion.data.Ping;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * The pings of one window, turned into something that can be played back.
 *
 * <p>Pings do not arrive evenly: a car reports at the sync cadence, so the gap between two points can
 * be two minutes or overnight. Gaps longer than {@code gapSeconds} split the timeline into separate
 * legs, and nothing is ever interpolated across a break — a dashed line across a city would be a lie.
 */
public final class JourneyTimeline {

    public static final long DEFAULT_GAP_SECONDS = 30L * 60L;

    /** Start index of a leg. The first leg always starts at 0. */
    private final List<Integer> legStarts;
    private final List<Point> points;

    public static final class Point {
        public final long ts;
        public final double lat;
        public final double lng;
        /** Degrees clockwise from north as the car reported it, or null when unknown. */
        public final Double heading;
        /** Battery percentage at this point, or null when the recording did not carry one. */
        public final Integer soc;

        public Point(long ts, double lat, double lng) {
            this(ts, lat, lng, null, null);
        }

        public Point(long ts, double lat, double lng, Double heading) {
            this(ts, lat, lng, heading, null);
        }

        public Point(long ts, double lat, double lng, Double heading, Integer soc) {
            this.ts = ts;
            this.lat = lat;
            this.lng = lng;
            this.heading = heading;
            this.soc = soc != null && soc > 0 ? soc : null;
        }
    }

    private JourneyTimeline(List<Point> points, List<Integer> legStarts) {
        this.points = Collections.unmodifiableList(points);
        this.legStarts = Collections.unmodifiableList(legStarts);
    }

    public static JourneyTimeline of(List<Point> input, long gapSeconds) {
        List<Point> points = new ArrayList<>(input);
        Collections.sort(points, (a, b) -> Long.compare(a.ts, b.ts));
        List<Integer> starts = new ArrayList<>();
        for (int i = 0; i < points.size(); i++) {
            if (i == 0 || points.get(i).ts - points.get(i - 1).ts > gapSeconds) {
                starts.add(i);
            }
        }
        return new JourneyTimeline(points, starts);
    }

    /**
     * Turns stored ping rows into timeline points.
     *
     * <p>A parked row is not a drive: the car reaches the place at {@code firstTs} and sits there
     * until {@code lastTs}. So the arrival point is {@code firstTs}, and {@code lastTs} only becomes
     * a point when another ping follows it closely enough that the two rows are really one
     * continuous run — that bridges overnight parking into the next departure without pretending
     * the car was moving all night.
     */
    /** A legacy stay this short cannot hide a meaningful charge. */
    static final long LEGACY_STAY_REUSE_SECONDS = 900L;

    public static List<Point> pointsFromPings(List<Ping> pings, long sinceTs, long untilTs,
            long gapSeconds) {
        if (pings == null || pings.isEmpty()) return Collections.emptyList();
        List<Ping> sorted = new ArrayList<>(pings);
        sorted.sort((a, b) -> Long.compare(a.firstTs, b.firstTs));

        List<Point> points = new ArrayList<>();
        for (int i = 0; i < sorted.size(); i++) {
            Ping p = sorted.get(i);
            Ping next = i + 1 < sorted.size() ? sorted.get(i + 1) : null;
            if (next != null && next.firstTs > untilTs) next = null;
            Integer arrivalSoc = arrivalSoc(p, next);
            if (p.firstTs >= sinceTs && p.firstTs <= untilTs) {
                points.add(new Point(p.firstTs, p.lat, p.lng, p.heading, arrivalSoc));
            }
            if (p.lastTs > p.firstTs && p.lastTs >= sinceTs && p.lastTs <= untilTs) {
                if (next != null && (next.firstTs - p.lastTs) <= gapSeconds) {
                    // The departure point closes the stay at lastTs, so it uses the row's
                    // valid final observed SOC (p.soc) rather than repeating arrivalSoc.
                    points.add(new Point(p.lastTs, p.lat, p.lng, p.heading, p.soc));
                }
            }
        }
        return points;
    }

    /**
     * Arrival SOC for a row, in priority order:
     * <ol>
     *   <li>{@code socFirst} when the new recording stored it;</li>
     *   <li>legacy corroboration: a following row with the same SOC proves the stay never
     *       changed — stronger evidence than shortness, so this comes first;</li>
     *   <li>legacy short stay: at most {@link #LEGACY_STAY_REUSE_SECONDS} cannot hide a
     *       meaningful charge;</li>
     *   <li>otherwise unknown ({@code null}, rendered as an em dash).</li>
     * </ol>
     */
    static Integer arrivalSoc(@Nullable Ping row, @Nullable Ping nextRow) {
        if (row == null) return null;
        if (row.socFirst != null) return row.socFirst;
        if (nextRow != null && nextRow.soc != null && nextRow.soc.equals(row.soc)) {
            return row.soc;
        }
        if (row.lastTs - row.firstTs <= LEGACY_STAY_REUSE_SECONDS) {
            return row.soc;
        }
        return null;
    }

    /** The timeline for the pings of one window, split into legs by the real gaps between them. */
    public static JourneyTimeline fromPings(List<Ping> pings, long sinceTs, long untilTs,
            long gapSeconds) {
        return of(pointsFromPings(pings, sinceTs, untilTs, gapSeconds), gapSeconds);
    }

    public int size() {
        return points.size();
    }

    public Point get(int index) {
        return points.get(index);
    }

    public long startTs() {
        return points.isEmpty() ? 0L : points.get(0).ts;
    }

    public long endTs() {
        return points.isEmpty() ? 0L : points.get(points.size() - 1).ts;
    }

    public long durationSeconds() {
        return Math.max(0L, endTs() - startTs());
    }

    public int legCount() {
        return legStarts.size();
    }

    public int legStart(int leg) {
        return legStarts.get(leg);
    }

    /** True when index and index+1 belong to the same leg, i.e. may be joined by a line. */
    public boolean connected(int index) {
        if (index <= 0 || index >= points.size()) return false;
        long gap = points.get(index).ts - points.get(index - 1).ts;
        return gap <= DEFAULT_GAP_SECONDS;
    }

    /** Position at a moment, linearly between the two pings that bracket it, clamped at both ends. */
    public double[] positionAt(long ts) {
        return positionAt((double) ts);
    }

    public double[] positionAt(double ts) {
        if (points.isEmpty()) return null;
        if (ts <= points.get(0).ts) return new double[]{points.get(0).lat, points.get(0).lng};
        Point last = points.get(points.size() - 1);
        if (ts >= last.ts) return new double[]{last.lat, last.lng};

        for (int i = 1; i < points.size(); i++) {
            Point a = points.get(i - 1);
            Point b = points.get(i);
            if (ts > b.ts) continue;
            if (!connected(i)) {
                // Inside a break: sit still at the point before it rather than fly across it.
                return new double[]{a.lat, a.lng};
            }
            double span = b.ts - a.ts;
            double f = span <= 0 ? 1d : (ts - a.ts) / span;
            return new double[]{
                    a.lat + (b.lat - a.lat) * f,
                    a.lng + (b.lng - a.lng) * f};
        }
        return new double[]{last.lat, last.lng};
    }

    /** Total active driving time across connected segments, excluding parked breaks. */
    public long activeDurationSeconds() {
        long total = 0L;
        for (int i = 1; i < points.size(); i++) {
            if (!connected(i)) continue;
            total += Math.max(0L, points.get(i).ts - points.get(i - 1).ts);
        }
        return total;
    }

    /**
     * Maps normalized playback progress {@code [0, 1]} to a real timestamp across the connected
     * segments, so parked gaps do not dominate the animation.
     */
    public double timestampAtPlaybackProgress(double progress) {
        if (points.isEmpty()) return 0d;
        if (points.size() == 1) return points.get(0).ts;
        double p = Math.max(0d, Math.min(1d, progress));
        double totalActive = 0d;
        for (int i = 1; i < points.size(); i++) {
            if (!connected(i)) continue;
            totalActive += Math.max(1d, points.get(i).ts - points.get(i - 1).ts);
        }
        if (totalActive <= 0d) return startTs() + durationSeconds() * p;

        double target = p * totalActive;
        double accum = 0d;
        for (int i = 1; i < points.size(); i++) {
            if (!connected(i)) continue;
            Point a = points.get(i - 1);
            Point b = points.get(i);
            double span = Math.max(1d, b.ts - a.ts);
            if (target <= accum + span || i == points.size() - 1) {
                double f = Math.max(0d, Math.min(1d, (target - accum) / span));
                return a.ts + (b.ts - a.ts) * f;
            }
            accum += span;
        }
        return endTs();
    }

    /** Speed implied by the two pings around this moment, km/h; 0 inside a break. */
    public double speedKmhAt(long ts) {
        if (points.size() < 2) return 0d;
        for (int i = 1; i < points.size(); i++) {
            Point a = points.get(i - 1);
            Point b = points.get(i);
            if (ts > b.ts) continue;
            if (!connected(i)) return 0d;
            double seconds = Math.max(1d, b.ts - a.ts);
            return LocationMath.distanceMeters(a.lat, a.lng, b.lat, b.lng) / seconds * 3.6d;
        }
        return 0d;
    }

    /** Total great-circle distance, broken legs excluded. */
    public double distanceMeters() {
        double total = 0d;
        for (int i = 1; i < points.size(); i++) {
            if (!connected(i)) continue;
            Point a = points.get(i - 1);
            Point b = points.get(i);
            total += LocationMath.distanceMeters(a.lat, a.lng, b.lat, b.lng);
        }
        return total;
    }

    public List<Point> points() {
        return points;
    }
}
