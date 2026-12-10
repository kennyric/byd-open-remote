package com.bydwatch.companion.ui;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** One authoritative guide link: the published gist, not a README anchor that may not exist yet. */
@RunWith(RobolectricTestRunner.class)
public class AndroidAutoGuideUrlTest {

    private static final String GIST =
            "https://gist.github.com/kennyric/0a31fa9f94f4872b69f6fa17c511715e";

    @Test
    public void theGuideLinkIsThePublishedGist() {
        assertEquals(GIST, AndroidAutoAttributionView.GUIDE_URL);
        assertTrue("the link must be https",
                AndroidAutoAttributionView.GUIDE_URL.startsWith("https://"));
    }
}
