package com.bydwatch.companion.ui;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import com.bydwatch.companion.data.SecureConfigStore;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class MenuVisibilityTest {

    private SecureConfigStore store;

    @Before
    public void setUp() {
        Context context = RuntimeEnvironment.getApplication();
        SharedPreferences prefs = context.getSharedPreferences(
                "menu_visibility_test", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        store = new SecureConfigStore(prefs);
    }

    @Test
    public void bothMenuPrefsDefaultToOff() {
        assertFalse(store.isShowWatchBridgeMenu());
        assertFalse(store.isShowOverdriveMenu());
    }

    @Test
    public void watchBridgeVisibilityFollowsThePref() {
        assertFalse(MainActivity.showWatchBridgeMenuItem(store));

        store.setShowWatchBridgeMenu(true);

        assertTrue(MainActivity.showWatchBridgeMenuItem(store));
    }

    @Test
    public void overdriveVisibilityFollowsTheSinglePref() {
        assertFalse(MainActivity.showOverdriveMenuItem(store));

        store.setShowOverdriveMenu(true);

        assertTrue(MainActivity.showOverdriveMenuItem(store));

        store.setShowOverdriveMenu(false);

        assertFalse(MainActivity.showOverdriveMenuItem(store));
    }

    @Test
    public void chargingRowTargetsChargingActivity() {
        Intent intent = ChargingActivity.intent(RuntimeEnvironment.getApplication());

        assertNotNull(intent.getComponent());
        assertEquals(ChargingActivity.class.getName(),
                intent.getComponent().getClassName());
    }
}
