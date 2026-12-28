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
import java.util.concurrent.TimeUnit;

import androidx.core.graphics.Insets;
import androidx.core.view.GravityCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.recyclerview.widget.RecyclerView;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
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
    public void topLevelDrawerStartsWithThreeVisibleDestinationsAndBothCollapsed() {
        MainActivity activity = launch();
        NavigationView nav = activity.findViewById(R.id.navView);
        Menu menu = nav.getMenu();

        assertEquals(R.id.nav_charging, menu.getItem(0).getItemId());
        assertEquals(R.id.nav_settings, menu.getItem(1).getItemId());
        assertEquals(R.id.nav_account, menu.getItem(2).getItemId());
        assertEquals(R.id.nav_preferences, menu.getItem(3).getItemId());
        assertEquals(R.id.nav_advanced, menu.getItem(4).getItemId());
        assertEquals(R.id.nav_more, menu.getItem(5).getItemId());
        assertEquals(R.id.nav_car_web, menu.getItem(6).getItemId());
        assertEquals(R.id.nav_watch_bridge, menu.getItem(7).getItemId());
        assertEquals(R.id.nav_check_update, menu.getItem(8).getItemId());
        assertEquals(R.id.nav_support, menu.getItem(9).getItemId());

        assertTrue(menu.findItem(R.id.nav_charging).isVisible());
        assertTrue(menu.findItem(R.id.nav_settings).isVisible());
        assertTrue(menu.findItem(R.id.nav_more).isVisible());
        assertFalse(menu.findItem(R.id.nav_account).isVisible());
        assertFalse(menu.findItem(R.id.nav_preferences).isVisible());
        assertFalse(menu.findItem(R.id.nav_advanced).isVisible());
        assertFalse(menu.findItem(R.id.nav_car_web).isVisible());
        assertFalse(menu.findItem(R.id.nav_watch_bridge).isVisible());
        assertFalse(menu.findItem(R.id.nav_check_update).isVisible());
        assertFalse(menu.findItem(R.id.nav_support).isVisible());

        assertFalse(activity.isSettingsExpanded());
        assertFalse(activity.isMoreExpanded());
        assertFalse(menu.findItem(R.id.nav_settings).isChecked());
        assertFalse(menu.findItem(R.id.nav_more).isChecked());

        for (int id : new int[]{R.id.nav_settings, R.id.nav_more}) {
            View actionView = menu.findItem(id).getActionView();
            assertNotNull(actionView);
            ImageView chevron = actionView.findViewById(R.id.ivNavMoreChevron);
            assertNotNull(chevron);
            assertEquals(0f, chevron.getRotation(), 0.01f);
        }
    }

    @Test
    public void settingsAndMoreExpandInlineAndAreMutuallyExclusive() {
        store.setShowOverdriveMenu(true);
        store.setShowWatchBridgeMenu(true);
        MainActivity activity = launch();
        NavigationView nav = activity.findViewById(R.id.navView);
        Menu menu = nav.getMenu();

        // Expand Settings inline.
        menu.performIdentifierAction(R.id.nav_settings, 0);
        ShadowLooper.idleMainLooper();
        assertTrue(activity.isSettingsExpanded());
        assertFalse(activity.isMoreExpanded());
        assertTrue(menu.findItem(R.id.nav_account).isVisible());
        assertTrue(menu.findItem(R.id.nav_preferences).isVisible());
        assertTrue(menu.findItem(R.id.nav_advanced).isVisible());
        assertFalse(menu.findItem(R.id.nav_more).isChecked());
        assertFalse(menu.findItem(R.id.nav_settings).isChecked());
        assertEquals(180f,
                menu.findItem(R.id.nav_settings).getActionView()
                        .findViewById(R.id.ivNavMoreChevron).getRotation(),
                0.01f);

        // Expand More inline -> collapses Settings and shows gated More children.
        menu.performIdentifierAction(R.id.nav_more, 0);
        ShadowLooper.idleMainLooper();
        assertFalse(activity.isSettingsExpanded());
        assertTrue(activity.isMoreExpanded());
        assertFalse(menu.findItem(R.id.nav_account).isVisible());
        assertTrue(menu.findItem(R.id.nav_car_web).isVisible());
        assertTrue(menu.findItem(R.id.nav_watch_bridge).isVisible());
        assertTrue(menu.findItem(R.id.nav_check_update).isVisible());
        assertTrue(menu.findItem(R.id.nav_support).isVisible());
        assertEquals(0f,
                menu.findItem(R.id.nav_settings).getActionView()
                        .findViewById(R.id.ivNavMoreChevron).getRotation(),
                0.01f);
        assertEquals(180f,
                menu.findItem(R.id.nav_more).getActionView()
                        .findViewById(R.id.ivNavMoreChevron).getRotation(),
                0.01f);

        // Collapse More.
        menu.performIdentifierAction(R.id.nav_more, 0);
        ShadowLooper.idleMainLooper();
        assertFalse(activity.isMoreExpanded());
        assertFalse(menu.findItem(R.id.nav_check_update).isVisible());
        assertEquals(0f,
                menu.findItem(R.id.nav_more).getActionView()
                        .findViewById(R.id.ivNavMoreChevron).getRotation(),
                0.01f);
    }

    @Test
    public void settingsAndMoreRowsHaveAccessibilityAndIndentedChildren() {
        store.setShowOverdriveMenu(true);
        store.setShowWatchBridgeMenu(true);
        MainActivity activity = launch();
        DrawerLayout drawer = activity.findViewById(R.id.drawerLayout);
        NavigationView nav = activity.findViewById(R.id.navView);
        openDrawerFully(drawer);

        activity.setSettingsExpanded(true);
        layoutDrawer(drawer, nav, 800, 1600, View.LAYOUT_DIRECTION_LTR);
        RecyclerView rv = findMenuRecycler(nav);
        assertNotNull(rv);

        NavigationMenuItemView settingsRow = findRowByItemId(rv, R.id.nav_settings);
        assertNotNull(settingsRow);
        assertTrue(settingsRow.isActivated());
        assertTrue(settingsRow.getBackground() instanceof android.graphics.drawable.InsetDrawable);

        for (int childId : new int[]{R.id.nav_account, R.id.nav_preferences, R.id.nav_advanced}) {
            NavigationMenuItemView child = findRowByItemId(rv, childId);
            assertNotNull("Missing settings child " + childId, child);
            int marginStart = ((ViewGroup.MarginLayoutParams) child.getLayoutParams()).getMarginStart();
            assertTrue("settings child must be indented: " + childId, marginStart > 0);
        }

        AccessibilityNodeInfoCompat expandedInfo = AccessibilityNodeInfoCompat.obtain();
        ViewCompat.onInitializeAccessibilityNodeInfo(settingsRow, expandedInfo);
        assertTrue(hasAction(expandedInfo, AccessibilityNodeInfoCompat.ACTION_COLLAPSE));
        assertTrue(ViewCompat.performAccessibilityAction(
                settingsRow, AccessibilityNodeInfoCompat.ACTION_COLLAPSE, null));
        assertFalse(activity.isSettingsExpanded());
        assertFalse(settingsRow.isActivated());

        // Now verify More row too.
        activity.setMoreExpanded(true);
        layoutDrawer(drawer, nav, 800, 1600, View.LAYOUT_DIRECTION_LTR);
        NavigationMenuItemView moreRow = findRowByItemId(rv, R.id.nav_more);
        assertNotNull(moreRow);
        assertTrue(moreRow.isActivated());
        for (int childId : new int[]{R.id.nav_car_web, R.id.nav_watch_bridge,
                R.id.nav_check_update, R.id.nav_support}) {
            NavigationMenuItemView child = findRowByItemId(rv, childId);
            assertNotNull("Missing more child " + childId, child);
            int marginStart = ((ViewGroup.MarginLayoutParams) child.getLayoutParams()).getMarginStart();
            assertTrue("more child must be indented: " + childId, marginStart > 0);
        }
        assertTrue(ViewCompat.performAccessibilityAction(
                moreRow, AccessibilityNodeInfoCompat.ACTION_COLLAPSE, null));
        assertFalse(activity.isMoreExpanded());
    }

    @Test
    public void routesWorkForChargingInlineSettingsAndInlineMore() {
        store.setShowOverdriveMenu(true);
        store.setShowWatchBridgeMenu(true);
        MainActivity activity = launch();
        NavigationView nav = activity.findViewById(R.id.navView);

        MenuItem charging = nav.getMenu().findItem(R.id.nav_charging);
        nav.getMenu().performIdentifierAction(charging.getItemId(), 0);
        Intent chargingIntent = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(chargingIntent);
        assertEquals(ChargingActivity.class.getName(), chargingIntent.getComponent().getClassName());
        assertEquals(VIN_A, chargingIntent.getStringExtra(ChargingActivity.EXTRA_VIN));

        nav.getMenu().performIdentifierAction(R.id.nav_settings, 0);
        nav.getMenu().performIdentifierAction(R.id.nav_account, 0);
        assertEquals(View.VISIBLE, activity.findViewById(R.id.cardAccount).getVisibility());
        assertFalse(activity.isSettingsExpanded());

        nav.getMenu().performIdentifierAction(R.id.nav_settings, 0);
        nav.getMenu().performIdentifierAction(R.id.nav_preferences, 0);
        assertEquals(View.VISIBLE, activity.findViewById(R.id.cardPreferences).getVisibility());

        nav.getMenu().performIdentifierAction(R.id.nav_settings, 0);
        nav.getMenu().performIdentifierAction(R.id.nav_advanced, 0);
        Intent advIntent = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(advIntent);
        assertEquals(AdvancedActivity.class.getName(), advIntent.getComponent().getClassName());
        assertEquals(VIN_A, advIntent.getStringExtra(AdvancedActivity.EXTRA_VIN));

        nav.getMenu().performIdentifierAction(R.id.nav_more, 0);
        nav.getMenu().performIdentifierAction(R.id.nav_watch_bridge, 0);
        assertEquals(View.VISIBLE, activity.findViewById(R.id.cardBridge).getVisibility());
        assertFalse(activity.isMoreExpanded());

        nav.getMenu().performIdentifierAction(R.id.nav_more, 0);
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
    public void androidBackCollapsesExpandedSectionFirstThenClosesDrawer() {
        MainActivity activity = launch();
        DrawerLayout drawer = activity.findViewById(R.id.drawerLayout);
        NavigationView nav = activity.findViewById(R.id.navView);

        openDrawerFully(drawer);
        assertTrue(drawer.isDrawerOpen(GravityCompat.START));

        // Settings Back -> collapses Settings -> drawer stays open.
        nav.getMenu().performIdentifierAction(R.id.nav_settings, 0);
        assertTrue(activity.isSettingsExpanded());
        activity.getOnBackPressedDispatcher().onBackPressed();
        ShadowLooper.idleMainLooper();
        assertFalse(activity.isSettingsExpanded());
        assertTrue(drawer.isDrawerOpen(GravityCompat.START));

        // More Back -> collapses More -> second Back closes drawer.
        nav.getMenu().performIdentifierAction(R.id.nav_more, 0);
        assertTrue(activity.isMoreExpanded());
        activity.getOnBackPressedDispatcher().onBackPressed();
        ShadowLooper.idleMainLooper();
        assertFalse(activity.isMoreExpanded());
        assertTrue(drawer.isDrawerOpen(GravityCompat.START));

        activity.getOnBackPressedDispatcher().onBackPressed();
        for (int i = 0; i < 30 && drawer.isDrawerOpen(GravityCompat.START); i++) {
            ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
            drawer.computeScroll();
        }
        assertFalse(drawer.isDrawerOpen(GravityCompat.START));

        // Closing drawer resets expansion state.
        openDrawerFully(drawer);
        nav.getMenu().performIdentifierAction(R.id.nav_settings, 0);
        assertTrue(activity.isSettingsExpanded());
        closeDrawerFully(drawer);
        assertFalse(activity.isSettingsExpanded());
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

        WindowInsetsCompat statusInsets = new WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 96, 0, 0))
                .build();
        ViewCompat.dispatchApplyWindowInsets(nav, statusInsets);
        measureAndLayout(header, 720, 400);
        assertEquals(basePaddingTop + 96, header.getPaddingTop());
        assertTrue(logoCard.getTop() >= 96 + basePaddingTop);

        ViewCompat.dispatchApplyWindowInsets(nav, statusInsets);
        assertEquals(basePaddingTop + 96, header.getPaddingTop());

        WindowInsetsCompat zeroInsets = new WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 0, 0, 0))
                .build();
        ViewCompat.dispatchApplyWindowInsets(header, zeroInsets);
        measureAndLayout(header, 720, 400);
        assertEquals(basePaddingTop, header.getPaddingTop());
    }

    @Test
    public void realTouchOnSettingsAndMoreBindsInlineRowsInLtrAndRtl() {
        store.setShowOverdriveMenu(true);
        store.setShowWatchBridgeMenu(true);
        MainActivity activity = launch();
        DrawerLayout drawer = activity.findViewById(R.id.drawerLayout);
        NavigationView nav = activity.findViewById(R.id.navView);
        openDrawerFully(drawer);
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);

        RecyclerView rv = findMenuRecycler(nav);
        assertNotNull(rv);

        NavigationMenuItemView settingsRow = findRowByItemId(rv, R.id.nav_settings);
        assertNotNull(settingsRow);
        tapViewCenter(drawer, settingsRow.findViewById(com.google.android.material.R.id.design_menu_item_text));
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_LTR);
        assertTrue(activity.isSettingsExpanded());
        List<Integer> settingsIds = listBoundRowIds(rv);
        assertTrue(settingsIds.contains(R.id.nav_account));
        assertTrue(settingsIds.contains(R.id.nav_preferences));
        assertTrue(settingsIds.contains(R.id.nav_advanced));

        // Tap More chevron in RTL -> collapses Settings and binds More children.
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_RTL);
        NavigationMenuItemView moreRow = findRowByItemId(rv, R.id.nav_more);
        assertNotNull(moreRow);
        tapViewCenter(drawer, moreRow.findViewById(R.id.ivNavMoreChevron));
        layoutDrawer(drawer, nav, 1080, 2400, View.LAYOUT_DIRECTION_RTL);
        assertFalse(activity.isSettingsExpanded());
        assertTrue(activity.isMoreExpanded());
        List<Integer> moreIds = listBoundRowIds(rv);
        assertTrue(moreIds.contains(R.id.nav_check_update));
        assertTrue(moreIds.contains(R.id.nav_support));
        assertFalse(moreIds.contains(R.id.nav_account));
    }

    private static boolean hasAction(AccessibilityNodeInfoCompat info, int actionId) {
        for (AccessibilityNodeInfoCompat.AccessibilityActionCompat action : info.getActionList()) {
            if (action.getId() == actionId) return true;
        }
        return false;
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
