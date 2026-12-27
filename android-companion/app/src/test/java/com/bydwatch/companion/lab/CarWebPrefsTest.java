package com.bydwatch.companion.lab;

import android.content.Context;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.data.BydRepositoryTest;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class CarWebPrefsTest {

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        BydWatchApp.setTestDependencies(new BydRepositoryTest.InMemoryConfigStore(), null, null);
        CarWebPrefs.reset(context);
    }

    @After
    public void tearDown() {
        CarWebPrefs.reset(context);
        BydWatchApp.resetForTesting();
    }

    @Test
    public void presentationDefaultsAreHiddenOverdriveAndHiddenUrlBar() {
        assertFalse(CarWebPrefs.showOverdrive(context));
        assertTrue(CarWebPrefs.hideUrlBar(context));
    }

    @Test
    public void presentationSettersPersist() {
        CarWebPrefs.setShowOverdrive(context, true);
        CarWebPrefs.setHideUrlBar(context, false);

        assertTrue(CarWebPrefs.showOverdrive(context));
        assertFalse(CarWebPrefs.hideUrlBar(context));
    }

    @Test
    public void controlsVisibilityDefaultsToHidden() {
        assertEquals(CarWebPrefs.CONTROLS_HIDDEN,
                CarWebPrefs.overdriveControlsVisibility(context));
        assertFalse(CarWebPrefs.overdriveControlsEnabled(context));
    }

    @Test
    public void controlsVisibilityPersistsEveryChoice() {
        for (String mode : new String[]{CarWebPrefs.CONTROLS_ALWAYS,
                CarWebPrefs.CONTROLS_CONNECTED, CarWebPrefs.CONTROLS_HIDDEN}) {
            CarWebPrefs.setOverdriveControlsVisibility(context, mode);
            assertEquals(mode, CarWebPrefs.overdriveControlsVisibility(context));
        }
        assertFalse(CarWebPrefs.overdriveControlsEnabled(context));
        CarWebPrefs.setOverdriveControlsVisibility(context, CarWebPrefs.CONTROLS_ALWAYS);
        assertTrue(CarWebPrefs.overdriveControlsEnabled(context));
    }

    @Test
    public void oldOnOffToggleIsReadAsOnlyWhenConnected() {
        context.getSharedPreferences("car_web", Context.MODE_PRIVATE)
                .edit().putBoolean("overdrive_shortcuts_enabled", true).commit();
        assertEquals(CarWebPrefs.CONTROLS_CONNECTED,
                CarWebPrefs.overdriveControlsVisibility(context));

        context.getSharedPreferences("car_web", Context.MODE_PRIVATE)
                .edit().putBoolean("overdrive_shortcuts_enabled", false).commit();
        assertEquals(CarWebPrefs.CONTROLS_HIDDEN,
                CarWebPrefs.overdriveControlsVisibility(context));
    }

    @Test
    public void defaultLiveViewDefaultsToGridAndPersistsFull() {
        assertEquals(CarWebPrefs.LIVE_VIEW_GRID, CarWebPrefs.defaultLiveView(context));

        CarWebPrefs.setDefaultLiveView(context, CarWebPrefs.LIVE_VIEW_FULL);
        assertEquals(CarWebPrefs.LIVE_VIEW_FULL, CarWebPrefs.defaultLiveView(context));

        CarWebPrefs.setDefaultLiveView(context, "unknown");
        assertEquals(CarWebPrefs.LIVE_VIEW_GRID, CarWebPrefs.defaultLiveView(context));

        CarWebPrefs.setDefaultLiveView(context, CarWebPrefs.LIVE_VIEW_FULL);
        CarWebPrefs.reset(context);
        assertEquals(CarWebPrefs.LIVE_VIEW_GRID, CarWebPrefs.defaultLiveView(context));
    }
}
