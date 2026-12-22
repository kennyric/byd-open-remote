package com.bydwatch.companion.ui;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.bydwatch.companion.BuildConfig;
import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.ChargingException;
import com.bydwatch.companion.data.ChargingSaveResult;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.lab.AdvancedActivity;
import com.bydwatch.companion.lab.CarWebActivity;
import com.bydwatch.companion.lab.OverdriveApi;
import com.bydwatch.companion.lab.OverdriveClient;
import com.bydwatch.companion.lab.OverdriveSession;
import com.bydwatch.companion.lab.OverdriveStartEligibility;
import com.bydwatch.companion.lab.OverdriveWork;
import com.bydwatch.companion.model.ChargingSchedule;
import com.bydwatch.companion.model.ChargingStatus;
import com.bydwatch.companion.model.VehicleMeta;
import com.bydwatch.companion.model.VehicleSummary;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.timepicker.MaterialTimePicker;
import com.google.android.material.timepicker.TimeFormat;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Smart-charging page. Built on real Material 3 components, bound to an explicit VIN, and
 * using the same vehicle carousel pattern as the Controls page.
 */
public class ChargingActivity extends AppCompatActivity {

    public static final String EXTRA_VIN = "charging_vin";
    public static final String EXTRA_EXPAND_OVERDRIVE = "expand_overdrive";

    static final String TIME_PICKER_START = "charging-time-start";
    static final String TIME_PICKER_END = "charging-time-end";
    private static final ChargingSchedule.Repeat[] REPEATS = {
            ChargingSchedule.Repeat.ONCE,
            ChargingSchedule.Repeat.DAILY,
            ChargingSchedule.Repeat.CUSTOM};

    private final ExecutorService io = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "byd-charging");
        thread.setDaemon(true);
        return thread;
    });

    private BydRepository repository;
    private ConfigStore configStore;

    private final List<VehicleSummary> vehicles = new ArrayList<>();
    private String selectedVin;
    private String loadedVin;
    private ChargingSchedule loadedSchedule;
    private int loadGeneration;
    private int saveGeneration;

    private boolean draftEnabled;
    private String draftStart = "22:00";
    private String draftEnd = ChargingSchedule.END_FULL;
    private ChargingSchedule.Repeat draftRepeat = ChargingSchedule.Repeat.DAILY;
    private final TreeSet<Integer> draftDays = new TreeSet<>();
    private boolean dirty;
    private boolean saving;
    private boolean binding;

    private MaterialToolbar toolbar;
    private VehicleCarouselView carousel;
    private MaterialCardView cardRepeat;
    private MaterialButton startTimeButton;
    private MaterialButton endTimeButton;
    private Chip nextDayChip;
    private LinearLayout dayChips;
    private MaterialButton[] dayChipViews;
    private View segmentIndicator;
    private MaterialSwitch enabledSwitch;
    private TextView headline;
    private TextView subtitle;
    private ChargingWindowBarView windowBar;
    private MaterialButton[] repeatButtons;
    private MaterialButton save;
    private TextView status;
    private MaterialButton chargeNowButton;
    private TextView chargeNowStatus;
    private boolean chargeNowStarting;
    private int chargeNowRequestGeneration;

    private static final class CloudStatusSnapshot {
        final String vin;
        final ChargingStatus status;

        CloudStatusSnapshot(String vin, ChargingStatus status) {
            this.vin = OverdriveSession.normalizeVin(vin);
            this.status = status;
        }
    }

    private final AtomicReference<CloudStatusSnapshot> lastCloudStatus = new AtomicReference<>();

    /** Immutable permit captured on the UI thread and revalidated right before any OverDrive write. */
    private static final class OverdriveWritePermit {
        final String vin;
        final String origin;
        final String deviceId;
        final String accountKey;
        final long sessionRevision;
        final int generation;
        final int startGeneration;
        final String jwt;
        final boolean requireFreshStartCheck;
        final OverdriveStartEligibility.FreshCheck freshCheck;
        final ConfigStore store;

        OverdriveWritePermit(String vin, String origin, String deviceId, String accountKey,
                             long sessionRevision, int generation, int startGeneration,
                             String jwt, boolean requireFreshStartCheck,
                             OverdriveStartEligibility.FreshCheck freshCheck,
                             ConfigStore store) {
            this.vin = OverdriveSession.normalizeVin(vin);
            this.origin = origin != null ? origin.trim() : "";
            this.deviceId = deviceId != null ? deviceId.trim() : "";
            this.accountKey = accountKey != null ? accountKey.trim() : "";
            this.sessionRevision = sessionRevision;
            this.generation = generation;
            this.startGeneration = startGeneration;
            this.jwt = jwt != null ? jwt.trim() : "";
            this.requireFreshStartCheck = requireFreshStartCheck;
            this.freshCheck = freshCheck;
            this.store = store;
        }
    }

    private volatile ConfigStore odConfigStore;
    private final AtomicBoolean odDestroyed = new AtomicBoolean(false);
    private final AtomicReference<String> activeOdVin = new AtomicReference<>("");
    private final AtomicInteger activeOdGeneration = new AtomicInteger(0);
    private final AtomicInteger activeOdStartGeneration = new AtomicInteger(0);
    private final AtomicBoolean activeOdConnected = new AtomicBoolean(false);

    // Unified OverDrive controls (secondary start + expandable AC current limit)
    private MaterialButton btnStartOverdrive;
    private TextView tvOverdriveStartStatus;
    private View cardOverdriveSection;
    private View rowOdHeader;
    private View layoutOdBody;
    private MaterialButton btnOdExpandToggle;
    private TextView tvOdStatusBadge;
    private TextView tvOdDetail;
    private MaterialButton btnOdRefresh;
    private MaterialButton btnOdSetup;
    private MaterialButton btnOdOpenDashboard;
    private MaterialButtonToggleGroup toggleOdCurrentLimit;
    private TextView tvOdCurrentHint;
    private TextView tvOdActionStatus;

    private boolean odExpanded;
    private boolean odBinding;
    private int odGeneration;
    private int odStartGeneration;
    private boolean odStartInFlight;
    private OverdriveStartEligibility.FreshCheck odFreshCheck;
    private boolean odConnected;

    private static volatile long testClockNowMs = -1L;

    @androidx.annotation.VisibleForTesting
    public static void setNowMsForTesting(long nowMs) {
        if (!BuildConfig.DEBUG) return;
        testClockNowMs = nowMs;
    }

    private static long nowMs() {
        long test = testClockNowMs;
        return test >= 0L ? test : System.currentTimeMillis();
    }

    private ValueAnimator indicatorAnimator;
    private ValueAnimator dayRowAnimator;
    private boolean dayRowShown;
    private ChargingSchedule.Repeat lastRenderedRepeat;
    private String lastRenderedStart;
    private String lastRenderedEnd;

    private static final int MODE_ANIM_MS = 200;
    private static final int TEXT_FADE_MS = 150;
    private static final Interpolator EMPHASIZED_DECELERATE =
            new PathInterpolator(0.05f, 0.7f, 0.1f, 1f);
    private static final Interpolator STANDARD_EASE = new AccelerateDecelerateInterpolator();

    public static Intent intent(Context context) {
        return new Intent(context, ChargingActivity.class);
    }

    public static Intent intent(Context context, @Nullable String vin) {
        Intent intent = new Intent(context, ChargingActivity.class);
        if (vin != null && !vin.trim().isEmpty()) {
            intent.putExtra(EXTRA_VIN, OverdriveSession.normalizeVin(vin));
        }
        return intent;
    }

    public static Intent intentForOverdrive(Context context, @Nullable String vin) {
        Intent intent = intent(context, vin);
        intent.putExtra(EXTRA_EXPAND_OVERDRIVE, true);
        return intent;
    }

    static boolean showCarousel(int vehicleCount) {
        return VehicleCarouselView.showCarousel(vehicleCount);
    }

    static boolean isSameTarget(String loadedVin, String selectedVin) {
        return loadedVin != null && selectedVin != null && loadedVin.equals(selectedVin);
    }

    /** The VIN a save may write to, or null when the car changed underneath the draft. */
    static String saveVin(String loadedVin, String selectedVin) {
        return isSameTarget(loadedVin, selectedVin) ? selectedVin : null;
    }

    static String vinAt(List<VehicleSummary> cars, int index) {
        return VehicleCarouselView.vinAt(cars, index);
    }

    static int indexOfVin(List<VehicleSummary> cars, String vin) {
        return VehicleCarouselView.indexOfVehicle(cars, vin);
    }

    /** Seven Mon..Sun flags used to restore the chip row from the saved wire way. */
    static boolean[] weekdayChipStateFor(String chargeWay) {
        boolean[] state = new boolean[7];
        for (int day : ChargingSchedule.weekdaysFor(chargeWay)) {
            if (day >= 0 && day < state.length) state[day] = true;
        }
        return state;
    }

    static boolean canSaveCustomDays(Collection<Integer> days) {
        return days != null && !days.isEmpty();
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        BydWatchApp app = (BydWatchApp) getApplication();
        repository = app.getRepository();
        configStore = app.getConfigStore();
        odConfigStore = configStore;
        odDestroyed.set(false);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_charging);
        bindViews();
        applyInsets();
        applySystemBarAppearance();
        applyThemeColors();
        bindActions();

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                attemptClose();
            }
        });

        vehicles.clear();
        if (configStore != null) vehicles.addAll(configStore.getVehicles());
        if (vehicles.isEmpty()) {
            renderCarousel();
            setStatus(getString(R.string.charging_no_vehicles), true);
            updateSaveState();
            return;
        }
        selectedVin = preferredVin();
        odExpanded = !BuildConfig.DEMO_BUILD
                && getIntent() != null
                && getIntent().getBooleanExtra(EXTRA_EXPAND_OVERDRIVE, false);
        applyOdExpandedState();
        renderCarousel();
        load(selectedVin);
        refreshOverdriveSection(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshChargeNow();
        refreshOverdriveSection(false);
    }

    @Override
    protected void onDestroy() {
        invalidateOverdriveOnDestroy();
        io.shutdownNow();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ view wiring

    private void bindViews() {
        toolbar = findViewById(R.id.chargingToolbar);
        carousel = findViewById(R.id.layoutCarCarousel);
        carousel.setShowSwitchButton(false);
        carousel.setSelectOnCardClick(true);
        carousel.setOnVehicleSelectedListener(this::onCarouselSelected);
        carousel.setSwipeHintDismissed(
                configStore != null && configStore.isVehicleSwipeHintDismissed());
        carousel.setCardBinder((car, photo, emoji, name, meta) -> {
            String customName = configStore != null
                    ? configStore.getVehicleCustomName(car.vin) : "";
            name.setText(customName != null && !customName.trim().isEmpty()
                    ? customName.trim()
                    : VehicleSummary.formatDisplayModel(car.watchShortLabel()));
            boolean showPlate = configStore != null && configStore.isVehicleShowPlate(car.vin);
            String plate = configStore != null ? configStore.getVehiclePlate(car.vin) : "";
            plate = plate != null ? plate.trim() : "";
            if (plate.isEmpty() && car.plateNo != null) {
                plate = car.plateNo.trim();
            }
            if (showPlate && !plate.isEmpty()) {
                meta.setText(getString(R.string.charging_car_plate_fmt, plate));
            } else {
                meta.setText(getString(R.string.charging_car_meta_fmt, VehicleMeta.maskVin(car.vin)));
            }
            String path = configStore != null ? configStore.getVehicleIconPhoto(car.vin) : "";
            Bitmap iconBitmap = path != null && !path.isEmpty()
                    ? VehicleIconStore.loadPhoto(path) : null;
            if (iconBitmap != null) {
                photo.setImageBitmap(iconBitmap);
                photo.setVisibility(View.VISIBLE);
                emoji.setVisibility(View.GONE);
            } else {
                photo.setVisibility(View.GONE);
                String stored = configStore != null
                        ? configStore.getVehicleIconEmoji(car.vin) : "";
                emoji.setText(VehicleIconStore.emojiOrDefault(stored));
                emoji.setVisibility(View.VISIBLE);
            }
        });
        cardRepeat = findViewById(R.id.cardRepeat);
        cardRepeat.setClipChildren(false);
        cardRepeat.setClipToPadding(false);
        startTimeButton = findViewById(R.id.btnStartTime);
        endTimeButton = findViewById(R.id.btnEndTime);
        nextDayChip = findViewById(R.id.chipNextDay);
        dayChips = findViewById(R.id.dayChips);
        segmentIndicator = findViewById(R.id.segmentIndicator);
        dayChipViews = new MaterialButton[]{
                findViewById(R.id.chipDayMon),
                findViewById(R.id.chipDayTue),
                findViewById(R.id.chipDayWed),
                findViewById(R.id.chipDayThu),
                findViewById(R.id.chipDayFri),
                findViewById(R.id.chipDaySat),
                findViewById(R.id.chipDaySun)};
        enabledSwitch = findViewById(R.id.switchCharging);
        headline = findViewById(R.id.tvHeadline);
        subtitle = findViewById(R.id.tvSubtitle);
        windowBar = findViewById(R.id.windowBar);
        repeatButtons = new MaterialButton[]{
                findViewById(R.id.btnRepeatOnce),
                findViewById(R.id.btnRepeatDaily),
                findViewById(R.id.btnRepeatCustom)};
        save = findViewById(R.id.btnSave);
        status = findViewById(R.id.tvStatus);
        chargeNowButton = findViewById(R.id.btnChargeNow);
        chargeNowStatus = findViewById(R.id.tvChargeNowStatus);
        if (chargeNowButton != null) {
            chargeNowButton.setOnClickListener(v -> confirmStartChargingNow());
        }
        bindOverdriveViews();

        // First layout must place the pill without animating from x=0.
        segmentIndicator.getViewTreeObserver().addOnPreDrawListener(
                new ViewTreeObserver.OnPreDrawListener() {
                    @Override
                    public boolean onPreDraw() {
                        if (repeatButtons[0].getWidth() > 0) {
                            segmentIndicator.getViewTreeObserver()
                                    .removeOnPreDrawListener(this);
                            updateIndicator(false);
                        }
                        return true;
                    }
                });
    }

    private void applyInsets() {
        View appBar = findViewById(R.id.chargingAppBar);
        View footer = findViewById(R.id.chargingFooter);
        ViewCompat.setOnApplyWindowInsetsListener(appBar, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            view.setPadding(view.getPaddingLeft(), bars.top, view.getPaddingRight(),
                    view.getPaddingBottom());
            return insets;
        });
        ViewCompat.setOnApplyWindowInsetsListener(footer, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            view.setPadding(view.getPaddingLeft(), view.getPaddingTop(), view.getPaddingRight(),
                    Math.max(view.getPaddingBottom(), bars.bottom + dp(12)));
            return insets;
        });
    }

    private void applySystemBarAppearance() {
        boolean night = (getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        androidx.core.view.WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        controller.setAppearanceLightStatusBars(!night);
        controller.setAppearanceLightNavigationBars(!night);
    }

    private void applyThemeColors() {
        windowBar.setColors(
                MaterialColors.getColor(windowBar,
                        com.google.android.material.R.attr.colorSurfaceContainerHighest),
                MaterialColors.getColor(windowBar,
                        com.google.android.material.R.attr.colorPrimary),
                MaterialColors.getColor(windowBar,
                        com.google.android.material.R.attr.colorOnSurfaceVariant),
                MaterialColors.getColor(windowBar,
                        com.google.android.material.R.attr.colorOnSurfaceVariant));
    }

    private void bindActions() {
        toolbar.setNavigationOnClickListener(v -> attemptClose());

        enabledSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (binding) return;
            draftEnabled = checked;
            markDirty();
            renderDraft();
        });

        for (int i = 0; i < repeatButtons.length; i++) {
            final ChargingSchedule.Repeat repeat = REPEATS[i];
            repeatButtons[i].setOnClickListener(v -> {
                if (binding) return;
                draftRepeat = repeat;
                markDirty();
                renderDraft();
            });
        }

        for (int day = 0; day < dayChipViews.length; day++) {
            final int index = day;
            dayChipViews[day].setOnClickListener(v -> {
                if (binding) return;
                if (dayChipViews[index].isChecked()) {
                    draftDays.add(index);
                } else {
                    draftDays.remove(index);
                }
                markDirty();
                renderDraft();
            });
        }

        startTimeButton.setOnClickListener(v -> openTimePicker(true));
        endTimeButton.setOnClickListener(v -> openTimePicker(false));
        save.setOnClickListener(v -> save());
    }

    // ------------------------------------------------------------------ carousel

    /** Mirrors the main-page carousel: one page per car, peek card, dots and swipe hint. */
    private void renderCarousel() {
        if (carousel == null) return;
        carousel.setCars(vehicles, selectedVin);
        carousel.setVisibility(VehicleCarouselView.showCarousel(vehicles.size())
                ? View.VISIBLE : View.GONE);
    }

    private String preferredVin() {
        String requested = getIntent() != null
                ? getIntent().getStringExtra(EXTRA_VIN) : null;
        if (requested != null && !requested.trim().isEmpty()) {
            String wanted = OverdriveSession.normalizeVin(requested);
            for (VehicleSummary vehicle : vehicles) {
                if (vehicle != null && wanted.equals(OverdriveSession.normalizeVin(vehicle.vin))) {
                    return vehicle.vin;
                }
            }
        }
        String active = configStore != null ? configStore.getVin() : null;
        if (active != null) {
            for (VehicleSummary vehicle : vehicles) {
                if (vehicle != null && active.equals(vehicle.vin)) return vehicle.vin;
            }
        }
        VehicleSummary first = vehicles.get(0);
        return first != null ? first.vin : null;
    }

    private void load(String vin) {
        String previousVin = selectedVin;
        boolean vinChanged = previousVin != null && !previousVin.equals(vin);
        selectedVin = vin;
        final int requestGeneration = ++loadGeneration;
        saveGeneration++;
        saving = false;
        if (vinChanged) {
            invalidateChargeNowForVinChange();
            invalidateOverdriveForVinChange();
        }
        activeOdVin.set(OverdriveSession.normalizeVin(vin));
        loadedVin = null;
        dirty = false;
        renderCarousel();
        setStatus(getString(R.string.charging_loading), false);
        updateSaveState();
        if (vinChanged) {
            refreshChargeNow();
            refreshOverdriveSection(false);
        }
        io.execute(() -> {
            try {
                ChargingSchedule schedule = repository.getChargingSchedule(vin);
                runOnUiThread(() -> {
                    if (!isCurrentLoad(requestGeneration, vin)) return;
                    applyLoaded(vin, schedule);
                });
            } catch (ChargingException failure) {
                runOnUiThread(() -> {
                    if (!isCurrentLoad(requestGeneration, vin)) return;
                    setStatus(messageFor(failure.kind()), true);
                    updateSaveState();
                });
            }
        });
    }

    private boolean isCurrentLoad(int generation, String vin) {
        return !isDestroyed() && generation == loadGeneration
                && vin != null && vin.equals(selectedVin);
    }

    private void applyLoaded(String vin, ChargingSchedule schedule) {
        loadedVin = vin;
        loadedSchedule = schedule;
        dirty = false;

        draftEnabled = schedule.enabled();
        draftStart = schedule.startHhMm();
        draftEnd = schedule.endHhMm();
        draftDays.clear();

        boolean[] chipState = weekdayChipStateFor(schedule.chargeWay());
        boolean customDays = false;
        for (int day = 0; day < chipState.length; day++) {
            if (chipState[day]) {
                draftDays.add(day);
                customDays = true;
            }
        }
        if (customDays) {
            draftRepeat = ChargingSchedule.Repeat.CUSTOM;
        } else if (schedule.repeat() == ChargingSchedule.Repeat.DAILY) {
            draftRepeat = ChargingSchedule.Repeat.DAILY;
        } else {
            draftRepeat = ChargingSchedule.Repeat.ONCE;
        }

        setStatus("", false);
        renderDraft();
        updateSaveState();
    }

    private void renderDraft() {
        boolean custom = draftRepeat == ChargingSchedule.Repeat.CUSTOM;
        boolean repeatChanged = lastRenderedRepeat != null
                && lastRenderedRepeat != draftRepeat;

        binding = true;
        enabledSwitch.setChecked(draftEnabled);
        for (int i = 0; i < repeatButtons.length; i++) {
            repeatButtons[i].setChecked(REPEATS[i] == draftRepeat);
        }
        for (int day = 0; day < dayChipViews.length; day++) {
            dayChipViews[day].setChecked(draftDays.contains(day));
        }
        binding = false;

        setDayRowVisible(custom, repeatChanged);
        updateIndicator(repeatChanged);

        String end = endLabel();
        startTimeButton.setText(draftStart);
        endTimeButton.setText(end);
        String range = getString(R.string.charging_time_range_fmt, draftStart, end);

        String newHeadline;
        String newSubtitle;
        if (!draftEnabled) {
            newHeadline = getString(R.string.charging_off_headline);
            newSubtitle = range;
        } else if (custom) {
            newHeadline = getString(R.string.charging_repeat_custom_days);
            newSubtitle = draftDays.isEmpty()
                    ? getString(R.string.charging_applies_pick_days)
                    : dayListLabel() + " · " + range;
        } else if (draftRepeat == ChargingSchedule.Repeat.DAILY) {
            newHeadline = getString(R.string.charging_headline_nightly);
            newSubtitle = getString(R.string.charging_every_day_label) + " · " + range;
        } else {
            newHeadline = onceHeadline();
            newSubtitle = getString(R.string.charging_once_label) + " · " + range;
        }
        applyHeroText(newHeadline, newSubtitle, repeatChanged);

        boolean overnight = !ChargingSchedule.END_FULL.equals(draftEnd)
                && ChargingSchedule.wrapsPastMidnight(draftStart, draftEnd);
        nextDayChip.setVisibility(overnight ? View.VISIBLE : View.GONE);

        boolean timeChanged = lastRenderedStart != null
                && (!lastRenderedStart.equals(draftStart)
                || !lastRenderedEnd.equals(draftEnd));
        windowBar.setWindow(draftStart, draftEnd, draftEnabled, timeChanged);
        lastRenderedStart = draftStart;
        lastRenderedEnd = draftEnd;
        lastRenderedRepeat = draftRepeat;

        startTimeButton.setContentDescription(
                getString(R.string.charging_start_time_a11y_fmt, draftStart));
        endTimeButton.setContentDescription(
                getString(R.string.charging_end_time_a11y_fmt, end));
        windowBar.setContentDescription(
                getString(R.string.charging_window_a11y_fmt, draftStart, end));
        updateSaveState();
    }

    private void applyHeroText(String newHeadline, String newSubtitle, boolean animate) {
        if (!animate || !ChargingMotion.enabled()) {
            headline.animate().cancel();
            subtitle.animate().cancel();
            headline.setAlpha(1f);
            headline.setTranslationY(0f);
            headline.setText(newHeadline);
            subtitle.setAlpha(1f);
            subtitle.setTranslationY(0f);
            subtitle.setText(newSubtitle);
            return;
        }
        crossfadeText(headline, newHeadline);
        crossfadeText(subtitle, newSubtitle);
    }

    private void crossfadeText(TextView view, String text) {
        view.animate().cancel();
        view.animate()
                .alpha(0f)
                .setDuration(TEXT_FADE_MS)
                .setInterpolator(STANDARD_EASE)
                .withEndAction(() -> {
                    if (isDestroyed()) return;
                    view.setText(text);
                    view.setTranslationY(dp(4));
                    view.animate()
                            .alpha(1f)
                            .translationY(0f)
                            .setDuration(TEXT_FADE_MS)
                            .setInterpolator(STANDARD_EASE)
                            .start();
                })
                .start();
    }

    private void setDayRowVisible(boolean show, boolean animate) {
        if (dayRowShown == show
                && (show ? dayChips.getVisibility() == View.VISIBLE
                : dayChips.getVisibility() == View.GONE)) {
            setDayChipsInteractive(show);
            return;
        }
        dayRowShown = show;
        setDayChipsInteractive(show);
        if (dayRowAnimator != null) {
            dayRowAnimator.cancel();
            dayRowAnimator = null;
        }
        int targetHeight = measureDayRowHeight();

        if (!animate || !ChargingMotion.enabled()) {
            dayChips.setAlpha(1f);
            setDayRowHeight(ViewGroup.LayoutParams.WRAP_CONTENT);
            dayChips.setVisibility(show ? View.VISIBLE : View.GONE);
            return;
        }

        boolean wasVisible = dayChips.getVisibility() == View.VISIBLE;
        int startHeight = show ? (wasVisible ? dayChips.getHeight() : 0)
                : dayChips.getHeight();
        if (!show && startHeight <= 0) startHeight = targetHeight;
        int endHeight = show ? targetHeight : 0;
        final int fromHeight = startHeight;
        final int toHeight = endHeight;

        dayChips.setVisibility(View.VISIBLE);
        setDayRowHeight(show ? 0 : startHeight);
        dayChips.setAlpha(show ? 0f : 1f);
        dayRowAnimator = ValueAnimator.ofFloat(0f, 1f);
        dayRowAnimator.setDuration(MODE_ANIM_MS);
        dayRowAnimator.setInterpolator(STANDARD_EASE);
        dayRowAnimator.addUpdateListener(animator -> {
            float fraction = animator.getAnimatedFraction();
            int height = Math.round(fromHeight + (toHeight - fromHeight) * fraction);
            setDayRowHeight(height);
            dayChips.setAlpha(show ? fraction : 1f - fraction);
        });
        dayRowAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animator) {
                if (show) {
                    setDayRowHeight(ViewGroup.LayoutParams.WRAP_CONTENT);
                    dayChips.setAlpha(1f);
                } else {
                    dayChips.setVisibility(View.GONE);
                    setDayRowHeight(ViewGroup.LayoutParams.WRAP_CONTENT);
                    dayChips.setAlpha(1f);
                }
            }
        });
        dayRowAnimator.start();
    }

    private int measureDayRowHeight() {
        int width = dayChips.getWidth();
        if (width <= 0) {
            width = getResources().getDisplayMetrics().widthPixels - dp(64);
        }
        dayChips.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        return dayChips.getMeasuredHeight();
    }

    private void setDayRowHeight(int height) {
        ViewGroup.LayoutParams params = dayChips.getLayoutParams();
        if (params.height != height) {
            params.height = height;
            dayChips.setLayoutParams(params);
        }
    }

    private void setDayChipsInteractive(boolean enabled) {
        for (MaterialButton button : dayChipViews) {
            button.setEnabled(enabled);
            button.setClickable(enabled);
            button.setFocusable(enabled);
        }
    }

    private void updateIndicator(boolean animate) {
        MaterialButton target = repeatButtons[repeatIndex(draftRepeat)];
        if (target.getWidth() <= 0) return;
        float targetX = target.getLeft();
        int targetWidth = target.getWidth();

        if (indicatorAnimator != null) {
            indicatorAnimator.cancel();
            indicatorAnimator = null;
        }
        int startWidth = segmentIndicator.getWidth();
        if (!animate || !ChargingMotion.enabled() || startWidth <= 0) {
            setIndicatorBounds(targetX, targetWidth);
            return;
        }
        float startX = segmentIndicator.getTranslationX();
        indicatorAnimator = ValueAnimator.ofFloat(0f, 1f);
        indicatorAnimator.setDuration(MODE_ANIM_MS);
        indicatorAnimator.setInterpolator(EMPHASIZED_DECELERATE);
        indicatorAnimator.addUpdateListener(animator -> {
            float fraction = animator.getAnimatedFraction();
            setIndicatorBounds(
                    startX + (targetX - startX) * fraction,
                    Math.round(startWidth + (targetWidth - startWidth) * fraction));
        });
        indicatorAnimator.start();
    }

    private void setIndicatorBounds(float translationX, int width) {
        ViewGroup.LayoutParams params = segmentIndicator.getLayoutParams();
        if (params.width != width) {
            params.width = width;
            segmentIndicator.setLayoutParams(params);
        }
        segmentIndicator.setTranslationX(translationX);
    }

    private static int repeatIndex(ChargingSchedule.Repeat repeat) {
        for (int i = 0; i < REPEATS.length; i++) {
            if (REPEATS[i] == repeat) return i;
        }
        return 0;
    }

    private String endLabel() {
        return ChargingSchedule.END_FULL.equals(draftEnd)
                ? getString(R.string.charging_full) : draftEnd;
    }

    private String onceHeadline() {
        int minutes = ChargingSchedule.minutesOfDay(draftStart, 0);
        Calendar at = Calendar.getInstance();
        at.set(Calendar.HOUR_OF_DAY, minutes / 60);
        at.set(Calendar.MINUTE, minutes % 60);
        at.set(Calendar.SECOND, 0);
        at.set(Calendar.MILLISECOND, 0);
        if (!at.after(Calendar.getInstance())) {
            at.add(Calendar.DAY_OF_YEAR, 1);
        }
        int index = (at.get(Calendar.DAY_OF_WEEK) + 5) % 7;
        return getString(R.string.charging_once_on_fmt, getString(dayLabelRes()[index]));
    }

    private String dayListLabel() {
        List<String> selected = new ArrayList<>();
        int[] labels = dayLabelRes();
        for (int day : draftDays) {
            if (day >= 0 && day < labels.length) selected.add(getString(labels[day]));
        }
        return TextUtils.join(", ", selected);
    }

    private static int[] dayLabelRes() {
        return new int[]{
                R.string.charging_day_mon,
                R.string.charging_day_tue,
                R.string.charging_day_wed,
                R.string.charging_day_thu,
                R.string.charging_day_fri,
                R.string.charging_day_sat,
                R.string.charging_day_sun};
    }

    private void openTimePicker(boolean start) {
        String current = start ? draftStart : draftEnd;
        if (!ChargingSchedule.isValidTime(current)) current = draftStart;
        int hour = ChargingSchedule.minutesOfDay(current, 0) / 60;
        int minute = ChargingSchedule.minutesOfDay(current, 0) % 60;
        MaterialTimePicker picker = new MaterialTimePicker.Builder()
                .setTimeFormat(TimeFormat.CLOCK_24H)
                .setHour(hour)
                .setMinute(minute)
                .setInputMode(MaterialTimePicker.INPUT_MODE_KEYBOARD)
                .setTitleText(start ? R.string.charging_start : R.string.charging_end)
                .build();
        picker.addOnPositiveButtonClickListener(view ->
                applyPickedTime(start, picker.getHour(), picker.getMinute()));
        picker.show(getSupportFragmentManager(), start ? TIME_PICKER_START : TIME_PICKER_END);
    }

    void applyPickedTime(boolean start, int hour, int minute) {
        String value = ChargingSchedule.formatTime(hour, minute);
        if (start) {
            draftStart = value;
        } else {
            draftEnd = value;
        }
        markDirty();
        renderDraft();
    }

    private void markDirty() {
        dirty = true;
        updateSaveState();
    }

    private void updateSaveState() {
        if (save == null) return;
        if (saving) {
            save.setText(R.string.charging_saving);
            save.setEnabled(false);
            return;
        }
        if (!dirty) {
            save.setText(R.string.charging_saved_state);
            save.setEnabled(false);
        } else {
            save.setText(R.string.charging_save_changes);
            save.setEnabled(loadedVin != null && !vehicles.isEmpty());
        }
    }

    private void save() {
        if (saving) return;
        if (saveVin(loadedVin, selectedVin) == null) {
            setStatus(getString(R.string.charging_car_changed), true);
            return;
        }
        if (!ChargingSchedule.isValidTime(draftStart)
                || (!ChargingSchedule.END_FULL.equals(draftEnd)
                && !ChargingSchedule.isValidTime(draftEnd))) {
            setStatus(getString(R.string.charging_invalid_time), true);
            return;
        }
        if (draftRepeat == ChargingSchedule.Repeat.CUSTOM
                && !canSaveCustomDays(draftDays)) {
            setStatus(getString(R.string.charging_pick_days), true);
            return;
        }
        String chargeWay = draftRepeat == ChargingSchedule.Repeat.CUSTOM
                ? ChargingSchedule.weekdayWay(draftDays)
                : ChargingSchedule.chargeWayFor(draftRepeat);
        saveNow(new ChargingSchedule(draftEnabled, draftStart, draftEnd, chargeWay));
    }

    private void saveNow(ChargingSchedule schedule) {
        final String targetVin = loadedVin;
        final int requestGeneration = ++saveGeneration;
        saving = true;
        updateSaveState();
        io.execute(() -> {
            try {
                ChargingSaveResult result = repository.setChargingSchedule(targetVin, schedule);
                runOnUiThread(() -> {
                    if (!isCurrentSave(requestGeneration, targetVin)) return;
                    saving = false;
                    loadedSchedule = schedule;
                    dirty = false;
                    setStatus(getString(result == ChargingSaveResult.APPLIED
                            ? R.string.charging_saved : R.string.charging_not_confirmed), false);
                    updateSaveState();
                });
            } catch (ChargingException failure) {
                runOnUiThread(() -> {
                    if (!isCurrentSave(requestGeneration, targetVin)) return;
                    saving = false;
                    setStatus(messageFor(failure.kind()), true);
                    updateSaveState();
                });
            }
        });
    }

    private boolean isCurrentSave(int generation, String vin) {
        return !isDestroyed() && generation == saveGeneration
                && vin != null && vin.equals(selectedVin) && vin.equals(loadedVin);
    }

    private boolean onCarouselSelected(String vin) {
        if (vin == null || vin.equals(selectedVin)) return false;
        if (dirty) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.charging_discard_title)
                    .setMessage(R.string.charging_discard_message)
                    .setPositiveButton(R.string.charging_discard_confirm,
                            (dialog, which) -> {
                                dirty = false;
                                load(vin);
                            })
                    .setNegativeButton(R.string.charging_cancel, null)
                    .show();
            return false;
        }
        load(vin);
        return true;
    }

    /** Show Charge now only when the cloud confirms the car is plugged in and waiting. */
    private void refreshChargeNow() {
        if (chargeNowButton == null) return;
        if (chargeNowStarting) return;
        final int generation = ++chargeNowRequestGeneration;
        chargeNowButton.setVisibility(View.GONE);
        clearChargeNowStatus();
        final String vin = selectedVin;
        final BydRepository repo = repository;
        if (repo == null || vin == null || vin.trim().isEmpty()) {
            lastCloudStatus.set(null);
            updateOverdriveStartButton();
            return;
        }
        repo.getExecutor().execute(() -> {
            try {
                ChargingStatus status = repo.getChargingStatus(vin);
                runOnUiThread(() -> {
                    if (!isCurrentChargeNow(generation, vin)) return;
                    lastCloudStatus.set(new CloudStatusSnapshot(vin, status));
                    if (!ChargingStartGuard.isInFlight(vin)) {
                        ChargingStartGuard.reconcileIfProven(vin, status);
                    }
                    if (status.offersChargeNow()
                            && !ChargingStartGuard.isInFlight(vin)
                            && !ChargingStartGuard.isOutcomeUnknown(vin)) {
                        chargeNowButton.setText(R.string.battery_charge_now);
                        chargeNowButton.setEnabled(true);
                        chargeNowButton.setVisibility(View.VISIBLE);
                    } else {
                        chargeNowButton.setVisibility(View.GONE);
                        if (ChargingStartGuard.isOutcomeUnknown(vin)) {
                            showChargeNowStatus(
                                    getString(R.string.charging_start_outcome_unknown), true);
                        }
                    }
                    updateOverdriveStartButton();
                });
            } catch (ChargingException failure) {
                runOnUiThread(() -> {
                    if (!isCurrentChargeNow(generation, vin)) return;
                    lastCloudStatus.set(null);
                    chargeNowButton.setVisibility(View.GONE);
                    if (ChargingStartGuard.isOutcomeUnknown(vin)) {
                        showChargeNowStatus(
                                getString(R.string.charging_start_outcome_unknown), true);
                    }
                    updateOverdriveStartButton();
                });
            }
        });
    }

    private void invalidateChargeNowForVinChange() {
        chargeNowRequestGeneration++;
        chargeNowStarting = false;
        lastCloudStatus.set(null);
        if (chargeNowButton != null) {
            chargeNowButton.setEnabled(true);
            chargeNowButton.setText(R.string.battery_charge_now);
            chargeNowButton.setVisibility(View.GONE);
        }
        clearChargeNowStatus();
    }

    private boolean isCurrentChargeNow(int generation, String vin) {
        return !isDestroyed() && generation == chargeNowRequestGeneration
                && vin != null && vin.equals(selectedVin);
    }

    private void confirmStartChargingNow() {
        if (chargeNowStarting) return;
        if (ChargingStartGuard.isInFlight(selectedVin)) {
            showChargeNowStatus(getString(R.string.charging_start_in_flight), true);
            return;
        }
        if (ChargingStartGuard.isOutcomeUnknown(selectedVin)) {
            showChargeNowStatus(getString(R.string.charging_start_outcome_unknown), true);
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.charging_charge_now_confirm_title)
                .setMessage(R.string.charging_charge_now_confirm_message)
                .setNegativeButton(R.string.charging_charge_now_confirm_cancel, null)
                .setPositiveButton(R.string.charging_charge_now_confirm_start,
                        (dialog, which) -> startChargingNow())
                .show();
    }

    private void startChargingNow() {
        if (chargeNowStarting || repository == null) return;
        final String vin = selectedVin;
        if (vin == null || vin.trim().isEmpty()) return;
        final ChargingStartGuard.Token guardToken =
                ChargingStartGuard.begin(vin, ChargingStartGuard.Transport.CLOUD);
        if (guardToken == null) {
            showChargeNowStatus(getString(ChargingStartGuard.isOutcomeUnknown(vin)
                    ? R.string.charging_start_outcome_unknown
                    : R.string.charging_start_in_flight), true);
            updateOverdriveStartButton();
            return;
        }
        final int generation = ++chargeNowRequestGeneration;
        chargeNowStarting = true;
        clearChargeNowStatus();
        chargeNowButton.setEnabled(false);
        chargeNowButton.setText(R.string.battery_charge_now_starting);
        updateOverdriveStartButton();
        final BydRepository repo = repository;
        repo.getExecutor().execute(() -> {
            try {
                ChargingSaveResult result = repo.startChargingNow(vin);
                ChargingStartGuard.completeKnown(guardToken);
                runOnUiThread(() -> {
                    if (!isCurrentChargeNow(generation, vin)) return;
                    chargeNowStarting = false;
                    if (result == ChargingSaveResult.APPLIED) {
                        chargeNowButton.setVisibility(View.GONE);
                        showChargeNowStatus(getString(R.string.battery_charge_now_started), false);
                    } else {
                        restoreChargeNowButton();
                        showChargeNowStatus(getString(R.string.battery_charge_now_not_confirmed), true);
                    }
                    updateOverdriveStartButton();
                });
            } catch (ChargingException failure) {
                boolean unknown = failure.kind() == ChargingException.Kind.UNREACHABLE;
                if (unknown) {
                    ChargingStartGuard.completeUnknown(guardToken);
                } else {
                    ChargingStartGuard.completeKnown(guardToken);
                }
                runOnUiThread(() -> {
                    if (!isCurrentChargeNow(generation, vin)) return;
                    chargeNowStarting = false;
                    restoreChargeNowButton();
                    showChargeNowStatus(unknown
                            ? getString(R.string.charging_unreachable)
                            : chargeNowErrorMessage(failure.kind()), true);
                    updateOverdriveStartButton();
                });
            }
        });
    }

    private void restoreChargeNowButton() {
        chargeNowButton.setEnabled(true);
        chargeNowButton.setText(R.string.battery_charge_now);
        chargeNowButton.setVisibility(View.VISIBLE);
    }

    private void clearChargeNowStatus() {
        if (chargeNowStatus == null) return;
        chargeNowStatus.setVisibility(View.GONE);
        chargeNowStatus.setText("");
    }

    private void showChargeNowStatus(String message, boolean error) {
        if (chargeNowStatus == null) return;
        chargeNowStatus.setVisibility(View.VISIBLE);
        chargeNowStatus.setText(message);
        chargeNowStatus.setTextColor(androidx.core.content.ContextCompat.getColor(this,
                error ? R.color.accent_rose : R.color.accent_emerald));
    }

    private String chargeNowErrorMessage(ChargingException.Kind kind) {
        if (kind == ChargingException.Kind.UNREACHABLE) {
            return getString(R.string.charging_unreachable);
        }
        if (kind == ChargingException.Kind.AUTH) return getString(R.string.charging_auth);
        if (kind == ChargingException.Kind.UNKNOWN_VEHICLE) {
            return getString(R.string.charging_unknown_vehicle);
        }
        if (kind == ChargingException.Kind.UNSUPPORTED) {
            return getString(R.string.charging_unsupported);
        }
        return getString(R.string.battery_charge_now_error);
    }

    private void attemptClose() {
        if (!dirty) {
            finish();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.charging_discard_title)
                .setMessage(R.string.charging_discard_message)
                .setPositiveButton(R.string.charging_discard_confirm,
                        (dialog, which) -> finish())
                .setNegativeButton(R.string.charging_cancel, null)
                .show();
    }

    // ------------------------------------------------------------------ OverDrive integration

    private void bindOverdriveViews() {
        btnStartOverdrive = findViewById(R.id.btnStartOverdrive);
        tvOverdriveStartStatus = findViewById(R.id.tvOverdriveStartStatus);
        cardOverdriveSection = findViewById(R.id.cardOverdriveSection);
        rowOdHeader = findViewById(R.id.rowOdHeader);
        layoutOdBody = findViewById(R.id.layoutOdBody);
        btnOdExpandToggle = findViewById(R.id.btnOdExpandToggle);
        tvOdStatusBadge = findViewById(R.id.tvOdStatusBadge);
        tvOdDetail = findViewById(R.id.tvOdDetail);
        btnOdRefresh = findViewById(R.id.btnOdRefresh);
        btnOdSetup = findViewById(R.id.btnOdSetup);
        btnOdOpenDashboard = findViewById(R.id.btnOdOpenDashboard);
        toggleOdCurrentLimit = findViewById(R.id.toggleOdCurrentLimit);
        tvOdCurrentHint = findViewById(R.id.tvOdCurrentHint);
        tvOdActionStatus = findViewById(R.id.tvOdActionStatus);

        if (BuildConfig.DEMO_BUILD) {
            if (cardOverdriveSection != null) cardOverdriveSection.setVisibility(View.GONE);
            if (btnStartOverdrive != null) btnStartOverdrive.setVisibility(View.GONE);
            if (tvOverdriveStartStatus != null) tvOverdriveStartStatus.setVisibility(View.GONE);
            return;
        }

        if (btnStartOverdrive != null) {
            btnStartOverdrive.setOnClickListener(v -> confirmStartOverdrive());
        }
        if (tvOverdriveStartStatus != null) {
            tvOverdriveStartStatus.setOnClickListener(v -> confirmClearUnknownStartLock());
        }
        if (chargeNowStatus != null) {
            chargeNowStatus.setOnClickListener(v -> confirmClearUnknownStartLock());
        }
        View.OnClickListener toggleExpand = v -> {
            odExpanded = !odExpanded;
            applyOdExpandedState();
            if (odExpanded) refreshOverdriveSection(false);
        };
        if (rowOdHeader != null) rowOdHeader.setOnClickListener(toggleExpand);
        if (btnOdExpandToggle != null) btnOdExpandToggle.setOnClickListener(toggleExpand);
        if (btnOdRefresh != null) btnOdRefresh.setOnClickListener(v -> refreshOverdriveSection(true));
        if (btnOdSetup != null) {
            btnOdSetup.setOnClickListener(v -> startActivity(
                    AdvancedActivity.intent(this, selectedVin)));
        }
        if (btnOdOpenDashboard != null) {
            btnOdOpenDashboard.setOnClickListener(v -> startActivity(
                    CarWebActivity.intent(this, selectedVin, null, null)));
        }
        if (toggleOdCurrentLimit != null) {
            toggleOdCurrentLimit.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
                if (odBinding || !isChecked) return;
                int state = odStateForButton(checkedId);
                if (state != 0) writeOdCurrentLimit(state);
            });
        }
        applyOdExpandedState();
    }

    private void applyOdExpandedState() {
        if (layoutOdBody != null) {
            layoutOdBody.setVisibility(odExpanded ? View.VISIBLE : View.GONE);
        }
        if (btnOdExpandToggle != null) {
            btnOdExpandToggle.setText(odExpanded ? "▴" : "▾");
        }
    }

    private int bumpOdGeneration() {
        odGeneration++;
        return activeOdGeneration.incrementAndGet();
    }

    private int bumpOdStartGeneration() {
        odStartGeneration++;
        return activeOdStartGeneration.incrementAndGet();
    }

    private void setOdConnected(boolean connected) {
        odConnected = connected;
        activeOdConnected.set(connected);
    }

    private ChargingStatus cloudStatusFor(String vin) {
        CloudStatusSnapshot snap = lastCloudStatus.get();
        String norm = OverdriveSession.normalizeVin(vin);
        if (snap == null || norm.isEmpty() || !norm.equals(snap.vin)) return null;
        return snap.status;
    }

    private OverdriveWritePermit captureOdWritePermit(String vin, boolean forStart,
                                                      @Nullable OverdriveStartEligibility.FreshCheck freshCheck) {
        if (odDestroyed.get() || !activeOdConnected.get() || !odConnected) return null;
        String norm = OverdriveSession.normalizeVin(vin);
        if (norm.isEmpty() || !norm.equals(activeOdVin.get())) return null;
        if (OverdriveSession.isBindingAmbiguous(this, norm)) return null;
        if (!OverdriveSession.isAccountValid(this, norm)) return null;
        String origin = OverdriveSession.origin(this, norm);
        String deviceId = OverdriveSession.deviceId(this, norm);
        long now = nowMs();
        if (origin.isEmpty() || deviceId == null || deviceId.isEmpty()
                || !OverdriveSession.hasJwt(this, norm, now)) {
            return null;
        }
        String jwt = OverdriveSession.jwt(this, norm);
        if (jwt == null || jwt.isEmpty()) return null;
        ConfigStore store = odConfigStore;
        String accountKey = OverdriveSession.currentAccountKey(store);
        long revision = OverdriveSession.revision(norm);
        int gen = activeOdGeneration.get();
        int startGen = forStart ? activeOdStartGeneration.get() : -1;
        OverdriveWritePermit permit = new OverdriveWritePermit(
                norm, origin, deviceId, accountKey, revision, gen, startGen,
                jwt, forStart, freshCheck, store);
        return isWritePermitValid(getApplicationContext(), permit, now) ? permit : null;
    }

    /** Thread-safe pre-send validity gate checked on the worker immediately before any OverDrive write. */
    private boolean isWritePermitValid(Context app, OverdriveWritePermit permit, long now) {
        if (permit == null || app == null) return false;
        if (odDestroyed.get() || !activeOdConnected.get()) return false;
        if (permit.vin.isEmpty() || !permit.vin.equals(activeOdVin.get())) return false;
        if (permit.generation != activeOdGeneration.get()) return false;
        if (permit.startGeneration >= 0 && permit.startGeneration != activeOdStartGeneration.get()) {
            return false;
        }
        if (permit.origin.isEmpty() || permit.deviceId.isEmpty() || permit.jwt.isEmpty()) {
            return false;
        }
        if (permit.sessionRevision != OverdriveSession.revision(permit.vin)) return false;
        String currentAccount = OverdriveSession.currentAccountKey(permit.store);
        if (!permit.accountKey.equals(currentAccount)) return false;
        if (!OverdriveSession.isAccountValid(app, permit.vin)) return false;
        if (OverdriveSession.isBindingAmbiguous(app, permit.vin)) return false;
        String currentOrigin = OverdriveSession.origin(app, permit.vin);
        if (!permit.origin.equalsIgnoreCase(currentOrigin)) return false;
        String currentDevice = OverdriveSession.deviceId(app, permit.vin);
        if (currentDevice == null || !permit.deviceId.equalsIgnoreCase(currentDevice)) return false;
        if (!OverdriveSession.hasJwt(app, permit.vin, now)) return false;
        String currentJwt = OverdriveSession.jwt(app, permit.vin);
        if (currentJwt == null || !permit.jwt.equals(currentJwt)) return false;
        if (permit.requireFreshStartCheck) {
            return OverdriveStartEligibility.canStart(
                    permit.freshCheck,
                    permit.vin,
                    currentOrigin,
                    currentDevice,
                    currentAccount,
                    permit.sessionRevision,
                    true,
                    false,
                    OverdriveSession.isOwnerAttested(app, permit.vin),
                    cloudStatusFor(permit.vin),
                    false,
                    false,
                    BuildConfig.DEMO_BUILD,
                    now);
        }
        return true;
    }

    private void invalidateOverdriveOnDestroy() {
        odDestroyed.set(true);
        bumpOdGeneration();
        bumpOdStartGeneration();
        setOdConnected(false);
        activeOdVin.set("");
        odFreshCheck = null;
        odStartInFlight = false;
    }

    private void invalidateOverdriveForVinChange() {
        bumpOdGeneration();
        bumpOdStartGeneration();
        activeOdVin.set("");
        odFreshCheck = null;
        setOdConnected(false);
        odStartInFlight = false;
        clearOdActionStatus();
        clearOdStartStatus();
        updateOverdriveStartButton();
        setOdControlsEnabled(false);
    }

    private void refreshOverdriveSection(boolean userInitiated) {
        if (BuildConfig.DEMO_BUILD || cardOverdriveSection == null) return;
        final String vin = selectedVin;
        final int run = bumpOdGeneration();
        activeOdVin.set(OverdriveSession.normalizeVin(vin));
        odFreshCheck = null;
        setOdConnected(false);
        if (btnOdOpenDashboard != null) {
            boolean showDash = configStore != null && configStore.isShowOverdriveMenu()
                    && vin != null && !OverdriveSession.baseUrl(this, vin).isEmpty();
            btnOdOpenDashboard.setVisibility(showDash ? View.VISIBLE : View.GONE);
        }
        updateOverdriveStartButton();
        setOdControlsEnabled(false);

        if (userInitiated && vin != null && !vin.trim().isEmpty()
                && ChargingStartGuard.isOutcomeUnknown(vin)) {
            // OverDrive read probes cannot prove whether charging started;
            // request a fresh BYD Cloud status read instead of unlocking blindly.
            refreshChargeNow();
        }

        if (vin == null || vin.trim().isEmpty()) {
            renderOdBadge(getString(R.string.charging_od_not_setup), R.color.text_muted,
                    getString(R.string.advanced_overdrive_no_vehicle));
            return;
        }
        if (OverdriveSession.isBindingAmbiguous(this, vin)) {
            renderOdBadge(getString(R.string.charging_od_conflict), R.color.accent_rose,
                    getString(R.string.advanced_overdrive_ambiguous));
            return;
        }
        if (!OverdriveSession.isAccountValid(this, vin)) {
            renderOdBadge(getString(R.string.overdrive_status_login_needed), R.color.accent_amber,
                    getString(R.string.charging_od_account_changed));
            return;
        }
        final String base = OverdriveSession.baseUrl(this, vin);
        final String boundDevice = OverdriveSession.deviceId(this, vin);
        if (base.isEmpty()) {
            renderOdBadge(getString(R.string.charging_od_not_setup), R.color.text_muted,
                    getString(R.string.overdrive_status_detail_unreachable));
            return;
        }
        final long revision = OverdriveSession.revision(vin);
        final String accountKey = OverdriveSession.currentAccountKey(configStore);
        renderOdBadge(getString(R.string.overdrive_status_checking), R.color.text_muted,
                getString(R.string.overdrive_controls_detail_loading));

        final Context app = getApplicationContext();
        OverdriveWork.run(() -> {
            long checkTime = nowMs();
            String liveDeviceId = OverdriveClient.deviceId(base);
            if (liveDeviceId == null) {
                postOd(run, vin, revision, () -> renderOdBadge(
                        getString(R.string.overdrive_status_unreachable), R.color.accent_rose,
                        getString(R.string.overdrive_status_detail_unreachable)));
                return;
            }
            if (boundDevice != null && !boundDevice.isEmpty()
                    && !boundDevice.equalsIgnoreCase(liveDeviceId)) {
                postOd(run, vin, revision, () -> renderOdBadge(
                        getString(R.string.overdrive_status_unreachable), R.color.accent_rose,
                        getString(R.string.charging_od_device_mismatch)));
                return;
            }
            String jwt = OverdriveSession.hasJwt(app, vin, checkTime)
                    ? OverdriveSession.jwt(app, vin) : null;
            if (jwt == null) {
                postOd(run, vin, revision, () -> renderOdBadge(
                        getString(R.string.overdrive_status_login_needed), R.color.accent_amber,
                        getString(R.string.overdrive_status_detail_login_needed)));
                return;
            }

            OverdriveClient.Outcome<OverdriveApi.CurrentLimit> current =
                    OverdriveClient.currentLimit(base, jwt);
            if (current.authFailed()) {
                OverdriveSession.clearJwtIfMatches(app, vin, revision, jwt);
                runOnUiThread(() -> {
                    if (isDestroyed() || run != odGeneration || !isSameTarget(vin, selectedVin)) {
                        return;
                    }
                    odFreshCheck = null;
                    setOdConnected(false);
                    renderOdBadge(getString(R.string.overdrive_status_login_needed),
                            R.color.accent_amber,
                            getString(R.string.overdrive_status_detail_login_needed));
                    updateOverdriveStartButton();
                });
                return;
            }

            boolean nativeAuthed = current.ok();
            String probeError = current.error;
            if (!nativeAuthed && !current.unreachable()) {
                // Fallback auth-readiness probe only: OverdriveClient has no other authenticated
                // read endpoint besides ac-charge-current-limit and charging-schedule. The
                // schedule payload is intentionally discarded — never displayed, stored, or edited.
                OverdriveClient.Outcome<OverdriveApi.Schedule> authProbe =
                        probeOverdriveNativeAuthFallback(base, jwt);
                if (authProbe.authFailed()) {
                    OverdriveSession.clearJwtIfMatches(app, vin, revision, jwt);
                    runOnUiThread(() -> {
                        if (isDestroyed() || run != odGeneration || !isSameTarget(vin, selectedVin)) {
                            return;
                        }
                        odFreshCheck = null;
                        setOdConnected(false);
                        renderOdBadge(getString(R.string.overdrive_status_login_needed),
                                R.color.accent_amber,
                                getString(R.string.overdrive_status_detail_login_needed));
                        updateOverdriveStartButton();
                    });
                    return;
                }
                nativeAuthed = authProbe.ok();
                if (!nativeAuthed && probeError == null) {
                    probeError = authProbe.error;
                }
            }

            long verifiedAt = nowMs();
            OverdriveStartEligibility.FreshCheck check = new OverdriveStartEligibility.FreshCheck(
                    vin,
                    base,
                    boundDevice != null ? boundDevice : "",
                    liveDeviceId,
                    accountKey,
                    revision,
                    verifiedAt,
                    true,
                    nativeAuthed);

            final boolean isAuthed = nativeAuthed;
            final String finalError = probeError;
            postOd(run, vin, revision, () -> {
                odFreshCheck = check;
                setOdConnected(isAuthed);
                if (isAuthed) {
                    renderOdBadge(getString(R.string.overdrive_status_connected),
                            R.color.accent_emerald,
                            getString(R.string.overdrive_status_detail_connected));
                } else {
                    renderOdBadge(getString(R.string.overdrive_status_unreachable),
                            R.color.accent_rose,
                            finalError != null ? finalError
                                    : getString(R.string.overdrive_controls_error_generic));
                }
                applyOdCurrentLimit(current.ok() ? current.value : null);
                updateOverdriveStartButton();
            });
        });
    }

    /**
     * Isolated read-only native authentication fallback used solely when the AC current limit
     * endpoint fails without an auth or transport error (e.g. unsupported on a vehicle model).
     * Never exposes or mutates any charging schedule.
     */
    private static OverdriveClient.Outcome<OverdriveApi.Schedule> probeOverdriveNativeAuthFallback(
            String base, String jwt) {
        return OverdriveClient.schedule(base, jwt);
    }

    private void postOd(int run, String vin, long revision, Runnable action) {
        runOnUiThread(() -> {
            if (isDestroyed()
                    || run != odGeneration
                    || !isSameTarget(vin, selectedVin)
                    || revision != OverdriveSession.revision(vin)) {
                return;
            }
            action.run();
        });
    }

    private void renderOdBadge(String badge, int colorRes, String detail) {
        if (tvOdStatusBadge != null) {
            tvOdStatusBadge.setText(badge);
            tvOdStatusBadge.setTextColor(androidx.core.content.ContextCompat.getColor(this, colorRes));
        }
        if (tvOdDetail != null) {
            tvOdDetail.setText(detail);
        }
    }

    private boolean isOverdriveStartEligibleNow() {
        if (BuildConfig.DEMO_BUILD || selectedVin == null || selectedVin.trim().isEmpty()) {
            return false;
        }
        String vin = selectedVin;
        long now = nowMs();
        return OverdriveStartEligibility.canStart(
                odFreshCheck,
                vin,
                OverdriveSession.origin(this, vin),
                OverdriveSession.deviceId(this, vin),
                OverdriveSession.currentAccountKey(configStore),
                OverdriveSession.revision(vin),
                OverdriveSession.hasJwt(this, vin, now),
                OverdriveSession.isBindingAmbiguous(this, vin),
                OverdriveSession.isOwnerAttested(this, vin),
                cloudStatusFor(vin),
                ChargingStartGuard.isInFlight(vin),
                ChargingStartGuard.isOutcomeUnknown(vin),
                BuildConfig.DEMO_BUILD,
                now);
    }

    private void updateOverdriveStartButton() {
        if (btnStartOverdrive == null) return;
        if (odStartInFlight) {
            btnStartOverdrive.setVisibility(View.VISIBLE);
            btnStartOverdrive.setEnabled(false);
            btnStartOverdrive.setText(R.string.charging_start_overdrive_starting);
            return;
        }
        if (isOverdriveStartEligibleNow()) {
            btnStartOverdrive.setVisibility(View.VISIBLE);
            btnStartOverdrive.setEnabled(true);
            btnStartOverdrive.setText(R.string.charging_start_overdrive);
        } else {
            btnStartOverdrive.setVisibility(View.GONE);
        }
        if (ChargingStartGuard.isOutcomeUnknown(selectedVin)) {
            showOdStartStatus(getString(R.string.charging_start_outcome_unknown), true);
        }
    }

    private void confirmStartOverdrive() {
        if (!isOverdriveStartEligibleNow()) {
            showOdStartStatus(getString(R.string.charging_od_starting_conflict), true);
            updateOverdriveStartButton();
            return;
        }
        final String targetVin = selectedVin;
        final String origin = OverdriveSession.origin(this, targetVin);
        final String deviceId = OverdriveSession.deviceId(this, targetVin);
        final long revision = OverdriveSession.revision(targetVin);
        final String carName = displayCarName(targetVin);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.charging_start_overdrive_confirm_title)
                .setMessage(getString(R.string.charging_start_overdrive_confirm_message,
                        carName,
                        VehicleMeta.maskVin(targetVin),
                        origin,
                        deviceId != null ? deviceId : ""))
                .setNegativeButton(R.string.charging_charge_now_confirm_cancel, null)
                .setPositiveButton(R.string.charging_charge_now_confirm_start,
                        (dialog, which) -> dispatchOverdriveStart(targetVin, origin, deviceId, revision))
                .show();
    }

    private void confirmClearUnknownStartLock() {
        final String vin = selectedVin;
        if (vin == null || vin.trim().isEmpty() || !ChargingStartGuard.isOutcomeUnknown(vin)) {
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.charging_start_unknown_clear_title)
                .setMessage(R.string.charging_start_unknown_clear_message)
                .setNegativeButton(R.string.charging_cancel, null)
                .setPositiveButton(R.string.charging_start_unknown_clear_confirm, (dialog, which) -> {
                    if (isDestroyed() || !isSameTarget(vin, selectedVin)) return;
                    ChargingStartGuard.reconcile(vin);
                    clearOdStartStatus();
                    showChargeNowStatus(getString(R.string.charging_start_unknown_cleared), false);
                    updateOverdriveStartButton();
                    refreshChargeNow();
                })
                .show();
    }

    private void dispatchOverdriveStart(String targetVin, String expectedOrigin,
                                        String expectedDeviceId, long expectedRevision) {
        if (!isSameTarget(targetVin, selectedVin)
                || expectedRevision != OverdriveSession.revision(targetVin)
                || !isOverdriveStartEligibleNow()) {
            showOdStartStatus(getString(R.string.charging_od_starting_conflict), true);
            updateOverdriveStartButton();
            return;
        }
        final String jwt = OverdriveSession.jwt(this, targetVin);
        final String currentOrigin = OverdriveSession.origin(this, targetVin);
        final String currentDevice = OverdriveSession.deviceId(this, targetVin);
        if (jwt == null || !currentOrigin.equalsIgnoreCase(expectedOrigin)
                || expectedDeviceId == null || !expectedDeviceId.equalsIgnoreCase(currentDevice)) {
            showOdStartStatus(getString(R.string.charging_od_starting_conflict), true);
            updateOverdriveStartButton();
            return;
        }
        final ChargingStartGuard.Token guardToken =
                ChargingStartGuard.begin(targetVin, ChargingStartGuard.Transport.OVERDRIVE);
        if (guardToken == null) {
            showOdStartStatus(getString(ChargingStartGuard.isOutcomeUnknown(targetVin)
                    ? R.string.charging_start_outcome_unknown
                    : R.string.charging_start_in_flight), true);
            updateOverdriveStartButton();
            return;
        }

        final int startGen = bumpOdStartGeneration();
        final OverdriveWritePermit permit = captureOdWritePermit(targetVin, true, odFreshCheck);
        if (permit == null) {
            ChargingStartGuard.completeKnown(guardToken);
            showOdStartStatus(getString(R.string.charging_od_starting_conflict), true);
            updateOverdriveStartButton();
            return;
        }

        odStartInFlight = true;
        clearOdStartStatus();
        updateOverdriveStartButton();
        if (chargeNowButton != null) chargeNowButton.setEnabled(false);

        final Context app = getApplicationContext();
        OverdriveWork.run(() -> {
            // Final thread-safe send-time revalidation right before hitting the wire.
            if (!isWritePermitValid(app, permit, nowMs())) {
                ChargingStartGuard.completeKnown(guardToken);
                runOnUiThread(() -> {
                    if (isDestroyed() || startGen != odStartGeneration
                            || !isSameTarget(permit.vin, selectedVin)) {
                        return;
                    }
                    odStartInFlight = false;
                    if (chargeNowButton != null && !chargeNowStarting) {
                        chargeNowButton.setEnabled(true);
                    }
                    showOdStartStatus(getString(R.string.charging_od_starting_conflict), true);
                    updateOverdriveStartButton();
                });
                return;
            }

            OverdriveClient.Outcome<String> outcome =
                    OverdriveClient.startCharging(permit.origin, permit.jwt);
            if (outcome.unreachable()) {
                ChargingStartGuard.completeUnknown(guardToken);
            } else {
                ChargingStartGuard.completeKnown(guardToken);
            }
            if (outcome.authFailed()) {
                OverdriveSession.clearJwtIfMatches(
                        app, permit.vin, permit.sessionRevision, permit.jwt);
            }
            runOnUiThread(() -> {
                if (isDestroyed() || startGen != odStartGeneration
                        || !isSameTarget(permit.vin, selectedVin)) {
                    return;
                }
                odStartInFlight = false;
                if (chargeNowButton != null && !chargeNowStarting) {
                    chargeNowButton.setEnabled(true);
                }
                if (outcome.authFailed()) {
                    odFreshCheck = null;
                    setOdConnected(false);
                    renderOdBadge(getString(R.string.overdrive_status_login_needed),
                            R.color.accent_amber,
                            getString(R.string.overdrive_status_detail_login_needed));
                    showOdStartStatus(getString(R.string.overdrive_status_login_needed), true);
                } else if (outcome.unreachable()) {
                    showOdStartStatus(getString(R.string.charging_start_outcome_unknown), true);
                } else if (outcome.ok()) {
                    showOdStartStatus(getString(R.string.charging_start_overdrive_started), false);
                } else {
                    showOdStartStatus(outcome.error != null ? outcome.error
                            : getString(R.string.overdrive_controls_error_generic), true);
                }
                updateOverdriveStartButton();
            });
        });
    }

    private void applyOdCurrentLimit(OverdriveApi.CurrentLimit limit) {
        odBinding = true;
        try {
            boolean adjustable = odConnected && limit != null && limit.supported && limit.state > 0;
            if (toggleOdCurrentLimit != null) {
                toggleOdCurrentLimit.setEnabled(adjustable);
                toggleOdCurrentLimit.clearChecked();
                if (limit != null && limit.state > 0) {
                    int btn = odButtonForState(limit.state);
                    if (btn != View.NO_ID) toggleOdCurrentLimit.check(btn);
                }
            }
            if (tvOdCurrentHint != null) {
                tvOdCurrentHint.setText(limit != null && !limit.supported
                        ? R.string.overdrive_current_unsupported
                        : R.string.overdrive_current_hint);
            }
        } finally {
            odBinding = false;
        }
    }

    private void writeOdCurrentLimit(int state) {
        final OverdriveWritePermit permit = captureOdWritePermit(selectedVin, false, null);
        if (permit == null) {
            renderOdBadge(getString(R.string.overdrive_status_login_needed), R.color.accent_amber,
                    getString(R.string.overdrive_status_detail_login_needed));
            return;
        }
        setOdControlsEnabled(false);
        final Context app = getApplicationContext();
        OverdriveWork.run(() -> {
            if (!isWritePermitValid(app, permit, nowMs())) {
                postOd(permit.generation, permit.vin, permit.sessionRevision, () -> {
                    odFreshCheck = null;
                    setOdConnected(false);
                    setOdControlsEnabled(false);
                    showOdActionStatus(getString(R.string.charging_od_starting_conflict), true);
                    updateOverdriveStartButton();
                });
                return;
            }
            OverdriveClient.Outcome<OverdriveApi.CurrentLimit> outcome =
                    OverdriveClient.setCurrentLimit(permit.origin, permit.jwt, state);
            if (outcome.authFailed()) {
                OverdriveSession.clearJwtIfMatches(
                        app, permit.vin, permit.sessionRevision, permit.jwt);
            }
            postOd(permit.generation, permit.vin, permit.sessionRevision, () -> {
                setOdControlsEnabled(true);
                if (outcome.authFailed()) {
                    odFreshCheck = null;
                    setOdConnected(false);
                    renderOdBadge(getString(R.string.overdrive_status_login_needed),
                            R.color.accent_amber,
                            getString(R.string.overdrive_status_detail_login_needed));
                    updateOverdriveStartButton();
                    return;
                }
                if (!outcome.ok()) {
                    showOdActionStatus(outcome.error != null ? outcome.error
                            : getString(R.string.overdrive_controls_error_generic), true);
                    refreshOverdriveSection(false);
                    return;
                }
                applyOdCurrentLimit(outcome.value);
                if (outcome.value != null && outcome.value.label != null) {
                    showOdActionStatus(getString(R.string.overdrive_current_applied,
                            outcome.value.label), false);
                }
            });
        });
    }

    private void setOdControlsEnabled(boolean enabled) {
        if (toggleOdCurrentLimit != null) toggleOdCurrentLimit.setEnabled(enabled);
    }

    private void clearOdActionStatus() {
        if (tvOdActionStatus == null) return;
        tvOdActionStatus.setVisibility(View.GONE);
        tvOdActionStatus.setText("");
    }

    private void showOdActionStatus(String message, boolean error) {
        if (tvOdActionStatus == null) return;
        tvOdActionStatus.setVisibility(View.VISIBLE);
        tvOdActionStatus.setText(message);
        tvOdActionStatus.setTextColor(androidx.core.content.ContextCompat.getColor(this,
                error ? R.color.accent_rose : R.color.accent_emerald));
    }

    private void clearOdStartStatus() {
        if (tvOverdriveStartStatus == null) return;
        tvOverdriveStartStatus.setVisibility(View.GONE);
        tvOverdriveStartStatus.setText("");
    }

    private void showOdStartStatus(String message, boolean error) {
        if (tvOverdriveStartStatus == null) return;
        tvOverdriveStartStatus.setVisibility(View.VISIBLE);
        tvOverdriveStartStatus.setText(message);
        tvOverdriveStartStatus.setTextColor(androidx.core.content.ContextCompat.getColor(this,
                error ? R.color.accent_rose : R.color.accent_emerald));
    }

    private String displayCarName(String vin) {
        String norm = OverdriveSession.normalizeVin(vin);
        if (configStore != null) {
            String custom = configStore.getVehicleCustomName(norm);
            if (custom != null && !custom.trim().isEmpty()) return custom.trim();
        }
        for (VehicleSummary car : vehicles) {
            if (car != null && norm.equals(OverdriveSession.normalizeVin(car.vin))) {
                return VehicleSummary.formatDisplayModel(car.watchShortLabel());
            }
        }
        return VehicleMeta.maskVin(norm);
    }

    private static int odButtonForState(int state) {
        switch (state) {
            case OverdriveApi.STATE_6A: return R.id.btnOdCurrent6;
            case OverdriveApi.STATE_8A: return R.id.btnOdCurrent8;
            case OverdriveApi.STATE_10A: return R.id.btnOdCurrent10;
            case OverdriveApi.STATE_16A: return R.id.btnOdCurrent16;
            case OverdriveApi.STATE_MAX: return R.id.btnOdCurrentMax;
            default: return View.NO_ID;
        }
    }

    private static int odStateForButton(int id) {
        if (id == R.id.btnOdCurrent6) return OverdriveApi.STATE_6A;
        if (id == R.id.btnOdCurrent8) return OverdriveApi.STATE_8A;
        if (id == R.id.btnOdCurrent10) return OverdriveApi.STATE_10A;
        if (id == R.id.btnOdCurrent16) return OverdriveApi.STATE_16A;
        if (id == R.id.btnOdCurrentMax) return OverdriveApi.STATE_MAX;
        return 0;
    }

    private String messageFor(ChargingException.Kind kind) {
        if (kind == ChargingException.Kind.UNSUPPORTED) {
            return getString(R.string.charging_unsupported);
        }
        if (kind == ChargingException.Kind.UNREACHABLE) {
            return getString(R.string.charging_unreachable);
        }
        if (kind == ChargingException.Kind.AUTH) return getString(R.string.charging_auth);
        if (kind == ChargingException.Kind.UNKNOWN_VEHICLE) {
            return getString(R.string.charging_unknown_vehicle);
        }
        return getString(R.string.charging_error);
    }

    private void setStatus(String message, boolean error) {
        if (status == null) return;
        if (message == null || message.trim().isEmpty()) {
            status.setVisibility(View.GONE);
            return;
        }
        status.setVisibility(View.VISIBLE);
        status.setText(message);
        status.setTextColor(androidx.core.content.ContextCompat.getColor(this,
                error ? R.color.accent_rose : R.color.accent_emerald));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
