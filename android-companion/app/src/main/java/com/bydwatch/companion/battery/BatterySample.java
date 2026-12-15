package com.bydwatch.companion.battery;

import androidx.annotation.Nullable;

/** One battery sample from the loc_ping history. SOC fields may be missing. */
public final class BatterySample {

    public final long tsSec;
    @Nullable
    public final Integer soc;
    @Nullable
    public final Integer socFirst;
    @Nullable
    public final Integer odoKm;
    public final int charging;
    public final String source;

    public BatterySample(long tsSec, @Nullable Integer soc, @Nullable Integer socFirst,
                         @Nullable Integer odoKm, int charging, @Nullable String source) {
        this.tsSec = tsSec;
        this.soc = soc;
        this.socFirst = socFirst;
        this.odoKm = odoKm;
        this.charging = charging;
        this.source = source != null ? source : "";
    }
}
