package com.bydwatch.companion.ui;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class TimelapsePreviewTest {

    @Test
    public void previewDrawsNoCardAndNoMask() throws Exception {
        String source = read("src/main/java/com/bydwatch/companion/ui/TimelapseActivity.java");

        assertFalse(source.contains("PreviewOverlayView"));
        assertFalse(source.contains("OverlayPreviewView"));
        assertFalse(source.contains("drawCard"));
        assertFalse(source.contains("drawEndCard"));
        assertFalse(source.contains("previewMaskColor"));
        assertFalse(source.contains("fitPreviewFrame"));
        assertFalse(source.contains("PreviewFit"));
        assertFalse(source.contains("0x66000000"));
        assertFalse(source.contains("0xFFE7F2EC"));
        assertFalse(source.contains("0xFFF4F6F5"));
        assertFalse(source.contains("0xFFC4CEC8"));
        assertFalse("preview must not scale the export card",
                source.contains("CARD_HEIGHT_PX"));
    }

    @Test
    public void previewBottomPaddingIsSheetPlusMarginOnly() throws Exception {
        assertEquals(812, TimelapseActivity.previewBottomPadding(800, 12));
        assertEquals(0, TimelapseActivity.previewBottomPadding(-10, 0));

        String source = read("src/main/java/com/bydwatch/companion/ui/TimelapseActivity.java");
        assertTrue(source.contains("previewBottomPadding(sheet.getHeight(), dp(12))"));
        assertTrue("sheet height changes must refit",
                source.contains("sheet.addOnLayoutChangeListener"));
        assertTrue(source.contains("applyViewportPadding();"));
        assertTrue("route resolution must refit", source.contains("surface.fit(route)"));
        assertTrue("resolved polyline must refit", source.contains("surface.fit(polyline)"));
    }

    private static String read(String relative) throws Exception {
        File file = new File(relative);
        if (!file.isFile()) file = new File("app/" + relative);
        assertTrue("missing " + relative, file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
