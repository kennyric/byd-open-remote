package com.bydwatch.companion.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.bydwatch.companion.R;
import com.bydwatch.companion.model.VehicleSummary;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared vehicle carousel: N cards with a peek, dots and a two-car swipe hint. The Controls
 * page and the charging page both use this class instead of each owning a copy.
 *
 * <p>The host supplies the data, the card text/icon binder and what a selection means; this view
 * owns the scroll/snap/dot behaviour.
 */
public class VehicleCarouselView extends LinearLayout {

    public interface VehicleCardBinder {
        void bind(VehicleSummary car, ImageView photo, TextView emoji,
                  TextView name, TextView meta);
    }

    /** Return true when the selection was accepted; false snaps back to the previous car. */
    public interface OnVehicleSelectedListener {
        boolean onVehicleSelected(String vin);
    }

    private static final long SWIPE_COOLDOWN_MS = 350L;
    private static final long SNAP_DELAY_MS = 60L;

    private final HorizontalScrollView scroller;
    private final LinearLayout cards;
    private final LinearLayout dots;
    private final TextView hint;

    private final List<VehicleSummary> cars = new ArrayList<>();
    private String selectedVin;
    private int cardWidthPx;
    private boolean showSwitchButton = true;
    private boolean selectOnCardClick;
    private boolean swipeHintDismissed;

    private VehicleCardBinder cardBinder;
    private OnVehicleSelectedListener selectionListener;
    private Runnable switchClickListener;
    private Runnable cardTapListener;

    private float downX;
    private float downY;
    private int dragStartIndex;
    private long lastSwipeAt;
    private VelocityTracker velocityTracker;

    public VehicleCarouselView(Context context) {
        this(context, null);
    }

    public VehicleCarouselView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public VehicleCarouselView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setOrientation(VERTICAL);
        LayoutInflater.from(context).inflate(R.layout.view_vehicle_carousel, this, true);
        scroller = findViewById(R.id.scrollVehicle);
        cards = findViewById(R.id.layoutVehicleCards);
        dots = findViewById(R.id.layoutVehicleDots);
        hint = findViewById(R.id.tvVehicleSwipeHint);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setClipChildren(false);
    }

    public void setCardBinder(VehicleCardBinder binder) {
        this.cardBinder = binder;
        if (!cars.isEmpty()) rebuild();
    }

    public void setOnVehicleSelectedListener(OnVehicleSelectedListener listener) {
        this.selectionListener = listener;
    }

    public void setOnSwitchClickListener(Runnable listener) {
        this.switchClickListener = listener;
    }

    public void setOnCardTapListener(Runnable listener) {
        this.cardTapListener = listener;
    }

    /** Main page shows a Switch button; the charging page does not. */
    public void setShowSwitchButton(boolean show) {
        this.showSwitchButton = show;
        if (!cars.isEmpty()) rebuild();
    }

    /** Charging lets a tap pick a car; the main page keeps tap = open garage. */
    public void setSelectOnCardClick(boolean select) {
        this.selectOnCardClick = select;
    }

    public void setSwipeHintDismissed(boolean dismissed) {
        this.swipeHintDismissed = dismissed;
        updateHint();
    }

    public String getSelectedVin() {
        return selectedVin;
    }

    public void setCars(List<VehicleSummary> source, String selectedVin) {
        cars.clear();
        if (source != null) {
            for (VehicleSummary car : source) {
                if (car != null) cars.add(car);
            }
        }
        this.selectedVin = selectedVin;
        rebuild();
    }

    /**
     * Updates selection without rebuilding cards or resetting scroll for telemetry refreshes.
     * A genuinely different VIN (programmatic switch) scrolls to that card.
     */
    public void setSelectedVin(String vin) {
        if (vin == null) return;
        boolean changed = !vin.equals(selectedVin);
        selectedVin = vin;
        if (changed) {
            int index = indexOfVehicle(cars, vin);
            rebuildDots(index);
            scrollToIndex(index, false);
        } else {
            dots.setVisibility(cars.size() > 1 ? VISIBLE : GONE);
        }
        updateHint();
    }

    private void rebuild() {
        cards.removeAllViews();
        int peek = getResources().getDimensionPixelSize(R.dimen.carousel_peek);
        int minWidth = getResources().getDimensionPixelSize(R.dimen.carousel_card_min_width);
        int gap = getResources().getDimensionPixelSize(R.dimen.carousel_card_gap);
        int screenPadding = getResources().getDimensionPixelSize(R.dimen.screen_padding);
        boolean multi = cars.size() > 1;
        int available = getResources().getDisplayMetrics().widthPixels - screenPadding * 2;
        cardWidthPx = Math.max(minWidth, available - peek * 2);

        for (VehicleSummary car : cars) {
            View card = LayoutInflater.from(getContext())
                    .inflate(R.layout.item_vehicle_card, cards, false);
            ImageView photo = card.findViewById(R.id.ivCarouselIcon);
            TextView emoji = card.findViewById(R.id.tvCarouselIconEmoji);
            TextView name = card.findViewById(R.id.tvCarouselName);
            TextView meta = card.findViewById(R.id.tvCarouselMeta);
            TextView switchButton = card.findViewById(R.id.btnCarouselSwitch);
            if (cardBinder != null) cardBinder.bind(car, photo, emoji, name, meta);
            switchButton.setVisibility(multi && showSwitchButton ? VISIBLE : GONE);
            switchButton.setOnClickListener(v -> {
                if (switchClickListener != null) switchClickListener.run();
            });
            if (selectOnCardClick) {
                final String vin = car.vin;
                card.setOnClickListener(v -> selectFromUser(vin));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    multi ? cardWidthPx : ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(multi ? gap : 0);
            card.setLayoutParams(lp);
            cards.addView(card);
        }

        scroller.setEnabled(multi);
        int index = indexOfVehicle(cars, selectedVin);
        rebuildDots(index);
        updateHint();
        scrollToIndex(index, false);
        setupSwipe(multi);
    }

    private void setupSwipe(boolean multi) {
        if (!multi) {
            scroller.setOnTouchListener(null);
            return;
        }
        scroller.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getX();
                    downY = event.getY();
                    // Use the selected car, not scrollX: the carousel may still be settling.
                    dragStartIndex = indexOfVehicle(cars, selectedVin);
                    if (velocityTracker == null) {
                        velocityTracker = VelocityTracker.obtain();
                    } else {
                        velocityTracker.clear();
                    }
                    velocityTracker.addMovement(event);
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (velocityTracker != null) velocityTracker.addMovement(event);
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    float dx = event.getX() - downX;
                    float dy = event.getY() - downY;
                    float vx = 0f;
                    if (velocityTracker != null) {
                        velocityTracker.computeCurrentVelocity(1000);
                        vx = velocityTracker.getXVelocity();
                        velocityTracker.recycle();
                        velocityTracker = null;
                    }
                    final float fdx = dx;
                    final float fdy = dy;
                    final float fvx = vx;
                    // Let the ScrollView start its own fling, then snap over it.
                    view.postDelayed(() -> finishSwipe(fdx, fdy, fvx), SNAP_DELAY_MS);
                    break;
                default:
                    break;
            }
            return false;
        });
    }

    /** Forgiving swipe: a modest drag or a quick fling advances one card, wrapping at the ends. */
    private void finishSwipe(float dx, float dy, float velocityX) {
        if (cars.size() < 2) return;
        long now = System.currentTimeMillis();
        if (now - lastSwipeAt < SWIPE_COOLDOWN_MS) return;
        lastSwipeAt = now;

        float density = getResources().getDisplayMetrics().density;
        boolean horizontal = Math.abs(dx) > Math.abs(dy) * 1.2f;
        if (!horizontal) {
            if (Math.abs(dx) < 10 * density && Math.abs(dy) < 10 * density
                    && cardTapListener != null) {
                cardTapListener.run();
            }
            return;
        }
        float distanceThreshold = 14 * density;
        float flingThreshold = 300 * density;
        int count = cars.size();
        int target = dragStartIndex;
        if (dx < -distanceThreshold || velocityX < -flingThreshold) {
            target = (dragStartIndex + 1) % count;
        } else if (dx > distanceThreshold || velocityX > flingThreshold) {
            target = (dragStartIndex - 1 + count) % count;
        }
        if (target == dragStartIndex) return;

        scrollToIndex(target, true);
        rebuildDots(target);
        String vin = vinAt(cars, target);
        if (vin != null) selectFromUser(vin);
    }

    private void selectFromUser(String vin) {
        if (vin == null || vin.equals(selectedVin)) return;
        int previousIndex = indexOfVehicle(cars, selectedVin);
        if (selectionListener == null || !selectionListener.onVehicleSelected(vin)) {
            // Rejected (unsaved draft or action in flight): snap back.
            rebuildDots(previousIndex);
            scrollToIndex(previousIndex, true);
            return;
        }
        selectedVin = vin;
        swipeHintDismissed = true;
        int index = indexOfVehicle(cars, vin);
        rebuildDots(index);
        updateHint();
        scrollToIndex(index, false);
    }

    private void rebuildDots(int selected) {
        dots.removeAllViews();
        if (cars.size() <= 1) {
            dots.setVisibility(GONE);
            return;
        }
        int size = getResources().getDimensionPixelSize(R.dimen.carousel_dot_size);
        int gap = getResources().getDimensionPixelSize(R.dimen.carousel_dot_gap);
        int selectedColor = ContextCompat.getColor(getContext(), R.color.accent_emerald);
        int normalColor = ContextCompat.getColor(getContext(), R.color.text_muted);
        for (int i = 0; i < cars.size(); i++) {
            View dot = new View(getContext());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    i == selected ? size * 2 : size, size);
            lp.setMarginEnd(gap);
            dot.setLayoutParams(lp);
            dot.setBackgroundResource(R.drawable.bg_console);
            dot.setBackgroundTintList(ColorStateList.valueOf(
                    i == selected ? selectedColor : normalColor));
            dots.addView(dot);
        }
        dots.setVisibility(VISIBLE);
    }

    private void updateHint() {
        hint.setVisibility(cars.size() > 1 && !swipeHintDismissed ? VISIBLE : GONE);
    }

    private void scrollToIndex(int index, boolean smooth) {
        int step = cardWidthPx + getResources().getDimensionPixelSize(R.dimen.carousel_card_gap);
        int x = Math.max(0, index) * step;
        if (smooth) {
            scroller.smoothScrollTo(x, 0);
        } else {
            scroller.scrollTo(x, 0);
            scroller.post(() -> scroller.scrollTo(x, 0));
        }
    }

    public static boolean showCarousel(int count) {
        return count > 1;
    }

    public static int indexOfVehicle(List<VehicleSummary> cars, String vin) {
        if (cars == null || vin == null) return 0;
        for (int i = 0; i < cars.size(); i++) {
            VehicleSummary car = cars.get(i);
            if (car != null && vin.equals(car.vin)) return i;
        }
        return 0;
    }

    public static String vinAt(List<VehicleSummary> cars, int index) {
        if (cars == null || index < 0 || index >= cars.size()) return null;
        VehicleSummary car = cars.get(index);
        return car != null ? car.vin : null;
    }
}
