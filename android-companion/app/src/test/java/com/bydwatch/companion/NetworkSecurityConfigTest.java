package com.bydwatch.companion;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Guards the owner-selected network security policy: main/release and debug builds allow global
 * cleartext HTTP traffic (for the OverDrive/Tailscale-IP workflow; Android cannot restrict this to
 * Tailscale routes) with trust anchors restricted to system certificates only, and the manifest
 * references {@code @xml/network_security_config}.
 */
public class NetworkSecurityConfigTest {

    @Test
    public void mainConfigAllowsCleartextWithSystemTrustAnchors() throws Exception {
        File file = new File(moduleDir(), "src/main/res/xml/network_security_config.xml");
        Document doc = assertBaseConfig(file, "true");

        NodeList domainConfigs = doc.getElementsByTagName("domain-config");
        assertEquals(
                "Main network_security_config.xml must not define domain-config overrides",
                0, domainConfigs.getLength());
    }

    @Test
    public void debugConfigAllowsCleartextWithSystemTrustAnchors() throws Exception {
        File file = new File(moduleDir(), "src/debug/res/xml/network_security_config.xml");
        assertBaseConfig(file, "true");
    }

    @Test
    public void manifestReferencesNetworkSecurityConfig() throws Exception {
        File file = new File(moduleDir(), "src/main/AndroidManifest.xml");
        Document doc = parseXml(file);

        NodeList applications = doc.getElementsByTagName("application");
        assertEquals("Expected exactly one <application> element", 1, applications.getLength());
        Element application = (Element) applications.item(0);

        assertEquals(
                "@xml/network_security_config",
                application.getAttribute("android:networkSecurityConfig"));
        assertFalse(
                "Manifest must not set android:usesCleartextTraffic=\"true\"",
                "true".equals(application.getAttribute("android:usesCleartextTraffic")));
    }

    private static Document assertBaseConfig(File file, String expectedCleartextPermitted)
            throws Exception {
        Document doc = parseXml(file);
        Element root = doc.getDocumentElement();
        assertEquals("network-security-config", root.getTagName());

        NodeList baseConfigs = root.getElementsByTagName("base-config");
        assertEquals("Expected exactly one <base-config> element in " + file.getPath(),
                1, baseConfigs.getLength());
        Element baseConfig = (Element) baseConfigs.item(0);

        assertEquals(
                expectedCleartextPermitted,
                baseConfig.getAttribute("cleartextTrafficPermitted"));

        NodeList trustAnchorsList = baseConfig.getElementsByTagName("trust-anchors");
        assertEquals("Expected exactly one <trust-anchors> element in " + file.getPath(),
                1, trustAnchorsList.getLength());
        Element trustAnchors = (Element) trustAnchorsList.item(0);

        NodeList certificatesList = trustAnchors.getElementsByTagName("certificates");
        assertEquals("Expected exactly one <certificates> element in " + file.getPath(),
                1, certificatesList.getLength());
        Element certificates = (Element) certificatesList.item(0);

        assertEquals("system", certificates.getAttribute("src"));

        NodeList allCertificates = root.getElementsByTagName("certificates");
        assertEquals("Expected only system <certificates> element in " + file.getPath(),
                1, allCertificates.getLength());
        return doc;
    }

    private static Document parseXml(File file) throws Exception {
        assertTrue("Expected file to exist: " + file.getPath(), file.isFile());
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file);
    }

    private static File moduleDir() {
        File cwd = new File(".").getAbsoluteFile();
        if (new File(cwd, "src/main").isDirectory()) {
            return cwd;
        }
        return new File(cwd, "app");
    }
}
