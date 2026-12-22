package com.bydwatch.companion.lab;

import android.content.Context;
import android.content.Intent;

import com.bydwatch.companion.ui.ChargingActivity;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class OverdriveControlActivityTest {

    private static final String VIN_A = "TESTVIN000000000A";

    @Test
    public void redirectsToUnifiedChargingWithOverdriveExpanded() {
        Context context = RuntimeEnvironment.getApplication();
        OverdriveControlActivity activity = Robolectric.buildActivity(
                OverdriveControlActivity.class,
                OverdriveControlActivity.intent(context, VIN_A))
                .setup().get();

        assertTrue(activity.isFinishing());
        Intent next = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(next);
        assertEquals(ChargingActivity.class.getName(), next.getComponent().getClassName());
        assertEquals(VIN_A, next.getStringExtra(ChargingActivity.EXTRA_VIN));
        assertTrue(next.getBooleanExtra(ChargingActivity.EXTRA_EXPAND_OVERDRIVE, false));
    }
}
