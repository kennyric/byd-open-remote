package com.bydwatch.companion.ui;

import android.content.Context;

import com.bydwatch.companion.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
@Config(qualifiers = "en")
public class TimelapseStatsTest {

    @Test
    public void legQuantityUsesSingularForOneAndPluralForZeroOrTwo() {
        Context context = RuntimeEnvironment.getApplication();

        assertEquals("1 leg", context.getResources().getQuantityString(
                R.plurals.timelapse_legs, 1, 1));
        assertEquals("0 legs", context.getResources().getQuantityString(
                R.plurals.timelapse_legs, 0, 0));
        assertEquals("2 legs", context.getResources().getQuantityString(
                R.plurals.timelapse_legs, 2, 2));
    }

    @Test
    public void composedStatsLineKeepsTheMiddleDotSeparators() {
        Context context = RuntimeEnvironment.getApplication();

        assertEquals("12 km · 34 min · 1 leg",
                TimelapseActivity.formatStats(context, 12, 34, 1));
        assertEquals("12 km · 34 min · 2 legs",
                TimelapseActivity.formatStats(context, 12, 34, 2));
    }
}
