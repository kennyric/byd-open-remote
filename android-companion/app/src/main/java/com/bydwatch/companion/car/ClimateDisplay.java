package com.bydwatch.companion.car;

import android.content.Context;

import androidx.annotation.Nullable;

import com.bydwatch.companion.R;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.model.VehicleStatus;
import com.bydwatch.companion.protocol.WatchProtocol;

/**
 * What the car actually uses as its setpoint: a 1..9 gear in manual climate, Celsius in auto.
 * Shared by the grid title and the media metadata so both read the same.
 */
public final class ClimateDisplay {

    private ClimateDisplay() {
    }

    public static String temperature(Context context, @Nullable VehicleStatus status,
                                     ConfigStore configStore) {
        if (ClimateCommand.manualMode(status, configStore)) {
            int gear = status != null
                    && status.targetTempGear != null
                    && status.targetTempGear >= ConfigStore.MIN_TEMP_GEAR
                    && status.targetTempGear <= ConfigStore.MAX_TEMP_GEAR
                    ? status.targetTempGear
                    : Math.max(ConfigStore.MIN_TEMP_GEAR,
                            Math.min(ConfigStore.MAX_TEMP_GEAR, configStore.getDefaultTempGear()));
            return context.getString(R.string.climate_level_fmt, gear);
        }
        if (status != null
                && status.targetTempC >= WatchProtocol.MIN_TEMP_C
                && status.targetTempC <= WatchProtocol.MAX_TEMP_C) {
            return context.getString(R.string.car_climate_temp, status.targetTempC);
        }
        return context.getString(R.string.car_climate_temp_unknown);
    }
}
