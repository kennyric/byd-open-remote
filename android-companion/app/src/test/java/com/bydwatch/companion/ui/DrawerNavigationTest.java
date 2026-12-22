package com.bydwatch.companion.ui;

import android.content.Intent;
import android.os.SystemClock;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import androidx.core.graphics.Insets;
import androidx.core.view.GravityCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.recyclerview.widget.RecyclerView;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.battery.BatteryActivity;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.BydRepositoryTest;
import com.bydwatch.companion.lab.AdvancedActivity;
import com.bydwatch.companion.lab.CarWebActivity;
import com.google.android.material.internal.NavigationMenuItemView;
import com.google.android.material.navigation.NavigationView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DrawerNavigationTest {

    private static final String VIN_A = "TESTVIN000000000A";

    private BydRepositoryTest.InMemoryConfigStore store;

    @Before
    public void setUp() {
        store = new BydRepositoryTest.InMemoryConfigStore();
        store.setUsername("driver@example.com");
        store.setPassword("ValidPass123");
        store.setPin("123456");
        store.setRegion("id");
        store.setVin(VIN_A);
        BydRepositoryTest.FakeBydGateway gateway = new BydRepositoryTest.FakeBydGateway();
        BydRepository repository = new BydRepository(gateway, store);
        BydWatchApp.setTestDependencies(store, gateway, repository);
    }

    @After
    public void tearDown() {
        BydWatchApp.resetForTesting();
    }

    private MainActivity launch() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        ShadowLooper.idleMainLooper();
        return activity;
    }

    private static void openDrawerFully(DrawerLayout drawer) {
        drawer.openDrawer(GravityCompat.START);
        for (int i = 0; i < 30 && !drawer.isDrawerOpen(GravityCompat.START); i++) {
            ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
            drawer.computeScroll();
        }
        ShadowLooper.idleMainLooper();
    }

    private static void closeDrawerFully(DrawerLayout drawer) {
        drawer.closeDrawer(GravityCompat.START);
        for (int i = 0; i < 30 && drawer.isDrawerOpen(GravityCompat.START); i++) {
            ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
            drawer.computeScroll();
        }
        ShadowLooper.idleMainLooper();
    }

    @Test
    public void topLevelDrawerStartsWithFiveVisibleDestinationsAndMoreCollapsed() {
        MainActivity activity = launch();
        NavigationView nav = activity.findViewById(R.id.navView);
        Menu menu = nav.getMenu();

        assertEquals(R.id.nav_controls, menu.getItem(0).getItemId());
        assertEquals(R.id.nav_charging, menu.getItem(1).getItemId());
        assertEquals(R.id.nav_battery, menu.getItem(2).getItemId());
        assertEquals(R.id.nav_settings, menu.getItem(3).getItemId());
        assertEquals(R.id.nav_more, menu.getItem(4).getItemId());
        assertEquals(R.id.nav_car_web, menu.getItem(5).getItemId());
        assertEquals(R.id.nav_watch_bridge, menu.getItem(6).getItemId());
        assertEquals(R.id.nav_check_update, menu.getItem(7).getItemId());
        assertEquals(R.id.nav_support, menu.getItem(8).getItemId());

        for (int i = 0; i < 5; i++) {
            assertTrue("top row must be visible: " + i, menu.getItem(i).isVisible());
        }
        for (int i = 5; i < 9; i++) {
            assertFalse("more child must start hidden: " + i, menu.getItem(i).isVisible());
        }
        assertFalse(activity.isMoreExpanded());
        assertTrue(menu.findItem(R.id.nav_controls).isChecked());
        assertFalse(menu.findItem(R.id.nav_more).isChecked());

        View actionView = menu.findItem(R.id.nav_more).getActionView();
        assertNotNull(actionView);
        ImageView chevron = actionView.findViewById(R.id.ivNavMoreChevron);
        assertNotNull(chevron);
        assertEquals(0f, chevron.getRotation(), 0.01f);
    }

    @Test
    public void moreExpandsInlinePreservesTopEntriesSelectionAndGates() {
        MainActivity activity = launch();
        NavigationView nav = activity.findViewById(R.id.navView);
        Menu menu = nav.getMenu();

        // Tap More while OverDrive and Watch gates are off.
        menu.performIdentifierAction(R.id.nav_more, 0);
        ShadowLooper.idleMainLooper();

        assertTrue(activity.isMoreExpanded());
        assertEquals(MainActivity.DrawerMenuLevel.ROOT, activity.getDrawerMenuLevel());
        for (int i = 0; i < 5; i++) {
            assertTrue("top row must stay visible when More expands: " + i,
                    menu.getItem(i).isVisible());
        }
        assertTrue("current page selection must remain unchanged",
                menu.findItem(R.id.nav_controls).isChecked());
        assertFalse("More is a disclosure toggle, not a checked page",
                menu.findItem(R.id.nav_more).isChecked());
        assertEquals(180f,
                menu.findItem(R.id.nav_more).getActionView()
                        .findViewById(R.id.ivNavMoreChevron).getRotation(),
                0.01f);

        // Gates preserved.
        assertFalse(menu.findItem(R.id.nav_car_web).isVisible());
        assertFalse(menu.findItem(R.id.nav_watch_bridge).isVisible());
        assertTrue(menu.findItem(R.id.nav_check_update).isVisible());
        assertTrue(menu.findItem(R.id.nav_support).isVisible());

        // Enable both gates and verify they appear inline under More.
        store.setShowOverdriveMenu(true);
        store.setShowWatchBridgeMenu(true);
        activity.showDrawerMenu(MainActivity.DrawerMenuLevel.ROOT);
        ShadowLooper.idleMainLooper();
        assertTrue(menu.findItem(R.id.nav_car_web).isVisible());
        assertTrue(menu.findItem(R.id.nav_watch_bridge).isVisible());

        // Tap More again to collapse inline.
        menu.performIdentifierAction(R.id.nav_more, 0);
        ShadowLooper.idleMainLooper();

        assertFalse(activity.isMoreExpanded());
        assertFalse(menu.findItem(R.id.nav_more).isChecked());
        assertTrue(menu.findItem(R.id.nav_controls).isChecked());
        for (int i = 5; i < 9; i++) {
            assertFalse(menu.getItem(i).isVisible());
        }
        assertEquals(0f,
                menu.findItem(R.id.nav_more).getActionView()
                        .findViewById(R.id.ivNavMoreChevron).getRotation(),
                0.01f);
    }

    @Test
    public void moreRowHasAccessibilityExpandCollapseAndChildrenAreIndented() {
        store.setShowOverdriveMenu(true);
        store.setShowWatchBridgeMenu(true);
        MainActivity activity = launch();
        DrawerLayout drawer = activity.findViewById(R.id.drawerLayout);
        NavigationView nav = activity.findViewById(R.id.navView);
        openDrawerFully(drawer);

        activity.setMoreExpanded(true);
        nav.measure(
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY));
        nav.layout(0, 0, 800, 1600);
        ShadowLooper.idleMainLooper();

        RecyclerView rv = null;
        for (int i = 0; i < nav.getChildCount(); i++) {
            if (nav.getChildAt(i) instanceof RecyclerView) {
                rv = (RecyclerView) nav.getChildAt(i);
                break;
            }
        }
        assertNotNull(rv);
        rv.measure(
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY));
        rv.layout(0, 0, 800, 1600);
        ShadowLooper.idleMainLooper();

        NavigationMenuItemView moreRow = null;
        int minPx = Math.round(44 * activity.getResources().getDisplayMetrics().density);
        int foundChildren = 0;
        for (int i = 0; i < rv.getChildCount(); i++) {
            View child = rv.getChildAt(i);
            if (!(child instanceof NavigationMenuItemView)) continue;
            NavigationMenuItemView itemView = (NavigationMenuItemView) child;
            int id = itemView.getItemData().getItemId();
            assertTrue("row must meet 44dp min target", itemView.getMinimumHeight() >= minPx
                    || itemView.getHeight() >= minPx);
            int marginStart = ((ViewGroup.MarginLayoutParams) itemView.getLayoutParams()).getMarginStart();
            if (id == R.id.nav_more) {
                moreRow = itemView;
                assertEquals(0, marginStart);
            } else if (id == R.id.nav_car_web || id == R.id.nav_watch_bridge
                    || id == R.id.nav_check_update || id == R.id.nav_support) {
                foundChildren++;
                assertTrue("more child must be indented: " + id, marginStart > 0);
            } else {
                assertEquals("primary row must not be indented: " + id, 0, marginStart);
            }
        }
        assertEquals(4, foundChildren);
        assertNotNull(moreRow);
        assertTrue("More row must show activated tonal state while expanded",
                moreRow.isActivated());
        assertTrue("More row must use InsetDrawable tonal pill while expanded",
                moreRow.getBackground() instanceof android.graphics.drawable.InsetDrawable);

        AccessibilityNodeInfoCompat expandedInfo = AccessibilityNodeInfoCompat.obtain();
        ViewCompat.onInitializeAccessibilityNodeInfo(moreRow, expandedInfo);
        assertTrue(hasAction(expandedInfo, AccessibilityNodeInfoCompat.ACTION_COLLAPSE));

        assertTrue(ViewCompat.performAccessibilityAction(
                moreRow, AccessibilityNodeInfoCompat.ACTION_COLLAPSE, null));
        assertFalse(activity.isMoreExpanded());
        assertFalse("More row must clear activated tonal state when collapsed",
                moreRow.isActivated());

        AccessibilityNodeInfoCompat collapsedInfo = AccessibilityNodeInfoCompat.obtain();
        ViewCompat.onInitializeAccessibilityNodeInfo(moreRow, collapsedInfo);
        assertTrue(hasAction(collapsedInfo, AccessibilityNodeInfoCompat.ACTION_EXPAND));
    }

    private static boolean hasAction(AccessibilityNodeInfoCompat info, int actionId) {
        for (AccessibilityNodeInfoCompat.AccessibilityActionCompat action : info.getActionList()) {
            if (action.getId() == actionId) return true;
        }
        return false;
    }

    @Test
    public void settingsSubmenuRemainsUnchangedAndTopLevelRoutesWork() {
        store.setShowOverdriveMenu(true);
        store.setShowWatchBridgeMenu(true);
        MainActivity activity = launch();
        NavigationView nav = activity.findViewById(R.id.navView);

        activity.showDrawerMenu(MainActivity.DrawerMenuLevel.SETTINGS);
        Menu settings = nav.getMenu();
        assertEquals(R.id.nav_drawer_back, settings.getItem(0).getItemId());
        assertEquals(R.id.nav_account, settings.getItem(1).getItemId());
        assertEquals(R.id.nav_preferences, settings.getItem(2).getItemId());
        assertEquals(R.id.nav_advanced, settings.getItem(3).getItemId());
        assertTrue(settings.findItem(R.id.nav_advanced).isVisible());

        // Back from settings returns to ROOT.
        settings.performIdentifierAction(R.id.nav_drawer_back, 0);
        assertEquals(MainActivity.DrawerMenuLevel.ROOT, activity.getDrawerMenuLevel());

        MenuItem charging = nav.getMenu().findItem(R.id.nav_charging);
        nav.getMenu().performIdentifierAction(charging.getItemId(), 0);
        Intent chargingIntent = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(chargingIntent);
        assertEquals(ChargingActivity.class.getName(), chargingIntent.getComponent().getClassName());
        assertEquals(VIN_A, chargingIntent.getStringExtra(ChargingActivity.EXTRA_VIN));

        nav.getMenu().performIdentifierAction(R.id.nav_battery, 0);
        Intent batteryIntent = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(batteryIntent);
        assertEquals(BatteryActivity.class.getName(), batteryIntent.getComponent().getClassName());

        activity.showDrawerMenu(MainActivity.DrawerMenuLevel.SETTINGS);
        nav.getMenu().performIdentifierAction(R.id.nav_account, 0);
        assertEquals(View.VISIBLE, activity.findViewById(R.id.cardAccount).getVisibility());

        activity.showDrawerMenu(MainActivity.DrawerMenuLevel.SETTINGS);
        nav.getMenu().performIdentifierAction(R.id.nav_preferences, 0);
        assertEquals(View.VISIBLE, activity.findViewById(R.id.cardPreferences).getVisibility());

        activity.showDrawerMenu(MainActivity.DrawerMenuLevel.SETTINGS);
        nav.getMenu().performIdentifierAction(R.id.nav_advanced, 0);
        Intent advIntent = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(advIntent);
        assertEquals(AdvancedActivity.class.getName(), advIntent.getComponent().getClassName());
        assertEquals(VIN_A, advIntent.getStringExtra(AdvancedActivity.EXTRA_VIN));

        // Expand More inline for the remaining 4 items.
        nav.getMenu().performIdentifierAction(R.id.nav_more, 0);
        nav.getMenu().performIdentifierAction(R.id.nav_watch_bridge, 0);
        assertEquals(View.VISIBLE, activity.findViewById(R.id.cardBridge).getVisibility());
        assertFalse("Watch bridge page collapses More on close", activity.isMoreExpanded());
        assertFalse("More must not stay tonal while collapsed",
                nav.getMenu().findItem(R.id.nav_more).isChecked());

        nav.getMenu().performIdentifierAction(R.id.nav_more, 0);
        assertTrue("watch bridge stays selected when More re-expands",
                nav.getMenu().findItem(R.id.nav_watch_bridge).isChecked());
        nav.getMenu().performIdentifierAction(R.id.nav_car_web, 0);
        Intent webIntent = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(webIntent);
        assertEquals(CarWebActivity.class.getName(), webIntent.getComponent().getClassName());
        assertEquals(VIN_A, webIntent.getStringExtra(CarWebActivity.EXTRA_VIN));

        nav.getMenu().performIdentifierAction(R.id.nav_more, 0);
        nav.getMenu().performIdentifierAction(R.id.nav_support, 0);
        Intent supportIntent = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(supportIntent);
        assertEquals(Intent.ACTION_VIEW, supportIntent.getAction());
        assertEquals(activity.getString(R.string.support_url), supportIntent.getDataString());
    }

    @Test
    public void androidBackCollapsesMoreFirstThenClosesDrawerAndReopenResets() {
        MainActivity activity = launch();
        DrawerLayout drawer = activity.findViewById(R.id.drawerLayout);
        NavigationView nav = activity.findViewById(R.id.navView);

        openDrawerFully(drawer);
        assertTrue(drawer.isDrawerOpen(GravityCompat.START));

        // Settings submenu Back -> ROOT -> Close
        nav.getMenu().performIdentifierAction(R.id.nav_settings, 0);
        assertEquals(MainActivity.DrawerMenuLevel.SETTINGS, activity.getDrawerMenuLevel());
        activity.getOnBackPressedDispatcher().onBackPressed();
        ShadowLooper.idleMainLooper();
        assertEquals(MainActivity.DrawerMenuLevel.ROOT, activity.getDrawerMenuLevel());
        assertTrue(drawer.isDrawerOpen(GravityCompat.START));

        // Inline More Back -> collapses More -> keeps drawer open -> second Back closes drawer.
        nav.getMenu().performIdentifierAction(R.id.nav_more, 0);
        assertTrue(activity.isMoreExpanded());
        assertTrue(nav.getMenu().findItem(R.id.nav_controls).isChecked());

        activity.getOnBackPressedDispatcher().onBackPressed();
        ShadowLooper.idleMainLooper();
        assertFalse("first Back collapses More", activity.isMoreExpanded());
        assertFalse(nav.getMenu().findItem(R.id.nav_more).isChecked());
        assertTrue("current page selection unchanged",
                nav.getMenu().findItem(R.id.nav_controls).isChecked());
        assertTrue("drawer stays open after collapsing More",
                drawer.isDrawerOpen(GravityCompat.START));

        activity.getOnBackPressedDispatcher().onBackPressed();
        for (int i = 0; i < 30 && drawer.isDrawerOpen(GravityCompat.START); i++) {
            ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
            drawer.computeScroll();
        }
        assertFalse("second Back closes drawer", drawer.isDrawerOpen(GravityCompat.START));

        // Expand then close via drawer swipe/API -> reopening resets More to collapsed.
        openDrawerFully(drawer);
        nav.getMenu().performIdentifierAction(R.id.nav_more, 0);
        assertTrue(activity.isMoreExpanded());
        closeDrawerFully(drawer);
        assertFalse("closing drawer resets More", activity.isMoreExpanded());
        openDrawerFully(drawer);
        assertFalse("reopening drawer starts collapsed", activity.isMoreExpanded());
        assertTrue(nav.getMenu().findItem(R.id.nav_controls).isChecked());
    }

    @Test
    public void drawerHeaderAppliesTopInsetOnceIncludingCutoutAndZeroInset() {
        MainActivity activity = launch();
        NavigationView nav = activity.findViewById(R.id.navView);
        View header = nav.getHeaderView(0);
        View logoCard = header.findViewById(R.id.drawerHeaderLogoCard);
        assertNotNull(logoCard);

        int basePaddingTop = header.getPaddingTop();
        int expectedBase = Math.round(16 * activity.getResources().getDisplayMetrics().density);
        assertEquals(expectedBase, basePaddingTop);

        // Synthetic status-bar inset (e.g. 96px).
        WindowInsetsCompat statusInsets = new WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 96, 0, 0))
                .build();
        ViewCompat.dispatchApplyWindowInsets(nav, statusInsets);
        measureAndLayout(header, 720, 400);
        assertEquals(basePaddingTop + 96, header.getPaddingTop());
        assertTrue("logo card must sit below status-bar inset + breathing space",
                logoCard.getTop() >= 96 + basePaddingTop);

        // Dispatch same insets repeatedly -> must NOT stack/double inset.
        ViewCompat.dispatchApplyWindowInsets(nav, statusInsets);
        ViewCompat.dispatchApplyWindowInsets(nav, statusInsets);
        assertEquals(basePaddingTop + 96, header.getPaddingTop());

        // Cutout deeper than status bar uses the larger safe top inset.
        WindowInsetsCompat cutoutInsets = new WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 72, 0, 0))
                .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(0, 120, 0, 0))
                .build();
        ViewCompat.dispatchApplyWindowInsets(header, cutoutInsets);
        measureAndLayout(header, 720, 400);
        assertEquals(basePaddingTop + 120, header.getPaddingTop());
        assertTrue(logoCard.getTop() >= 120 + basePaddingTop);

        // Non-edge-to-edge zero inset restores baseline padding cleanly.
        WindowInsetsCompat zeroInsets = new WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 0, 0, 0))
                .build();
        ViewCompat.dispatchApplyWindowInsets(header, zeroInsets);
        measureAndLayout(header, 720, 400);
        assertEquals(basePaddingTop, header.getPaddingTop());
        assertEquals(basePaddingTop, logoCard.getTop());
    }

    @Test
    public void realTouchOnSettingsFirstOpensSettingsAndDoesNotOpenMore() {
        store.setShowOverdriveMenu(true);
        store.setShowWatchBridgeMenu(true);
        MainActivity activity = launch();
        DrawerLayout drawer = activity.findViewById(R.id.drawerLayout);
        NavigationView nav = activity.findViewById(R.id.navView);
        openDrawerFully(drawer);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);

        RecyclerView rv = findMenuRecycler(nav);
        assertNotNull(rv);

        // Verify all 5 rows are strictly ordered, non-overlapping, and match their labels.
        int[] expectedIds = {
                R.id.nav_controls, R.id.nav_charging, R.id.nav_battery,
                R.id.nav_settings, R.id.nav_more
        };
        int[] expectedLabels = {
                R.string.nav_controls, R.string.nav_charging, R.string.nav_battery_history,
                R.string.nav_settings, R.string.nav_more
        };
        int prevBottom = Integer.MIN_VALUE;
        for (int i = 0; i < expectedIds.length; i++) {
            NavigationMenuItemView row = findRowByItemId(rv, expectedIds[i]);
            assertNotNull("Row missing for id index " + i, row);
            TextView tv = row.findViewById(com.google.android.material.R.id.design_menu_item_text);
            assertNotNull(tv);
            assertEquals("Label mismatch for row " + i,
                    activity.getString(expectedLabels[i]), tv.getText().toString());
            assertTrue("Row " + i + " overlaps previous row (prevBottom=" + prevBottom
                    + ", top=" + row.getTop() + ")", row.getTop() >= prevBottom);
            assertTrue("Row " + i + " has positive height", row.getHeight() > 0);
            prevBottom = row.getBottom();
            if (expectedIds[i] == R.id.nav_more) {
                View chevron = row.findViewById(R.id.ivNavMoreChevron);
                assertNotNull(chevron);
                assertFalse("chevron must not be clickable", chevron.isClickable());
                View actionArea = row.findViewById(com.google.android.material.R.id.design_menu_item_action_area);
                assertNotNull(actionArea);
                assertFalse("action area must not be clickable", actionArea.isClickable());
                assertTrue("text and action area must not overlap in LTR",
                        tv.getRight() <= actionArea.getLeft());
            }
        }

        // Tap Settings text directly (first interaction after drawer open).
        NavigationMenuItemView settingsRow = findRowByItemId(rv, R.id.nav_settings);
        TextView settingsText = settingsRow.findViewById(com.google.android.material.R.id.design_menu_item_text);
        tapViewCenter(drawer, settingsText);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);

        assertEquals(MainActivity.DrawerMenuLevel.SETTINGS, activity.getDrawerMenuLevel());
        assertFalse(activity.isMoreExpanded());
        List<Integer> settingsIds = listBoundRowIds(rv);
        assertEquals(4, settingsIds.size());
        assertEquals(Integer.valueOf(R.id.nav_drawer_back), settingsIds.get(0));
        assertEquals(Integer.valueOf(R.id.nav_account), settingsIds.get(1));
        assertEquals(Integer.valueOf(R.id.nav_preferences), settingsIds.get(2));
        assertEquals(Integer.valueOf(R.id.nav_advanced), settingsIds.get(3));

        // Tap Back row -> returns to ROOT with 5 rows in order.
        NavigationMenuItemView backRow = findRowByItemId(rv, R.id.nav_drawer_back);
        tapViewCenter(drawer, backRow);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);

        assertEquals(MainActivity.DrawerMenuLevel.ROOT, activity.getDrawerMenuLevel());
        assertFalse(activity.isMoreExpanded());
        List<Integer> rootIds = listBoundRowIds(rv);
        assertEquals(5, rootIds.size());
        for (int i = 0; i < expectedIds.length; i++) {
            assertEquals(Integer.valueOf(expectedIds[i]), rootIds.get(i));
        }

        // Check More chevron and Settings text didn't get swapped or corrupted after Back.
        settingsRow = findRowByItemId(rv, R.id.nav_settings);
        NavigationMenuItemView moreRow = findRowByItemId(rv, R.id.nav_more);
        assertNotNull(settingsRow);
        assertNotNull(moreRow);
        assertNullOrHiddenActionArea(settingsRow);
        assertNotNull(moreRow.findViewById(R.id.ivNavMoreChevron));
    }

    private static void assertNullOrHiddenActionArea(NavigationMenuItemView row) {
        View actionArea = row.findViewById(com.google.android.material.R.id.design_menu_item_action_area);
        if (actionArea instanceof ViewGroup) {
            assertEquals("recycled non-More row must have no action children",
                    0, ((ViewGroup) actionArea).getChildCount());
        }
    }

    @Test
    public void realTouchOnSettingsMoreTextAndChevronRoutesAndUpdatesBoundRows() {
        store.setShowOverdriveMenu(true);
        store.setShowWatchBridgeMenu(true);
        MainActivity activity = launch();
        DrawerLayout drawer = activity.findViewById(R.id.drawerLayout);
        NavigationView nav = activity.findViewById(R.id.navView);
        openDrawerFully(drawer);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);

        RecyclerView rv = findMenuRecycler(nav);
        assertNotNull(rv);

        // Verify initial bound rows are non-overlapping and match labels.
        NavigationMenuItemView settingsRow = findRowByTitle(rv, activity.getString(R.string.nav_settings));
        NavigationMenuItemView moreRow = findRowByTitle(rv, activity.getString(R.string.nav_more));
        assertNotNull("Settings row must be bound", settingsRow);
        assertNotNull("More row must be bound", moreRow);
        assertEquals(R.id.nav_settings, settingsRow.getItemData().getItemId());
        assertEquals(R.id.nav_more, moreRow.getItemData().getItemId());
        assertTrue("Settings must sit strictly above More without overlap",
                settingsRow.getBottom() <= moreRow.getTop());

        TextView settingsText = settingsRow.findViewById(com.google.android.material.R.id.design_menu_item_text);
        TextView moreText = moreRow.findViewById(com.google.android.material.R.id.design_menu_item_text);
        View moreChevron = moreRow.findViewById(R.id.ivNavMoreChevron);
        assertNotNull(settingsText);
        assertNotNull(moreText);
        assertNotNull(moreChevron);

        // 1. Tap More text -> expands inline and ACTUALLY BINDS the 4 child rows.
        tapViewCenter(drawer, moreText);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        assertEquals(MainActivity.DrawerMenuLevel.ROOT, activity.getDrawerMenuLevel());
        assertTrue("tapping More text must expand More", activity.isMoreExpanded());
        List<Integer> expandedIds = listBoundRowIds(rv);
        assertTrue("tapping More text must bind Check updates row; actual=" + expandedIds,
                expandedIds.contains(R.id.nav_check_update));
        assertTrue("tapping More text must bind Support row; actual=" + expandedIds,
                expandedIds.contains(R.id.nav_support));
        assertTrue("tapping More text must bind OverDrive row; actual=" + expandedIds,
                expandedIds.contains(R.id.nav_car_web));
        assertTrue("tapping More text must bind Watch Bridge row; actual=" + expandedIds,
                expandedIds.contains(R.id.nav_watch_bridge));

        // 2. Tap More chevron -> collapses inline and ACTUALLY REMOVES the 4 child rows.
        moreRow = findRowByItemId(rv, R.id.nav_more);
        assertNotNull(moreRow);
        moreChevron = moreRow.findViewById(R.id.ivNavMoreChevron);
        assertNotNull(moreChevron);
        tapViewCenter(drawer, moreChevron);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        assertFalse("tapping More chevron must collapse More", activity.isMoreExpanded());
        List<Integer> collapsedIds = listBoundRowIds(rv);
        assertFalse("collapsing More must remove child rows; actual=" + collapsedIds,
                collapsedIds.contains(R.id.nav_check_update));

        // 3. Tap Settings text -> opens Settings submenu and ACTUALLY BINDS Settings rows.
        settingsRow = findRowByTitle(rv, activity.getString(R.string.nav_settings));
        assertNotNull(settingsRow);
        settingsText = settingsRow.findViewById(com.google.android.material.R.id.design_menu_item_text);
        tapViewCenter(drawer, settingsText);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        assertEquals("tapping Settings text must open Settings submenu",
                MainActivity.DrawerMenuLevel.SETTINGS, activity.getDrawerMenuLevel());
        assertFalse("tapping Settings text must NOT expand More", activity.isMoreExpanded());
        List<Integer> settingsIds = listBoundRowIds(rv);
        assertTrue("tapping Settings text must bind Back row; actual=" + settingsIds,
                settingsIds.contains(R.id.nav_drawer_back));
        assertTrue("tapping Settings text must bind BYD account; actual=" + settingsIds,
                settingsIds.contains(R.id.nav_account));
        assertTrue("tapping Settings text must bind App preferences; actual=" + settingsIds,
                settingsIds.contains(R.id.nav_preferences));
        assertTrue("tapping Settings text must bind OverDrive setup; actual=" + settingsIds,
                settingsIds.contains(R.id.nav_advanced));

        // 4. Tap Back row -> returns to ROOT and ACTUALLY BINDS ROOT rows.
        NavigationMenuItemView backRow = findRowByItemId(rv, R.id.nav_drawer_back);
        assertNotNull(backRow);
        tapViewCenter(drawer, backRow);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        assertEquals(MainActivity.DrawerMenuLevel.ROOT, activity.getDrawerMenuLevel());
        List<Integer> rootIds = listBoundRowIds(rv);
        assertTrue("tapping Back must rebind Settings row; actual=" + rootIds,
                rootIds.contains(R.id.nav_settings));
        assertTrue("tapping Back must rebind More row; actual=" + rootIds,
                rootIds.contains(R.id.nav_more));

        // 5. Tap More text again to expand, then tap Settings while More is expanded.
        moreRow = findRowByItemId(rv, R.id.nav_more);
        assertNotNull(moreRow);
        tapViewCenter(drawer, moreRow.findViewById(com.google.android.material.R.id.design_menu_item_text));
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        assertTrue(activity.isMoreExpanded());
        assertTrue(listBoundRowIds(rv).contains(R.id.nav_check_update));

        settingsRow = findRowByItemId(rv, R.id.nav_settings);
        assertNotNull(settingsRow);
        tapViewCenter(drawer, settingsRow.findViewById(com.google.android.material.R.id.design_menu_item_text));
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        assertEquals(MainActivity.DrawerMenuLevel.SETTINGS, activity.getDrawerMenuLevel());
        assertFalse("opening Settings while More is expanded must collapse More",
                activity.isMoreExpanded());
        assertTrue(listBoundRowIds(rv).contains(R.id.nav_account));
    }

    @Test
    public void realTouchOnMoreWithGatesOffAndHamburgerOpenBindsOnlyUngatedChildren() {
        MainActivity activity = launch();
        DrawerLayout drawer = activity.findViewById(R.id.drawerLayout);
        NavigationView nav = activity.findViewById(R.id.navView);
        RecyclerView rv = findMenuRecycler(nav);
        assertNotNull(rv);

        activity.findViewById(R.id.btnHamburger).performClick();
        for (int i = 0; i < 30 && !drawer.isDrawerOpen(GravityCompat.START); i++) {
            ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
            drawer.computeScroll();
        }
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);

        NavigationMenuItemView moreRow = findRowByItemId(rv, R.id.nav_more);
        assertNotNull(moreRow);
        tapViewCenter(drawer, moreRow.findViewById(com.google.android.material.R.id.design_menu_item_text));
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);

        List<Integer> ids = listBoundRowIds(rv);
        assertTrue(activity.isMoreExpanded());
        assertFalse("OverDrive gate off must stay hidden", ids.contains(R.id.nav_car_web));
        assertFalse("Watch Bridge gate off must stay hidden", ids.contains(R.id.nav_watch_bridge));
        assertTrue("Check updates must bind", ids.contains(R.id.nav_check_update));
        assertTrue("Support must bind", ids.contains(R.id.nav_support));
        assertEquals(7, ids.size());

        // Tap Support row via real touch.
        NavigationMenuItemView supportRow = findRowByItemId(rv, R.id.nav_support);
        assertNotNull(supportRow);
        tapViewCenter(drawer, supportRow);
        ShadowLooper.idleMainLooper();
        Intent supportIntent = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(supportIntent);
        assertEquals(Intent.ACTION_VIEW, supportIntent.getAction());
        assertEquals(activity.getString(R.string.support_url), supportIntent.getDataString());
    }

    @Test
    public void realTouchInRtlDoesNotOverlapOrMisrouteSettingsAndMore() {
        store.setShowOverdriveMenu(true);
        store.setShowWatchBridgeMenu(true);
        MainActivity activity = launch();
        DrawerLayout drawer = activity.findViewById(R.id.drawerLayout);
        NavigationView nav = activity.findViewById(R.id.navView);
        openDrawerFully(drawer);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_RTL);

        RecyclerView rv = findMenuRecycler(nav);
        assertNotNull(rv);

        NavigationMenuItemView settingsRow = findRowByItemId(rv, R.id.nav_settings);
        NavigationMenuItemView moreRow = findRowByItemId(rv, R.id.nav_more);
        assertNotNull(settingsRow);
        assertNotNull(moreRow);
        assertTrue("Settings and More must not overlap in RTL",
                settingsRow.getBottom() <= moreRow.getTop());

        View moreText = moreRow.findViewById(com.google.android.material.R.id.design_menu_item_text);
        View moreChevron = moreRow.findViewById(R.id.ivNavMoreChevron);
        assertNotNull(moreText);
        assertNotNull(moreChevron);

        // Tap More chevron in RTL -> expands and binds children.
        tapViewCenter(drawer, moreChevron);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_RTL);
        assertTrue(activity.isMoreExpanded());
        assertTrue(listBoundRowIds(rv).contains(R.id.nav_check_update));

        // Android BACK collapses More inline first and actually removes bound child rows.
        activity.getOnBackPressedDispatcher().onBackPressed();
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_RTL);
        assertFalse(activity.isMoreExpanded());
        assertTrue(drawer.isDrawerOpen(GravityCompat.START));
        assertFalse(listBoundRowIds(rv).contains(R.id.nav_check_update));

        // Tap Settings text in RTL -> opens Settings submenu.
        settingsRow = findRowByItemId(rv, R.id.nav_settings);
        assertNotNull(settingsRow);
        tapViewCenter(drawer, settingsRow.findViewById(com.google.android.material.R.id.design_menu_item_text));
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_RTL);
        assertEquals(MainActivity.DrawerMenuLevel.SETTINGS, activity.getDrawerMenuLevel());
        assertTrue(listBoundRowIds(rv).contains(R.id.nav_account));
    }

    @Test
    public void realTouchPerformClickOnSettingsAndMoreAfterReopenAndSubmenuRoutes() {
        store.setShowOverdriveMenu(true);
        store.setShowWatchBridgeMenu(true);
        MainActivity activity = launch();
        DrawerLayout drawer = activity.findViewById(R.id.drawerLayout);
        NavigationView nav = activity.findViewById(R.id.navView);
        RecyclerView rv = findMenuRecycler(nav);
        assertNotNull(rv);

        openDrawerFully(drawer);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);

        // Settings -> BYD account via actual bound row clicks.
        NavigationMenuItemView settingsRow = findRowByItemId(rv, R.id.nav_settings);
        assertNotNull(settingsRow);
        settingsRow.performClick();
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        NavigationMenuItemView accountRow = findRowByItemId(rv, R.id.nav_account);
        assertNotNull("BYD account row must be bound after clicking Settings", accountRow);
        accountRow.performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(View.VISIBLE, activity.findViewById(R.id.cardAccount).getVisibility());

        // Reopen -> Settings -> App preferences.
        openDrawerFully(drawer);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        settingsRow = findRowByItemId(rv, R.id.nav_settings);
        assertNotNull(settingsRow);
        settingsRow.performClick();
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        NavigationMenuItemView prefsRow = findRowByItemId(rv, R.id.nav_preferences);
        assertNotNull("App preferences row must be bound after clicking Settings", prefsRow);
        prefsRow.performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(View.VISIBLE, activity.findViewById(R.id.cardPreferences).getVisibility());

        // Reopen -> Settings -> OverDrive setup.
        openDrawerFully(drawer);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        settingsRow = findRowByItemId(rv, R.id.nav_settings);
        assertNotNull(settingsRow);
        settingsRow.performClick();
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        NavigationMenuItemView advRow = findRowByItemId(rv, R.id.nav_advanced);
        assertNotNull("OverDrive setup row must be bound after clicking Settings", advRow);
        advRow.performClick();
        ShadowLooper.idleMainLooper();
        Intent advIntent = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(advIntent);
        assertEquals(AdvancedActivity.class.getName(), advIntent.getComponent().getClassName());

        // Reopen -> More -> Watch bridge -> Reopen -> More -> OverDrive dashboard.
        openDrawerFully(drawer);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        NavigationMenuItemView moreRow = findRowByItemId(rv, R.id.nav_more);
        assertNotNull(moreRow);
        moreRow.performClick();
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        NavigationMenuItemView watchRow = findRowByItemId(rv, R.id.nav_watch_bridge);
        assertNotNull("Watch bridge row must be bound after clicking More", watchRow);
        watchRow.performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(View.VISIBLE, activity.findViewById(R.id.cardBridge).getVisibility());

        openDrawerFully(drawer);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        moreRow = findRowByItemId(rv, R.id.nav_more);
        assertNotNull(moreRow);
        moreRow.performClick();
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        NavigationMenuItemView carWebRow = findRowByItemId(rv, R.id.nav_car_web);
        assertNotNull("OverDrive dashboard row must be bound after clicking More", carWebRow);
        carWebRow.performClick();
        ShadowLooper.idleMainLooper();
        Intent carWebIntent = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(carWebIntent);
        assertEquals(CarWebActivity.class.getName(), carWebIntent.getComponent().getClassName());
    }

    @Test
    public void drawerRowsPreserveHorizontalAndVerticalPaddingAcrossStatesRecyclingAndRtl() {
        store.setShowOverdriveMenu(true);
        store.setShowWatchBridgeMenu(true);
        MainActivity activity = launch();
        DrawerLayout drawer = activity.findViewById(R.id.drawerLayout);
        NavigationView nav = activity.findViewById(R.id.navView);
        openDrawerFully(drawer);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);

        RecyclerView rv = findMenuRecycler(nav);
        assertNotNull(rv);

        float density = activity.getResources().getDisplayMetrics().density;
        int expectedPadH = Math.round(28 * density);
        int expectedPadV = Math.round(4 * density);
        int expectedPillInsetH = Math.round(12 * density);
        int expectedChildIndent = Math.round(24 * density);
        int expectedGapFromPill = expectedPadH - expectedPillInsetH;

        assertEquals("NavigationView default horizontal padding",
                expectedPadH, nav.getItemHorizontalPadding());
        assertEquals("NavigationView default vertical padding",
                expectedPadV, nav.getItemVerticalPadding());

        // 1. Initial ROOT rows (collapsed): selected Vehicle controls + all other root rows.
        int[] rootIds = {
                R.id.nav_controls, R.id.nav_charging, R.id.nav_battery,
                R.id.nav_settings, R.id.nav_more
        };
        assertDrawerRowGeometry(rv, rootIds, expectedPadH, expectedPadV,
                expectedPillInsetH, expectedGapFromPill, 0, false, "ROOT collapsed LTR");

        // 2. Expand More inline: root rows keep 28dp padding, expanded More pill stays inset 12dp
        //    without mutating content padding, and 4 children add 24dp start margin separately.
        activity.setMoreExpanded(true);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        assertDrawerRowGeometry(rv, rootIds, expectedPadH, expectedPadV,
                expectedPillInsetH, expectedGapFromPill, 0, false, "ROOT expanded LTR (roots)");
        NavigationMenuItemView expandedMore = findRowByItemId(rv, R.id.nav_more);
        assertNotNull(expandedMore);
        android.graphics.drawable.Drawable expandedMoreBg = expandedMore.getBackground();
        assertTrue("expanded More must use InsetDrawable tonal pill",
                expandedMoreBg instanceof android.graphics.drawable.InsetDrawable);
        android.graphics.Rect pillPad = new android.graphics.Rect();
        assertFalse("expanded More InsetDrawable must not report View padding",
                expandedMoreBg.getPadding(pillPad));
        assertTrue("expanded More InsetDrawable padding rect must stay empty", pillPad.isEmpty());
        int[] childIds = {
                R.id.nav_car_web, R.id.nav_watch_bridge, R.id.nav_check_update, R.id.nav_support
        };
        assertDrawerRowGeometry(rv, childIds, expectedPadH, expectedPadV,
                expectedPillInsetH, expectedGapFromPill, expectedChildIndent, false,
                "ROOT expanded LTR (children)");

        // 3. Collapse More again: padding must stay identical and non-cumulative.
        activity.setMoreExpanded(false);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        assertDrawerRowGeometry(rv, rootIds, expectedPadH, expectedPadV,
                expectedPillInsetH, expectedGapFromPill, 0, false, "ROOT re-collapsed LTR");
        NavigationMenuItemView collapsedMore = findRowByItemId(rv, R.id.nav_more);
        assertNotNull(collapsedMore);
        assertTrue("collapsed More must restore default background",
                collapsedMore.getBackground() != expandedMoreBg);

        // 4. Settings submenu clear/reinflate + return to ROOT (exercises RecyclerView reuse).
        activity.showDrawerMenu(MainActivity.DrawerMenuLevel.SETTINGS);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        int[] settingsIds = {
                R.id.nav_drawer_back, R.id.nav_account, R.id.nav_preferences, R.id.nav_advanced
        };
        assertDrawerRowGeometry(rv, settingsIds, expectedPadH, expectedPadV,
                expectedPillInsetH, expectedGapFromPill, 0, false, "SETTINGS LTR");

        // Trigger explicit rebind on a row recycled across Settings -> ROOT and verify stability.
        activity.showDrawerMenu(MainActivity.DrawerMenuLevel.ROOT);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        RecyclerView.Adapter<?> adapter = rv.getAdapter();
        assertNotNull(adapter);
        adapter.notifyDataSetChanged();
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        assertDrawerRowGeometry(rv, rootIds, expectedPadH, expectedPadV,
                expectedPillInsetH, expectedGapFromPill, 0, false, "ROOT after reinflate+rebind LTR");

        // 5. Force re-styling passes repeatedly (simulate attach/scroll/rotation passes).
        activity.setMoreExpanded(true);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        activity.setMoreExpanded(true);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        assertDrawerRowGeometry(rv, rootIds, expectedPadH, expectedPadV,
                expectedPillInsetH, expectedGapFromPill, 0, false, "ROOT repeated style LTR");
        assertDrawerRowGeometry(rv, childIds, expectedPadH, expectedPadV,
                expectedPillInsetH, expectedGapFromPill, expectedChildIndent, false,
                "children repeated style LTR");

        // 6. RTL symmetry: leading (right) edge distance to icon/label matches LTR.
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_RTL);
        assertDrawerRowGeometry(rv, rootIds, expectedPadH, expectedPadV,
                expectedPillInsetH, expectedGapFromPill, 0, true, "ROOT expanded RTL");
        assertDrawerRowGeometry(rv, childIds, expectedPadH, expectedPadV,
                expectedPillInsetH, expectedGapFromPill, expectedChildIndent, true,
                "children expanded RTL");

        activity.setMoreExpanded(false);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_RTL);
        assertDrawerRowGeometry(rv, rootIds, expectedPadH, expectedPadV,
                expectedPillInsetH, expectedGapFromPill, 0, true, "ROOT collapsed RTL");
    }

    @Test
    public void clickingVisibleRowsSettingsBackMoreAndRebindNeverShiftsIcons() {
        store.setShowOverdriveMenu(true);
        store.setShowWatchBridgeMenu(true);
        MainActivity activity = launch();
        DrawerLayout drawer = activity.findViewById(R.id.drawerLayout);
        NavigationView nav = activity.findViewById(R.id.navView);
        openDrawerFully(drawer);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);

        RecyclerView rv = findMenuRecycler(nav);
        assertNotNull(rv);

        float density = activity.getResources().getDisplayMetrics().density;
        int expectedPadH = Math.round(28 * density);
        int expectedPadV = Math.round(4 * density);
        int expectedPillInsetH = Math.round(12 * density);
        int expectedChildIndent = Math.round(24 * density);
        int expectedGapFromPill = expectedPadH - expectedPillInsetH;

        int[] rootIds = {
                R.id.nav_controls, R.id.nav_charging, R.id.nav_battery,
                R.id.nav_settings, R.id.nav_more
        };
        int[] childIds = {
                R.id.nav_car_web, R.id.nav_watch_bridge, R.id.nav_check_update, R.id.nav_support
        };
        int[] settingsIds = {
                R.id.nav_drawer_back, R.id.nav_account, R.id.nav_preferences, R.id.nav_advanced
        };

        // 1. Tap More row to expand inline -> roots and children keep exact icon/label padding.
        NavigationMenuItemView moreRow = findRowByItemId(rv, R.id.nav_more);
        assertNotNull(moreRow);
        tapViewCenter(drawer, moreRow);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        assertTrue(activity.isMoreExpanded());
        assertDrawerRowGeometry(rv, rootIds, expectedPadH, expectedPadV,
                expectedPillInsetH, expectedGapFromPill, 0, false,
                "after tap More expand (roots)");
        assertDrawerRowGeometry(rv, childIds, expectedPadH, expectedPadV,
                expectedPillInsetH, expectedGapFromPill, expectedChildIndent, false,
                "after tap More expand (children)");

        // 2. Tap More row again to collapse -> padding unchanged and non-cumulative.
        moreRow = findRowByItemId(rv, R.id.nav_more);
        assertNotNull(moreRow);
        tapViewCenter(drawer, moreRow);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        assertFalse(activity.isMoreExpanded());
        assertDrawerRowGeometry(rv, rootIds, expectedPadH, expectedPadV,
                expectedPillInsetH, expectedGapFromPill, 0, false,
                "after tap More collapse");

        // 3. Tap Settings row -> Settings submenu rows keep exact icon/label padding.
        NavigationMenuItemView settingsRow = findRowByItemId(rv, R.id.nav_settings);
        assertNotNull(settingsRow);
        tapViewCenter(drawer, settingsRow);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        assertEquals(MainActivity.DrawerMenuLevel.SETTINGS, activity.getDrawerMenuLevel());
        assertDrawerRowGeometry(rv, settingsIds, expectedPadH, expectedPadV,
                expectedPillInsetH, expectedGapFromPill, 0, false,
                "after tap Settings");

        // 4. Tap Back row -> returns to ROOT with recycled rows keeping exact padding.
        NavigationMenuItemView backRow = findRowByItemId(rv, R.id.nav_drawer_back);
        assertNotNull(backRow);
        tapViewCenter(drawer, backRow);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        assertEquals(MainActivity.DrawerMenuLevel.ROOT, activity.getDrawerMenuLevel());
        assertDrawerRowGeometry(rv, rootIds, expectedPadH, expectedPadV,
                expectedPillInsetH, expectedGapFromPill, 0, false,
                "after tap Back to ROOT");

        // 5. Tap More while expanded then tap Settings -> back -> explicit rebind.
        moreRow = findRowByItemId(rv, R.id.nav_more);
        assertNotNull(moreRow);
        tapViewCenter(drawer, moreRow);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        assertTrue(activity.isMoreExpanded());

        settingsRow = findRowByItemId(rv, R.id.nav_settings);
        assertNotNull(settingsRow);
        tapViewCenter(drawer, settingsRow);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        assertEquals(MainActivity.DrawerMenuLevel.SETTINGS, activity.getDrawerMenuLevel());
        assertFalse(activity.isMoreExpanded());
        assertDrawerRowGeometry(rv, settingsIds, expectedPadH, expectedPadV,
                expectedPillInsetH, expectedGapFromPill, 0, false,
                "after tap Settings while More expanded");

        backRow = findRowByItemId(rv, R.id.nav_drawer_back);
        assertNotNull(backRow);
        tapViewCenter(drawer, backRow);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);

        RecyclerView.Adapter<?> adapter = rv.getAdapter();
        assertNotNull(adapter);
        adapter.notifyDataSetChanged();
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        assertDrawerRowGeometry(rv, rootIds, expectedPadH, expectedPadV,
                expectedPillInsetH, expectedGapFromPill, 0, false,
                "after tap roundtrip + rebind");

        // 6. Tap visible destination rows (Vehicle controls & Watch bridge via More) and confirm
        //    reopening keeps exact icon/label padding with no drift.
        NavigationMenuItemView controlsRow = findRowByItemId(rv, R.id.nav_controls);
        assertNotNull(controlsRow);
        tapViewCenter(drawer, controlsRow);
        ShadowLooper.idleMainLooper();

        openDrawerFully(drawer);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        assertDrawerRowGeometry(rv, rootIds, expectedPadH, expectedPadV,
                expectedPillInsetH, expectedGapFromPill, 0, false,
                "after tap Controls + reopen");
    }

    private static void assertDrawerRowGeometry(RecyclerView rv, int[] itemIds,
                                                int expectedPadH, int expectedPadV,
                                                int expectedPillInsetH, int expectedGapFromPill,
                                                int expectedChildIndent, boolean rtl,
                                                String contextLabel) {
        for (int itemId : itemIds) {
            NavigationMenuItemView row = findRowByItemId(rv, itemId);
            assertNotNull(contextLabel + ": missing bound row for id " + itemId, row);
            String label = contextLabel + " [id=" + itemId + "]";

            assertEquals(label + " paddingStart", expectedPadH, row.getPaddingStart());
            assertEquals(label + " paddingEnd", expectedPadH, row.getPaddingEnd());
            assertEquals(label + " paddingTop", expectedPadV, row.getPaddingTop());
            assertEquals(label + " paddingBottom", expectedPadV, row.getPaddingBottom());
            assertNotNull(label + " background", row.getBackground());
            assertNotNull(label + " foreground ripple", row.getForeground());
            if (itemId == R.id.nav_controls) {
                assertTrue(label + " Vehicle controls remains checked",
                        row.getItemData().isChecked());
            }

            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) row.getLayoutParams();
            assertEquals(label + " marginStart", expectedChildIndent, lp.getMarginStart());

            TextView tv = row.findViewById(com.google.android.material.R.id.design_menu_item_text);
            assertNotNull(label + " label view", tv);
            android.graphics.drawable.Drawable[] rel = tv.getCompoundDrawablesRelative();
            assertNotNull(label + " compound start icon", rel[0]);

            // Leading offset from row edge to label/icon content box (compound start icon draws at tv leading edge).
            int leadingFromRow = rtl ? (row.getWidth() - tv.getRight()) : tv.getLeft();
            assertEquals(label + " icon/label leading inset within row",
                    expectedPadH, leadingFromRow);

            // Relative gap between pill leading edge (12dp inside row) and icon/label leading edge (28dp inside row).
            int gapFromPill = leadingFromRow - expectedPillInsetH;
            assertEquals(label + " gap from pill leading edge to icon",
                    expectedGapFromPill, gapFromPill);

            // Verify background drawable bounds on drawer root edge vs icon position.
            int leadingFromRecycler = rtl ? (rv.getWidth() - (row.getLeft() + tv.getRight()))
                    : (row.getLeft() + tv.getLeft());
            assertEquals(label + " icon/label leading offset from drawer edge",
                    expectedChildIndent + expectedPadH, leadingFromRecycler);
        }
    }

    private static RecyclerView findMenuRecycler(NavigationView nav) {
        for (int i = 0; i < nav.getChildCount(); i++) {
            if (nav.getChildAt(i) instanceof RecyclerView) {
                return (RecyclerView) nav.getChildAt(i);
            }
        }
        return null;
    }

    private static void layoutDrawer(DrawerLayout drawer, NavigationView nav,
                                     int width, int height, int layoutDirection) {
        drawer.setLayoutDirection(layoutDirection);
        nav.setLayoutDirection(layoutDirection);
        drawer.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        drawer.layout(0, 0, width, height);
        RecyclerView rv = findMenuRecycler(nav);
        if (rv != null) {
            rv.measure(
                    View.MeasureSpec.makeMeasureSpec(nav.getMeasuredWidth(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(nav.getMeasuredHeight(), View.MeasureSpec.EXACTLY));
            rv.layout(0, 0, nav.getMeasuredWidth(), nav.getMeasuredHeight());
        }
        ShadowLooper.idleMainLooper();
        // Run another measure/layout pass after posted styling/adapter updates.
        drawer.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        drawer.layout(0, 0, width, height);
    }

    private static NavigationMenuItemView findRowByItemId(RecyclerView rv, int itemId) {
        for (int i = 0; i < rv.getChildCount(); i++) {
            View child = rv.getChildAt(i);
            if (!(child instanceof NavigationMenuItemView)) continue;
            if (child.getVisibility() != View.VISIBLE) continue;
            NavigationMenuItemView itemView = (NavigationMenuItemView) child;
            if (itemView.getItemData() != null && itemView.getItemData().getItemId() == itemId) {
                return itemView;
            }
        }
        return null;
    }

    private static NavigationMenuItemView findRowByTitle(RecyclerView rv, CharSequence title) {
        for (int i = 0; i < rv.getChildCount(); i++) {
            View child = rv.getChildAt(i);
            if (!(child instanceof NavigationMenuItemView)) continue;
            if (child.getVisibility() != View.VISIBLE) continue;
            NavigationMenuItemView itemView = (NavigationMenuItemView) child;
            TextView tv = itemView.findViewById(com.google.android.material.R.id.design_menu_item_text);
            if (tv != null && title.toString().contentEquals(tv.getText())) {
                return itemView;
            }
        }
        return null;
    }

    private static List<Integer> listBoundRowIds(RecyclerView rv) {
        List<NavigationMenuItemView> rows = new ArrayList<>();
        for (int i = 0; i < rv.getChildCount(); i++) {
            View child = rv.getChildAt(i);
            if (child instanceof NavigationMenuItemView && child.getVisibility() == View.VISIBLE) {
                rows.add((NavigationMenuItemView) child);
            }
        }
        rows.sort(Comparator.comparingInt(View::getTop));
        List<Integer> ids = new ArrayList<>();
        for (NavigationMenuItemView row : rows) {
            ids.add(row.getItemData() != null ? row.getItemData().getItemId() : 0);
        }
        return ids;
    }

    private static void tapViewCenter(View root, View target) {
        int[] rootLoc = new int[2];
        int[] targetLoc = new int[2];
        root.getLocationOnScreen(rootLoc);
        target.getLocationOnScreen(targetLoc);
        float x = (targetLoc[0] - rootLoc[0]) + target.getWidth() / 2f;
        float y = (targetLoc[1] - rootLoc[1]) + target.getHeight() / 2f;
        long downTime = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0);
        MotionEvent up = MotionEvent.obtain(downTime, downTime + 40, MotionEvent.ACTION_UP, x, y, 0);
        try {
            root.dispatchTouchEvent(down);
            root.dispatchTouchEvent(up);
        } finally {
            down.recycle();
            up.recycle();
        }
        ShadowLooper.idleMainLooper();
    }

    private static void measureAndLayout(View view, int width, int height) {
        view.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST));
        view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
    }
}
