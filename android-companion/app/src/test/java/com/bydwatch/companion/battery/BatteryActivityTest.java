package com.bydwatch.companion.battery;

import android.app.Application;
import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.BydRepositoryTest;
import com.bydwatch.companion.data.LocationStore;
import com.bydwatch.companion.model.VehicleStatus;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** Robolectric regression tests for BatteryActivity rows and session detail dialogs. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class BatteryActivityTest {

    private static final String VIN = "LC0TESTVINBATTERY";

    private Locale previousLocale;
    private TimeZone previousZone;
    private BydRepositoryTest.InMemoryConfigStore configStore;
    private BydRepositoryTest.FakeBydGateway gateway;
    private BydRepository repository;
    private ActivityController<BatteryActivity> controller;

    @Before
    public void setUp() throws Exception {
        previousLocale = Locale.getDefault();
        previousZone = TimeZone.getDefault();
        Locale.setDefault(Locale.US);
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        resetLocationStoreSingleton();

        configStore = new BydRepositoryTest.InMemoryConfigStore();
        configStore.setVin(VIN);
        gateway = new BydRepositoryTest.FakeBydGateway();
        repository = new BydRepository(gateway, configStore);
        BydWatchApp.setTestDependencies(configStore, gateway, repository);
    }

    @After
    public void tearDown() throws Exception {
        if (controller != null) {
            try {
                controller.destroy();
            } catch (Exception ignored) {
            }
            controller = null;
        }
        if (repository != null) {
            repository.shutdown();
            repository = null;
        }
        BydWatchApp.resetForTesting();
        resetLocationStoreSingleton();
        Locale.setDefault(previousLocale);
        TimeZone.setDefault(previousZone);
    }

    @Test
    public void clickingDischargeRowOpensDetailDialogWithTimeRangeSocEndpointsChartAndChips()
            throws Exception {
        long base = (System.currentTimeMillis() / 1000L / 3600L) * 3600L - 4L * 3600L;
        long dischargeStart = base + 2108L;
        long dischargeEnd = base + 7508L;
        configStore.setBatteryCapacityKwh(60f);
        seedPoints(Arrays.asList(
                new BatteryPoint(base, 50, VehicleStatus.CHARGING_ACTIVE, 7.0, null, 1000, 200),
                new BatteryPoint(base + 1800L, 99, VehicleStatus.CHARGING_ACTIVE, 7.0, null, 1000, 396),
                new BatteryPoint(dischargeStart, 100, VehicleStatus.CHARGING_NONE, null, null, 1000, 400),
                new BatteryPoint(base + 4800L, 92, VehicleStatus.CHARGING_NONE, null, null, 1020, 368),
                new BatteryPoint(dischargeEnd, 85, VehicleStatus.CHARGING_NONE, null, null, 1040, 340)));

        BatteryActivity activity = launch();
        View chargeRow = findRowWithTitlePrefix(activity, "AC charge");
        assertNotNull("charge row must render", chargeRow);
        TextView chargeSoc = chargeRow.findViewById(R.id.tvSessionSoc);
        assertEquals("50% → 100%", chargeSoc.getText().toString());
        TextView chargeCost = chargeRow.findViewById(R.id.tvSessionCost);
        assertEquals(View.VISIBLE, chargeCost.getVisibility());
        for (String text : visibleRowTexts(chargeRow)) {
            assertFalse("charge row must not show distance: " + text, text.contains(" km"));
            assertFalse("charge row must not show consumption: " + text, text.contains("kWh/100 km"));
        }

        View dischargeRow = findRowWithTitlePrefix(activity, "Discharge");
        assertNotNull("discharge row must render", dischargeRow);
        assertTrue("discharge row must be clickable", dischargeRow.isClickable());
        assertTrue("discharge row must be focusable", dischargeRow.isFocusable());
        TextView dischargeCost = dischargeRow.findViewById(R.id.tvSessionCost);
        assertEquals(View.GONE, dischargeCost.getVisibility());
        assertTrue("discharge row must show distance and estimated consumption: " + visibleRowTexts(dischargeRow),
                visibleRowTexts(dischargeRow).contains("40 km · ~22.5 kWh/100 km est."));

        dischargeRow.performClick();
        ShadowLooper.idleMainLooper();

        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull("discharge dialog must open", dialog);
        assertTrue("discharge dialog must be showing", dialog.isShowing());

        TextView title = dialog.findViewById(R.id.tvSessionDialogTitle);
        TextView sub = dialog.findViewById(R.id.tvSessionDialogSub);
        SocChartView dialogChart = dialog.findViewById(R.id.dialogSocChart);
        ChipGroup chipGroup = dialog.findViewById(R.id.chipGroupSession);

        assertNotNull(title);
        assertNotNull(sub);
        assertNotNull(dialogChart);
        assertNotNull(chipGroup);

        assertEquals("Discharge", title.getText().toString());
        assertEquals(expectedDialogSub(dischargeStart, dischargeEnd, 100, 85, Locale.US),
                sub.getText().toString());
        List<BatteryPoint> charted = dialogChart.pointsForTesting();
        assertEquals(3, charted.size());
        assertEquals(dischargeStart, charted.get(0).ts);
        assertEquals(base + 4800L, charted.get(1).ts);
        assertEquals(dischargeEnd, charted.get(2).ts);
        assertEquals(Arrays.asList("1h 30m", "-15%", "-9.0 kWh", "40 km", "~22.5 kWh/100 km est."),
                chipTexts(chipGroup));

        dialog.dismiss();
        ShadowLooper.idleMainLooper();

        chargeRow.performClick();
        ShadowLooper.idleMainLooper();

        AlertDialog chargeDialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull("charge dialog must still open", chargeDialog);
        assertTrue(chargeDialog.isShowing());
        TextView chargeTitle = chargeDialog.findViewById(R.id.tvSessionDialogTitle);
        TextView chargeSub = chargeDialog.findViewById(R.id.tvSessionDialogSub);
        assertEquals("AC charge", chargeTitle.getText().toString());
        assertTrue(chargeSub.getText().toString().contains("50→100%"));
    }

    @Test
    public void clickingDischargeRowWithoutCapacityShowsUnavailableHintInsteadOfZeroKwh()
            throws Exception {
        long base = (System.currentTimeMillis() / 1000L / 3600L) * 3600L - 4L * 3600L;
        configStore.setBatteryCapacityKwh(0f);
        seedPoints(Arrays.asList(
                new BatteryPoint(base + 2108L, 100, VehicleStatus.CHARGING_NONE, null, null, 1000, 400),
                new BatteryPoint(base + 4800L, 92, VehicleStatus.CHARGING_NONE, null, null, 1020, 368),
                new BatteryPoint(base + 7508L, 85, VehicleStatus.CHARGING_NONE, null, null, 1040, 340)));

        BatteryActivity activity = launch();
        View dischargeRow = findRowWithTitlePrefix(activity, "Discharge");
        assertNotNull("discharge row must render", dischargeRow);
        TextView rowKwh = dischargeRow.findViewById(R.id.tvSessionKwh);
        assertFalse("row must not display 0.0 kWh when capacity is unset: " + rowKwh.getText(),
                rowKwh.getText().toString().contains("0.0 kWh"));
        List<String> rowTexts = visibleRowTexts(dischargeRow);
        assertTrue("row must still show distance when capacity is unset: " + rowTexts,
                rowTexts.contains("40 km"));
        for (String text : rowTexts) {
            assertFalse("row must not display 0.0 kWh when capacity is unset: " + text,
                    text.contains("0.0 kWh"));
            assertFalse("row must not display consumption when capacity is unset: " + text,
                    text.contains("kWh/100 km"));
        }

        assertTrue(dischargeRow.isClickable());
        assertTrue(dischargeRow.isFocusable());

        dischargeRow.performClick();
        ShadowLooper.idleMainLooper();

        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());

        List<String> chips = chipTexts(dialog.findViewById(R.id.chipGroupSession));
        assertEquals(Arrays.asList("1h 30m", "-15%", "Set capacity for kWh", "40 km"), chips);
        for (String chip : chips) {
            assertFalse("must not show 0.0 kWh chip: " + chip, chip.contains("0.0 kWh"));
            assertFalse("must not show consumption chip when capacity is unset: " + chip,
                    chip.contains("kWh/100 km"));
        }
    }

    @Test
    @Config(sdk = 34, qualifiers = "in")
    public void clickingDischargeRowInIndonesianLocaleShowsLocalizedDetailsAndCapacityHint()
            throws Exception {
        Locale indonesian = new Locale("in", "ID");
        Locale.setDefault(indonesian);
        long base = (System.currentTimeMillis() / 1000L / 3600L) * 3600L - 4L * 3600L;
        configStore.setBatteryCapacityKwh(0f);
        seedPoints(Arrays.asList(
                new BatteryPoint(base + 2108L, 100, VehicleStatus.CHARGING_NONE, null, null, 1000, 400),
                new BatteryPoint(base + 4800L, 92, VehicleStatus.CHARGING_NONE, null, null, 1020, 368),
                new BatteryPoint(base + 7508L, 85, VehicleStatus.CHARGING_NONE, null, null, 1040, 340)));

        BatteryActivity activity = launch();
        View dischargeRow = findRowWithTitlePrefix(activity, "Pengosongan");
        assertNotNull("Indonesian discharge row must render", dischargeRow);
        assertTrue(dischargeRow.isClickable());
        assertTrue(dischargeRow.isFocusable());
        List<String> rowTexts = visibleRowTexts(dischargeRow);
        assertTrue("Indonesian row must show distance when capacity is unset: " + rowTexts,
                rowTexts.contains("40 km"));
        for (String text : rowTexts) {
            assertFalse("Indonesian row must not show consumption when capacity is unset: " + text,
                    text.contains("kWh/100 km"));
        }

        dischargeRow.performClick();
        ShadowLooper.idleMainLooper();

        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());

        TextView title = dialog.findViewById(R.id.tvSessionDialogTitle);
        TextView sub = dialog.findViewById(R.id.tvSessionDialogSub);
        assertEquals("Pengosongan", title.getText().toString());
        assertTrue(sub.getText().toString().contains("100→85%"));

        List<String> chips = chipTexts(dialog.findViewById(R.id.chipGroupSession));
        assertEquals(Arrays.asList("1j 30m", "-15%", "Atur kapasitas untuk kWh", "40 km"), chips);
        for (String chip : chips) {
            assertFalse("must not show 0.0 kWh chip: " + chip, chip.contains("0.0 kWh"));
        }
    }

    @Test
    @Config(sdk = 34, qualifiers = "in")
    public void clickingDischargeRowInIndonesianLocaleWithCapacityShowsLocalizedDistanceAndEstimatedUse()
            throws Exception {
        Locale indonesian = new Locale("in", "ID");
        Locale.setDefault(indonesian);
        long base = (System.currentTimeMillis() / 1000L / 3600L) * 3600L - 4L * 3600L;
        configStore.setBatteryCapacityKwh(60f);
        seedPoints(Arrays.asList(
                new BatteryPoint(base + 2108L, 100, VehicleStatus.CHARGING_NONE, null, null, 1000, 400),
                new BatteryPoint(base + 4800L, 92, VehicleStatus.CHARGING_NONE, null, null, 1020, 368),
                new BatteryPoint(base + 7508L, 85, VehicleStatus.CHARGING_NONE, null, null, 1040, 340)));

        BatteryActivity activity = launch();
        View dischargeRow = findRowWithTitlePrefix(activity, "Pengosongan");
        assertNotNull("Indonesian discharge row must render", dischargeRow);
        List<String> rowTexts = visibleRowTexts(dischargeRow);
        assertTrue("Indonesian row must show localized distance and estimated use: " + rowTexts,
                rowTexts.contains("40 km · ~22.5 kWh/100 km estimasi"));

        dischargeRow.performClick();
        ShadowLooper.idleMainLooper();

        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());

        List<String> chips = chipTexts(dialog.findViewById(R.id.chipGroupSession));
        assertEquals(Arrays.asList("1j 30m", "-15%", "-9.0 kWh", "40 km", "~22.5 kWh/100 km estimasi"),
                chips);
    }

    @Test
    public void dischargeWithMissingOdometerOmitsDistanceAndEstimatedUseInRowAndDialog()
            throws Exception {
        long base = (System.currentTimeMillis() / 1000L / 3600L) * 3600L - 4L * 3600L;
        configStore.setBatteryCapacityKwh(60f);
        seedPoints(Arrays.asList(
                new BatteryPoint(base + 2108L, 100, VehicleStatus.CHARGING_NONE, null, null, 1000, 400),
                new BatteryPoint(base + 4800L, 92, VehicleStatus.CHARGING_NONE, null, null, null, 368),
                new BatteryPoint(base + 7508L, 85, VehicleStatus.CHARGING_NONE, null, null, null, 340)));

        BatteryActivity activity = launch();
        View dischargeRow = findRowWithTitlePrefix(activity, "Discharge");
        assertNotNull("discharge row must render", dischargeRow);
        for (String text : visibleRowTexts(dischargeRow)) {
            assertFalse("row must omit distance when odometer is missing: " + text, text.contains(" km"));
            assertFalse("row must omit consumption when odometer is missing: " + text, text.contains("kWh/100 km"));
        }

        dischargeRow.performClick();
        ShadowLooper.idleMainLooper();

        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        assertEquals(Arrays.asList("1h 30m", "-15%", "-9.0 kWh"),
                chipTexts(dialog.findViewById(R.id.chipGroupSession)));
    }

    @Test
    public void dischargeWithDecreasingOdometerOmitsDistanceAndEstimatedUseInRowAndDialog()
            throws Exception {
        long base = (System.currentTimeMillis() / 1000L / 3600L) * 3600L - 4L * 3600L;
        configStore.setBatteryCapacityKwh(60f);
        seedPoints(Arrays.asList(
                new BatteryPoint(base + 2108L, 100, VehicleStatus.CHARGING_NONE, null, null, 1040, 400),
                new BatteryPoint(base + 4800L, 92, VehicleStatus.CHARGING_NONE, null, null, 1020, 368),
                new BatteryPoint(base + 7508L, 85, VehicleStatus.CHARGING_NONE, null, null, 1030, 340)));

        BatteryActivity activity = launch();
        View dischargeRow = findRowWithTitlePrefix(activity, "Discharge");
        assertNotNull("discharge row must render", dischargeRow);
        for (String text : visibleRowTexts(dischargeRow)) {
            assertFalse("row must omit distance when odometer decreases: " + text, text.contains(" km"));
            assertFalse("row must omit consumption when odometer decreases: " + text, text.contains("kWh/100 km"));
        }

        dischargeRow.performClick();
        ShadowLooper.idleMainLooper();

        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        assertEquals(Arrays.asList("1h 30m", "-15%", "-9.0 kWh"),
                chipTexts(dialog.findViewById(R.id.chipGroupSession)));
    }

    @Test
    public void dischargeWithZeroDistanceShowsZeroKmAndOmitsEstimatedUseInRowAndDialog()
            throws Exception {
        long base = (System.currentTimeMillis() / 1000L / 3600L) * 3600L - 4L * 3600L;
        configStore.setBatteryCapacityKwh(60f);
        seedPoints(Arrays.asList(
                new BatteryPoint(base + 2108L, 100, VehicleStatus.CHARGING_NONE, null, null, 1000, 400),
                new BatteryPoint(base + 4800L, 92, VehicleStatus.CHARGING_NONE, null, null, 1000, 368),
                new BatteryPoint(base + 7508L, 85, VehicleStatus.CHARGING_NONE, null, null, 1000, 340)));

        BatteryActivity activity = launch();
        View dischargeRow = findRowWithTitlePrefix(activity, "Discharge");
        assertNotNull("discharge row must render", dischargeRow);
        List<String> rowTexts = visibleRowTexts(dischargeRow);
        assertTrue("row must show 0 km for parked drain: " + rowTexts, rowTexts.contains("0 km"));
        for (String text : rowTexts) {
            assertFalse("row must omit consumption when distance is 0: " + text, text.contains("kWh/100 km"));
        }

        dischargeRow.performClick();
        ShadowLooper.idleMainLooper();

        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        assertEquals(Arrays.asList("1h 30m", "-15%", "-9.0 kWh", "0 km"),
                chipTexts(dialog.findViewById(R.id.chipGroupSession)));
    }

    @Test
    public void clickingCrossDayDischargeRowShowsBothWeekdaysInDialogSubtitle() throws Exception {
        Calendar utcMidnight = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US);
        utcMidnight.set(Calendar.HOUR_OF_DAY, 0);
        utcMidnight.set(Calendar.MINUTE, 0);
        utcMidnight.set(Calendar.SECOND, 0);
        utcMidnight.set(Calendar.MILLISECOND, 0);
        long midnightSec = utcMidnight.getTimeInMillis() / 1000L;
        long dischargeStart = midnightSec - 1800L; // 23:30 previous day
        long dischargeEnd = midnightSec + 60L;     // 00:01 today (still <= now within 24h)
        configStore.setBatteryCapacityKwh(60f);
        seedPoints(Arrays.asList(
                new BatteryPoint(dischargeStart, 80, VehicleStatus.CHARGING_NONE, null, null, 1000, 320),
                new BatteryPoint(dischargeEnd, 75, VehicleStatus.CHARGING_NONE, null, null, 1010, 300)));

        BatteryActivity activity = launch();
        View dischargeRow = findRowWithTitlePrefix(activity, "Discharge");
        assertNotNull("cross-day discharge row must render", dischargeRow);
        dischargeRow.performClick();
        ShadowLooper.idleMainLooper();

        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        TextView sub = dialog.findViewById(R.id.tvSessionDialogSub);
        String startDay = new SimpleDateFormat("EEE", Locale.US).format(new Date(dischargeStart * 1000L));
        String endDay = new SimpleDateFormat("EEE", Locale.US).format(new Date(dischargeEnd * 1000L));
        assertEquals(startDay + " 23:30 → " + endDay + " 00:01 · 80→75%",
                sub.getText().toString());
    }

    private BatteryActivity launch() {
        controller = Robolectric.buildActivity(BatteryActivity.class).setup();
        ShadowLooper.idleMainLooper();
        return controller.get();
    }

    private static View findRowWithTitlePrefix(BatteryActivity activity, String prefix) {
        LinearLayout container = activity.findViewById(R.id.containerBatteryActivity);
        assertNotNull(container);
        for (int i = 0; i < container.getChildCount(); i++) {
            View child = container.getChildAt(i);
            TextView title = child.findViewById(R.id.tvSessionTitle);
            if (title != null && title.getText().toString().startsWith(prefix)) {
                return child;
            }
        }
        return null;
    }

    private static List<String> chipTexts(ChipGroup group) {
        assertNotNull(group);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < group.getChildCount(); i++) {
            Chip chip = (Chip) group.getChildAt(i);
            out.add(chip.getText().toString());
        }
        return out;
    }

    private static List<String> visibleRowTexts(View view) {
        List<String> out = new ArrayList<>();
        collectVisibleTexts(view, out);
        return out;
    }

    private static void collectVisibleTexts(View view, List<String> out) {
        if (view == null || view.getVisibility() != View.VISIBLE) {
            return;
        }
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && text.length() > 0) {
                out.add(text.toString());
            }
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectVisibleTexts(group.getChildAt(i), out);
            }
        }
    }

    private static String expectedDialogSub(long startTs, long endTs, int startSoc, int endSoc,
                                            Locale locale) {
        Calendar start = Calendar.getInstance(locale);
        start.setTimeInMillis(startTs * 1000L);
        Calendar end = Calendar.getInstance(locale);
        end.setTimeInMillis(endTs * 1000L);
        SimpleDateFormat dayFmt = new SimpleDateFormat("EEE", locale);
        SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm", locale);
        String startDay = dayFmt.format(new Date(startTs * 1000L));
        String endDay = dayFmt.format(new Date(endTs * 1000L));
        String startTime = timeFmt.format(new Date(startTs * 1000L));
        String endTime = timeFmt.format(new Date(endTs * 1000L));
        if (start.get(Calendar.YEAR) == end.get(Calendar.YEAR)
                && start.get(Calendar.DAY_OF_YEAR) == end.get(Calendar.DAY_OF_YEAR)) {
            return String.format(locale, "%s %s → %s · %d→%d%%",
                    startDay, startTime, endTime, startSoc, endSoc);
        }
        return String.format(locale, "%s %s → %s %s · %d→%d%%",
                startDay, startTime, endDay, endTime, startSoc, endSoc);
    }

    private static void seedPoints(List<BatteryPoint> points) throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        LocationStore.get(app).batteryPoints(VIN, 0L, 0L);
        resetLocationStoreSingleton();

        SQLiteDatabase db = app.openOrCreateDatabase("location_history.db",
                Context.MODE_PRIVATE, null);
        try {
            db.delete("battery_sample", null, null);
            for (BatteryPoint p : points) {
                ContentValues values = new ContentValues();
                values.put("vin", VIN);
                values.put("ts", p.ts);
                if (p.soc != null) values.put("soc", p.soc);
                if (p.charging != null) values.put("charging", p.charging);
                if (p.chargeKw != null) values.put("charge_kw", p.chargeKw);
                if (p.remainingMin != null) values.put("remaining_min", p.remainingMin);
                if (p.odoKm != null) values.put("odo_km", p.odoKm);
                if (p.rangeKm != null) values.put("range_km", p.rangeKm);
                db.insertOrThrow("battery_sample", null, values);
            }
        } finally {
            db.close();
        }
    }

    private static void resetLocationStoreSingleton() throws Exception {
        Method reset = LocationStore.class.getDeclaredMethod("resetSingletonForTesting");
        reset.setAccessible(true);
        reset.invoke(null);
    }
}
