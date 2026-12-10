package com.bydwatch.companion;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class NetworkSecurityConfigTest {

    @Test
    public void mainConfigIsStrictAndDebugAllowsCleartext() throws Exception {
        String main = read("src/main/res/xml/network_security_config.xml");
        String debug = read("src/debug/res/xml/network_security_config.xml");

        assertTrue(main.contains("cleartextTrafficPermitted=\"false\""));
        assertFalse("main config must not permit cleartext",
                main.contains("cleartextTrafficPermitted=\"true\""));
        assertTrue("debug lab needs cleartext",
                debug.contains("cleartextTrafficPermitted=\"true\""));
    }

    @Test
    public void bothConfigsTrustOnlySystemAnchors() throws Exception {
        for (String path : new String[]{
                "src/main/res/xml/network_security_config.xml",
                "src/debug/res/xml/network_security_config.xml"}) {
            String xml = read(path);
            assertTrue(path + " must use system anchors", xml.contains("<certificates src=\"system\" />"));
            assertFalse(path + " must not trust user certificates", xml.contains("src=\"user\""));
        }
    }

    private static String read(String relative) throws Exception {
        File file = new File(relative);
        if (!file.isFile()) file = new File("app/" + relative);
        assertTrue("missing " + relative, file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
