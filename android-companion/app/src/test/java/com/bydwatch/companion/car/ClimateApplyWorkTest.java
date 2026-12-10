package com.bydwatch.companion.car;

import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkRequest;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** When the foreground start is refused, the command rides an expedited one-off work request. */
@RunWith(RobolectricTestRunner.class)
public class ClimateApplyWorkTest {

    @Test
    public void theFallbackIsExpeditedAndCarriesTheSerializedCommand() {
        String json = "{\"id\":\"media_1\",\"action\":\"ac_on\",\"fanLevel\":4}";

        WorkRequest request = ClimateApplyWork.request(json);

        assertTrue(request instanceof OneTimeWorkRequest);
        assertEquals(ClimateApplyWorker.class.getName(),
                request.getWorkSpec().workerClassName);
        assertEquals(json, request.getWorkSpec().input
                .getString(ClimateApplyWork.KEY_PAYLOAD));
        assertTrue("expedited so it is not deferred by Doze",
                request.getWorkSpec().expedited);
    }
}
