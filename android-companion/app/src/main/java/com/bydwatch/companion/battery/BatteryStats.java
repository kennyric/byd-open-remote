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

    /** Minimum SOC delta for a power-based session to imply a pack capacity. */
    public static final int MIN_IMPLIED_SOC_DELTA = 30;

    /** Minimum distance before a consumption figure is considered meaningful. */
    public static final double MIN_CONSUMPTION_KM = 5.0;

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
        @Nullable
        public final Double impliedCapacityKwh;

        ChargeSession(long startTs, long endTs, int startSoc, int endSoc, double kwh,
                      double durationMin, double avgKw, double peakKw, double costRp,
                      boolean dc, boolean hasPower, @Nullable Double impliedCapacityKwh) {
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
            this.impliedCapacityKwh = impliedCapacityKwh;
        }
    }

    /** Aggregate figures for the battery screen. */
    public static final class Summary {
        public final List<ChargeSession> sessions;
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

        Summary(List<ChargeSession> sessions, @Nullable Double consumption,
                @Nullable Double rangeKm, @Nullable Double healthPercent,
                @Nullable Double cycles, double totalKwh,
                @Nullable Long lastFullChargeTs) {
            this.sessions = Collections.unmodifiableList(new ArrayList<>(sessions));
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
            boolean active = point.charging != null
                    && point.charging == VehicleStatus.CHARGING_ACTIVE;
            if (!active) {
                if (current != null) {
                    addSession(out, current, ratedKwh, acTariff, dcTariff);
                    current = null;
                }
                continue;
            }
            if (current != null && point.ts - current.lastTs > MAX_CHARGING_GAP_SEC) {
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
        return out;
    }

    public static List<ChargeSession> sessions(@Nullable List<BatteryPoint> points,
                                               double ratedKwh, double acTariff, double dcTariff) {
        return sessions(points, (float) ratedKwh, (float) acTariff, (float) dcTariff);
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
        int powerSampleCount;
        double peakKw;
        double powerEnergyKwh;
        BatteryPoint lastPowerPoint;

        SessionBuilder(BatteryPoint first) {
            this.startTs = first.ts;
            this.lastTs = first.ts;
            this.endTs = first.ts;
            this.startSoc = first.soc;
            this.endSoc = first.soc;
            if (hasPower(first)) {
                powerSampleCount = 1;
                peakKw = first.chargeKw;
                lastPowerPoint = first;
            }
        }

        void add(BatteryPoint point) {
            lastTs = point.ts;
            endTs = point.ts;
            endSoc = point.soc;
            if (hasPower(point)) {
                if (powerSampleCount == 0) {
                    peakKw = point.chargeKw;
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

        @Nullable
        ChargeSession build(float ratedKwh, float acTariff, float dcTariff) {
            if (startSoc == null || endSoc == null || startSoc <= 0 || endSoc <= 0) {
                return null;
            }
            boolean hasPower = powerSampleCount >= 2;
            double kwh;
            if (hasPower) {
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
            boolean dc = peakKw > 11.0;
            double tariff = dc ? dcTariff : acTariff;
            double costRp = tariff > 0f ? kwh * tariff : 0.0;
            Double impliedCapacityKwh = null;
            int socDelta = endSoc - startSoc;
            if (hasPower && socDelta >= MIN_IMPLIED_SOC_DELTA && socDelta > 0) {
                impliedCapacityKwh = kwh / (socDelta / 100.0);
            }
            return new ChargeSession(startTs, endTs, startSoc, endSoc, kwh, durationMin,
                    avgKw, peakKw, costRp, dc, hasPower, impliedCapacityKwh);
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
            if (charging) continue;
            if (point.soc != null && (point.soc <= 0 || point.soc > 100)) continue;
            if (previous != null
                    && previous.soc != null && point.soc != null
                    && previous.odoKm != null && point.odoKm != null) {
                int deltaOdo = point.odoKm - previous.odoKm;
                if (deltaOdo >= 1) {
                    int deltaSoc = point.soc - previous.soc;
                    energyKwh += -(deltaSoc) / 100.0 * capacityKwh;
                    km += deltaOdo;
                }
            }
            previous = point;
        }
        if (km < MIN_CONSUMPTION_KM) {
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

        return new Summary(newestFirst, consumption, range, health, cycles, totalKwh, lastFull);
    }

    public static Summary summary(@Nullable List<BatteryPoint> points,
                                  double ratedKwh, double acTariff, double dcTariff) {
        return summary(points, (float) ratedKwh, (float) acTariff, (float) dcTariff);
    }
}
