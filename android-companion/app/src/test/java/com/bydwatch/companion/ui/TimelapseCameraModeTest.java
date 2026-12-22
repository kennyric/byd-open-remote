package com.bydwatch.companion.ui;

import android.content.Context;
import android.view.LayoutInflater;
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

@RunWith(RobolectricTestRunner.class)
public class TimelapseCameraModeTest {

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
    }

    private ViewGroup inflateRow() {
        return (ViewGroup) LayoutInflater.from(context)
                .inflate(R.layout.view_timelapse_camera_mode, null);
    }

    @Test
    public void selectorOffersOverviewAndFollowCarWithOverviewDefault() {
        ViewGroup row = inflateRow();

        assertEquals(2, row.getChildCount());
        assertEquals(FollowCamera.Mode.OVERVIEW,
                TimelapseActivity.cameraModeForChip(row.getChildAt(0)));
        assertEquals(FollowCamera.Mode.FOLLOW,
                TimelapseActivity.cameraModeForChip(row.getChildAt(1)));

        TimelapseActivity.applyCameraModeSelection(row, FollowCamera.Mode.OVERVIEW);
        assertEquals(context.getString(R.string.timelapse_camera_overview),
                ((TextView) row.getChildAt(0)).getText().toString());
        assertEquals(context.getString(R.string.timelapse_camera_follow),
                ((TextView) row.getChildAt(1)).getText().toString());
        assertTrue(row.getChildAt(0).isSelected());
        assertFalse(row.getChildAt(1).isSelected());
    }

    @Test
    public void selectionSwitchesAndDisablesCleanly() {
        ViewGroup row = inflateRow();

        TimelapseActivity.applyCameraModeSelection(row, FollowCamera.Mode.FOLLOW);
        assertFalse(row.getChildAt(0).isSelected());
        assertTrue(row.getChildAt(1).isSelected());

        TimelapseActivity.setCameraModeRowEnabled(row, false);
        assertFalse(row.getChildAt(0).isEnabled());
        assertFalse(row.getChildAt(1).isEnabled());

        TimelapseActivity.setCameraModeRowEnabled(row, true);
        assertTrue(row.getChildAt(0).isEnabled());
        assertTrue(row.getChildAt(1).isEnabled());
    }
}
