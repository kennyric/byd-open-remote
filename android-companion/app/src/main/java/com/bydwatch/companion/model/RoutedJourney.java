package com.bydwatch.companion.model;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A journey with the road filled in between breadcrumbs.
 *
 * <p>Each leg keeps its own polyline, so a break in the record never becomes a line across a city.
 * Time is distributed along a leg by distance, which is the closest honest guess when only the
 * endpoints are timestamped.
 */
public final class RoutedJourney {

    public static final class Vertex {
        public final double lat;
        public final double lng;

        public Vertex(double lat, double lng) {
            this.lat = lat;
            this.lng = lng;
        }
    }

    /**
     * A partial trail leg plus, per vertex, how far along the whole active journey that vertex sits.
     * {@code vertexProgress} is what lets the exporter fade history by age instead of drawing it flat.
     */
    public static final class TrailLeg {
        public final List<Vertex> vertices;
        public final float[] vertexProgress;
        public final int tripIndex;

        public TrailLeg(List<Vertex> vertices, float[] vertexProgress, int tripIndex) {
            this.vertices = vertices;
            this.vertexProgress = vertexProgress;
            this.tripIndex = tripIndex;
        }
    }

    private static final class Leg {
        final long t0;
        final long t1;
        final List<Vertex> vertices;
        final double[] cumulative;
        final double meters;
        /** SOC per vertex, interpolated from the leg's endpoints; nulls mean unknown. */
        final Integer[] vertexSoc;
        /** Where this leg starts within the whole active playback, normalized to [0, 1]. */
        double activeStart;
        /** Where this leg ends within the whole active playback, normalized to [0, 1]. */
        double activeEnd;
        /** Bumped for every parked break before this leg, so prior drives can be told apart. */
        int tripIndex;

        Leg(long t0, long t1, List<Vertex> vertices, Integer startSoc, Integer endSoc) {
            this.t0 = t0;
            this.t1 = t1;
            this.vertices = vertices;
            this.cumulative = new double[vertices.size()];
            double total = 0d;
            for (int i = 1; i < vertices.size(); i++) {
                Vertex a = vertices.get(i - 1);
                Vertex b = vertices.get(i);
                total += LocationMath.distanceMeters(a.lat, a.lng, b.lat, b.lng);
                cumulative[i] = total;
            }
            this.meters = total;
            this.vertexSoc = new Integer[vertices.size()];
            for (int i = 0; i < vertices.size(); i++) {
                double f = total <= 0d
                        ? 1d
                        : Math.max(0d, Math.min(1d, cumulative[i] / total));
                vertexSoc[i] = interpolateSoc(startSoc, endSoc, f);
            }
        }

        Integer socAtFraction(double fraction) {
            if (vertexSoc.length == 0) return null;
            if (vertexSoc.length == 1 || meters <= 0d) {
                return vertexSoc[vertexSoc.length - 1];
            }
            double f = Math.max(0d, Math.min(1d, fraction));
            double target = f * meters;
            for (int i = 1; i < vertices.size(); i++) {
                if (cumulative[i] < target) continue;
                double segment = cumulative[i] - cumulative[i - 1];
                double local = segment <= 0d ? 0d : (target - cumulative[i - 1]) / segment;
                return interpolateSoc(vertexSoc[i - 1], vertexSoc[i], local);
            }
            return vertexSoc[vertexSoc.length - 1];
        }
    }

    private final List<Leg> legs;
    private final double[] activeSpans;
    private final double[] cumulativeActiveEnds;
    private final double totalActiveSpan;
    private final boolean legEndsNonDecreasing;
    private final TrailLeg[] fullTrailLegs;

    /** Playback cuts are separate from road geometry. Never add a leg across missing data. */
    public static final class TripCut {
        public final double progress;
        public final Vertex departure, arrival;
        public final double meters;

        private TripCut(Leg before, Leg after) {
            progress = before.activeEnd;
            departure = before.vertices.get(before.vertices.size() - 1);
            arrival = after.vertices.get(0);
            meters = LocationMath.distanceMeters(departure.lat, departure.lng, arrival.lat, arrival.lng);
        }
    }

    private final List<TripCut> cuts;

    public List<TripCut> tripCuts() {
        return cuts;
    }

    private RoutedJourney(List<Leg> legs) {
        List<TripCut> boundaries = new ArrayList<>();
        int count = legs.size();
        double[] spans = new double[count];
        double[] cumulativeEnds = new double[count];
        double totalActive = 0d;
        boolean endsNonDecreasing = true;
        for (int i = 0; i < count; i++) {
            Leg leg = legs.get(i);
            double span = Math.max(1d, leg.t1 - leg.t0);
            spans[i] = span;
            totalActive += span;
            cumulativeEnds[i] = totalActive;
            if (i > 0 && leg.t1 < legs.get(i - 1).t1) {
                endsNonDecreasing = false;
            }
        }
        TrailLeg[] cachedTrailLegs = new TrailLeg[count];
        for (int i = 0; i < count; i++) {
            Leg leg = legs.get(i);
            double startAccum = i == 0 ? 0d : cumulativeEnds[i - 1];
            double endAccum = cumulativeEnds[i];
            if (count == 1) {
                leg.activeStart = 0d;
                leg.activeEnd = 1d;
            } else if (totalActive > 0d) {
                leg.activeStart = startAccum / totalActive;
                leg.activeEnd = endAccum / totalActive;
            } else {
                leg.activeStart = 0d;
                leg.activeEnd = 1d;
            }
            if (i == 0) {
                leg.tripIndex = 0;
            } else {
                Leg previous = legs.get(i - 1);
                if (leg.t0 > previous.t1) {
                    TripCut cut = new TripCut(previous, leg);
                    // A parked stop must not shorten a nearby camera move.
                    if (cut.meters >= 25d) boundaries.add(cut);
                }
                leg.tripIndex = leg.t0 > previous.t1
                        ? previous.tripIndex + 1
                        : previous.tripIndex;
            }
            cachedTrailLegs[i] = fullTrailLeg(leg);
        }
        this.cuts = Collections.unmodifiableList(boundaries);
        this.legs = Collections.unmodifiableList(legs);
        this.activeSpans = spans;
        this.cumulativeActiveEnds = cumulativeEnds;
        this.totalActiveSpan = totalActive;
        this.legEndsNonDecreasing = endsNonDecreasing;
        this.fullTrailLegs = cachedTrailLegs;
    }

    /**
     * @param timeline source pings, already split into legs
     * @param routes   one entry per consecutive ping pair, in order; null or missing means "no road
     *                 data, join them straight"
     */
    public static RoutedJourney of(JourneyTimeline timeline, List<List<double[]>> routes) {
        List<Leg> legs = new ArrayList<>();
        for (int i = 1; i < timeline.size(); i++) {
            if (!timeline.connected(i)) continue;
            JourneyTimeline.Point a = timeline.get(i - 1);
            JourneyTimeline.Point b = timeline.get(i);
            List<double[]> geometry = routes != null && routes.size() >= i ? routes.get(i - 1) : null;
            List<Vertex> vertices = new ArrayList<>();
            if (geometry != null && geometry.size() >= 2) {
                for (double[] point : geometry) {
                    vertices.add(new Vertex(point[0], point[1]));
                }
            } else {
                vertices.add(new Vertex(a.lat, a.lng));
                vertices.add(new Vertex(b.lat, b.lng));
            }
            legs.add(new Leg(a.ts, b.ts, vertices, a.soc, b.soc));
        }
        return new RoutedJourney(legs);
    }

    /**
     * Interpolates the battery percentage between two breadcrumb values. A fraction outside
     * [0, 1] is clamped exactly like position and speed are; 0 and null are both "unknown".
     */
    public static Integer interpolateSoc(Integer start, Integer end, double fraction) {
        Integer a = normalizeSoc(start);
        Integer b = normalizeSoc(end);
        if (a == null && b == null) return null;
        if (a == null) return b;
        if (b == null) return a;
        double f = Math.max(0d, Math.min(1d, fraction));
        return (int) Math.round(a + (b - a) * f);
    }

    private static Integer normalizeSoc(Integer soc) {
        return soc != null && soc > 0 ? soc : null;
    }

    public boolean isEmpty() {
        return legs.isEmpty();
    }

    public int legCount() {
        return legs.size();
    }

    /** One leg's endpoints and SOC for the diagnostic trip JSON. */
    public static final class LegInfo {
        public final long t0;
        public final long t1;
        public final Integer startSoc;
        public final Integer endSoc;
        public final int vertexCount;
        public final int tripIndex;

        LegInfo(long t0, long t1, Integer startSoc, Integer endSoc,
                int vertexCount, int tripIndex) {
            this.t0 = t0;
            this.t1 = t1;
            this.startSoc = startSoc;
            this.endSoc = endSoc;
            this.vertexCount = vertexCount;
            this.tripIndex = tripIndex;
        }
    }

    /** Legs with their endpoint SOC values, in playback order. */
    public List<LegInfo> legs() {
        List<LegInfo> out = new ArrayList<>(legs.size());
        for (Leg leg : legs) {
            Integer start = leg.vertexSoc.length == 0 ? null : leg.vertexSoc[0];
            Integer end = leg.vertexSoc.length == 0
                    ? null : leg.vertexSoc[leg.vertexSoc.length - 1];
            out.add(new LegInfo(leg.t0, leg.t1, start, end, leg.vertices.size(), leg.tripIndex));
        }
        return out;
    }

    /** Exact leg geometry for diagnostic replay, including straight-line fallback legs. */
    public static final class ResolvedLeg {
        public final long t0;
        public final long t1;
        public final int tripIndex;
        public final List<Vertex> vertices;

        private ResolvedLeg(Leg leg) {
            this.t0 = leg.t0;
            this.t1 = leg.t1;
            this.tripIndex = leg.tripIndex;
            this.vertices = Collections.unmodifiableList(new ArrayList<>(leg.vertices));
        }
    }

    /** Immutable snapshot of the resolved legs in playback order. Contains precise location data. */
    public List<ResolvedLeg> resolvedLegs() {
        List<ResolvedLeg> out = new ArrayList<>(legs.size());
        for (Leg leg : legs) {
            out.add(new ResolvedLeg(leg));
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * SHA-256 of the resolved leg snapshot. Version 1 encodes the UTF-8 tag, a big-endian
     * 32-bit leg count, then each leg's 64-bit timestamps, 32-bit trip index and vertex count,
     * followed by the ordered latitude and longitude raw IEEE 754 double bits (64 bits each).
     */
    public static String routeFingerprint(List<ResolvedLeg> resolvedLegs) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
        digest.update("RoutedJourney/v1".getBytes(StandardCharsets.UTF_8));
        ByteBuffer buffer = ByteBuffer.allocate(24);
        buffer.putInt(resolvedLegs.size());
        digest.update(buffer.array(), 0, buffer.position());
        for (ResolvedLeg leg : resolvedLegs) {
            buffer.clear();
            buffer.putLong(leg.t0).putLong(leg.t1).putInt(leg.tripIndex).putInt(leg.vertices.size());
            digest.update(buffer.array(), 0, buffer.position());
            for (Vertex vertex : leg.vertices) {
                buffer.clear();
                buffer.putLong(Double.doubleToRawLongBits(vertex.lat));
                buffer.putLong(Double.doubleToRawLongBits(vertex.lng));
                digest.update(buffer.array(), 0, buffer.position());
            }
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte b : digest.digest()) {
            hex.append(Character.forDigit((b & 0xff) >>> 4, 16));
            hex.append(Character.forDigit(b & 0x0f, 16));
        }
        return hex.toString();
    }

    public long startTs() {
        return legs.isEmpty() ? 0L : legs.get(0).t0;
    }

    public long endTs() {
        return legs.isEmpty() ? 0L : legs.get(legs.size() - 1).t1;
    }

    public long durationSeconds() {
        return Math.max(0L, endTs() - startTs());
    }

    public double distanceMeters() {
        double total = 0d;
        for (Leg leg : legs) total += leg.meters;
        return total;
    }

    /** Total active driving time across legs, excluding long parked breaks between trips. */
    public long activeDurationSeconds() {
        long total = 0L;
        for (Leg leg : legs) {
            total += Math.max(0L, leg.t1 - leg.t0);
        }
        return total;
    }

    /**
     * Maps normalized playback progress {@code [0, 1]} to a real timestamp across active legs,
     * compressing multi-hour or multi-day parked gaps so multi-trip timelines animate smoothly.
     */
    public double timestampAtPlaybackProgress(double progress) {
        if (legs.isEmpty()) return 0d;
        double p = Math.max(0d, Math.min(1d, progress));
        if (legs.size() == 1) {
            Leg only = legs.get(0);
            return only.t0 + (only.t1 - only.t0) * p;
        }
        if (totalActiveSpan <= 0d) return legs.get(0).t0;
        double target = p * totalActiveSpan;
        int lo = 0;
        int hi = legs.size() - 1;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (target <= cumulativeActiveEnds[mid]) {
                hi = mid;
            } else {
                lo = mid + 1;
            }
        }
        Leg leg = legs.get(lo);
        double accum = lo == 0 ? 0d : cumulativeActiveEnds[lo - 1];
        double f = Math.max(0d, Math.min(1d, (target - accum) / activeSpans[lo]));
        return leg.t0 + (leg.t1 - leg.t0) * f;
    }

    public double[] positionAt(long ts) {
        return positionAt((double) ts);
    }

    public double[] positionAt(double ts) {
        if (legs.isEmpty()) return null;
        if (ts <= legs.get(0).t0) return asArray(legs.get(0).vertices.get(0));
        for (Leg leg : legs) {
            if (ts > leg.t1) continue;
            double span = leg.t1 - leg.t0;
            double f = span <= 0 ? 1d : (ts - leg.t0) / span;
            return asArray(pointAlong(leg, f));
        }
        Leg last = legs.get(legs.size() - 1);
        return asArray(last.vertices.get(last.vertices.size() - 1));
    }

    public double speedKmhAt(long ts) {
        return speedKmhAt((double) ts);
    }

    public double speedKmhAt(double ts) {
        if (legs.isEmpty()) return 0d;
        if (!legEndsNonDecreasing) {
            for (Leg leg : legs) {
                if (ts > leg.t1) continue;
                double span = Math.max(1d, leg.t1 - leg.t0);
                return leg.meters / span * 3.6d;
            }
            return 0d;
        }
        int lastIndex = legs.size() - 1;
        if (ts > legs.get(lastIndex).t1) return 0d;
        int lo = 0;
        int hi = lastIndex;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (ts > legs.get(mid).t1) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        Leg leg = legs.get(lo);
        return leg.meters / activeSpans[lo] * 3.6d;
    }

    /** Battery percentage at a moment, or null for journeys recorded before SOC was stored. */
    public Integer socAt(long ts) {
        return socAt((double) ts);
    }

    public Integer socAt(double ts) {
        if (legs.isEmpty()) return null;
        Leg leg = legs.get(legIndexAt(ts));
        double span = leg.t1 - leg.t0;
        double f = span <= 0d ? 1d : (ts - leg.t0) / span;
        return leg.socAtFraction(f);
    }

    /** The trail as it looked at this moment, one polyline per leg, for drawing or encoding. */
    public List<List<Vertex>> partialLegsAt(long ts) {
        return partialLegsAt((double) ts);
    }

    public List<List<Vertex>> partialLegsAt(double ts) {
        List<List<Vertex>> result = new ArrayList<>();
        for (Leg leg : legs) {
            if (ts <= leg.t0) {
                if (result.isEmpty()) {
                    List<Vertex> single = new ArrayList<>(1);
                    single.add(leg.vertices.get(0));
                    result.add(single);
                }
                break;
            }
            if (ts >= leg.t1) {
                result.add(leg.vertices);
                continue;
            }
            double span = Math.max(1d, leg.t1 - leg.t0);
            double f = (ts - leg.t0) / span;
            result.add(prefix(leg, f * leg.meters));
            break;
        }
        return result;
    }

    /**
     * The trail as it looked at this moment, with per-vertex playback progress so callers can fade
     * older history. Mirrors {@link #partialLegsAt(double)} leg for leg.
     */
    public List<TrailLeg> partialTrailLegsAt(double ts) {
        List<TrailLeg> result = new ArrayList<>();
        for (int i = 0; i < legs.size(); i++) {
            Leg leg = legs.get(i);
            if (ts <= leg.t0) {
                if (result.isEmpty()) {
                    List<Vertex> single = new ArrayList<>(1);
                    single.add(leg.vertices.get(0));
                    result.add(new TrailLeg(single,
                            new float[]{(float) leg.activeStart}, leg.tripIndex));
                }
                break;
            }
            if (ts >= leg.t1) {
                result.add(fullTrailLegs[i]);
                continue;
            }
            double span = Math.max(1d, leg.t1 - leg.t0);
            double f = (ts - leg.t0) / span;
            result.add(prefixTrailLeg(leg, f));
            break;
        }
        return result;
    }

    /**
     * Writes interleaved {@code (lat, lng)} pairs for the live Follow preview trail tip between
     * {@code fromMomentSec} and {@code toMomentSec} (inclusive of endpoints) into
     * {@code outLatLng}, preserving intermediate vertices/corners without allocating per frame.
     *
     * <p>Never bridges a parked gap or different trips: when {@code fromMomentSec} and
     * {@code toMomentSec} cross a break, a non-joined leg boundary, or more than one leg, only the
     * current leg's prefix from its start vertex up to {@code toMomentSec} is written.
     *
     * @return number of {@code (lat, lng)} points written (0 when empty, backward, already
     *         covered, or non-finite/invalid coordinates), or {@code -1} when the subpath exceeds
     *         {@code maxPoints} (caller should flush the committed base trail instead of dropping
     *         corners).
     */
    public int copyLiveTipSubpath(double fromMomentSec, double toMomentSec,
                                  double[] outLatLng, int maxPoints) {
        if (legs.isEmpty() || outLatLng == null) return 0;
        int cap = Math.min(maxPoints, outLatLng.length / 2);
        if (cap < 2) return 0;
        if (!Double.isFinite(fromMomentSec) || !Double.isFinite(toMomentSec)) return 0;
        if (toMomentSec <= fromMomentSec) return 0;

        int curIdx = legIndexAt(toMomentSec);
        Leg cur = legs.get(curIdx);
        if (toMomentSec <= cur.t0 || cur.vertices.isEmpty()) return 0;

        double curSpan = cur.t1 - cur.t0;
        double fEnd = curSpan <= 0d ? 1d : Math.max(0d, Math.min(1d, (toMomentSec - cur.t0) / curSpan));
        double endDist = fEnd * cur.meters;
        if (endDist <= 0d && fromMomentSec >= cur.t0) return 0;

        int count = 0;
        if (fromMomentSec >= cur.t0) {
            if (fromMomentSec >= cur.t1) return 0;
            double fStart = curSpan <= 0d ? 1d
                    : Math.max(0d, Math.min(1d, (fromMomentSec - cur.t0) / curSpan));
            double startDist = fStart * cur.meters;
            if (endDist <= startDist) return 0;

            Vertex start = pointAtDistance(cur, startDist);
            count = appendTipVertex(outLatLng, count, cap, start.lat, start.lng);
            if (count <= 0) return count;

            for (int i = 1; i < cur.vertices.size(); i++) {
                double d = cur.cumulative[i];
                if (d > startDist && d < endDist) {
                    Vertex mid = cur.vertices.get(i);
                    count = appendTipVertex(outLatLng, count, cap, mid.lat, mid.lng);
                    if (count <= 0) return count;
                }
            }

            Vertex end = pointAtDistance(cur, endDist);
            count = appendTipVertex(outLatLng, count, cap, end.lat, end.lng);
            if (count <= 0) return count;
        } else {
            int fromIdx = legIndexAt(fromMomentSec);
            boolean contiguous = false;
            Leg prev = null;
            if (fromIdx == curIdx - 1 && curIdx > 0) {
                prev = legs.get(fromIdx);
                if (prev.tripIndex == cur.tripIndex && cur.t0 <= prev.t1
                        && !prev.vertices.isEmpty()) {
                    Vertex prevLast = prev.vertices.get(prev.vertices.size() - 1);
                    Vertex curFirst = cur.vertices.get(0);
                    if (isValidCoord(prevLast.lat, prevLast.lng)
                            && isValidCoord(curFirst.lat, curFirst.lng)
                            && LocationMath.distanceMeters(prevLast.lat, prevLast.lng,
                            curFirst.lat, curFirst.lng) <= 5d) {
                        contiguous = true;
                    }
                }
            }

            if (contiguous && prev != null) {
                double prevSpan = prev.t1 - prev.t0;
                double fStart = prevSpan <= 0d ? 1d
                        : Math.max(0d, Math.min(1d, (fromMomentSec - prev.t0) / prevSpan));
                double startDist = fStart * prev.meters;
                Vertex start = pointAtDistance(prev, startDist);
                count = appendTipVertex(outLatLng, count, cap, start.lat, start.lng);
                if (count <= 0) return count;

                for (int i = 1; i < prev.vertices.size(); i++) {
                    if (prev.cumulative[i] > startDist) {
                        Vertex mid = prev.vertices.get(i);
                        count = appendTipVertex(outLatLng, count, cap, mid.lat, mid.lng);
                        if (count <= 0) return count;
                    }
                }

                Vertex curFirst = cur.vertices.get(0);
                double lastLat = outLatLng[(count - 1) * 2];
                double lastLng = outLatLng[(count - 1) * 2 + 1];
                if (LocationMath.distanceMeters(lastLat, lastLng, curFirst.lat, curFirst.lng) > 0.5d) {
                    count = appendTipVertex(outLatLng, count, cap, curFirst.lat, curFirst.lng);
                    if (count <= 0) return count;
                }
            } else {
                // Gap, different trip, or jumped >1 leg: start fresh at current leg's first point.
                Vertex curFirst = cur.vertices.get(0);
                count = appendTipVertex(outLatLng, count, cap, curFirst.lat, curFirst.lng);
                if (count <= 0) return count;
            }

            for (int i = 1; i < cur.vertices.size(); i++) {
                double d = cur.cumulative[i];
                if (d > 0d && d < endDist) {
                    Vertex mid = cur.vertices.get(i);
                    count = appendTipVertex(outLatLng, count, cap, mid.lat, mid.lng);
                    if (count <= 0) return count;
                }
            }

            if (endDist > 0d) {
                Vertex end = pointAtDistance(cur, endDist);
                count = appendTipVertex(outLatLng, count, cap, end.lat, end.lng);
                if (count <= 0) return count;
            }
        }

        return count >= 2 ? count : 0;
    }

    private static boolean isValidCoord(double lat, double lng) {
        return Double.isFinite(lat) && Double.isFinite(lng)
                && lat >= -90d && lat <= 90d
                && lng >= -180d && lng <= 180d;
    }

    /** Returns new count, 0 on invalid coord, or -1 on buffer overflow. */
    private static int appendTipVertex(double[] outLatLng, int count, int cap,
                                       double lat, double lng) {
        if (!isValidCoord(lat, lng)) return 0;
        if (count > 0) {
            double prevLat = outLatLng[(count - 1) * 2];
            double prevLng = outLatLng[(count - 1) * 2 + 1];
            if (Double.compare(prevLat, lat) == 0 && Double.compare(prevLng, lng) == 0) {
                return count;
            }
        }
        if (count >= cap) return -1;
        outLatLng[count * 2] = lat;
        outLatLng[count * 2 + 1] = lng;
        return count + 1;
    }

    private static TrailLeg fullTrailLeg(Leg leg) {
        int count = leg.vertices.size();
        float[] progress = new float[count];
        for (int j = 0; j < count; j++) {
            progress[j] = (float) vertexProgress(leg, j);
        }
        return new TrailLeg(leg.vertices, progress, leg.tripIndex);
    }

    private TrailLeg prefixTrailLeg(Leg leg, double f) {
        List<Vertex> prefix = prefix(leg, f * leg.meters);
        int count = prefix.size();
        float[] progress = new float[count];
        if (leg.meters <= 0d) {
            for (int j = 0; j < count; j++) {
                progress[j] = (float) (j == 0 ? leg.activeStart : leg.activeEnd);
            }
            return new TrailLeg(prefix, progress, leg.tripIndex);
        }
        int last = count - 1;
        for (int j = 0; j < count; j++) {
            double distFrac = j == last
                    ? f
                    : Math.max(0d, Math.min(1d, leg.cumulative[j] / leg.meters));
            progress[j] = (float) (leg.activeStart
                    + (leg.activeEnd - leg.activeStart) * distFrac);
        }
        return new TrailLeg(prefix, progress, leg.tripIndex);
    }

    private static double vertexProgress(Leg leg, int j) {
        if (leg.meters <= 0d) {
            return j == 0 ? leg.activeStart : leg.activeEnd;
        }
        double distFrac = Math.max(0d, Math.min(1d, leg.cumulative[j] / leg.meters));
        return leg.activeStart + (leg.activeEnd - leg.activeStart) * distFrac;
    }

    /**
     * Last point of every leg that ends at a parked break the playback has already passed, so a
     * whole-day video can mark where the car slept between drives.
     */
    public List<double[]> parkedStopsAt(double ts) {
        List<double[]> stops = new ArrayList<>();
        for (int k = 0; k + 1 < legs.size(); k++) {
            Leg current = legs.get(k);
            Leg next = legs.get(k + 1);
            if (next.t0 <= current.t1 || ts < current.t1) continue;
            if (current.vertices.isEmpty()) continue;
            Vertex last = current.vertices.get(current.vertices.size() - 1);
            stops.add(new double[]{last.lat, last.lng});
        }
        return stops;
    }

    /**
     * Heading of travel at this moment, degrees clockwise from north, or {@code fallbackDeg} when
     * the car is parked, the moment sits on a break, or there is no road data to lean on.
     *
     * <p>Sampled inside one leg only, so a parked break never invents a bearing across a city.
     */
    public double bearingAt(double ts, double fallbackDeg) {
        if (legs.isEmpty()) return fallbackDeg;
        if (ts <= legs.get(0).t0) {
            for (Leg leg : legs) {
                if (leg.meters < 1d) continue;
                return bearingAlong(leg, 0d, Math.min(35d, leg.meters), fallbackDeg);
            }
            return fallbackDeg;
        }
        int index = legIndexAt(ts);
        Leg leg = legs.get(index);
        if (leg.meters < 1d) return fallbackDeg;
        double span = leg.t1 - leg.t0;
        double fraction = span <= 0d ? 1d : Math.max(0d, Math.min(1d, (ts - leg.t0) / span));
        double target = fraction * leg.meters;
        double look = Math.min(35d, Math.max(8d, leg.meters * 0.15d));
        return bearingAlong(leg, target, look, fallbackDeg);
    }

    /** Which drive {@code ts} belongs to, so callers can snap instead of smoothing across trips. */
    public int tripIndexAt(double ts) {
        if (legs.isEmpty()) return 0;
        return legs.get(legIndexAt(ts)).tripIndex;
    }

    /** Index of the leg that owns {@code ts}; clamped at both ends. Never samples a break. */
    private int legIndexAt(double ts) {
        for (int i = 0; i < legs.size(); i++) {
            if (ts <= legs.get(i).t1) return i;
        }
        return legs.size() - 1;
    }

    private static double bearingAlong(Leg leg, double targetMeters, double look,
                                       double fallbackDeg) {
        double from = Math.max(0d, targetMeters - look);
        double to = Math.min(leg.meters, targetMeters + look);
        Vertex a = pointAtDistance(leg, from);
        Vertex b = pointAtDistance(leg, to);
        double east = shortestLngDelta(a.lng, b.lng) * Math.cos(Math.toRadians((a.lat + b.lat) * 0.5d));
        double north = b.lat - a.lat;
        if (Math.abs(east) < 1e-9d && Math.abs(north) < 1e-9d) return fallbackDeg;
        double degrees = Math.toDegrees(Math.atan2(east, north));
        return ((degrees % 360d) + 360d) % 360d;
    }

    private static double shortestLngDelta(double fromLng, double toLng) {
        double delta = toLng - fromLng;
        while (delta > 180d) delta -= 360d;
        while (delta < -180d) delta += 360d;
        return delta;
    }

    private static double interpolateLng(double fromLng, double toLng, double f) {
        double delta = toLng - fromLng;
        if (delta <= 180d && delta >= -180d) {
            return fromLng + delta * f;
        }
        double lng = fromLng + shortestLngDelta(fromLng, toLng) * f;
        while (lng > 180d) lng -= 360d;
        while (lng < -180d) lng += 360d;
        return lng;
    }

    private static Vertex pointAtDistance(Leg leg, double targetMeters) {
        if (leg.meters <= 0d || leg.vertices.isEmpty()) {
            return leg.vertices.get(Math.max(0, leg.vertices.size() - 1));
        }
        double target = Math.max(0d, Math.min(leg.meters, targetMeters));
        for (int i = 1; i < leg.vertices.size(); i++) {
            if (leg.cumulative[i] < target) continue;
            double segment = leg.cumulative[i] - leg.cumulative[i - 1];
            double f = segment <= 0d ? 0d : (target - leg.cumulative[i - 1]) / segment;
            Vertex a = leg.vertices.get(i - 1);
            Vertex b = leg.vertices.get(i);
            return new Vertex(a.lat + (b.lat - a.lat) * f, interpolateLng(a.lng, b.lng, f));
        }
        return leg.vertices.get(leg.vertices.size() - 1);
    }

    /** Distance covered by this moment, so a HUD can show a live odometer. */
    public double distanceMetersAt(double ts) {
        double total = 0d;
        for (Leg leg : legs) {
            if (ts <= leg.t0) break;
            if (ts >= leg.t1) {
                total += leg.meters;
                continue;
            }
            double span = leg.t1 - leg.t0;
            double f = span <= 0 ? 1d : Math.max(0d, Math.min(1d, (ts - leg.t0) / span));
            total += leg.meters * f;
            break;
        }
        return total;
    }

    /** First vertex of the first leg, or null when there is nothing to draw. */
    public double[] startPoint() {
        if (legs.isEmpty()) return null;
        Leg first = legs.get(0);
        if (first.vertices.isEmpty()) return null;
        return asArray(first.vertices.get(0));
    }

    /** Last vertex of the last leg, or null when there is nothing to draw. */
    public double[] endPoint() {
        if (legs.isEmpty()) return null;
        Leg last = legs.get(legs.size() - 1);
        if (last.vertices.isEmpty()) return null;
        return asArray(last.vertices.get(last.vertices.size() - 1));
    }

    private List<Vertex> prefix(Leg leg, double targetMeters) {
        List<Vertex> out = new ArrayList<>();
        out.add(leg.vertices.get(0));
        for (int i = 1; i < leg.vertices.size(); i++) {
            if (leg.cumulative[i] <= targetMeters) {
                out.add(leg.vertices.get(i));
                continue;
            }
            double segment = leg.cumulative[i] - leg.cumulative[i - 1];
            double f = segment <= 0d ? 0d : (targetMeters - leg.cumulative[i - 1]) / segment;
            Vertex a = leg.vertices.get(i - 1);
            Vertex b = leg.vertices.get(i);
            out.add(new Vertex(a.lat + (b.lat - a.lat) * f, interpolateLng(a.lng, b.lng, f)));
            break;
        }
        return out;
    }

    private Vertex pointAlong(Leg leg, double fraction) {
        if (leg.meters <= 0d) return leg.vertices.get(leg.vertices.size() - 1);
        double target = Math.max(0d, Math.min(1d, fraction)) * leg.meters;
        for (int i = 1; i < leg.vertices.size(); i++) {
            if (leg.cumulative[i] < target) continue;
            double segment = leg.cumulative[i] - leg.cumulative[i - 1];
            double f = segment <= 0d ? 0d : (target - leg.cumulative[i - 1]) / segment;
            Vertex a = leg.vertices.get(i - 1);
            Vertex b = leg.vertices.get(i);
            return new Vertex(a.lat + (b.lat - a.lat) * f, interpolateLng(a.lng, b.lng, f));
        }
        return leg.vertices.get(leg.vertices.size() - 1);
    }

    private static double[] asArray(Vertex vertex) {
        return new double[]{vertex.lat, vertex.lng};
    }
}
