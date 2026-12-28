package com.bydwatch.companion.battery;

import androidx.annotation.Nullable;

import com.bydwatch.companion.model.VehicleStatus;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * Battery statistics derived from stored {@link BatteryPoint}s. Pure Java, no Android imports,
 * unit tested on the JVM.
 *
 * <p>Timestamps in {@link BatteryPoint#ts} are epoch seconds (matching {@code VehicleStatus.ts}
 * and the {@code battery_sample} table).
 */
public final class BatteryStats {

    /** Maximum gap between two charging samples that still belong to the same session. */
    public static final long MAX_CHARGING_GAP_SEC = 30L * 60L;

    /** Maximum gap between two driving samples that still belong to one consumption leg. */
    public static final long MAX_CONSUMPTION_GAP_SEC = 2L * 3600L;

    /** Maximum odometer movement that still allows extending a charge across a telemetry gap. */
    public static final int MAX_ESTIMATED_ODO_DELTA_KM = 15;

    /** Minimum SOC delta for a power-based session to imply a pack capacity. */
    public static final int MIN_IMPLIED_SOC_DELTA = 30;

    /** Minimum distance before a consumption figure is considered meaningful. */
    public static final double MIN_CONSUMPTION_KM = 5.0;

    /** Minimum net SOC rise across non-charging samples that proves an unlogged charge. */
    public static final int MIN_INFERRED_CHARGE_SOC_DELTA = 12;

    private BatteryStats() {
    }

    /** One charging session. */
    public static final class ChargeSession {
        public final long startTs;
        public final long endTs;
        public final int startSoc;
        public final int endSoc;
        public final double kwh;
        public final double durationMin;
        public final double avgKw;
        public final double peakKw;
        public final double costRp;
        public final boolean dc;
        public final boolean hasPower;
        public final boolean endEstimated;
        public final boolean inferred;
        @Nullable
        public final Double impliedCapacityKwh;

        ChargeSession(long startTs, long endTs, int startSoc, int endSoc, double kwh,
                      double durationMin, double avgKw, double peakKw, double costRp,
                      boolean dc, boolean hasPower, boolean endEstimated,
                      @Nullable Double impliedCapacityKwh) {
            this(startTs, endTs, startSoc, endSoc, kwh, durationMin, avgKw, peakKw, costRp,
                    dc, hasPower, endEstimated, impliedCapacityKwh, false);
        }

        ChargeSession(long startTs, long endTs, int startSoc, int endSoc, double kwh,
                      double durationMin, double avgKw, double peakKw, double costRp,
                      boolean dc, boolean hasPower, boolean endEstimated,
                      @Nullable Double impliedCapacityKwh, boolean inferred) {
            this.startTs = startTs;
            this.endTs = endTs;
            this.startSoc = startSoc;
            this.endSoc = endSoc;
            this.kwh = kwh;
            this.durationMin = durationMin;
            this.avgKw = avgKw;
            this.peakKw = peakKw;
            this.costRp = costRp;
            this.dc = dc;
            this.hasPower = hasPower;
            this.endEstimated = endEstimated;
            this.impliedCapacityKwh = impliedCapacityKwh;
            this.inferred = inferred;
        }
    }

    /** One non-charging stretch whose ending SOC is below its starting SOC. */
    public static final class DischargeSession {
        public final long startTs;
        public final long endTs;
        public final int startSoc;
        public final int endSoc;
        public final int socDrop;
        public final double durationMin;
        public final double kwh;
        @Nullable
        public final Integer distanceKm;
        @Nullable
        public final Double estimatedKwhPer100Km;

        DischargeSession(long startTs, long endTs, int startSoc, int endSoc,
                         int socDrop, double durationMin, double kwh) {
            this(startTs, endTs, startSoc, endSoc, socDrop, durationMin, kwh, null, null);
        }

        DischargeSession(long startTs, long endTs, int startSoc, int endSoc,
                         int socDrop, double durationMin, double kwh,
                         @Nullable Integer distanceKm,
                         @Nullable Double estimatedKwhPer100Km) {
            this.startTs = startTs;
            this.endTs = endTs;
            this.startSoc = startSoc;
            this.endSoc = endSoc;
            this.socDrop = socDrop;
            this.durationMin = durationMin;
            this.kwh = kwh;
            this.distanceKm = distanceKm;
            this.estimatedKwhPer100Km = estimatedKwhPer100Km;
        }
    }

    /** Aggregate figures for the battery screen. */
    public static final class Summary {
        public final List<ChargeSession> sessions;
        public final List<DischargeSession> discharges;
        @Nullable
        public final Double consumption;
        @Nullable
        public final Double rangeKm;
        @Nullable
        public final Double healthPercent;
        @Nullable
        public final Double cycles;
        public final double totalKwh;
        @Nullable
        public final Long lastFullChargeTs;

        Summary(List<ChargeSession> sessions, List<DischargeSession> discharges,
                @Nullable Double consumption, @Nullable Double rangeKm,
                @Nullable Double healthPercent, @Nullable Double cycles,
                double totalKwh, @Nullable Long lastFullChargeTs) {
            this.sessions = Collections.unmodifiableList(new ArrayList<>(sessions));
            this.discharges = Collections.unmodifiableList(new ArrayList<>(discharges));
            this.consumption = consumption;
            this.rangeKm = rangeKm;
            this.healthPercent = healthPercent;
            this.cycles = cycles;
            this.totalKwh = totalKwh;
            this.lastFullChargeTs = lastFullChargeTs;
        }
    }

    public static List<ChargeSession> sessions(@Nullable List<BatteryPoint> points,
                                               float ratedKwh, float acTariff, float dcTariff) {
        if (points == null || points.isEmpty()) {
            return new ArrayList<>();
        }
        List<ChargeSession> out = new ArrayList<>();
        SessionBuilder current = null;
        for (BatteryPoint point : points) {
            if (point == null) {
                if (current != null) {
                    addSession(out, current, ratedKwh, acTariff, dcTariff);
                    current = null;
                }
                continue;
            }
            boolean active = isChargingActive(point);
            if (!active) {
                if (current != null) {
                    maybeExtendAcrossGap(current, point);
                    addSession(out, current, ratedKwh, acTariff, dcTariff);
                    current = null;
                }
                continue;
            }
            if (current != null && point.ts - current.lastTs > MAX_CHARGING_GAP_SEC) {
                if (canContinueAcrossGap(current, point)) {
                    current.addAcrossGap(point);
                    continue;
                }
                addSession(out, current, ratedKwh, acTariff, dcTariff);
                current = null;
            }
            if (current == null) {
                current = new SessionBuilder(point);
            } else {
                current.add(point);
            }
        }
        if (current != null) {
            addSession(out, current, ratedKwh, acTariff, dcTariff);
        }
        for (InferredSpan span : findInferredCharges(points)) {
            ChargeSession session = buildInferredSession(span, ratedKwh, acTariff, dcTariff);
            if (session != null) {
                out.add(session);
            }
        }
        Collections.sort(out, (a, b) -> {
            int cmp = Long.compare(a.startTs, b.startTs);
            return cmp != 0 ? cmp : Long.compare(a.endTs, b.endTs);
        });
        return out;
    }

    public static List<ChargeSession> sessions(@Nullable List<BatteryPoint> points,
                                               double ratedKwh, double acTariff, double dcTariff) {
        return sessions(points, (float) ratedKwh, (float) acTariff, (float) dcTariff);
    }

    public static List<DischargeSession> discharges(@Nullable List<BatteryPoint> points,
                                                     float ratedKwh) {
        if (points == null || points.isEmpty()) {
            return new ArrayList<>();
        }
        List<DischargeSession> out = new ArrayList<>();
        List<InferredSpan> inferred = findInferredCharges(points);
        int spanIdx = 0;
        boolean active = false;
        long startTs = 0L;
        long endTs = 0L;
        int startSoc = 0;
        int endSoc = 0;
        Integer firstOdo = null;
        Integer lastOdo = null;
        int validOdoCount = 0;
        boolean odoMonotonic = true;
        for (int i = 0; i < points.size(); i++) {
            BatteryPoint point = points.get(i);
            while (spanIdx < inferred.size() && inferred.get(spanIdx).endIdx <= i) {
                spanIdx++;
            }
            InferredSpan currentSpan = spanIdx < inferred.size() ? inferred.get(spanIdx) : null;
            if (point == null) continue;
            boolean charging = isChargingActive(point);
            if (charging) {
                if (active) {
                    addDischarge(out, ratedKwh, startTs, endTs, startSoc, endSoc,
                            firstOdo, lastOdo, validOdoCount, odoMonotonic);
                    active = false;
                }
                continue;
            }
            if (currentSpan != null && i > currentSpan.startIdx && i < currentSpan.endIdx) {
                continue;
            }
            if (!hasValidSoc(point)) continue;
            if (!active) {
                active = true;
                startTs = point.ts;
                startSoc = point.soc;
                endTs = point.ts;
                endSoc = point.soc;
                firstOdo = null;
                lastOdo = null;
                validOdoCount = 0;
                odoMonotonic = true;
            } else {
                endTs = point.ts;
                endSoc = point.soc;
            }
            if (point.odoKm != null && point.odoKm > 0) {
                if (firstOdo == null) {
                    firstOdo = point.odoKm;
                    lastOdo = point.odoKm;
                } else {
                    if (point.odoKm < lastOdo) {
                        odoMonotonic = false;
                    }
                    lastOdo = point.odoKm;
                }
                validOdoCount++;
            }
            if (currentSpan != null && i == currentSpan.startIdx) {
                addDischarge(out, ratedKwh, startTs, endTs, startSoc, endSoc,
                        firstOdo, lastOdo, validOdoCount, odoMonotonic);
                active = false;
            }
        }
        if (active) {
            addDischarge(out, ratedKwh, startTs, endTs, startSoc, endSoc,
                    firstOdo, lastOdo, validOdoCount, odoMonotonic);
        }
        return out;
    }

    public static List<DischargeSession> discharges(@Nullable List<BatteryPoint> points,
                                                     double ratedKwh) {
        return discharges(points, (float) ratedKwh);
    }

    private static void addDischarge(List<DischargeSession> out, float ratedKwh,
                                     long startTs, long endTs, int startSoc, int endSoc,
                                     @Nullable Integer firstOdo, @Nullable Integer lastOdo,
                                     int validOdoCount, boolean odoMonotonic) {
        if (endSoc >= startSoc) return;
        int drop = startSoc - endSoc;
        double durationMin = Math.max(0L, endTs - startTs) / 60.0;
        double kwh = ratedKwh > 0f ? drop / 100.0 * ratedKwh : 0.0;
        Integer distanceKm = null;
        if (odoMonotonic && validOdoCount >= 2 && firstOdo != null && lastOdo != null) {
            int delta = lastOdo - firstOdo;
            if (delta >= 0) {
                distanceKm = delta;
            }
        }
        Double estimatedKwhPer100Km = null;
        if (ratedKwh > 0f && kwh > 0.0 && distanceKm != null && distanceKm > 0) {
            estimatedKwhPer100Km = kwh / distanceKm * 100.0;
        }
        out.add(new DischargeSession(startTs, endTs, startSoc, endSoc,
                drop, durationMin, kwh, distanceKm, estimatedKwhPer100Km));
    }

    private static boolean canContinueAcrossGap(SessionBuilder builder, BatteryPoint next) {
        if (next.soc == null || builder.endSoc == null || next.soc <= builder.endSoc) {
            return false;
        }
        if (builder.lastOdoKm != null && next.odoKm != null) {
            int odoDelta = next.odoKm - builder.lastOdoKm;
            if (odoDelta < 0 || odoDelta > MAX_ESTIMATED_ODO_DELTA_KM) {
                return false;
            }
        }
        return true;
    }

    private static void maybeExtendAcrossGap(SessionBuilder builder, BatteryPoint next) {
        long gap = next.ts - builder.lastTs;
        if (gap <= 0L) return;
        if (next.soc == null || next.soc <= 0 || next.soc > 100) return;
        if (builder.endSoc == null || builder.endSoc <= 0 || next.soc <= builder.endSoc) return;
        if (builder.lastOdoKm == null || next.odoKm == null) return;
        int odoDelta = next.odoKm - builder.lastOdoKm;
        if (gap <= MAX_CHARGING_GAP_SEC) {
            if (!isKnownNonCharging(next.charging)) return;
            if (odoDelta != 0) return;
            builder.extendObservedEnd(next.ts, next.soc);
            return;
        }
        if (odoDelta < 0 || odoDelta > MAX_ESTIMATED_ODO_DELTA_KM) return;
        builder.extendEnd(next.ts, next.soc);
    }

    private static boolean isChargingActive(@Nullable BatteryPoint point) {
        return point != null
                && point.charging != null
                && point.charging == VehicleStatus.CHARGING_ACTIVE;
    }

    private static boolean hasValidSoc(@Nullable BatteryPoint point) {
        return point != null
                && point.soc != null
                && point.soc > 0
                && point.soc <= 100;
    }

    private static final class InferredSpan {
        final int startIdx;
        final int endIdx;
        final BatteryPoint startPoint;
        final BatteryPoint endPoint;

        InferredSpan(int startIdx, int endIdx, BatteryPoint startPoint, BatteryPoint endPoint) {
            this.startIdx = startIdx;
            this.endIdx = endIdx;
            this.startPoint = startPoint;
            this.endPoint = endPoint;
        }
    }

    private static List<InferredSpan> findInferredCharges(List<BatteryPoint> points) {
        List<InferredSpan> out = new ArrayList<>();
        int prevIdx = -1;
        BatteryPoint prev = null;
        int riseStartIdx = -1;
        BatteryPoint riseStart = null;
        int riseEndIdx = -1;
        BatteryPoint riseEnd = null;
        for (int i = 0; i < points.size(); i++) {
            BatteryPoint point = points.get(i);
            if (point == null || isChargingActive(point)) {
                maybeEmitInferredSpan(out, riseStartIdx, riseEndIdx, riseStart, riseEnd);
                prevIdx = -1;
                prev = null;
                riseStartIdx = -1;
                riseStart = null;
                riseEndIdx = -1;
                riseEnd = null;
                continue;
            }
            if (!hasValidSoc(point)) {
                continue;
            }
            if (prev != null && point.ts > prev.ts && point.soc > prev.soc) {
                if (riseStart != null && point.ts - prev.ts > MAX_CHARGING_GAP_SEC) {
                    maybeEmitInferredSpan(out, riseStartIdx, riseEndIdx, riseStart, riseEnd);
                    riseStartIdx = prevIdx;
                    riseStart = prev;
                } else if (riseStart == null) {
                    riseStartIdx = prevIdx;
                    riseStart = prev;
                }
                riseEndIdx = i;
                riseEnd = point;
            } else {
                maybeEmitInferredSpan(out, riseStartIdx, riseEndIdx, riseStart, riseEnd);
                riseStartIdx = -1;
                riseStart = null;
                riseEndIdx = -1;
                riseEnd = null;
            }
            prevIdx = i;
            prev = point;
        }
        maybeEmitInferredSpan(out, riseStartIdx, riseEndIdx, riseStart, riseEnd);
        return out;
    }

    private static void maybeEmitInferredSpan(List<InferredSpan> out,
                                              int startIdx, int endIdx,
                                              @Nullable BatteryPoint start,
                                              @Nullable BatteryPoint end) {
        if (start != null && end != null && (end.soc - start.soc) >= MIN_INFERRED_CHARGE_SOC_DELTA) {
            out.add(new InferredSpan(startIdx, endIdx, start, end));
        }
    }

    @Nullable
    private static ChargeSession buildInferredSession(InferredSpan span, float ratedKwh,
                                                      float acTariff, float dcTariff) {
        if (ratedKwh <= 0f) {
            return null;
        }
        int socDelta = span.endPoint.soc - span.startPoint.soc;
        if (socDelta < MIN_INFERRED_CHARGE_SOC_DELTA) {
            return null;
        }
        double kwh = socDelta / 100.0 * ratedKwh;
        double durationMin = Math.max(0L, span.endPoint.ts - span.startPoint.ts) / 60.0;
        double avgKw = durationMin > 0.0 ? kwh / (durationMin / 60.0) : 0.0;
        boolean dc = avgKw > 11.0;
        double tariff = dc ? dcTariff : acTariff;
        double costRp = tariff > 0f ? kwh * tariff : 0.0;
        return new ChargeSession(span.startPoint.ts, span.endPoint.ts,
                span.startPoint.soc, span.endPoint.soc, kwh, durationMin,
                avgKw, 0.0, costRp, dc, false, true, null, true);
    }

    private static boolean isKnownNonCharging(@Nullable Integer charging) {
        return charging != null
                && charging != VehicleStatus.CHARGING_UNKNOWN
                && charging >= 0
                && charging != VehicleStatus.CHARGING_ACTIVE;
    }

    private static void addSession(List<ChargeSession> out, SessionBuilder builder,
                                   float ratedKwh, float acTariff, float dcTariff) {
        ChargeSession session = builder.build(ratedKwh, acTariff, dcTariff);
        if (session != null) {
            out.add(session);
        }
    }

    private static final class SessionBuilder {
        final long startTs;
        @Nullable
        final Integer startSoc;
        long endTs;
        @Nullable
        Integer endSoc;
        long lastTs;
        @Nullable
        Integer lastOdoKm;
        int powerSampleCount;
        double peakKw;
        double powerEnergyKwh;
        boolean endEstimated;
        boolean internalGap;
        BatteryPoint lastPowerPoint;

        SessionBuilder(BatteryPoint first) {
            this.startTs = first.ts;
            this.lastTs = first.ts;
            this.endTs = first.ts;
            this.startSoc = first.soc;
            this.endSoc = first.soc;
            this.lastOdoKm = first.odoKm;
            if (hasPower(first)) {
                powerSampleCount = 1;
                peakKw = first.chargeKw;
                lastPowerPoint = first;
            }
        }

        void add(BatteryPoint point) {
            updatePoint(point);
            if (hasPower(point)) {
                if (lastPowerPoint == null) {
                    if (point.chargeKw > peakKw) peakKw = point.chargeKw;
                    lastPowerPoint = point;
                } else {
                    double dtHours = (point.ts - lastPowerPoint.ts) / 3600.0;
                    powerEnergyKwh += 0.5 * (lastPowerPoint.chargeKw + point.chargeKw) * dtHours;
                    if (point.chargeKw > peakKw) peakKw = point.chargeKw;
                    lastPowerPoint = point;
                }
                powerSampleCount++;
            }
        }

        void addAcrossGap(BatteryPoint point) {
            internalGap = true;
            updatePoint(point);
            // Never integrate chargeKw power across a gap; restart the chain at this point.
            lastPowerPoint = null;
            if (hasPower(point)) {
                if (point.chargeKw > peakKw) peakKw = point.chargeKw;
                lastPowerPoint = point;
                powerSampleCount++;
            }
        }

        private void updatePoint(BatteryPoint point) {
            lastTs = point.ts;
            endTs = point.ts;
            endSoc = point.soc;
            lastOdoKm = point.odoKm;
        }

        void extendObservedEnd(long ts, int soc) {
            endTs = ts;
            endSoc = soc;
        }

        void extendEnd(long ts, int soc) {
            endTs = ts;
            endSoc = soc;
            endEstimated = true;
        }

        @Nullable
        ChargeSession build(float ratedKwh, float acTariff, float dcTariff) {
            if (startSoc == null || endSoc == null || startSoc <= 0 || endSoc <= 0) {
                return null;
            }
            boolean spansGap = endEstimated || internalGap;
            boolean hasPower = powerSampleCount >= 2 && !spansGap;
            double kwh;
            if (spansGap) {
                if (ratedKwh <= 0f) {
                    return null;
                }
                kwh = (endSoc - startSoc) / 100.0 * ratedKwh;
                peakKw = peakKw > 0 ? peakKw : 0.0;
            } else if (hasPower) {
                kwh = powerEnergyKwh;
            } else {
                if (ratedKwh <= 0f) {
                    return null;
                }
                kwh = (endSoc - startSoc) / 100.0 * ratedKwh;
                peakKw = peakKw > 0 ? peakKw : 0.0;
            }
            double durationMin = Math.max(0L, endTs - startTs) / 60.0;
            double avgKw = durationMin > 0 ? kwh / (durationMin / 60.0) : 0.0;
            boolean dc = powerSampleCount > 0 && avgKw > 11.0;
            double tariff = dc ? dcTariff : acTariff;
            double costRp = tariff > 0f ? kwh * tariff : 0.0;
            Double impliedCapacityKwh = null;
            int socDelta = endSoc - startSoc;
            if (!spansGap && hasPower && socDelta >= MIN_IMPLIED_SOC_DELTA && socDelta > 0) {
                impliedCapacityKwh = kwh / (socDelta / 100.0);
            }
            return new ChargeSession(startTs, endTs, startSoc, endSoc, kwh, durationMin,
                    avgKw, peakKw, costRp, dc, hasPower, endEstimated, impliedCapacityKwh);
        }

        private static boolean hasPower(BatteryPoint point) {
            return point.chargeKw != null
                    && !point.chargeKw.isNaN()
                    && !point.chargeKw.isInfinite()
                    && point.chargeKw > 0.0;
        }
    }

    @Nullable
    public static Double consumptionKwhPer100Km(@Nullable List<BatteryPoint> points,
                                                 float capacityKwh) {
        if (points == null || points.isEmpty() || capacityKwh <= 0f) {
            return null;
        }
        double energyKwh = 0.0;
        double km = 0.0;
        BatteryPoint previous = null;
        for (BatteryPoint point : points) {
            if (point == null) continue;
            boolean charging = point.charging != null
                    && point.charging == VehicleStatus.CHARGING_ACTIVE;
            if (charging) {
                previous = null;
                continue;
            }
            if (point.soc != null && (point.soc <= 0 || point.soc > 100)) continue;
            if (previous != null
                    && previous.soc != null && point.soc != null
                    && previous.odoKm != null && point.odoKm != null) {
                long gap = point.ts - previous.ts;
                int deltaOdo = point.odoKm - previous.odoKm;
                int deltaSoc = point.soc - previous.soc;
                if (gap >= 0L && gap <= MAX_CONSUMPTION_GAP_SEC) {
                    if (deltaOdo >= 1 && deltaSoc <= 0) {
                        energyKwh += -(deltaSoc) / 100.0 * capacityKwh;
                        km += deltaOdo;
                    } else if (gap <= 360L && deltaOdo == 0 && deltaSoc < 0) {
                        // ~3 min driving samples on an integer odometer: SOC can drop
                        // before the odometer ticks. Count the energy, not any distance.
                        energyKwh += -(deltaSoc) / 100.0 * capacityKwh;
                    }
                }
            }
            previous = point;
        }
        if (km < MIN_CONSUMPTION_KM || energyKwh <= 0.0) {
            return null;
        }
        return energyKwh / km * 100.0;
    }

    @Nullable
    public static Double consumptionKwhPer100Km(@Nullable List<BatteryPoint> points,
                                                 double capacityKwh) {
        return consumptionKwhPer100Km(points, (float) capacityKwh);
    }

    @Nullable
    public static Double estimatedRangeKm(double soc, @Nullable Double consumption,
                                           double capacityKwh) {
        if (soc <= 0.0 || consumption == null || consumption <= 0.0 || capacityKwh <= 0.0) {
            return null;
        }
        return soc / 100.0 * capacityKwh / consumption * 100.0;
    }

    @Nullable
    public static Double healthPercent(@Nullable Collection<Double> impliedEstimates,
                                       double ratedKwh) {
        if (impliedEstimates == null || impliedEstimates.isEmpty() || ratedKwh <= 0.0) {
            return null;
        }
        double sum = 0.0;
        int count = 0;
        for (Double estimate : impliedEstimates) {
            if (estimate == null || !Double.isFinite(estimate) || estimate <= 0.0) continue;
            sum += estimate;
            count++;
        }
        if (count == 0) {
            return null;
        }
        return (sum / count) / ratedKwh * 100.0;
    }

    @Nullable
    public static Double equivalentCycles(double totalKwh, double ratedKwh) {
        if (totalKwh <= 0.0 || ratedKwh <= 0.0) {
            return null;
        }
        return totalKwh / ratedKwh;
    }

    @Nullable
    public static Long lastFullChargeTs(@Nullable List<BatteryPoint> points) {
        if (points == null || points.isEmpty()) {
            return null;
        }
        Long last = null;
        for (BatteryPoint point : points) {
            if (point != null && point.soc != null && point.soc >= 100) {
                last = point.ts;
            }
        }
        return last;
    }

    public static Summary summary(@Nullable List<BatteryPoint> points,
                                  float ratedKwh, float acTariff, float dcTariff) {
        List<ChargeSession> chronological = sessions(points, ratedKwh, acTariff, dcTariff);
        List<ChargeSession> newestFirst = new ArrayList<>(chronological);
        Collections.reverse(newestFirst);
        List<DischargeSession> dischargesNewestFirst = discharges(points, ratedKwh);
        Collections.reverse(dischargesNewestFirst);

        double totalKwh = 0.0;
        List<Double> impliedEstimates = new ArrayList<>();
        for (ChargeSession session : chronological) {
            totalKwh += session.kwh;
            if (session.impliedCapacityKwh != null) {
                impliedEstimates.add(session.impliedCapacityKwh);
            }
        }

        Double consumption = consumptionKwhPer100Km(points, ratedKwh);
        Integer latestSoc = null;
        if (points != null && !points.isEmpty()) {
            BatteryPoint last = points.get(points.size() - 1);
            if (last != null) {
                latestSoc = last.soc;
            }
        }
        Double range = latestSoc != null
                ? estimatedRangeKm(latestSoc.doubleValue(), consumption, ratedKwh)
                : null;
        Double health = healthPercent(impliedEstimates, ratedKwh);
        Double cycles = equivalentCycles(totalKwh, ratedKwh);
        Long lastFull = lastFullChargeTs(points);

        return new Summary(newestFirst, dischargesNewestFirst, consumption, range, health,
                cycles, totalKwh, lastFull);
    }

    public static Summary summary(@Nullable List<BatteryPoint> points,
                                  double ratedKwh, double acTariff, double dcTariff) {
        return summary(points, (float) ratedKwh, (float) acTariff, (float) dcTariff);
    }
}
