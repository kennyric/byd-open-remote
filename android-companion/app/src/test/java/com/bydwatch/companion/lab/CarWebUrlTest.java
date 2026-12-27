package com.bydwatch.companion.lab;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CarWebUrlTest {

    @Test
    public void addsSchemeAndDefaultPort() {
        assertEquals("http://192.168.1.50:8080/", CarWebUrl.normalize("192.168.1.50"));
        assertEquals("http://192.168.1.50:8080/", CarWebUrl.normalize("http://192.168.1.50"));
        assertEquals("http://192.168.1.50:8080/", CarWebUrl.normalize("http://192.168.1.50:8080"));
    }

    @Test
    public void keepsExplicitPortAndPath() {
        assertEquals("http://192.168.1.50:9090/login", CarWebUrl.normalize("192.168.1.50:9090/login"));
        assertEquals("https://car.local:443/", CarWebUrl.normalize("https://car.local"));
    }

    @Test
    public void httpsWithoutPortUsesImplicit443() {
        assertEquals("https://car.local:443/", CarWebUrl.normalize("https://car.local"));
        assertEquals("https://car.local:443/", CarWebUrl.normalize("https://car.local/"));
        assertEquals("https://car.local:443/login.html?redirect=/index.html",
                CarWebUrl.normalize("https://car.local/login.html?redirect=/index.html"));
        assertEquals("http://car.local:8080/", CarWebUrl.normalize("http://car.local"));
        assertEquals("http://car.local:8080/", CarWebUrl.normalize("car.local"));
    }

    @Test
    public void httpsKeepsExplicitPort() {
        assertEquals("https://car.local:443/", CarWebUrl.normalize("https://car.local:443"));
        assertEquals("https://car.local:8443/", CarWebUrl.normalize("https://car.local:8443"));
        assertEquals("https://car.local:8080/", CarWebUrl.normalize("https://car.local:8080"));
        assertEquals("http://car.local:8080/", CarWebUrl.normalize("http://car.local:8080"));
    }

    @Test
    public void rejectsEmptyOrInvalidInput() {
        assertEquals("", CarWebUrl.normalize(null));
        assertEquals("", CarWebUrl.normalize(""));
        assertEquals("", CarWebUrl.normalize("   "));
        assertEquals("", CarWebUrl.normalize("not a host"));
    }

    @Test
    public void originDropsPagePathAndQuery() {
        assertEquals("http://100.84.59.94:8080/",
                CarWebUrl.origin("http://100.84.59.94:8080/login.html?redirect=/index.html"));
        assertEquals("http://100.84.59.94:8080/",
                CarWebUrl.origin("100.84.59.94:8080/login.html?redirect=/index.html"));
        assertEquals("http://192.168.1.50:8080/",
                CarWebUrl.origin("192.168.1.50:8080/vehicle-control.html"));
        assertEquals("http://192.168.1.50:8080/", CarWebUrl.origin("192.168.1.50"));
        assertEquals("", CarWebUrl.origin(""));
        assertEquals("", CarWebUrl.origin("not a host"));
        assertEquals("https://car.local:443/", CarWebUrl.origin("https://car.local"));
        assertEquals("https://car.local:443/",
                CarWebUrl.origin("https://car.local/login.html?redirect=/index.html"));
        assertEquals("https://car.local:8443/", CarWebUrl.origin("https://car.local:8443/x"));
        assertEquals("https://car.local:8080/", CarWebUrl.origin("https://car.local:8080/x"));
    }

    @Test
    public void entryUsesAPastedPageUrlExactlyAsEntered() {
        String pasted = "http://100.84.59.94:8080/login.html?redirect=/index.html";
        assertTrue(CarWebUrl.hasPage(pasted));
        assertEquals(pasted, CarWebUrl.entry(pasted, "/vehicle-control.html"));

        assertFalse(CarWebUrl.hasPage("http://100.84.59.94:8080/"));
        assertEquals("http://100.84.59.94:8080/vehicle-control.html",
                CarWebUrl.entry("100.84.59.94:8080", "/vehicle-control.html"));
    }

    @Test
    public void buildsFromGateway() {
        assertEquals("http://192.168.43.1:8080/", CarWebUrl.fromGateway("192.168.43.1"));
        assertEquals("", CarWebUrl.fromGateway(null));
        assertEquals("", CarWebUrl.fromGateway(""));
    }

    @Test
    public void resolvesRelativePagesAgainstBase() {
        assertEquals("http://192.168.1.50:8080/vehicle-control.html",
                CarWebUrl.resolve("192.168.1.50", "vehicle-control.html"));
        assertEquals("http://192.168.1.50:8080/events.html",
                CarWebUrl.resolve("http://192.168.1.50:8080", "/events.html"));
        assertEquals("http://192.168.1.50:8080/",
                CarWebUrl.resolve("http://192.168.1.50:8080", "/"));
    }

    @Test
    public void absolutePageOverridesBase() {
        assertEquals("http://10.0.0.5:9090/events.html",
                CarWebUrl.resolve("http://192.168.1.50:8080", "http://10.0.0.5:9090/events.html"));
    }

    @Test
    public void relativePageWithoutBaseIsEmpty() {
        assertEquals("", CarWebUrl.resolve("", "events.html"));
        assertEquals("", CarWebUrl.resolve(null, "events.html"));
    }

    @Test
    public void sameOriginRequiresSchemeHostAndPort() {
        assertTrue(CarWebUrl.sameOrigin(
                "http://192.168.1.50:8080/vehicle-control.html", "192.168.1.50:8080"));
        assertTrue(CarWebUrl.sameOrigin(
                "http://192.168.1.50:8080/a?b=c", "http://192.168.1.50:8080/login.html"));
        assertFalse(CarWebUrl.sameOrigin(
                "http://192.168.1.50:9999/login", "http://192.168.1.50:8080"));
        assertFalse(CarWebUrl.sameOrigin(
                "https://192.168.1.50:8080/login", "http://192.168.1.50:8080"));
        assertFalse(CarWebUrl.sameOrigin("http://evil.example/login", "192.168.1.50:8080"));
        assertFalse(CarWebUrl.sameOrigin("", "192.168.1.50:8080"));
        assertFalse(CarWebUrl.sameOrigin("http://192.168.1.50:8080", ""));
    }

    @Test
    public void httpsDefaultAndExplicit443AreSameOrigin() {
        assertTrue(CarWebUrl.sameOrigin("https://car.local/login.html", "https://car.local"));
        assertTrue(CarWebUrl.sameOrigin("https://car.local/login.html", "https://car.local:443"));
        assertTrue(CarWebUrl.sameOrigin("https://car.local:443/a?b=c", "https://car.local"));
        assertFalse("custom port is not stripped",
                CarWebUrl.sameOrigin("https://car.local:8443/login", "https://car.local"));
        assertFalse("custom port is not stripped",
                CarWebUrl.sameOrigin("https://car.local:8443/login", "https://car.local:443"));
        assertFalse("explicit :8080 is not rewritten",
                CarWebUrl.sameOrigin("https://car.local:8080/login", "https://car.local"));
        assertFalse(CarWebUrl.sameOrigin("https://car.local/login", "http://car.local:8080"));
        assertFalse(CarWebUrl.sameOrigin("http://car.local:8080/login", "https://car.local"));
    }

    @Test
    public void httpsBareAddressResolvesDefaultPageOn443() {
        assertFalse(CarWebUrl.hasPage("https://car.local"));
        assertEquals("https://car.local:443/vehicle-control.html",
                CarWebUrl.entry("https://car.local", "/vehicle-control.html"));
        assertEquals("https://car.local:443/events.html",
                CarWebUrl.resolve("https://car.local", "events.html"));
        assertEquals("https://car.local:8443/events.html",
                CarWebUrl.resolve("https://car.local:8443", "/events.html"));
        String pasted = "https://car.local:8443/login.html?redirect=/index.html";
        assertTrue(CarWebUrl.hasPage(pasted));
        assertEquals(pasted, CarWebUrl.entry(pasted, "/vehicle-control.html"));
    }

    @Test
    public void appendsSafeFragmentOnlyOnce() {
        assertEquals("http://x:8080/vehicle-control.html#panelCharging",
                CarWebUrl.withFragment("http://x:8080/vehicle-control.html", "panelCharging"));
        assertEquals("http://x:8080/vehicle-control.html#acChargeCurrentSection",
                CarWebUrl.withFragment("http://x:8080/vehicle-control.html", "acChargeCurrentSection"));
        assertEquals("http://x:8080/vehicle-control.html",
                CarWebUrl.withFragment("http://x:8080/vehicle-control.html", ""));
    }

    @Test
    public void detectsLiveViewPathIgnoringQueryAndFragment() {
        assertTrue(CarWebUrl.isLiveView("http://10.0.0.10:8080/live-view.html"));
        assertTrue(CarWebUrl.isLiveView("https://car.example/live-view.html?foo=1#cam"));
        assertTrue(CarWebUrl.isLiveView("http://10.0.0.10:8080/LIVE-VIEW.HTML"));
        assertTrue(CarWebUrl.isLiveView("http://10.0.0.10:8080/live-view"));
        assertFalse(CarWebUrl.isLiveView("http://10.0.0.10:8080/events.html"));
        assertFalse(CarWebUrl.isLiveView("http://10.0.0.10:8080/"));
        assertFalse(CarWebUrl.isLiveView("http://10.0.0.10:8080/other/live-view.html"));
        assertFalse(CarWebUrl.isLiveView(""));
        assertFalse(CarWebUrl.isLiveView(null));
    }
}
