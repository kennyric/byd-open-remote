package com.bydwatch.companion.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.util.DisplayMetrics;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import androidx.core.widget.NestedScrollView;

import com.bydwatch.companion.R;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Guards the two-pane Controls spread: the 600dp threshold, the weighted columns, the single
 * action scroll container, the one-pane fallback and the ids that must survive the move.
 */
@RunWith(RobolectricTestRunner.class)
public class AdaptiveControlsLayoutTest {

    private Context themeContext;
    private View root;
    private View paneRoot;
    private View stateColumn;
    private View actionColumn;
    private View rootScroll;

    @Before
    public void setUp() {
        themeContext = new ContextThemeWrapper(
                RuntimeEnvironment.getApplication(), R.style.Theme_BydWatch);
        root = LayoutInflater.from(themeContext).inflate(R.layout.activity_main, null);
        paneRoot = root.findViewById(R.id.controlsPaneRoot);
        stateColumn = root.findViewById(R.id.controlsStateColumn);
        actionColumn = root.findViewById(R.id.controlsActionColumn);
        rootScroll = root.findViewById(R.id.rootScroll);

        assertNotNull(paneRoot);
        assertNotNull(stateColumn);
        assertNotNull(actionColumn);
        assertNotNull(rootScroll);
    }

    @Test
    public void thresholdIsSixHundredDp() {
        assertFalse(AdaptiveControlsLayout.shouldUseTwoPane(599));
        assertTrue(AdaptiveControlsLayout.shouldUseTwoPane(600));
        assertTrue(AdaptiveControlsLayout.shouldUseTwoPane(840));
    }

    @Test
    public void innerScrollIsNeededOnlyWhenTheActionContentIsTaller() {
        assertFalse(AdaptiveControlsLayout.needsInnerScroll(199, 200));
        assertTrue(AdaptiveControlsLayout.needsInnerScroll(201, 200));
        assertFalse("equal height fits exactly",
                AdaptiveControlsLayout.needsInnerScroll(200, 200));
    }

    @Test
    public void controlsTileMinHeightIsLargerAtW600Dp() {
        int phone = themeContext.getResources()
                .getDimensionPixelSize(R.dimen.controls_tile_min_height);
        int tablet = width(themeContext, 700).getResources()
                .getDimensionPixelSize(R.dimen.controls_tile_min_height);
        assertTrue("w600dp tile height must be larger (" + tablet + "px vs " + phone + "px)",
                tablet > phone);
    }

    @Test
    public void twoPaneUsesHorizontalWeightedColumnsAndOneActionScroll() {
        AdaptiveControlsLayout.apply(width(700), paneRoot, stateColumn, actionColumn, rootScroll);

        assertEquals(LinearLayout.HORIZONTAL, ((LinearLayout) paneRoot).getOrientation());

        LinearLayout.LayoutParams stateParams =
                (LinearLayout.LayoutParams) stateColumn.getLayoutParams();
        LinearLayout.LayoutParams actionParams =
                (LinearLayout.LayoutParams) actionColumn.getLayoutParams();
        assertEquals(1f, stateParams.weight, 0f);
        assertEquals(1f, actionParams.weight, 0f);
        assertEquals(0, stateParams.width);
        assertEquals(0, actionParams.width);

        View actionScroll = paneRoot.findViewById(R.id.controlsActionScroll);
        assertEquals(View.VISIBLE, actionScroll.getVisibility());
        assertEquals(1, countScrollViews(actionColumn));
        assertEquals("state page must never become a scroll container",
                0, countScrollViews(stateColumn));
        assertTrue("two-pane starts in fit mode until the layout measurement decides",
                rootScroll.isEnabled());
        assertFalse("inner scroll is disabled while the content fits",
                ((NestedScrollView) actionScroll).isNestedScrollingEnabled());

        assertSame(stateColumn, root.findViewById(R.id.cardLocation).getParent());
        assertSame(stateColumn, root.findViewById(R.id.layoutHealthPanel).getParent());
    }

    @Test
    public void onePaneRestoresTheSingleColumnAndClearsWeights() {
        AdaptiveControlsLayout.apply(width(700), paneRoot, stateColumn, actionColumn, rootScroll);
        AdaptiveControlsLayout.apply(width(500), paneRoot, stateColumn, actionColumn, rootScroll);

        assertEquals(LinearLayout.VERTICAL, ((LinearLayout) paneRoot).getOrientation());

        LinearLayout.LayoutParams stateParams =
                (LinearLayout.LayoutParams) stateColumn.getLayoutParams();
        LinearLayout.LayoutParams actionParams =
                (LinearLayout.LayoutParams) actionColumn.getLayoutParams();
        assertEquals(0f, stateParams.weight, 0f);
        assertEquals(0f, actionParams.weight, 0f);
        assertEquals(LinearLayout.LayoutParams.MATCH_PARENT, stateParams.width);
        assertEquals(LinearLayout.LayoutParams.MATCH_PARENT, actionParams.width);

        View actionScroll = paneRoot.findViewById(R.id.controlsActionScroll);
        assertEquals(View.GONE, actionScroll.getVisibility());
        assertTrue("root scroll is the only scroll unit in one-pane", rootScroll.isEnabled());
        assertSame(paneRoot, actionColumn.getParent());
        assertEquals(1, ((LinearLayout) paneRoot).indexOfChild(actionColumn));

        // Both trailing cards are back at the end of the action column, as before.
        assertSame(actionColumn, root.findViewById(R.id.cardLocation).getParent());
        assertSame(actionColumn, root.findViewById(R.id.layoutHealthPanel).getParent());
    }

    @Test
    public void applyingTwiceDoesNotNestOrDuplicateTheScrollContainer() {
        Context wide = width(700);
        AdaptiveControlsLayout.apply(wide, paneRoot, stateColumn, actionColumn, rootScroll);

        View firstScroll = paneRoot.findViewById(R.id.controlsActionScroll);
        int firstCount = countScrollViews(actionColumn);

        AdaptiveControlsLayout.apply(wide, paneRoot, stateColumn, actionColumn, rootScroll);

        assertSame(firstScroll, paneRoot.findViewById(R.id.controlsActionScroll));
        assertEquals(1, countScrollViews(actionColumn));
        assertEquals(firstCount, countScrollViews(actionColumn));
        View primaryRow = (View) paneRoot.findViewById(R.id.btnLock).getParent();
        assertSame(paneRoot.findViewById(R.id.controlsActionScrollContent),
                primaryRow.getParent());
    }

    @Test
    public void everyExistingControlIdSurvivesTheReparenting() {
        int[] ids = {
                R.id.btnLock, R.id.btnUnlock, R.id.btnRefresh,
                R.id.btnAcToggle, R.id.btnAcAdjust,
                R.id.btnLights, R.id.btnHorn,
                R.id.btnVentWindows, R.id.btnCloseWindows,
                R.id.btnBatHeat, R.id.btnSeatHeat, R.id.btnSeatVent
        };
        // Move to two-pane and back; nothing may be dropped on either path.
        AdaptiveControlsLayout.apply(width(700), paneRoot, stateColumn, actionColumn, rootScroll);
        AdaptiveControlsLayout.apply(width(500), paneRoot, stateColumn, actionColumn, rootScroll);
        for (int id : ids) {
            assertNotNull("missing control after the split: " + id, root.findViewById(id));
        }
    }

    @Test
    public void seatVentMatchesPairedButtonWidthAtFoldInnerWidth() {
        // Galaxy Z Fold6 inner display: 794dp at 374dpi = 1856px.
        DisplayMetrics metrics = RuntimeEnvironment.getApplication()
                .getResources().getDisplayMetrics();
        float oldDensity = metrics.density;
        float oldScaledDensity = metrics.scaledDensity;
        int oldDensityDpi = metrics.densityDpi;
        metrics.density = 374f / 160f;
        metrics.scaledDensity = metrics.density;
        metrics.densityDpi = 374;
        try {
            Context foldContext = new ContextThemeWrapper(
                    width(RuntimeEnvironment.getApplication(), 794), R.style.Theme_BydWatch);
            View foldRoot = LayoutInflater.from(foldContext)
                    .inflate(R.layout.activity_main, null);
            AdaptiveControlsLayout.apply(foldContext,
                    foldRoot.findViewById(R.id.controlsPaneRoot),
                    foldRoot.findViewById(R.id.controlsStateColumn),
                    foldRoot.findViewById(R.id.controlsActionColumn),
                    foldRoot.findViewById(R.id.rootScroll));

            int widthPx = 1856;
            int heightPx = 2400;
            foldRoot.measure(
                    View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY));
            foldRoot.layout(0, 0, widthPx, heightPx);

            int seatVent = foldRoot.findViewById(R.id.btnSeatVent).getMeasuredWidth();
            int ventWindows = foldRoot.findViewById(R.id.btnVentWindows).getMeasuredWidth();
            assertTrue("Seat Vent should have a real measured width", seatVent > 0);
            assertTrue("Vent Windows should have a real measured width", ventWindows > 0);
            assertTrue("Seat Vent (" + seatVent + "px) must match Vent Windows ("
                            + ventWindows + "px) within a pixel or two",
                    Math.abs(seatVent - ventWindows) <= 2);
        } finally {
            metrics.density = oldDensity;
            metrics.scaledDensity = oldScaledDensity;
            metrics.densityDpi = oldDensityDpi;
        }
    }

    // ---------------------------------------------------------------- helpers

    private Context width(int widthDp) {
        return width(themeContext, widthDp);
    }

    private static Context width(Context base, int widthDp) {
        Configuration configuration = new Configuration(
                base.getResources().getConfiguration());
        configuration.screenWidthDp = widthDp;
        return base.createConfigurationContext(configuration);
    }

    private static int countScrollViews(View view) {
        int count = view instanceof NestedScrollView ? 1 : 0;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                count += countScrollViews(group.getChildAt(i));
            }
        }
        return count;
    }
}
