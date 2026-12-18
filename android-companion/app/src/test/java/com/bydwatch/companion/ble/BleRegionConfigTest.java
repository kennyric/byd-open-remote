package com.bydwatch.companion.ble;

import static org.junit.Assert.assertEquals;

import com.bydwatch.companion.data.BydRepositoryTest;
import com.bydwatch.companion.model.RegionOption;

import org.junit.Test;

import java.util.Locale;

public class BleRegionConfigTest {

    @Test
    public void mapsEveryRegionOptionToItsUppercaseIsoCode() {
        for (RegionOption option : RegionOption.ALL_REGIONS) {
            assertEquals(option.code.toUpperCase(Locale.US),
                    BleRegionConfig.isoCountryCode(option.code));
        }
    }

    @Test
    public void indonesiaRegionUsesTheIndonesiaWatchEndpoint() {
        BydConfig config = BleRegionConfig.fromRegionCode("id");

        assertEquals("ID", config.getCountryCode());
        assertEquals("https://dilinkappoversea-id.byd.auto", config.getBaseUrl());
        assertEquals("Asia/Jakarta", config.getTimeZone());
    }

    @Test
    public void missingRegionFallsBackToTheAppDefaultNotKorea() {
        BydConfig config = BleRegionConfig.fromRegionCode(null);

        assertEquals("ID", config.getCountryCode());
        assertEquals("https://dilinkappoversea-id.byd.auto", config.getBaseUrl());
    }

    @Test
    public void configStoreRegionIsUsedForTheWatchConfig() {
        BydRepositoryTest.InMemoryConfigStore store =
                new BydRepositoryTest.InMemoryConfigStore();
        store.setRegion("au");

        BydConfig config = BleRegionConfig.fromConfigStore(store);

        assertEquals("AU", config.getCountryCode());
        assertEquals("https://dilinkappoversea-au.byd.auto", config.getBaseUrl());
    }
}
