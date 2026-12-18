package com.bydwatch.companion.ble;

import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.data.SecureConfigStore;
import com.bydwatch.companion.model.RegionOption;

import java.util.Locale;

/**
 * Bridges the companion app's {@link RegionOption} codes (id/au/kr/eu/...) to the
 * BYD Watch config's uppercase ISO country codes. The default comes from the app's
 * existing default region, never a hardcoded KR.
 */
public final class BleRegionConfig {
    public static final String DEFAULT_ISO_COUNTRY =
            RegionOption.findByCode(SecureConfigStore.DEFAULT_REGION).code.toUpperCase(Locale.US);

    private BleRegionConfig() {
    }

    public static String isoCountryCode(String regionCode) {
        if (regionCode == null || regionCode.trim().isEmpty()) {
            return DEFAULT_ISO_COUNTRY;
        }
        String code = RegionOption.extractCodeFromText(regionCode);
        if (code == null || code.trim().isEmpty()) {
            return DEFAULT_ISO_COUNTRY;
        }
        return code.trim().toUpperCase(Locale.US);
    }

    public static BydConfig fromRegionCode(String regionCode) {
        return BydConfig.fromRegion(isoCountryCode(regionCode));
    }

    public static BydConfig fromConfigStore(ConfigStore configStore) {
        String region = configStore != null ? configStore.getRegion() : null;
        return fromRegionCode(region);
    }
}
