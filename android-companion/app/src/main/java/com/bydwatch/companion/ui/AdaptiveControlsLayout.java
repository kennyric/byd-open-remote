package com.bydwatch.companion.ui;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.LinearLayout;

import androidx.core.widget.NestedScrollView;

import com.bydwatch.companion.R;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Turns the single-column Controls card into a two-page "book spread" on windows that are at
 * least {@link #TWO_PANE_MIN_WIDTH_DP} wide.
 *
 * <p>The left page holds state and does not scroll; the right page holds actions. The card only
 * grows to fill the window when the action content actually needs its own scroll container. With
 * light content both pages stay {@code wrap_content} and the activity root scroll remains the
 * scroll owner, so the card never shows a dead area below the controls.
 *
 * <p>Below the threshold everything is put back exactly the way the XML declares it: one vertical
 * column whose only scroll container is the activity's root scroll.
 *
 * <p>All entry points are idempotent: applying twice neither duplicates views nor nests a second
 * scroll container, and a fit/scroll decision is taken at most once per measured size.
 */
public final class AdaptiveControlsLayout {

    static final int TWO_PANE_MIN_WIDTH_DP = 600;
    private static final int COLUMN_GUTTER_DP = 8;
    private static final Map<View, PaneState> STATES = new WeakHashMap<>();

    private AdaptiveControlsLayout() {
    }

    static boolean shouldUseTwoPane(int widthDp) {
        return widthDp >= TWO_PANE_MIN_WIDTH_DP;
    }

    /** Whether the action content is taller than the space the card can occupy. */
    static boolean needsInnerScroll(int contentPx, int availablePx) {
        return contentPx > availablePx;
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
        if (!twoPane || !controlsVisible) {
            STATES.remove(controlsPaneRoot);
            applyDecision(controlsPaneRoot, rootScroll, false);
            return;
        }
        applyTwoPaneHeight(controlsPaneRoot, rootScroll, actionContent);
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
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            NestedScrollView scroll = (NestedScrollView) actionScroll;
            // FillViewport would stretch the measured content to the viewport height in scroll
            // mode, which would make the fit/scroll decision oscillate on the next apply.
            scroll.setFillViewport(false);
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

    /**
     * In two-pane mode, start from wrap-content (never clipped, no dead card area) and let the
     * first layout pass decide whether the action content overflows the space available for the
     * card. The decision is cached per measured size so repeated applies cannot oscillate.
     */
    private static void applyTwoPaneHeight(View paneRoot, View rootScroll, View actionContent) {
        View card = findAncestor(paneRoot, R.id.cardControls);
        int width = rootScroll.getWidth();
        int height = rootScroll.getHeight();
        int available = availableHeight(rootScroll, card);
        int content = actionContent != null ? actionContent.getMeasuredHeight() : 0;

        PaneState state = STATES.get(paneRoot);
        if (state == null) {
            state = new PaneState();
            STATES.put(paneRoot, state);
        }
        if (state.matches(width, height, available, content)) {
            applyDecision(paneRoot, rootScroll, state.scroll);
            return;
        }

        applyDecision(paneRoot, rootScroll, false);
        if (state.measuring) return;
        state.measuring = true;

        ViewTreeObserver observer = rootScroll.getViewTreeObserver();
        if (!observer.isAlive()) {
            state.measuring = false;
            return;
        }
        observer.addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                ViewTreeObserver current = rootScroll.getViewTreeObserver();
                if (current.isAlive()) {
                    current.removeOnGlobalLayoutListener(this);
                }
                measureTwoPane(paneRoot, rootScroll);
            }
        });
    }

    private static void measureTwoPane(View paneRoot, View rootScroll) {
        PaneState state = STATES.get(paneRoot);
        if (state == null) return;
        state.measuring = false;
        if (!paneRoot.isAttachedToWindow() || rootScroll.getHeight() <= 0) return;

        View actionContent = paneRoot.findViewById(R.id.controlsActionScrollContent);
        View card = findAncestor(paneRoot, R.id.cardControls);
        int width = rootScroll.getWidth();
        int height = rootScroll.getHeight();
        int available = availableHeight(rootScroll, card);
        int content = actionContent != null ? actionContent.getMeasuredHeight() : 0;
        boolean scroll = needsInnerScroll(content, available);
        state.record(width, height, available, content, scroll);
        applyDecision(paneRoot, rootScroll, scroll);
    }

    private static void applyDecision(View paneRoot, View rootScroll, boolean scroll) {
        View paneParent = paneRoot.getParent() instanceof View
                ? (View) paneRoot.getParent() : null;
        View card = findAncestor(paneRoot, R.id.cardControls);
        View rootContent = card != null && card.getParent() instanceof View
                ? (View) card.getParent() : null;

        int height = scroll
                ? ViewGroup.LayoutParams.MATCH_PARENT
                : ViewGroup.LayoutParams.WRAP_CONTENT;
        setHeight(paneRoot, height);
        setHeight(paneParent, height);
        setHeight(card, height);
        setHeight(rootContent, height);

        View actionScroll = paneRoot.findViewById(R.id.controlsActionScroll);
        if (actionScroll != null) {
            setHeight(actionScroll, height);
            actionScroll.setNestedScrollingEnabled(scroll);
        }

        // Fit mode leaves the root scroll in charge so nothing clips. Only the overflow case
        // locks the root and lets the action column scroll inside the card.
        rootScroll.setEnabled(!scroll);
        if (scroll) {
            rootScroll.scrollTo(0, 0);
        }
    }

    /** Space from the card's top to the bottom of the window, minus padding and bottom margin. */
    private static int availableHeight(View rootScroll, View card) {
        if (rootScroll == null || card == null || rootScroll.getHeight() <= 0) return 0;

        int top = 0;
        View current = card;
        while (current != null && current != rootScroll) {
            top += current.getTop();
            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        View rootContent = card.getParent() instanceof View ? (View) card.getParent() : null;
        int reserve = rootContent != null ? rootContent.getPaddingBottom() : 0;
        ViewGroup.LayoutParams params = card.getLayoutParams();
        if (params instanceof ViewGroup.MarginLayoutParams) {
            reserve += ((ViewGroup.MarginLayoutParams) params).bottomMargin;
        }
        return Math.max(0, rootScroll.getHeight() - top - reserve);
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

    /** Last measured card window and fit/scroll decision, cached per Controls pane. */
    private static final class PaneState {
        private int width = -1;
        private int height = -1;
        private int available = -1;
        private int content = -1;
        private boolean scroll;
        private boolean measuring;

        boolean matches(int width, int height, int available, int content) {
            return this.width == width && this.height == height
                    && this.available == available && this.content == content;
        }

        void record(int width, int height, int available, int content, boolean scroll) {
            this.width = width;
            this.height = height;
            this.available = available;
            this.content = content;
            this.scroll = scroll;
        }
    }
}
