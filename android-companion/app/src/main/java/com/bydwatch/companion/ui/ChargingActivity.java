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

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.ChargingException;
import com.bydwatch.companion.data.ChargingSaveResult;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.model.ChargingSchedule;
import com.bydwatch.companion.model.ChargingStatus;
import com.bydwatch.companion.model.VehicleMeta;
import com.bydwatch.companion.model.VehicleSummary;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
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

/**
 * Smart-charging page. Built on real Material 3 components, bound to an explicit VIN, and
 * using the same vehicle carousel pattern as the Controls page.
 */
public class ChargingActivity extends AppCompatActivity {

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
        renderCarousel();
        load(selectedVin);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshChargeNow();
    }

    @Override
    protected void onDestroy() {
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
        }
        loadedVin = null;
        dirty = false;
        renderCarousel();
        setStatus(getString(R.string.charging_loading), false);
        updateSaveState();
        if (vinChanged) {
            refreshChargeNow();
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
        if (repo == null || vin == null || vin.trim().isEmpty()) return;
        repo.getExecutor().execute(() -> {
            try {
                ChargingStatus status = repo.getChargingStatus(vin);
                runOnUiThread(() -> {
                    if (!isCurrentChargeNow(generation, vin)) return;
                    if (status.offersChargeNow()) {
                        chargeNowButton.setText(R.string.battery_charge_now);
                        chargeNowButton.setEnabled(true);
                        chargeNowButton.setVisibility(View.VISIBLE);
                    } else {
                        chargeNowButton.setVisibility(View.GONE);
                    }
                });
            } catch (ChargingException failure) {
                runOnUiThread(() -> {
                    if (!isCurrentChargeNow(generation, vin)) return;
                    chargeNowButton.setVisibility(View.GONE);
                });
            }
        });
    }

    private void invalidateChargeNowForVinChange() {
        chargeNowRequestGeneration++;
        chargeNowStarting = false;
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
        final int generation = ++chargeNowRequestGeneration;
        chargeNowStarting = true;
        clearChargeNowStatus();
        chargeNowButton.setEnabled(false);
        chargeNowButton.setText(R.string.battery_charge_now_starting);
        final BydRepository repo = repository;
        repo.getExecutor().execute(() -> {
            try {
                ChargingSaveResult result = repo.startChargingNow(vin);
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
                });
            } catch (ChargingException failure) {
                runOnUiThread(() -> {
                    if (!isCurrentChargeNow(generation, vin)) return;
                    chargeNowStarting = false;
                    restoreChargeNowButton();
                    showChargeNowStatus(chargeNowErrorMessage(failure.kind()), true);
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
