package com.bydwatch.companion.ui;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.LinearLayout;

import androidx.core.widget.NestedScrollView;

import com.bydwatch.companion.R;

import java.util.ArrayList;
import java.util.List;

/**
 * Turns the single-column Controls card into a two-page "book spread" on windows that are at
 * least {@link #TWO_PANE_MIN_WIDTH_DP} wide.
 *
 * <p>The left page holds state and does not scroll; the right page holds actions and scrolls
 * inside its own container. Below the threshold everything is put back exactly the way the XML
 * declares it: one vertical column whose only scroll container is the activity's root scroll.
 *
 * <p>All entry points are idempotent: applying twice neither duplicates views nor nests a second
 * scroll container.
 */
public final class AdaptiveControlsLayout {

    static final int TWO_PANE_MIN_WIDTH_DP = 600;
    private static final int COLUMN_GUTTER_DP = 8;

    private AdaptiveControlsLayout() {
    }

    static boolean shouldUseTwoPane(int widthDp) {
        return widthDp >= TWO_PANE_MIN_WIDTH_DP;
    }

    static void apply(Context context, View controlsPaneRoot, View stateColumn,
                      View actionColumn, View rootScroll) {
        if (context == null || controlsPaneRoot == null || stateColumn == null
                || actionColumn == null || rootScroll == null) {
            return;
        }
        int widthDp = context.getResources().getConfiguration().screenWidthDp;
        boolean twoPane = shouldUseTwoPane(widthDp);

        View actionScroll = controlsPaneRoot.findViewById(R.id.controlsActionScroll);
        View actionContent = controlsPaneRoot.findViewById(R.id.controlsActionScrollContent);

        if (twoPane) {
            arrangeTwoPane(context, controlsPaneRoot, stateColumn, actionColumn,
                    actionScroll, actionContent);
        } else {
            arrangeOnePane(controlsPaneRoot, stateColumn, actionColumn, actionScroll);
        }

        boolean controlsVisible = isControlsCardVisible(controlsPaneRoot);
        applyRootScrollMode(controlsPaneRoot, rootScroll, twoPane && controlsVisible);
    }

    private static void arrangeTwoPane(Context context, View paneRoot, View state,
                                       View action, View actionScroll, View actionContent) {
        if (!(paneRoot instanceof LinearLayout) || !(state instanceof LinearLayout)
                || !(action instanceof LinearLayout)) {
            return;
        }
        LinearLayout root = (LinearLayout) paneRoot;
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBaselineAligned(false);

        state.setLayoutParams(weightedParams(context, true));
        action.setLayoutParams(weightedParams(context, false));

        if (actionScroll instanceof NestedScrollView && actionContent instanceof LinearLayout) {
            LinearLayout actionColumn = (LinearLayout) action;
            LinearLayout content = (LinearLayout) actionContent;
            // Move the action children into the scroll, preserving their order. The scroll is
            // the only child left behind, so this call is safe to repeat.
            View[] children = snapshotChildren(actionColumn, actionScroll);
            for (View child : children) {
                actionColumn.removeView(child);
                content.addView(child);
            }
            actionScroll.setVisibility(View.VISIBLE);
            actionScroll.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            NestedScrollView scroll = (NestedScrollView) actionScroll;
            scroll.setFillViewport(true);
            scroll.setNestedScrollingEnabled(true);
        }

        // The left page owns the state cards; keep location and health there.
        moveToEnd(paneRoot, state, R.id.cardLocation);
        moveToEnd(paneRoot, state, R.id.layoutHealthPanel);
    }

    private static void arrangeOnePane(View paneRoot, View state, View action, View actionScroll) {
        if (!(paneRoot instanceof LinearLayout)) return;
        LinearLayout root = (LinearLayout) paneRoot;
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBaselineAligned(true);

        state.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        action.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (actionScroll != null) {
            if (action instanceof LinearLayout) {
                View contentView = actionScroll.findViewById(R.id.controlsActionScrollContent);
                if (contentView instanceof LinearLayout) {
                    LinearLayout actionColumn = (LinearLayout) action;
                    LinearLayout content = (LinearLayout) contentView;
                    // Put the action children back under the column before hiding the scroll.
                    View[] children = snapshotChildren(content, null);
                    for (View child : children) {
                        content.removeView(child);
                        actionColumn.addView(child);
                    }
                }
            }
            actionScroll.setVisibility(View.GONE);
            actionScroll.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        // Restore today's order: location and health were the last action children.
        moveToEnd(paneRoot, action, R.id.cardLocation);
        moveToEnd(paneRoot, action, R.id.layoutHealthPanel);
    }

    private static void applyRootScrollMode(View paneRoot, View rootScroll, boolean fillViewport) {
        View paneParent = paneRoot.getParent() instanceof View
                ? (View) paneRoot.getParent() : null;
        View card = findAncestor(paneRoot, R.id.cardControls);
        View rootContent = card != null && card.getParent() instanceof View
                ? (View) card.getParent() : null;

        int height = fillViewport
                ? ViewGroup.LayoutParams.MATCH_PARENT
                : ViewGroup.LayoutParams.WRAP_CONTENT;
        setHeight(paneRoot, height);
        setHeight(paneParent, height);
        setHeight(card, height);
        setHeight(rootContent, height);

        // In two-pane the card fills the viewport, so the root must not scroll. In one-pane the
        // root is the one and only scroll container, exactly as before.
        rootScroll.setEnabled(!fillViewport);
        if (fillViewport) {
            rootScroll.scrollTo(0, 0);
        }
    }

    private static LinearLayout.LayoutParams weightedParams(Context context, boolean withGutter) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        if (withGutter) {
            params.setMarginEnd(dp(context, COLUMN_GUTTER_DP));
        }
        return params;
    }

    private static void moveToEnd(View searchRoot, View target, int viewId) {
        if (!(target instanceof ViewGroup)) return;
        View view = searchRoot.findViewById(viewId);
        if (view == null || view.getParent() == target) return;
        ViewParent parent = view.getParent();
        if (parent instanceof ViewGroup) {
            ((ViewGroup) parent).removeView(view);
        }
        ((ViewGroup) target).addView(view);
    }

    private static View[] snapshotChildren(ViewGroup parent, View excluded) {
        List<View> children = new ArrayList<>(parent.getChildCount());
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child != excluded) children.add(child);
        }
        return children.toArray(new View[0]);
    }

    private static boolean isControlsCardVisible(View paneRoot) {
        View card = findAncestor(paneRoot, R.id.cardControls);
        return card == null || card.getVisibility() == View.VISIBLE;
    }

    private static View findAncestor(View view, int id) {
        ViewParent parent = view.getParent();
        while (parent instanceof View) {
            View candidate = (View) parent;
            if (candidate.getId() == id) return candidate;
            parent = candidate.getParent();
        }
        return null;
    }

    private static void setHeight(View view, int height) {
        if (view == null) return;
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params == null || params.height == height) return;
        params.height = height;
        view.setLayoutParams(params);
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
