package com.bydwatch.companion.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.bydwatch.companion.R;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Guards the preview-speed row: every duration is an always-visible chip, so no tap can cycle past
 * the speed the driver wanted.
 */
@RunWith(RobolectricTestRunner.class)
public class TimelapseSpeedRowTest {

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
    }

    private ViewGroup inflateRow() {
        return (ViewGroup) LayoutInflater.from(context)
                .inflate(R.layout.view_timelapse_speed, null);
    }

    private static String label(ViewGroup row, int index) {
        return ((TextView) row.getChildAt(index)).getText().toString();
    }

    @Test
    public void theRowOffersEveryDurationAsItsOwnChip() {
        ViewGroup row = inflateRow();

        assertEquals(4, row.getChildCount());
        assertEquals(5, TimelapseActivity.previewSecondsForChip(row.getChildAt(0)));
        assertEquals(10, TimelapseActivity.previewSecondsForChip(row.getChildAt(1)));
        assertEquals(15, TimelapseActivity.previewSecondsForChip(row.getChildAt(2)));
        assertEquals(30, TimelapseActivity.previewSecondsForChip(row.getChildAt(3)));
    }

    @Test
    public void everyChipLabelsItsOwnSeconds() {
        ViewGroup row = inflateRow();

        TimelapseActivity.applyPreviewSpeedSelection(row, 15);

        assertEquals("5s", label(row, 0));
        assertEquals("10s", label(row, 1));
        assertEquals("15s", label(row, 2));
        assertEquals("30s", label(row, 3));
    }

    @Test
    public void onlyTheChosenDurationIsSelected() {
        ViewGroup row = inflateRow();

        TimelapseActivity.applyPreviewSpeedSelection(row, 30);

        assertFalse(row.getChildAt(0).isSelected());
        assertFalse(row.getChildAt(1).isSelected());
        assertFalse(row.getChildAt(2).isSelected());
        assertTrue(row.getChildAt(3).isSelected());

        TimelapseActivity.applyPreviewSpeedSelection(row, 5);

        assertTrue(row.getChildAt(0).isSelected());
        assertFalse(row.getChildAt(3).isSelected());
    }

    @Test
    public void theRowCannotBeTappedUntilTheJourneyFinishesLoading() {
        ViewGroup row = inflateRow();

        TimelapseActivity.setSpeedRowEnabled(row, false);

        for (int i = 0; i < row.getChildCount(); i++) {
            assertFalse("chip " + i + " stayed tappable while loading", row.getChildAt(i).isEnabled());
        }

        TimelapseActivity.setSpeedRowEnabled(row, true);

        for (int i = 0; i < row.getChildCount(); i++) {
            assertTrue("chip " + i + " stayed disabled after loading", row.getChildAt(i).isEnabled());
        }
    }

    @Test
    public void anUnavailableStoredDurationFallsBackToFifteenSeconds() {
        assertEquals(30, TimelapseActivity.normalizePreviewDurationSeconds(30));
        assertEquals(5, TimelapseActivity.normalizePreviewDurationSeconds(5));
        assertEquals(15, TimelapseActivity.normalizePreviewDurationSeconds(7));
        assertEquals(15, TimelapseActivity.normalizePreviewDurationSeconds(0));
        assertEquals(15, TimelapseActivity.normalizePreviewDurationSeconds(-30));
    }
}
