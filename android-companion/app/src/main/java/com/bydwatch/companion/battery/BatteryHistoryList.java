package com.bydwatch.companion.battery;

import androidx.annotation.Nullable;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Merged, day-grouped battery activity list and its shared row formatting helpers. */
final class BatteryHistoryList {

    private BatteryHistoryList() {
    }

    static final class Row {
        @Nullable
        final BatteryStats.ChargeSession charge;
        @Nullable
        final BatteryStats.DischargeSession discharge;

        private Row(@Nullable BatteryStats.ChargeSession charge,
                    @Nullable BatteryStats.DischargeSession discharge) {
            this.charge = charge;
            this.discharge = discharge;
        }

        boolean isCharge() {
            return charge != null;
        }

        long startTs() {
            return charge != null ? charge.startTs : discharge.startTs;
        }

        long endTs() {
            return charge != null ? charge.endTs : discharge.endTs;
        }
    }

    static final class DaySection {
        final String label;
        final List<Row> rows = new ArrayList<>();

        DaySection(String label) {
            this.label = label;
        }
    }

    static List<Row> merge(@Nullable List<BatteryStats.ChargeSession> charges,
                           @Nullable List<BatteryStats.DischargeSession> discharges) {
        List<Row> out = new ArrayList<>();
        if (charges != null) {
            for (BatteryStats.ChargeSession session : charges) {
                if (session != null) out.add(new Row(session, null));
            }
        }
        if (discharges != null) {
            for (BatteryStats.DischargeSession session : discharges) {
                if (session != null) out.add(new Row(null, session));
            }
        }
        Collections.sort(out, (a, b) -> Long.compare(b.endTs(), a.endTs()));
        return out;
    }

    static List<DaySection> groupByDay(@Nullable List<Row> rows, long nowMs, Locale locale,
                                       String todayTemplate, String yesterdayTemplate) {
        List<DaySection> sections = new ArrayList<>();
        if (rows == null || rows.isEmpty()) return sections;

        Calendar now = Calendar.getInstance(locale);
        now.setTimeInMillis(nowMs);
        Calendar yesterday = (Calendar) now.clone();
        yesterday.add(Calendar.DAY_OF_YEAR, -1);

        Calendar currentDay = null;
        DaySection current = null;
        for (Row row : rows) {
            long endMs = row.endTs() * 1000L;
            Calendar rowDay = Calendar.getInstance(locale);
            rowDay.setTimeInMillis(endMs);
            if (current == null || !sameDay(rowDay, currentDay)) {
                String label = dayLabel(rowDay, now, yesterday, locale,
                        todayTemplate, yesterdayTemplate);
                current = new DaySection(label);
                sections.add(current);
                currentDay = rowDay;
            }
            current.rows.add(row);
        }
        return sections;
    }

    static String formatTimeRange(long startTs, long endTs, boolean estimated, Locale locale,
                                  String sameFmt, String sameEstimatedFmt,
                                  String crossFmt, String crossEstimatedFmt) {
        Calendar start = Calendar.getInstance(locale);
        start.setTimeInMillis(startTs * 1000L);
        Calendar end = Calendar.getInstance(locale);
        end.setTimeInMillis(endTs * 1000L);

        SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm", locale);
        String startTime = timeFormat.format(start.getTime());
        String endTime = timeFormat.format(end.getTime());
        if (sameDay(start, end)) {
            return String.format(locale, estimated ? sameEstimatedFmt : sameFmt,
                    startTime, endTime);
        }
        SimpleDateFormat dayFormat = new SimpleDateFormat("EEE", locale);
        String startDay = dayFormat.format(start.getTime());
        String endDay = dayFormat.format(end.getTime());
        return String.format(locale, estimated ? crossEstimatedFmt : crossFmt,
                startDay, startTime, endDay, endTime);
    }

    private static String dayLabel(Calendar rowDay, Calendar now, Calendar yesterday,
                                   Locale locale, String todayTemplate,
                                   String yesterdayTemplate) {
        String weekday = new SimpleDateFormat("EEE", locale).format(rowDay.getTime());
        if (sameDay(rowDay, now)) {
            return String.format(locale, todayTemplate, weekday);
        }
        if (sameDay(rowDay, yesterday)) {
            return String.format(locale, yesterdayTemplate, weekday);
        }
        return new SimpleDateFormat("EEE d MMM", locale)
                .format(new Date(rowDay.getTimeInMillis()));
    }

    private static boolean sameDay(Calendar a, Calendar b) {
        if (a == null || b == null) return false;
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR)
                && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR);
    }
}
