package com.bydwatch.companion.lab;

import android.content.Context;
import android.content.Intent;

import androidx.appcompat.app.AlertDialog;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.data.BydRepositoryTest;
import com.google.android.material.switchmaterial.SwitchMaterial;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class AdvancedActivityTest {

    private static final String VIN_A = "TESTVIN000000000A";

    private Context context;
    private BydRepositoryTest.InMemoryConfigStore configStore;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        CarWebPrefs.reset(context);
        configStore = new BydRepositoryTest.InMemoryConfigStore();
        configStore.setVin(VIN_A);
        BydWatchApp.setTestDependencies(configStore, null, null);
    }

    @After
    public void tearDown() {
        OverdriveClient.setTransportForTesting(null);
        OverdriveWork.setExecutorForTesting(null);
        CarWebPrefs.reset(context);
        BydWatchApp.resetForTesting();
    }

    private AdvancedActivity open() {
        return Robolectric.buildActivity(
                AdvancedActivity.class, AdvancedActivity.intent(context, VIN_A))
                .setup().get();
    }

    private static void confirmLatestDialog() {
        ShadowLooper.idleMainLooper();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull("expected confirmation dialog", dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
    }

    @Test
    public void savingTopPagePersistsAndFinishes() {
        AdvancedActivity activity = open();

        SwitchMaterial show = activity.findViewById(
                com.bydwatch.companion.R.id.switchAdvShowOverdriveMenu);
        show.setChecked(true);

        android.widget.RadioButton vehicle = activity.findViewById(
                com.bydwatch.companion.R.id.rbAdvVehicleControl);
        vehicle.setChecked(true);

        activity.findViewById(com.bydwatch.companion.R.id.btnAdvSave).performClick();

        assertTrue(configStore.isShowOverdriveMenu());
        assertFalse("the legacy pref must stay untouched", CarWebPrefs.showOverdrive(context));
        assertEquals("/vehicle-control.html", OverdriveSession.defaultPage(context, VIN_A));
        assertTrue(activity.isFinishing());
    }

    @Test
    public void manualUrlOverridesPreset() {
        AdvancedActivity activity = open();

        android.widget.EditText manual = activity.findViewById(
                com.bydwatch.companion.R.id.etAdvManualUrl);
        manual.setText("http://10.0.0.10:8080/events.html");

        activity.findViewById(com.bydwatch.companion.R.id.btnAdvSave).performClick();

        assertEquals("http://10.0.0.10:8080/events.html",
                OverdriveSession.defaultPage(context, VIN_A));
    }

    @Test
    public void loadAllRevealsMorePages() {
        AdvancedActivity activity = open();
        android.view.View more = activity.findViewById(
                com.bydwatch.companion.R.id.layoutAdvMorePages);
        assertEquals(android.view.View.GONE, more.getVisibility());

        activity.findViewById(com.bydwatch.companion.R.id.btnAdvLoadAll).performClick();
        assertEquals(android.view.View.VISIBLE, more.getVisibility());
    }

    @Test
    public void resetSelectsVehicleControl() {
        OverdriveSession.saveEndpoint(context, VIN_A, "http://10.0.0.10:8080/", "/events.html");
        AdvancedActivity activity = open();

        activity.findViewById(com.bydwatch.companion.R.id.btnAdvReset).performClick();

        android.widget.RadioButton vehicle = activity.findViewById(
                com.bydwatch.companion.R.id.rbAdvVehicleControl);
        assertTrue(vehicle.isChecked());
    }

    @Test
    public void visibilityChoicePersists() {
        AdvancedActivity activity = open();

        android.widget.RadioButton always = activity.findViewById(
                com.bydwatch.companion.R.id.rbAdvControlsAlways);
        always.setChecked(true);
        activity.findViewById(com.bydwatch.companion.R.id.btnAdvSave).performClick();

        assertEquals(CarWebPrefs.CONTROLS_ALWAYS,
                CarWebPrefs.overdriveControlsVisibility(context));
    }

    @Test
    public void savedVisibilityChoiceIsRestored() {
        CarWebPrefs.setOverdriveControlsVisibility(context, CarWebPrefs.CONTROLS_CONNECTED);
        AdvancedActivity activity = open();

        android.widget.RadioGroup group = activity.findViewById(
                com.bydwatch.companion.R.id.rgAdvControlsVisibility);
        assertEquals(com.bydwatch.companion.R.id.rbAdvControlsConnected,
                group.getCheckedRadioButtonId());
    }

    @Test
    public void resetHidesOverdriveControls() {
        CarWebPrefs.setOverdriveControlsVisibility(context, CarWebPrefs.CONTROLS_ALWAYS);
        AdvancedActivity activity = open();

        activity.findViewById(com.bydwatch.companion.R.id.btnAdvReset).performClick();

        android.widget.RadioGroup group = activity.findViewById(
                com.bydwatch.companion.R.id.rgAdvControlsVisibility);
        assertEquals(com.bydwatch.companion.R.id.rbAdvControlsHidden,
                group.getCheckedRadioButtonId());
    }

    @Test
    public void defaultLiveViewChoicePersistsAndResets() {
        AdvancedActivity activity = open();

        android.widget.RadioButton full = activity.findViewById(
                com.bydwatch.companion.R.id.rbAdvLiveViewFull);
        full.setChecked(true);
        activity.findViewById(com.bydwatch.companion.R.id.btnAdvSave).performClick();
        assertEquals(CarWebPrefs.LIVE_VIEW_FULL, CarWebPrefs.defaultLiveView(context));

        AdvancedActivity reopened = open();
        android.widget.RadioGroup group = reopened.findViewById(
                com.bydwatch.companion.R.id.rgAdvLiveViewMode);
        assertEquals(com.bydwatch.companion.R.id.rbAdvLiveViewFull,
                group.getCheckedRadioButtonId());

        reopened.findViewById(com.bydwatch.companion.R.id.btnAdvReset).performClick();
        assertEquals(com.bydwatch.companion.R.id.rbAdvLiveViewGrid,
                group.getCheckedRadioButtonId());
    }

    @Test
    public void reachableWithoutSessionShowsLoginNeeded() {
        OverdriveSession.saveEndpoint(context, VIN_A, "10.0.0.10:8080", "/");
        withTransport(true);

        AdvancedActivity activity = open();

        android.widget.TextView status = activity.findViewById(
                com.bydwatch.companion.R.id.tvAdvOverdriveStatus);
        assertEquals("Login needed", status.getText().toString());
        assertEquals(android.view.View.VISIBLE,
                activity.findViewById(com.bydwatch.companion.R.id.btnAdvOverdriveLogin)
                        .getVisibility());
    }

    @Test
    public void unreachableCarHidesLoginButton() {
        OverdriveSession.saveEndpoint(context, VIN_A, "10.0.0.10:8080", "/");
        withTransport(false);

        AdvancedActivity activity = open();

        android.widget.TextView status = activity.findViewById(
                com.bydwatch.companion.R.id.tvAdvOverdriveStatus);
        assertEquals("Not reachable", status.getText().toString());
        assertEquals(android.view.View.GONE,
                activity.findViewById(com.bydwatch.companion.R.id.btnAdvOverdriveLogin)
                        .getVisibility());
    }

    @Test
    public void unreachableCarOffersRetry() {
        OverdriveSession.saveEndpoint(context, VIN_A, "10.0.0.10:8080", "/");
        RecordingTransport transport = withTransport(false);

        AdvancedActivity activity = open();

        assertEquals(android.view.View.VISIBLE,
                activity.findViewById(com.bydwatch.companion.R.id.btnAdvOverdriveRetry)
                        .getVisibility());

        transport.reachable = true;
        activity.findViewById(com.bydwatch.companion.R.id.btnAdvOverdriveRetry).performClick();

        assertEquals("Login needed",
                ((android.widget.TextView) activity.findViewById(
                        com.bydwatch.companion.R.id.tvAdvOverdriveStatus)).getText().toString());
    }

    @Test
    public void connectedSessionHidesRetry() {
        OverdriveSession.saveEndpoint(context, VIN_A, "10.0.0.10:8080", "/");
        OverdriveSession.saveCredentials(context, VIN_A, "byd-test-dev", "x7k9m2p5",
                "jwt-1", 3600L, System.currentTimeMillis());
        withTransport(true);

        AdvancedActivity activity = open();

        assertEquals(android.view.View.GONE,
                activity.findViewById(com.bydwatch.companion.R.id.btnAdvOverdriveRetry)
                        .getVisibility());
    }

    @Test
    public void loginNeededStillOffersRetry() {
        OverdriveSession.saveEndpoint(context, VIN_A, "10.0.0.10:8080", "/");
        withTransport(true);

        AdvancedActivity activity = open();

        assertEquals(android.view.View.VISIBLE,
                activity.findViewById(com.bydwatch.companion.R.id.btnAdvOverdriveRetry)
                        .getVisibility());
        assertEquals(android.view.View.VISIBLE,
                activity.findViewById(com.bydwatch.companion.R.id.btnAdvOverdriveLogin)
                        .getVisibility());
    }

    @Test
    public void connectedSessionShowsConnected() {
        OverdriveSession.saveEndpoint(context, VIN_A, "10.0.0.10:8080", "/");
        OverdriveSession.saveCredentials(context, VIN_A, "byd-test-dev", "x7k9m2p5",
                "jwt-1", 3600L, System.currentTimeMillis());
        withTransport(true);

        AdvancedActivity activity = open();

        android.widget.TextView status = activity.findViewById(
                com.bydwatch.companion.R.id.tvAdvOverdriveStatus);
        assertEquals("Connected", status.getText().toString());
        assertEquals(android.view.View.GONE,
                activity.findViewById(com.bydwatch.companion.R.id.btnAdvOverdriveLogin)
                        .getVisibility());
    }

    @Test
    public void loginButtonOpensOverdriveWebViewForSelectedVin() {
        OverdriveSession.saveEndpoint(context, VIN_A, "10.0.0.10:8080", "/");
        withTransport(true);
        AdvancedActivity activity = open();

        activity.findViewById(com.bydwatch.companion.R.id.btnAdvOverdriveLogin).performClick();

        Intent next = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(next);
        assertEquals(CarWebActivity.class.getName(), next.getComponent().getClassName());
        assertEquals(VIN_A, next.getStringExtra(CarWebActivity.EXTRA_VIN));
    }

    @Test
    public void connectStoresSessionAfterOwnerConfirmationAndShowsConnected() {
        OverdriveSession.saveEndpoint(context, VIN_A, "10.0.0.10:8080", "/");
        withTransport(true);
        AdvancedActivity activity = open();

        android.widget.EditText code = activity.findViewById(
                com.bydwatch.companion.R.id.etAdvAccessCode);
        code.setText("x7k9m2p5");
        activity.findViewById(com.bydwatch.companion.R.id.btnAdvAccessConnect).performClick();
        confirmLatestDialog();

        assertNotNull(OverdriveSession.jwt(context, VIN_A));
        assertEquals("byd-test-dev", OverdriveSession.deviceId(context, VIN_A));
        assertEquals("x7k9m2p5", OverdriveSession.accessCode(context, VIN_A));
        assertTrue(OverdriveSession.isOwnerAttested(context, VIN_A));
        android.widget.TextView status = activity.findViewById(
                com.bydwatch.companion.R.id.tvAdvOverdriveStatus);
        assertEquals("Connected", status.getText().toString());
    }

    @Test
    public void shortCodeDoesNotReachTheCar() {
        OverdriveSession.saveEndpoint(context, VIN_A, "10.0.0.10:8080", "/");
        RecordingTransport transport = withTransport(true);
        AdvancedActivity activity = open();
        transport.tokenCalls = 0;

        android.widget.EditText code = activity.findViewById(
                com.bydwatch.companion.R.id.etAdvAccessCode);
        code.setText("short");
        activity.findViewById(com.bydwatch.companion.R.id.btnAdvAccessConnect).performClick();

        assertEquals(0, transport.tokenCalls);
        assertNull(OverdriveSession.jwt(context, VIN_A));
    }

    @Test
    public void invalidCodeKeepsUserDisconnected() {
        OverdriveSession.saveEndpoint(context, VIN_A, "10.0.0.10:8080", "/");
        RecordingTransport transport = withTransport(true);
        transport.token = "{\"success\":false,\"error\":\"Invalid access code\"}";
        AdvancedActivity activity = open();

        android.widget.EditText code = activity.findViewById(
                com.bydwatch.companion.R.id.etAdvAccessCode);
        code.setText("wrong-code");
        activity.findViewById(com.bydwatch.companion.R.id.btnAdvAccessConnect).performClick();
        confirmLatestDialog();

        assertNull(OverdriveSession.jwt(context, VIN_A));
        assertEquals("Login needed",
                ((android.widget.TextView) activity.findViewById(
                        com.bydwatch.companion.R.id.tvAdvOverdriveStatus)).getText().toString());
    }

    @Test
    public void disconnectForgetsSession() {
        OverdriveSession.saveEndpoint(context, VIN_A, "10.0.0.10:8080", "/");
        OverdriveSession.saveCredentials(context, VIN_A, "byd-test-dev", "x7k9m2p5",
                "jwt-1", 3600L, System.currentTimeMillis());
        withTransport(true);
        AdvancedActivity activity = open();

        activity.findViewById(com.bydwatch.companion.R.id.btnAdvAccessDisconnect).performClick();

        assertNull(OverdriveSession.jwt(context, VIN_A));
        assertFalse(OverdriveSession.hasAccessCode(context, VIN_A));
    }

    @Test
    public void sessionTtlDefaultsToOneTwentyAndPersists() {
        AdvancedActivity activity = open();

        android.widget.EditText ttl = activity.findViewById(
                com.bydwatch.companion.R.id.etAdvSessionTtl);
        assertEquals("120", ttl.getText().toString());

        ttl.setText("90");
        activity.findViewById(com.bydwatch.companion.R.id.btnAdvSave).performClick();

        assertEquals(90, configStore.getSessionTtlMinutes());
    }

    @Test
    public void invalidSessionTtlKeepsTheFormOpen() {
        AdvancedActivity activity = open();

        android.widget.EditText ttl = activity.findViewById(
                com.bydwatch.companion.R.id.etAdvSessionTtl);
        ttl.setText("1");
        activity.findViewById(com.bydwatch.companion.R.id.btnAdvSave).performClick();

        assertEquals(120, configStore.getSessionTtlMinutes());
        assertFalse(activity.isFinishing());
    }

    @Test
    public void savingAPastedLoginPageUrlKeepsItForTheWebView() {
        String pasted = "http://10.0.0.94:8080/login.html?redirect=/index.html";
        AdvancedActivity activity = open();

        android.widget.EditText base = activity.findViewById(
                com.bydwatch.companion.R.id.etAdvBaseUrl);
        base.setText(pasted);
        activity.findViewById(com.bydwatch.companion.R.id.btnAdvSave).performClick();

        assertEquals("http://10.0.0.94:8080/", OverdriveSession.baseUrl(context, VIN_A));
        assertEquals(pasted, OverdriveSession.entryUrl(context, VIN_A));
    }

    @Test
    public void pageUrlForVinIsProbedAtTheServerRoot() {
        OverdriveSession.saveEndpoint(context, VIN_A,
                "http://10.0.0.94:8080/login.html?redirect=/index.html", "/");
        RecordingTransport transport = withTransport(true);

        AdvancedActivity activity = open();

        assertEquals("http://10.0.0.94:8080/auth/status", transport.lastStatusUrl);
        assertEquals("Login needed",
                ((android.widget.TextView) activity.findViewById(
                        com.bydwatch.companion.R.id.tvAdvOverdriveStatus)).getText().toString());
    }

    @Test
    public void microgMapsChoicePersists() {
        AdvancedActivity activity = open();

        SwitchMaterial microg = activity.findViewById(
                com.bydwatch.companion.R.id.switchAdvMicrogMaps);
        microg.setChecked(true);
        activity.findViewById(com.bydwatch.companion.R.id.btnAdvSave).performClick();

        assertEquals(com.bydwatch.companion.data.VehicleStatusBroadcaster.MICROG_TARGET_PACKAGE,
                configStore.getVehicleStatusTargetPackage());
    }

    @Test
    public void microgMapsChoiceSurvivesReopeningAdvancedWithTheRealStore() {
        android.content.SharedPreferences prefs = context.getSharedPreferences(
                "advanced_real_store_test", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        com.bydwatch.companion.data.SecureConfigStore realStore =
                new com.bydwatch.companion.data.SecureConfigStore(prefs);
        realStore.setVin(VIN_A);
        BydWatchApp.setTestDependencies(realStore, null, null);

        AdvancedActivity first = open();
        SwitchMaterial microg = first.findViewById(
                com.bydwatch.companion.R.id.switchAdvMicrogMaps);
        microg.setChecked(true);
        first.findViewById(com.bydwatch.companion.R.id.btnAdvSave).performClick();

        AdvancedActivity reopened = open();
        SwitchMaterial reread = reopened.findViewById(
                com.bydwatch.companion.R.id.switchAdvMicrogMaps);
        assertTrue("microG choice must survive save and reopen", reread.isChecked());
    }

    @Test
    public void batteryCapacityIsEditableInAdvanced() {
        AdvancedActivity activity = open();

        android.widget.EditText capacity = activity.findViewById(
                com.bydwatch.companion.R.id.etAdvBatteryCapacity);
        capacity.setText("30.08");
        activity.findViewById(com.bydwatch.companion.R.id.btnAdvSave).performClick();

        assertEquals(30.08f, configStore.getBatteryCapacityKwh(), 0.001f);
    }

    @Test
    public void invalidBatteryCapacityIsRejected() {
        AdvancedActivity activity = open();

        android.widget.EditText capacity = activity.findViewById(
                com.bydwatch.companion.R.id.etAdvBatteryCapacity);
        capacity.setText("0");
        activity.findViewById(com.bydwatch.companion.R.id.btnAdvSave).performClick();

        assertFalse("invalid capacity must not save and close", activity.isFinishing());
        assertEquals(0f, configStore.getBatteryCapacityKwh(), 0.001f);
    }

    @Test
    public void batteryCapacityLoadsIntoTheField() {
        configStore.setBatteryCapacityKwh(44.9f);
        AdvancedActivity activity = open();

        android.widget.EditText capacity = activity.findViewById(
                com.bydwatch.companion.R.id.etAdvBatteryCapacity);
        assertEquals("44.9", capacity.getText().toString());
    }

    @Test
    public void guideButtonOpensTheRemoteAccessGuide() {
        AdvancedActivity activity = open();

        activity.findViewById(com.bydwatch.companion.R.id.btnAdvOverdriveGuide).performClick();

        Intent next = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(next);
        assertEquals(Intent.ACTION_VIEW, next.getAction());
        assertEquals(activity.getString(com.bydwatch.companion.R.string.overdrive_guide_url),
                next.getDataString());
    }

    private static final class RecordingTransport implements OverdriveClient.Transport {
        boolean reachable;
        int tokenCalls;
        String lastStatusUrl;
        String token = "{\"success\":true,\"jwt\":\"jwt-1\",\"expiresIn\":2592000}";

        @Override
        public OverdriveClient.Response execute(String method, String url, String jwt, String body)
                throws java.io.IOException {
            if (!reachable) throw new java.io.IOException("no route");
            if (url.endsWith("/auth/status")) {
                lastStatusUrl = url;
                return new OverdriveClient.Response(200, "{\"deviceId\":\"byd-test-dev\"}");
            }
            if (url.endsWith("/auth/token")) {
                tokenCalls++;
                return new OverdriveClient.Response(200, token);
            }
            return new OverdriveClient.Response(404, "{}");
        }
    }

    private RecordingTransport withTransport(boolean reachable) {
        RecordingTransport transport = new RecordingTransport();
        transport.reachable = reachable;
        OverdriveClient.setTransportForTesting(transport);
        OverdriveWork.setExecutorForTesting(Runnable::run);
        return transport;
    }
}
