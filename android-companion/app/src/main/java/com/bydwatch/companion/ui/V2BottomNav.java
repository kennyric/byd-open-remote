package com.bydwatch.companion.ui;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.util.TypedValue;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import com.bydwatch.companion.R;
import com.bydwatch.companion.automation.AutomationsActivity;
import com.bydwatch.companion.battery.BatteryActivity;

/**
 * Shared v2.0 three-tab bottom navigation helper (Controls · Routines · Battery).
 */
public final class V2BottomNav {

    public static final int TAB_CONTROLS = 1;
    public static final int TAB_AUTO = 2;
    public static final int TAB_BATTERY = 3;

    private V2BottomNav() {}

    public static void bind(Activity activity, int activeTab, String activeVin) {
        View root = activity.findViewById(R.id.v2BottomNav);
        if (root == null) return;

        styleTab(activity, root, R.id.navTabControls, R.id.ivTabControls, R.id.tvTabControls,
                activeTab == TAB_CONTROLS);
        styleTab(activity, root, R.id.navTabAuto, R.id.ivTabAuto, R.id.tvTabAuto,
                activeTab == TAB_AUTO);
        styleTab(activity, root, R.id.navTabBattery, R.id.ivTabBattery, R.id.tvTabBattery,
                activeTab == TAB_BATTERY);

        root.findViewById(R.id.navTabControls).setOnClickListener(v -> {
            if (activity instanceof MainActivity) {
                ((MainActivity) activity).showControlsPage();
                return;
            }
            if (activeTab == TAB_CONTROLS) return;
            navigate(activity, activeTab, new Intent(activity, MainActivity.class));
        });
        root.findViewById(R.id.navTabAuto).setOnClickListener(v -> {
            if (activeTab == TAB_AUTO) return;
            navigate(activity, activeTab, AutomationsActivity.intent(activity, activeVin));
        });
        root.findViewById(R.id.navTabBattery).setOnClickListener(v -> {
            if (activeTab == TAB_BATTERY) return;
            navigate(activity, activeTab, BatteryActivity.intent(activity));
        });
    }

    private static void navigate(Activity activity, int activeTab, Intent intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        activity.startActivity(intent);
        activity.overridePendingTransition(0, 0);
        if (activeTab != TAB_CONTROLS) {
            activity.finish();
            activity.overridePendingTransition(0, 0);
        }
    }

    private static void styleTab(Activity activity, View root, int tabId, int iconId, int labelId,
                                 boolean selected) {
        View tab = root.findViewById(tabId);
        ImageView icon = root.findViewById(iconId);
        TextView label = root.findViewById(labelId);
        int bgColor = selected
                ? resolveAttr(activity, com.google.android.material.R.attr.colorSecondaryContainer, Color.DKGRAY)
                : Color.TRANSPARENT;
        int fgColor = selected
                ? resolveAttr(activity, com.google.android.material.R.attr.colorOnSecondaryContainer, Color.WHITE)
                : resolveAttr(activity, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY);
        if (tab != null) tab.setBackgroundTintList(ColorStateList.valueOf(bgColor));
        if (icon != null) icon.setImageTintList(ColorStateList.valueOf(fgColor));
        if (label != null) label.setTextColor(fgColor);
    }

    private static int resolveAttr(Activity activity, int attr, int fallback) {
        TypedValue tv = new TypedValue();
        return activity.getTheme().resolveAttribute(attr, tv, true) ? tv.data : fallback;
    }
}
