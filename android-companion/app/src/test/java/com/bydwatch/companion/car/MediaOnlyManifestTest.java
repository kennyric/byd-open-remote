package com.bydwatch.companion.car;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;

import javax.xml.parsers.DocumentBuilderFactory;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * The Android Auto integration is media only: a package that declares a non-SETTINGS
 * CarAppService is filtered out of the media source list, so the parked template app must not be
 * declared even though its classes stay in the tree.
 */
public class MediaOnlyManifestTest {

    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";
    private static final String NAMESPACE = "com.bydwatch.companion";

    @Test
    public void theAutomotiveDescriptorDeclaresMediaOnly() throws Exception {
        Document descriptor = parse(resource("src/main/res/xml/automotive_app_desc.xml"));

        assertEquals("automotiveApp", descriptor.getDocumentElement().getTagName());
        NodeList uses = descriptor.getElementsByTagName("uses");
        assertEquals("exactly one uses entry", 1, uses.getLength());
        assertEquals("media", ((Element) uses.item(0)).getAttribute("name"));
    }

    @Test
    public void noCarAppServiceIsDeclared() throws Exception {
        Document manifest = parse(resource("src/main/AndroidManifest.xml"));

        NodeList services = manifest.getElementsByTagName("service");
        for (int i = 0; i < services.getLength(); i++) {
            Element service = (Element) services.item(i);
            assertFalse("the template app must not be declared: " + service.getAttributeNS(ANDROID_NS, "name"),
                    service.getAttributeNS(ANDROID_NS, "name").endsWith(".car.ClimateCarAppService"));
        }

        NodeList actions = manifest.getElementsByTagName("action");
        for (int i = 0; i < actions.getLength(); i++) {
            assertFalse("no CarAppService intent filter may remain",
                    "androidx.car.app.CarAppService".equals(
                            ((Element) actions.item(i)).getAttributeNS(ANDROID_NS, "name")));
        }
    }

    @Test
    public void theMediaServiceAndMediaButtonReceiverStayDeclared() throws Exception {
        Document manifest = parse(resource("src/main/AndroidManifest.xml"));

        Element media = findByName(manifest.getElementsByTagName("service"),
                "com.bydwatch.companion.car.ClimateMediaService");
        assertNotNull("the media browser service must stay", media);
        assertEquals("true", media.getAttributeNS(ANDROID_NS, "exported"));
        assertEquals("mediaPlayback", media.getAttributeNS(ANDROID_NS, "foregroundServiceType"));
        assertNotNull("the media browser action must stay",
                findAction(media, "android.media.browse.MediaBrowserService"));

        Element receiver = findByName(manifest.getElementsByTagName("receiver"),
                "androidx.media.session.MediaButtonReceiver");
        assertNotNull("the media button receiver must stay", receiver);
        assertNotNull("the media button filter must stay",
                findAction(receiver, "android.intent.action.MEDIA_BUTTON"));
    }

    private static Element findByName(NodeList nodes, String name) {
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (name.equals(expand(element.getAttributeNS(ANDROID_NS, "name")))) return element;
        }
        return null;
    }

    /** Manifest class names may be relative to the app namespace. */
    private static String expand(String name) {
        return name.startsWith(".") ? NAMESPACE + name : name;
    }

    private static Element findAction(Element parent, String actionName) {
        NodeList actions = parent.getElementsByTagName("action");
        for (int i = 0; i < actions.getLength(); i++) {
            Element action = (Element) actions.item(i);
            if (actionName.equals(action.getAttributeNS(ANDROID_NS, "name"))) return action;
        }
        return null;
    }

    private static Document parse(File file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(file);
    }

    private static File resource(String path) {
        File module = new File(".").getAbsoluteFile();
        File direct = new File(module, path);
        if (direct.isFile()) return direct;
        return new File(module, "app/" + path);
    }
}
