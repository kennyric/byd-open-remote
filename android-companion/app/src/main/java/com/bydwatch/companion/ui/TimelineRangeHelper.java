package com.bydwatch.companion.ui;

import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.bydwatch.companion.R;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.Calendar;
import java.util.TimeZone;

/**
 * The presets and custom pickers behind "play this stretch of time", shared by the journey list
 * and the timelapse screen so both offer the same windows.
 */
public final class TimelineRangeHelper {

    static final int PRESET_TODAY = 0;
    static final int PRESET_LAST_3H = 1;
    static final int PRESET_LAST_12H = 2;
    static final int PRESET_LAST_24H = 3;
    static final int PRESET_LAST_3_DAYS = 4;
    static final int PRESET_LAST_7_DAYS = 5;
    static final int PRESET_LAST_30_DAYS = 6;
    static final int PRESET_CUSTOM = 7;
    static final int DEFAULT_PRESET = PRESET_LAST_3H;

    public interface RangeCallback {
        void onRangeSelected(long sinceSec, long untilSec);
    }

    private interface MomentCallback {
        void onPicked(long tsSec);
    }

    private TimelineRangeHelper() {
    }

    /** Start and end of a preset window, in epoch seconds. */
    static long[] presetRangeSeconds(int preset, long nowSec, TimeZone zone) {
        switch (preset) {
            case PRESET_TODAY: {
                Calendar cal = Calendar.getInstance(zone);
                cal.setTimeInMillis(nowSec * 1000L);
                cal.set(Calendar.HOUR_OF_DAY, 0);
                cal.set(Calendar.MINUTE, 0);
                cal.set(Calendar.SECOND, 0);
                cal.set(Calendar.MILLISECOND, 0);
                return new long[]{cal.getTimeInMillis() / 1000L, nowSec};
            }
            case PRESET_LAST_3H:
                return new long[]{nowSec - 3L * 3600L, nowSec};
            case PRESET_LAST_12H:
                return new long[]{nowSec - 12L * 3600L, nowSec};
            case PRESET_LAST_24H:
                return new long[]{nowSec - 24L * 3600L, nowSec};
            case PRESET_LAST_3_DAYS:
                return new long[]{nowSec - 3L * 24L * 3600L, nowSec};
            case PRESET_LAST_30_DAYS:
                return new long[]{nowSec - 30L * 24L * 3600L, nowSec};
            case PRESET_LAST_7_DAYS:
            default:
                return new long[]{nowSec - 7L * 24L * 3600L, nowSec};
        }
    }

    static boolean isValidRange(long sinceSec, long untilSec) {
        return sinceSec > 0 && untilSec > sinceSec;
    }

    static void showRangePickerDialog(AppCompatActivity activity, long initialSinceSec,
                                      long initialUntilSec, RangeCallback callback) {
        int[] presets = {
                PRESET_LAST_3H,
                PRESET_LAST_12H,
                PRESET_LAST_24H,
                PRESET_LAST_3_DAYS,
                PRESET_LAST_7_DAYS,
                PRESET_LAST_30_DAYS,
                PRESET_CUSTOM
        };
        CharSequence[] labels = {
                activity.getString(R.string.timeline_range_3h),
                activity.getString(R.string.timeline_range_12h),
                activity.getString(R.string.timeline_range_24h),
                activity.getString(R.string.timeline_range_3d),
                activity.getString(R.string.timeline_range_7d),
                activity.getString(R.string.timeline_range_30d),
                activity.getString(R.string.timeline_range_custom)
        };
        int defaultIndex = 0;
        for (int i = 0; i < presets.length; i++) {
            if (presets[i] == DEFAULT_PRESET) {
                defaultIndex = i;
                break;
            }
        }
        final int[] selected = {DEFAULT_PRESET};
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.timeline_range_title)
                .setSingleChoiceItems(labels, defaultIndex,
                        (dialog, which) -> selected[0] = presets[which])
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.timeline_range_open, (dialog, which) -> {
                    if (selected[0] != PRESET_CUSTOM) {
                        long[] range = presetRangeSeconds(selected[0],
                                System.currentTimeMillis() / 1000L, TimeZone.getDefault());
                        callback.onRangeSelected(range[0], range[1]);
                        return;
                    }
                    pickMoment(activity, initialSinceSec, R.string.timeline_pick_start_date,
                            customSince -> pickMoment(activity, initialUntilSec,
                                    R.string.timeline_pick_end_date, customUntil -> {
                                        if (!isValidRange(customSince, customUntil)) {
                                            Toast.makeText(activity,
                                                    R.string.timeline_range_invalid,
                                                    Toast.LENGTH_SHORT).show();
                                            return;
                                        }
                                        callback.onRangeSelected(customSince, customUntil);
                                    }));
                })
                .show();
    }

    private static void pickMoment(AppCompatActivity activity, long initialSec, int titleRes,
                                   MomentCallback callback) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(initialSec * 1000L);
        DatePickerDialog datePicker = new DatePickerDialog(activity,
                (view, year, month, dayOfMonth) -> {
                    TimePickerDialog timePicker = new TimePickerDialog(activity,
                            (timeView, hourOfDay, minute) -> {
                                Calendar exact = Calendar.getInstance();
                                exact.set(year, month, dayOfMonth, hourOfDay, minute, 0);
                                exact.set(Calendar.MILLISECOND, 0);
                                callback.onPicked(exact.getTimeInMillis() / 1000L);
                            },
                            cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true);
                    timePicker.setTitle(titleRes);
                    timePicker.show();
                },
                cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH));
        datePicker.setTitle(titleRes);
        datePicker.show();
    }
}
