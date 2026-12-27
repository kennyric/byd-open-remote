package com.bydwatch.companion.lab;

import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.webkit.WebView;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydRepositoryTest;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class CarWebActivityTest {

    private static final String VIN_A = "TESTVIN000000000A";
    private static final String VIN_B = "TESTVIN000000000B";

    private Context context;
    private BydRepositoryTest.InMemoryConfigStore store;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        store = new BydRepositoryTest.InMemoryConfigStore();
        BydWatchApp.setTestDependencies(store, null, null);
        CarWebPrefs.reset(context);
    }

    @After
    public void tearDown() {
        CarWebPrefs.reset(context);
        BydWatchApp.resetForTesting();
    }

    @Test
    public void missingVinFailsClosedEvenWhenAnotherCarIsConfigured() {
        OverdriveSession.saveEndpoint(context, VIN_A, "http://10.0.0.10:8080", "/events.html");

        CarWebActivity activity = Robolectric.buildActivity(
                CarWebActivity.class, CarWebActivity.intent(context, null, null, null))
                .setup().get();

        assertEquals(View.VISIBLE,
                activity.findViewById(R.id.layoutOverdriveEmpty).getVisibility());
        WebView webView = activity.findViewById(R.id.webCar);
        assertNull(Shadows.shadowOf(webView).getLastLoadedUrl());
    }

    @Test
    public void hideUrlBarDefaultsToGone() {
        OverdriveSession.saveEndpoint(context, VIN_A, "http://10.0.0.10:8080", "/events.html");
        CarWebActivity activity = Robolectric.buildActivity(
                CarWebActivity.class, CarWebActivity.intent(context, VIN_A, null, null))
                .setup().get();
        assertEquals(View.GONE,
                activity.findViewById(R.id.rowCarWebUrl).getVisibility());
    }

    @Test
    public void blankAddressAndRelativePageShowsEmptyState() {
        OverdriveSession.saveEndpoint(context, VIN_A, "", "/events.html");

        CarWebActivity activity = Robolectric.buildActivity(
                CarWebActivity.class, CarWebActivity.intent(context, VIN_A, null, null))
                .setup().get();

        assertEquals(View.VISIBLE,
                activity.findViewById(R.id.layoutOverdriveEmpty).getVisibility());
        WebView webView = activity.findViewById(R.id.webCar);
        assertNull(Shadows.shadowOf(webView).getLastLoadedUrl());
    }

    @Test
    public void baseAndPageLoadResolvedUrlForBoundVinOnly() {
        CarWebPrefs.setHideUrlBar(context, false);
        OverdriveSession.saveEndpoint(context, VIN_A, "http://10.0.0.10:8080", "/events.html");
        OverdriveSession.saveEndpoint(context, VIN_B, "http://10.0.0.20:8080", "/trips.html");

        CarWebActivity activityA = Robolectric.buildActivity(
                CarWebActivity.class, CarWebActivity.intent(context, VIN_A, null, null))
                .setup().get();
        assertEquals(View.VISIBLE,
                activityA.findViewById(R.id.rowCarWebUrl).getVisibility());
        String loadedA = Shadows.shadowOf((WebView) activityA.findViewById(R.id.webCar))
                .getLastLoadedUrl();
        assertTrue("loadedA=" + loadedA,
                loadedA != null && loadedA.contains("10.0.0.10:8080/events.html"));

        CarWebActivity activityB = Robolectric.buildActivity(
                CarWebActivity.class, CarWebActivity.intent(context, VIN_B, null, null))
                .setup().get();
        String loadedB = Shadows.shadowOf((WebView) activityB.findViewById(R.id.webCar))
                .getLastLoadedUrl();
        assertTrue("loadedB=" + loadedB,
                loadedB != null && loadedB.contains("10.0.0.20:8080/trips.html"));
    }

    @Test
    public void pastedPageUrlOpensExactlyAsEntered() {
        String pasted = "http://10.0.0.10:8080/login.html?redirect=/index.html";
        OverdriveSession.saveEndpoint(context, VIN_A, pasted, "/vehicle-control.html");

        CarWebActivity activity = Robolectric.buildActivity(
                CarWebActivity.class, CarWebActivity.intent(context, VIN_A, null, null))
                .setup().get();
        WebView webView = activity.findViewById(R.id.webCar);

        assertEquals(pasted, Shadows.shadowOf(webView).getLastLoadedUrl());
    }

    @Test
    public void crossOriginPageRevealsTheAddressBar() {
        OverdriveSession.saveEndpoint(context, VIN_A, "http://10.0.0.10:8080", "/vehicle-control.html");
        CarWebPrefs.setHideUrlBar(context, true);

        CarWebActivity activity = Robolectric.buildActivity(
                CarWebActivity.class, CarWebActivity.intent(context, VIN_A, null, null))
                .setup().get();
        WebView webView = activity.findViewById(R.id.webCar);
        View row = activity.findViewById(R.id.rowCarWebUrl);

        android.webkit.WebViewClient client = Shadows.shadowOf(webView).getWebViewClient();
        client.onPageStarted(webView, "http://10.0.0.10:8080/vehicle-control.html", null);
        assertEquals(View.GONE, row.getVisibility());

        client.onPageStarted(webView, "http://evil.example/login", null);
        assertEquals(View.VISIBLE, row.getVisibility());
    }

    @Test
    public void sameHostOnAnotherPortOrSchemeRevealsTheAddressBar() {
        OverdriveSession.saveEndpoint(context, VIN_A, "http://10.0.0.10:8080", "/vehicle-control.html");
        CarWebPrefs.setHideUrlBar(context, true);

        CarWebActivity activity = Robolectric.buildActivity(
                CarWebActivity.class, CarWebActivity.intent(context, VIN_A, null, null))
                .setup().get();
        WebView webView = activity.findViewById(R.id.webCar);
        View row = activity.findViewById(R.id.rowCarWebUrl);
        android.webkit.WebViewClient client = Shadows.shadowOf(webView).getWebViewClient();

        client.onPageStarted(webView, "http://10.0.0.10:9999/login", null);
        assertEquals("another port is another origin", View.VISIBLE, row.getVisibility());

        client.onPageStarted(webView, "http://10.0.0.10:8080/vehicle-control.html", null);
        assertEquals(View.GONE, row.getVisibility());

        client.onPageStarted(webView, "https://10.0.0.10:8080/vehicle-control.html", null);
        assertEquals("another scheme is another origin", View.VISIBLE, row.getVisibility());
    }

    @Test
    public void deepLinkLoadsVehicleControlSection() {
        OverdriveSession.saveEndpoint(context, VIN_A, "http://10.0.0.10:8080", "/vehicle-control.html");
        Intent intent = CarWebActivity.intent(
                context, VIN_A, "/vehicle-control.html", "panelCharging");

        CarWebActivity activity = Robolectric.buildActivity(CarWebActivity.class, intent)
                .setup().get();
        WebView webView = activity.findViewById(R.id.webCar);
        String loaded = Shadows.shadowOf(webView).getLastLoadedUrl();
        assertTrue("loaded=" + loaded,
                loaded != null && loaded.contains("/vehicle-control.html#panelCharging"));
    }

    @Test
    public void ambiguousSameOriginRecordFailsClosed() {
        store.setOverdriveVehiclesJson("{"
                + "\"" + VIN_A + "\":{\"entryUrl\":\"http://10.0.0.10:8080/\",\"origin\":\"http://10.0.0.10:8080/\"},"
                + "\"" + VIN_B + "\":{\"entryUrl\":\"http://10.0.0.10:8080/\",\"origin\":\"http://10.0.0.10:8080/\"}"
                + "}");

        CarWebActivity activity = Robolectric.buildActivity(
                CarWebActivity.class, CarWebActivity.intent(context, VIN_A, null, null))
                .setup().get();
        assertEquals(View.VISIBLE,
                activity.findViewById(R.id.layoutOverdriveEmpty).getVisibility());
        WebView webView = activity.findViewById(R.id.webCar);
        assertNull(Shadows.shadowOf(webView).getLastLoadedUrl());
    }

    @Test
    public void rawButtonShowsOnlyOnSameOriginLiveView() {
        OverdriveSession.saveEndpoint(context, VIN_A, "http://10.0.0.10:8080", "/events.html");

        CarWebActivity activity = Robolectric.buildActivity(
                CarWebActivity.class, CarWebActivity.intent(context, VIN_A, null, null))
                .setup().get();
        WebView webView = activity.findViewById(R.id.webCar);
        View rawBtn = activity.findViewById(R.id.btnCarWebRaw);
        android.webkit.WebViewClient client = Shadows.shadowOf(webView).getWebViewClient();

        assertEquals(View.GONE, rawBtn.getVisibility());

        client.onPageStarted(webView, "http://10.0.0.10:8080/live-view.html", null);
        assertEquals(View.VISIBLE, rawBtn.getVisibility());

        client.onPageStarted(webView, "http://10.0.0.10:8080/live-view.html?t=1#cam", null);
        assertEquals(View.VISIBLE, rawBtn.getVisibility());

        client.onPageStarted(webView, "http://evil.example:8080/live-view.html", null);
        assertEquals(View.GONE, rawBtn.getVisibility());

        client.onPageStarted(webView, "http://10.0.0.10:8080/events.html", null);
        assertEquals(View.GONE, rawBtn.getVisibility());
    }

    @Test
    public void rawButtonJsTargetsExpectedStreamViewEndpoint() {
        String rawJs = CarWebActivity.streamViewSwitchJs(CarWebActivity.VIEW_MODE_RAW);
        assertTrue(rawJs, rawJs.contains("/api/stream/view/5"));
        assertTrue(rawJs, rawJs.contains("credentials:'same-origin'"));

        String gridJs = CarWebActivity.streamViewSwitchJs(CarWebActivity.VIEW_MODE_GRID);
        assertTrue(gridJs, gridJs.contains("/api/stream/view/0"));
    }

    @Test
    public void rawButtonClickEvaluatesView5Switch() {
        OverdriveSession.saveEndpoint(context, VIN_A, "http://10.0.0.10:8080", "/live-view.html");

        CarWebActivity activity = Robolectric.buildActivity(
                CarWebActivity.class, CarWebActivity.intent(context, VIN_A, null, null))
                .setup().get();
        WebView webView = activity.findViewById(R.id.webCar);
        View rawBtn = activity.findViewById(R.id.btnCarWebRaw);
        android.webkit.WebViewClient client = Shadows.shadowOf(webView).getWebViewClient();
        client.onPageStarted(webView, "http://10.0.0.10:8080/live-view.html", null);

        rawBtn.performClick();
        String js = Shadows.shadowOf(webView).getLastEvaluatedJavascript();
        assertTrue("expected view/5 switch JS, got: " + js,
                js != null && js.contains("/api/stream/view/5"));
    }

    @Test
    public void rawButtonClickDoesNothingOutsideLiveView() {
        OverdriveSession.saveEndpoint(context, VIN_A, "http://10.0.0.10:8080", "/events.html");

        CarWebActivity activity = Robolectric.buildActivity(
                CarWebActivity.class, CarWebActivity.intent(context, VIN_A, null, null))
                .setup().get();
        WebView webView = activity.findViewById(R.id.webCar);
        View rawBtn = activity.findViewById(R.id.btnCarWebRaw);
        android.webkit.WebViewClient client = Shadows.shadowOf(webView).getWebViewClient();
        client.onPageStarted(webView, "http://10.0.0.10:8080/events.html", null);

        rawBtn.performClick();
        assertNull(Shadows.shadowOf(webView).getLastEvaluatedJavascript());
    }
}
