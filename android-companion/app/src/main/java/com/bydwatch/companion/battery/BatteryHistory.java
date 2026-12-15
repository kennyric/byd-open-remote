package com.bydwatch.companion.battery;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Downsampling and range summary for the SOC chart. Pure Java, unit tested. */
public final class BatteryHistory {

    public static final int MAX_POINTS = 500;

    private BatteryHistory() {
    }

    /**
     * Caps the series at {@code maxPoints}. Each bucket keeps its last sample, so the newest value
     * of every bucket survives and the chart never drops the latest reading.
     */
    public static List<BatterySample> downsample(List<BatterySample> samples, int maxPoints) {
        if (samples == null || samples.isEmpty() || maxPoints <= 0) {
            return Collections.emptyList();
        }
        if (samples.size() <= maxPoints) {
            return new ArrayList<>(samples);
        }
        int bucket = (int) Math.ceil(samples.size() / (double) maxPoints);
        List<BatterySample> out = new ArrayList<>(maxPoints);
        for (int end = bucket; end <= samples.size(); end += bucket) {
            out.add(samples.get(end - 1));
        }
        BatterySample last = samples.get(samples.size() - 1);
        if (out.isEmpty() || out.get(out.size() - 1).tsSec != last.tsSec) {
            if (out.size() >= maxPoints) out.remove(out.size() - 1);
            out.add(last);
        }
        return out;
    }

    public static Summary summarize(List<BatterySample> samples) {
        Integer current = null;
        Integer min = null;
        Integer max = null;
        Long firstTs = null;
        Long lastTs = null;
        Integer firstSoc = null;
        Integer lastSoc = null;
        if (samples != null) {
            for (BatterySample sample : samples) {
                if (sample == null || sample.soc == null) continue;
                if (min == null || sample.soc < min) min = sample.soc;
                if (max == null || sample.soc > max) max = sample.soc;
                current = sample.soc;
                if (firstTs == null) {
                    firstTs = sample.tsSec;
                    firstSoc = sample.soc;
                }
                lastTs = sample.tsSec;
                lastSoc = sample.soc;
            }
        }
        double changePerDay = 0d;
        if (firstTs != null && lastTs != null && lastTs > firstTs) {
            double days = (lastTs - firstTs) / 86_400d;
            changePerDay = (lastSoc - firstSoc) / days;
        }
        return new Summary(current, min, max, changePerDay);
    }

    /** Range figures; nulls when no sample carried a SOC. */
    public static final class Summary {
        @Nullable
        public final Integer current;
        @Nullable
        public final Integer min;
        @Nullable
        public final Integer max;
        public final double changePerDay;

        Summary(@Nullable Integer current, @Nullable Integer min, @Nullable Integer max,
                double changePerDay) {
            this.current = current;
            this.min = min;
            this.max = max;
            this.changePerDay = changePerDay;
        }
    }
}
