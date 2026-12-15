package com.bydwatch.companion.battery;

import androidx.annotation.Nullable;

/** One battery reading from the battery_sample history. Unknown fields stay null. */
public final class BatteryPoint {

    public final long ts;
    @Nullable
    public final Integer soc;
    @Nullable
    public final Integer charging;
    @Nullable
    public final Double chargeKw;
    @Nullable
    public final Integer remainingMin;
    @Nullable
    public final Integer odoKm;
    @Nullable
    public final Integer rangeKm;

    public BatteryPoint(long ts, @Nullable Integer soc, @Nullable Integer charging,
                        @Nullable Double chargeKw, @Nullable Integer remainingMin,
                        @Nullable Integer odoKm, @Nullable Integer rangeKm) {
        this.ts = ts;
        this.soc = soc;
        this.charging = charging;
        this.chargeKw = chargeKw;
        this.remainingMin = remainingMin;
        this.odoKm = odoKm;
        this.rangeKm = rangeKm;
    }
}
