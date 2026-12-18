package com.bydwatch.companion.ui;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.view.View;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.ble.BleCredentialStore;
import com.bydwatch.companion.data.BleLockTransport;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.BydRepositoryTest;
import com.bydwatch.companion.model.VehicleStatus;
import com.google.android.material.navigation.NavigationView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowToast;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MainActivityBleTest {

    private BydRepositoryTest.InMemoryConfigStore configStore;
    private BydRepositoryTest.FakeBydGateway gateway;
    private FakeBleTransport bleTransport;
    private BydRepository repository;
    private ActivityController<MainActivity> controller;
    private MainActivity activity;

    @Before
    public void setUp() {
        configStore = new BydRepositoryTest.InMemoryConfigStore();
        configStore.setUsername("testuser@byd.id");
        configStore.setPassword("ValidPass123");
        configStore.setPin("123456");
        configStore.setVin("LC0TESTVIN1234567");
        configStore.setRegion("id");
        configStore.setDefaultTempC(17);
        gateway = new BydRepositoryTest.FakeBydGateway();
        bleTransport = new FakeBleTransport();
    }

    @After
    public void tearDown() {
        BiometricLockHelper.resetTestHooks();
        com.bydwatch.companion.update.AppUpdateChecker.setSignatureCheckForTesting(null);
        if (controller != null) {
            try {
                controller.destroy();
            } catch (Exception ignored) {
            }
            controller = null;
        }
        if (repository != null) {
            repository.shutdown();
            repository = null;
        }
        BydWatchApp.resetForTesting();
    }

    private void launch(BleLockTransport.SessionState initialState) {
        bleTransport.state = initialState;
        repository = new BydRepository(gateway, configStore, bleTransport);
        BydWatchApp.setTestDependencies(configStore, gateway, repository);
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        awaitAsyncWork();
    }

    private void awaitAsyncWork() {
        try {
            repository.getExecutor().submit(() -> {
            }).get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new RuntimeException("Async work timed out or failed", e);
        }
        ShadowLooper.idleMainLooper();
    }

    private void openPreferences() {
        NavigationView nav = activity.findViewById(R.id.navView);
        nav.getMenu().performIdentifierAction(R.id.nav_preferences, 0);
        ShadowLooper.idleMainLooper();
    }

    private View indicator() {
        return activity.findViewById(R.id.bleIndicatorContainer);
    }

    private ImageView indicatorGlyph() {
        return activity.findViewById(R.id.ivHeaderBleIndicator);
    }

    private ProgressBar indicatorSpinner() {
        return activity.findViewById(R.id.pbHeaderBleIndicator);
    }

    private BleCredentialStore injectPairedStore() throws Exception {
        Context context = activity.getApplicationContext();
        SharedPreferences prefs = context.getSharedPreferences(
                "main_activity_ble_test", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        BleCredentialStore store = new BleCredentialStore(prefs);
        store.setBleDk("00112233445566778899AABBCCDDEEFF");
        store.setBleMacAddress("AA:BB:CC:DD:EE:FF");
        store.setBlePassword("pwd");
        Field field = MainActivity.class.getDeclaredField("bleCredentialStore");
        field.setAccessible(true);
        field.set(activity, store);
        controller.pause().resume();
        ShadowLooper.idleMainLooper();
        return store;
    }

    @Test
    public void bleIndicatorHelperMapsSessionStates() {
        assertEquals(R.drawable.ic_bluetooth,
                MainActivity.bleIndicatorIconRes(BleLockTransport.SessionState.CONNECTED));
        assertEquals(R.color.accent_emerald,
                MainActivity.bleIndicatorTintRes(BleLockTransport.SessionState.CONNECTED));
        assertEquals(R.string.ble_indicator_connected,
                MainActivity.bleIndicatorDescriptionRes(BleLockTransport.SessionState.CONNECTED));

        assertEquals(R.drawable.ic_bluetooth,
                MainActivity.bleIndicatorIconRes(BleLockTransport.SessionState.AUTHENTICATING));
        assertEquals(R.color.accent_emerald,
                MainActivity.bleIndicatorTintRes(BleLockTransport.SessionState.AUTHENTICATING));
        assertEquals(R.string.ble_indicator_not_connected,
                MainActivity.bleIndicatorDescriptionRes(
                        BleLockTransport.SessionState.AUTHENTICATING));

        assertEquals(R.drawable.ic_bluetooth,
                MainActivity.bleIndicatorIconRes(BleLockTransport.SessionState.NOT_CONNECTED));
        assertEquals(R.color.text_muted,
                MainActivity.bleIndicatorTintRes(BleLockTransport.SessionState.NOT_CONNECTED));
        assertEquals(R.string.ble_indicator_not_connected,
                MainActivity.bleIndicatorDescriptionRes(
                        BleLockTransport.SessionState.NOT_CONNECTED));

        assertEquals(R.drawable.ic_bluetooth_outline,
                MainActivity.bleIndicatorIconRes(BleLockTransport.SessionState.NOT_PAIRED));
        assertEquals(R.color.text_muted,
                MainActivity.bleIndicatorTintRes(BleLockTransport.SessionState.NOT_PAIRED));
        assertEquals(R.string.ble_indicator_not_set_up,
                MainActivity.bleIndicatorDescriptionRes(BleLockTransport.SessionState.NOT_PAIRED));
    }

    @Test
    public void bleAnimationAndResultToastDecisionsFollowStateAndPendingFlag() {
        assertTrue(MainActivity.bleIndicatorShouldSpin(
                BleLockTransport.SessionState.AUTHENTICATING));
        for (BleLockTransport.SessionState state : Arrays.asList(
                BleLockTransport.SessionState.NOT_PAIRED,
                BleLockTransport.SessionState.NOT_CONNECTED,
                BleLockTransport.SessionState.CONNECTED)) {
            assertFalse(MainActivity.bleIndicatorShouldSpin(state));
        }

        assertEquals(R.string.ble_indicator_connected,
                MainActivity.bleResultToastRes(
                        BleLockTransport.SessionState.CONNECTED, true));
        assertEquals(R.string.ble_indicator_not_connected,
                MainActivity.bleResultToastRes(
                        BleLockTransport.SessionState.NOT_CONNECTED, true));
        assertEquals(0, MainActivity.bleResultToastRes(
                BleLockTransport.SessionState.AUTHENTICATING, true));
        assertEquals(0, MainActivity.bleResultToastRes(
                BleLockTransport.SessionState.NOT_PAIRED, true));
        assertEquals(0, MainActivity.bleResultToastRes(
                BleLockTransport.SessionState.CONNECTED, false));
        assertEquals(0, MainActivity.bleResultToastRes(
                BleLockTransport.SessionState.NOT_CONNECTED, false));
    }

    @Test
    public void authenticatingStateShowsSpinnerWheelAndHidesGlyph() {
        launch(BleLockTransport.SessionState.NOT_PAIRED);
        ImageView glyph = indicatorGlyph();
        ProgressBar spinner = indicatorSpinner();

        assertEquals(View.VISIBLE, glyph.getVisibility());
        assertEquals(View.GONE, spinner.getVisibility());

        bleTransport.emit(BleLockTransport.SessionState.AUTHENTICATING);
        ShadowLooper.idleMainLooper();
        assertEquals(View.GONE, glyph.getVisibility());
        assertEquals(View.VISIBLE, spinner.getVisibility());
        assertEquals(ContextCompat.getColor(activity, R.color.accent_emerald),
                glyph.getImageTintList().getDefaultColor());
        assertEquals(0f, glyph.getRotation(), 0.0001f);
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS);
        assertEquals("glyph must not use a rotation animation", 0f,
                glyph.getRotation(), 0.0001f);

        bleTransport.emit(BleLockTransport.SessionState.CONNECTED);
        ShadowLooper.idleMainLooper();
        assertEquals(View.VISIBLE, glyph.getVisibility());
        assertEquals(View.GONE, spinner.getVisibility());

        bleTransport.emit(BleLockTransport.SessionState.AUTHENTICATING);
        ShadowLooper.idleMainLooper();
        assertEquals(View.GONE, glyph.getVisibility());
        assertEquals(View.VISIBLE, spinner.getVisibility());

        bleTransport.emit(BleLockTransport.SessionState.NOT_CONNECTED);
        ShadowLooper.idleMainLooper();
        assertEquals(View.VISIBLE, glyph.getVisibility());
        assertEquals(View.GONE, spinner.getVisibility());
        assertEquals(ContextCompat.getColor(activity, R.color.text_muted),
                glyph.getImageTintList().getDefaultColor());
    }

    @Test
    public void pairedIndicatorClickWhenBluetoothUnavailableShowsToastAndDoesNotStart() {
        launch(BleLockTransport.SessionState.NOT_CONNECTED);
        bleTransport.canUse = false;
        int requestsBeforeClick = bleTransport.authRequests;

        indicator().performClick();
        ShadowLooper.idleMainLooper();

        assertEquals(requestsBeforeClick, bleTransport.authRequests);
        assertEquals(activity.getString(R.string.ble_indicator_unavailable),
                ShadowToast.getTextOfLatestToast());
    }

    @Test
    public void pairedIndicatorClickToastsConnectedResultAndClearsPending() {
        launch(BleLockTransport.SessionState.NOT_CONNECTED);
        ShadowLooper.idleMainLooper();
        assertNull(ShadowToast.getTextOfLatestToast());
        int requestsBeforeClick = bleTransport.authRequests;

        indicator().performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(requestsBeforeClick + 1, bleTransport.authRequests);
        assertNull(ShadowToast.getTextOfLatestToast());

        bleTransport.emit(BleLockTransport.SessionState.CONNECTED);
        ShadowLooper.idleMainLooper();
        assertEquals(activity.getString(R.string.ble_indicator_connected),
                ShadowToast.getTextOfLatestToast());

        bleTransport.emit(BleLockTransport.SessionState.NOT_CONNECTED);
        ShadowLooper.idleMainLooper();
        assertEquals(activity.getString(R.string.ble_indicator_connected),
                ShadowToast.getTextOfLatestToast());
    }

    @Test
    public void pairedIndicatorClickToastsNotConnectedWhenAttemptFails() {
        launch(BleLockTransport.SessionState.NOT_CONNECTED);
        ShadowLooper.idleMainLooper();

        indicator().performClick();
        ShadowLooper.idleMainLooper();
        assertNull(ShadowToast.getTextOfLatestToast());

        bleTransport.emit(BleLockTransport.SessionState.NOT_CONNECTED);
        ShadowLooper.idleMainLooper();
        assertEquals(activity.getString(R.string.ble_indicator_not_connected),
                ShadowToast.getTextOfLatestToast());

        bleTransport.emit(BleLockTransport.SessionState.CONNECTED);
        ShadowLooper.idleMainLooper();
        assertEquals(activity.getString(R.string.ble_indicator_not_connected),
                ShadowToast.getTextOfLatestToast());
    }

    @Test
    public void backgroundAuthenticationDoesNotToastResult() {
        launch(BleLockTransport.SessionState.NOT_CONNECTED);
        ShadowLooper.idleMainLooper();
        assertNull(ShadowToast.getTextOfLatestToast());

        bleTransport.emit(BleLockTransport.SessionState.CONNECTED);
        ShadowLooper.idleMainLooper();
        assertNull(ShadowToast.getTextOfLatestToast());
    }

    @Test
    public void backgroundAuthenticationFailureStopsSpinnerWithoutToast() {
        launch(BleLockTransport.SessionState.NOT_CONNECTED);
        ShadowLooper.idleMainLooper();
        assertEquals(View.VISIBLE, indicatorSpinner().getVisibility());
        assertEquals(View.GONE, indicatorGlyph().getVisibility());
        assertNull(ShadowToast.getTextOfLatestToast());

        bleTransport.emit(BleLockTransport.SessionState.NOT_CONNECTED);
        ShadowLooper.idleMainLooper();
        assertEquals(View.GONE, indicatorSpinner().getVisibility());
        assertEquals(View.VISIBLE, indicatorGlyph().getVisibility());
        assertEquals(ContextCompat.getColor(activity, R.color.text_muted),
                indicatorGlyph().getImageTintList().getDefaultColor());
        assertNull(ShadowToast.getTextOfLatestToast());
    }

    @Test
    public void pendingTapResultDoesNotLeakOntoLaterBackgroundAttempt() {
        launch(BleLockTransport.SessionState.NOT_CONNECTED);
        ShadowLooper.idleMainLooper();
        indicator().performClick();
        ShadowLooper.idleMainLooper();
        assertNull(ShadowToast.getTextOfLatestToast());

        bleTransport.state = BleLockTransport.SessionState.NOT_CONNECTED;
        repository.requestBleAuthentication();
        ShadowLooper.idleMainLooper();
        bleTransport.emit(BleLockTransport.SessionState.CONNECTED);
        ShadowLooper.idleMainLooper();
        assertNull("later background attempt must not toast a stale tap",
                ShadowToast.getTextOfLatestToast());
    }

    @Test
    public void onStopClearsPendingResultToast() {
        launch(BleLockTransport.SessionState.NOT_CONNECTED);
        indicator().performClick();
        ShadowLooper.idleMainLooper();

        controller.pause().stop();
        ShadowLooper.idleMainLooper();
        controller.start().resume();
        ShadowLooper.idleMainLooper();

        bleTransport.emit(BleLockTransport.SessionState.CONNECTED);
        ShadowLooper.idleMainLooper();
        assertNull(ShadowToast.getTextOfLatestToast());
    }

    @Test
    public void indicatorIsVisibleAndReflectsObserverUpdates() throws Exception {
        launch(BleLockTransport.SessionState.NOT_PAIRED);
        View container = indicator();
        ImageView glyph = indicatorGlyph();
        assertNotNull(container);
        assertNotNull(glyph);
        assertEquals(View.VISIBLE, container.getVisibility());
        assertEquals(View.VISIBLE, glyph.getVisibility());
        assertEquals(View.GONE, indicatorSpinner().getVisibility());
        assertEquals("Bluetooth key not set up",
                container.getContentDescription().toString());

        bleTransport.emit(BleLockTransport.SessionState.AUTHENTICATING);
        ShadowLooper.idleMainLooper();
        assertEquals("Bluetooth not connected",
                container.getContentDescription().toString());
        assertEquals(View.GONE, glyph.getVisibility());
        assertEquals(View.VISIBLE, indicatorSpinner().getVisibility());

        bleTransport.emit(BleLockTransport.SessionState.CONNECTED);
        ShadowLooper.idleMainLooper();
        assertEquals("Bluetooth connected", container.getContentDescription().toString());
        assertEquals(View.VISIBLE, glyph.getVisibility());
        assertEquals(View.GONE, indicatorSpinner().getVisibility());
        assertEquals(ContextCompat.getColor(activity, R.color.accent_emerald),
                glyph.getImageTintList().getDefaultColor());

        bleTransport.emit(BleLockTransport.SessionState.NOT_CONNECTED);
        ShadowLooper.idleMainLooper();
        assertEquals("Bluetooth not connected",
                container.getContentDescription().toString());
        assertEquals(ContextCompat.getColor(activity, R.color.text_muted),
                glyph.getImageTintList().getDefaultColor());
    }

    @Test
    public void unpairedIndicatorClickOpensPreferencesAndExpandsBluetoothSection() {
        launch(BleLockTransport.SessionState.NOT_PAIRED);

        indicator().performClick();
        ShadowLooper.idleMainLooper();

        assertEquals(View.VISIBLE, activity.findViewById(R.id.cardPreferences).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.cardControls).getVisibility());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.prefCatBleBody).getVisibility());
        assertEquals("Not paired",
                ((TextView) activity.findViewById(R.id.tvPrefCatBleSummary)).getText().toString());
        assertEquals(View.GONE,
                activity.findViewById(R.id.tvPrefBlePairingStatus).getVisibility());
        TextView action = activity.findViewById(R.id.btnPrefBleAction);
        assertEquals("Pair Bluetooth key", action.getText().toString());
        assertEquals(1, action.getMaxLines());
        assertNull("must not launch AdvancedActivity", Shadows.shadowOf(activity).getNextStartedActivity());
    }

    @Test
    public void pairedIndicatorClickTriggersAuthWithoutOpeningPreferences() {
        launch(BleLockTransport.SessionState.NOT_CONNECTED);
        int requestsBeforeClick = bleTransport.authRequests;

        indicator().performClick();
        ShadowLooper.idleMainLooper();

        assertEquals(requestsBeforeClick + 1, bleTransport.authRequests);
        assertEquals(View.GONE, activity.findViewById(R.id.cardPreferences).getVisibility());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.cardControls).getVisibility());
        assertEquals("Bluetooth not connected",
                indicator().getContentDescription().toString());
        assertEquals(View.VISIBLE, indicatorSpinner().getVisibility());
        assertEquals(View.GONE, indicatorGlyph().getVisibility());
        assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
    }

    @Test
    public void preferencesBluetoothSectionExpandsAndCollapses() {
        launch(BleLockTransport.SessionState.NOT_PAIRED);
        openPreferences();

        View header = activity.findViewById(R.id.prefCatBleHeader);
        View body = activity.findViewById(R.id.prefCatBleBody);
        TextView chevron = activity.findViewById(R.id.tvPrefCatBleChev);
        assertNotNull(header);
        assertNotNull(body);
        assertEquals(View.GONE, body.getVisibility());

        header.performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(View.VISIBLE, body.getVisibility());
        assertEquals("▴", chevron.getText().toString());

        header.performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(View.GONE, body.getVisibility());
        assertEquals("▾", chevron.getText().toString());
    }

    @Test
    public void pairButtonRequestsBluetoothPermissionsWhenMissing() {
        launch(BleLockTransport.SessionState.NOT_PAIRED);
        openPreferences();
        activity.findViewById(R.id.prefCatBleHeader).performClick();
        ShadowLooper.idleMainLooper();

        activity.findViewById(R.id.btnPrefBleAction).performClick();
        ShadowLooper.idleMainLooper();

        ShadowActivity shadow = Shadows.shadowOf(activity);
        ShadowActivity.PermissionsRequest request = shadow.getLastRequestedPermission();
        assertNotNull(request);
        assertTrue(Arrays.asList(request.requestedPermissions)
                .contains(Manifest.permission.BLUETOOTH_SCAN));
        assertTrue(Arrays.asList(request.requestedPermissions)
                .contains(Manifest.permission.BLUETOOTH_CONNECT));

        activity.onRequestPermissionsResult(
                MainActivity.REQUEST_BLE_PERMISSIONS,
                new String[]{Manifest.permission.BLUETOOTH_SCAN,
                        Manifest.permission.BLUETOOTH_CONNECT},
                new int[]{PackageManager.PERMISSION_DENIED,
                        PackageManager.PERMISSION_DENIED});
        ShadowLooper.idleMainLooper();
        assertEquals(activity.getString(R.string.advanced_ble_permission_required),
                ShadowToast.getTextOfLatestToast());
        assertNull("denied permissions must not open the pairing dialog",
                ShadowDialog.getLatestDialog());
    }

    @Test
    public void pairedPreferencesCardShowsPairedAndUnpairClearsCredentials() throws Exception {
        launch(BleLockTransport.SessionState.NOT_CONNECTED);
        BleCredentialStore store = injectPairedStore();
        openPreferences();
        activity.findViewById(R.id.prefCatBleHeader).performClick();
        ShadowLooper.idleMainLooper();

        assertEquals("Paired",
                ((TextView) activity.findViewById(R.id.tvPrefCatBleSummary)).getText().toString());
        assertEquals(View.GONE,
                activity.findViewById(R.id.tvPrefBlePairingStatus).getVisibility());
        TextView action = activity.findViewById(R.id.btnPrefBleAction);
        assertEquals(View.VISIBLE, action.getVisibility());
        assertEquals("Unpair", action.getText().toString());

        action.performClick();
        ShadowLooper.idleMainLooper();

        assertFalse(store.isPaired());
        assertEquals(1, bleTransport.disconnectCalls);
        assertEquals("Not paired",
                ((TextView) activity.findViewById(R.id.tvPrefCatBleSummary)).getText().toString());
        assertEquals(View.GONE,
                activity.findViewById(R.id.tvPrefBlePairingStatus).getVisibility());
        assertEquals("Pair Bluetooth key", action.getText().toString());
        assertEquals(activity.getString(R.string.advanced_ble_unpaired_done),
                ShadowToast.getTextOfLatestToast());
        assertEquals("Bluetooth key not set up",
                indicator().getContentDescription().toString());
    }

    private static final class FakeBleTransport implements BleLockTransport {
        SessionState state = SessionState.NOT_PAIRED;
        boolean canUse = true;
        int authRequests;
        int attemptId;
        int disconnectCalls;
        final List<SessionStateListener> listeners = new ArrayList<>();

        @Override
        public boolean isPaired() {
            return state != SessionState.NOT_PAIRED;
        }

        @Override
        public boolean canUseBluetooth() {
            return canUse;
        }

        @Override
        public boolean isAuthenticated() {
            return state == SessionState.CONNECTED;
        }

        @Override
        public SessionState getSessionState() {
            return state;
        }

        @Override
        public void addSessionStateListener(SessionStateListener listener) {
            if (listener != null && !listeners.contains(listener)) listeners.add(listener);
        }

        @Override
        public void removeSessionStateListener(SessionStateListener listener) {
            listeners.remove(listener);
        }

        void emit(SessionState next) {
            state = next;
            for (SessionStateListener listener : new ArrayList<>(listeners)) {
                listener.onSessionStateChanged(next);
            }
        }

        @Override
        public int getAuthenticationAttemptId() {
            return attemptId;
        }

        @Override
        public void requestAuthentication() {
            authRequests++;
            if (state == SessionState.NOT_CONNECTED) {
                attemptId++;
                emit(SessionState.AUTHENTICATING);
            }
        }

        @Override
        public boolean execute(boolean targetLocked) {
            return false;
        }

        @Override
        public void disconnect() {
            disconnectCalls++;
            attemptId = 0;
            state = SessionState.NOT_PAIRED;
            for (SessionStateListener listener : new ArrayList<>(listeners)) {
                listener.onSessionStateChanged(state);
            }
        }
    }
}
