package com.bydwatch.companion.ui;

import android.content.Context;
import android.content.Intent;
import android.view.MenuItem;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.BydRepositoryTest;
import com.bydwatch.companion.lab.CarWebActivity;
import com.google.android.material.navigation.NavigationView;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowActivity;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class AdvancedEntryTest {

    @After
    public void tearDown() {
        BydWatchApp.resetForTesting();
    }

    private static Context context() {
        return RuntimeEnvironment.getApplication();
    }

    private static void seedRepository() {
        seedRepository(false);
    }

    private static void seedRepository(boolean showOverdriveMenu) {
        BydRepositoryTest.InMemoryConfigStore store = new BydRepositoryTest.InMemoryConfigStore();
        store.setUsername("test@byd.id");
        store.setPassword("ValidPass123");
        store.setPin("123456");
        store.setRegion("id");
        store.setVin("VIN_TEST");
        store.setShowOverdriveMenu(showOverdriveMenu);
        BydRepositoryTest.FakeBydGateway gateway = new BydRepositoryTest.FakeBydGateway();
        BydRepository repository = new BydRepository(gateway, store);
        BydWatchApp.setTestDependencies(store, gateway, repository);
    }

    @Test
    public void drawerShowsOverdriveAndOpensActivity() {
        seedRepository(true);

        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        NavigationView nav = activity.findViewById(R.id.navView);
        nav.getMenu().performIdentifierAction(R.id.nav_more, 0);
        MenuItem item = nav.getMenu().findItem(R.id.nav_car_web);
        assertNotNull(item);
        assertTrue(item.isVisible());

        nav.getMenu().performIdentifierAction(R.id.nav_car_web, 0);

        ShadowActivity shadow = Shadows.shadowOf(activity);
        Intent next = shadow.getNextStartedActivity();
        assertNotNull(next);
        assertEquals(CarWebActivity.class.getName(), next.getComponent().getClassName());
    }

    @Test
    public void freshInstallHidesOverdriveButShowsAdvanced() {
        seedRepository();

        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        NavigationView nav = activity.findViewById(R.id.navView);

        nav.getMenu().performIdentifierAction(R.id.nav_settings, 0);
        assertTrue(nav.getMenu().findItem(R.id.nav_advanced).isVisible());

        activity.setMoreExpanded(true);
        assertFalse(nav.getMenu().findItem(R.id.nav_car_web).isVisible());
    }

    @Test
    public void enablingOverdriveShowsIt() {
        seedRepository(true);

        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        NavigationView nav = activity.findViewById(R.id.navView);
        nav.getMenu().performIdentifierAction(R.id.nav_more, 0);

        assertTrue(nav.getMenu().findItem(R.id.nav_car_web).isVisible());
    }
}
