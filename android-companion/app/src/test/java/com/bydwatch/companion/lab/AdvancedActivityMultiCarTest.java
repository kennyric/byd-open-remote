package com.bydwatch.companion.lab;

import android.content.Context;
import android.view.View;
import android.widget.EditText;

import androidx.appcompat.app.AlertDialog;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydRepositoryTest;
import com.bydwatch.companion.model.VehicleSummary;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class AdvancedActivityMultiCarTest {

    private static final String VIN_A = "TESTVIN000000000A";
    private static final String VIN_B = "TESTVIN000000000B";

    private Context context;
    private BydRepositoryTest.InMemoryConfigStore store;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        store = new BydRepositoryTest.InMemoryConfigStore();
        store.setUsername("owner@example.com");
        store.setVin(VIN_A);
        store.setVehicles(Arrays.asList(
                new VehicleSummary(VIN_A, "Car Alpha", "", ""),
                new VehicleSummary(VIN_B, "Car Bravo", "", "")));
        BydWatchApp.setTestDependencies(store, null, null);
        CarWebPrefs.reset(context);
        OverdriveWork.setExecutorForTesting(Runnable::run);
        OverdriveClient.setTransportForTesting((method, url, jwt, body) ->
                new OverdriveClient.Response(404, "{}"));
    }

    @After
    public void tearDown() {
        OverdriveClient.setTransportForTesting(null);
        OverdriveWork.setExecutorForTesting(null);
        CarWebPrefs.reset(context);
        BydWatchApp.resetForTesting();
    }

    @Test
    public void legacyImportCardAppearsAndRequiresExplicitConfirmation() {
        context.getSharedPreferences("car_web", Context.MODE_PRIVATE)
                .edit()
                .putString("car_base_url", "http://10.0.0.99:8080/")
                .putString("overdrive_device_id", "dev-legacy")
                .putString("overdrive_access_code", "legacy-code-1")
                .commit();

        AdvancedActivity activity = Robolectric.buildActivity(
                AdvancedActivity.class, AdvancedActivity.intent(context, VIN_B))
                .setup().get();
        ShadowLooper.idleMainLooper();

        assertEquals(View.VISIBLE, activity.findViewById(R.id.cardAdvLegacyImport).getVisibility());
        // Must not silently assign legacy config on launch.
        assertEquals("", OverdriveSession.baseUrl(context, VIN_A));
        assertEquals("", OverdriveSession.baseUrl(context, VIN_B));
        assertEquals("active global VIN untouched", VIN_A, store.getVin());

        activity.findViewById(R.id.btnAdvLegacyImport).performClick();
        ShadowLooper.idleMainLooper();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();

        assertEquals("http://10.0.0.99:8080/", OverdriveSession.baseUrl(context, VIN_B));
        assertEquals("dev-legacy", OverdriveSession.deviceId(context, VIN_B));
        assertEquals("", OverdriveSession.baseUrl(context, VIN_A));
        assertEquals(View.GONE, activity.findViewById(R.id.cardAdvLegacyImport).getVisibility());
        assertFalse(OverdriveLegacy.hasRecoverable(context, store));
        assertEquals("global active VIN never changed by local setup", VIN_A, store.getVin());
    }

    @Test
    public void changingOriginPromptsConfirmationAndLeavesOtherVinIntact() {
        long now = System.currentTimeMillis();
        OverdriveSession.saveEndpoint(context, VIN_A, "http://10.0.0.10:8080/", "/");
        OverdriveSession.saveCredentials(context, VIN_A, "dev-alpha", "code-alpha-1",
                "jwt-a", 3600L, now);
        OverdriveSession.saveEndpoint(context, VIN_B, "http://10.0.0.20:8080/", "/");
        OverdriveSession.saveCredentials(context, VIN_B, "dev-bravo", "code-bravo-1",
                "jwt-b", 3600L, now);

        AdvancedActivity activity = Robolectric.buildActivity(
                AdvancedActivity.class, AdvancedActivity.intent(context, VIN_A))
                .setup().get();
        ShadowLooper.idleMainLooper();

        EditText etBase = activity.findViewById(R.id.etAdvBaseUrl);
        etBase.setText("http://10.0.0.30:8080/");
        activity.findViewById(R.id.btnAdvSave).performClick();
        ShadowLooper.idleMainLooper();

        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull("origin change must ask for reconfirmation", dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();

        assertEquals("http://10.0.0.30:8080/", OverdriveSession.baseUrl(context, VIN_A));
        assertNull(OverdriveSession.accessCode(context, VIN_A));
        assertNull(OverdriveSession.deviceId(context, VIN_A));

        assertEquals("http://10.0.0.20:8080/", OverdriveSession.baseUrl(context, VIN_B));
        assertEquals("dev-bravo", OverdriveSession.deviceId(context, VIN_B));
        assertEquals("code-bravo-1", OverdriveSession.accessCode(context, VIN_B));
    }

    @Test
    public void disconnectClearsOnlyDisplayedVin() {
        long now = System.currentTimeMillis();
        OverdriveSession.saveEndpoint(context, VIN_A, "http://10.0.0.10:8080/", "/");
        OverdriveSession.saveCredentials(context, VIN_A, "dev-alpha", "code-alpha-1",
                "jwt-a", 3600L, now);
        OverdriveSession.saveEndpoint(context, VIN_B, "http://10.0.0.20:8080/", "/");
        OverdriveSession.saveCredentials(context, VIN_B, "dev-bravo", "code-bravo-1",
                "jwt-b", 3600L, now);

        AdvancedActivity activity = Robolectric.buildActivity(
                AdvancedActivity.class, AdvancedActivity.intent(context, VIN_A))
                .setup().get();
        ShadowLooper.idleMainLooper();

        activity.findViewById(R.id.btnAdvAccessDisconnect).performClick();
        ShadowLooper.idleMainLooper();

        assertNull(OverdriveSession.accessCode(context, VIN_A));
        assertNull(OverdriveSession.jwt(context, VIN_A));
        assertEquals("dev-bravo", OverdriveSession.deviceId(context, VIN_B));
        assertEquals("jwt-b", OverdriveSession.jwt(context, VIN_B));
    }
}
