package com.bydwatch.companion.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.bydwatch.companion.R;
import com.bydwatch.companion.model.VehicleSummary;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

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

    /** Tap on the expanded cover's "Edit photo" chip. */
    public interface OnEditCarPhotoListener {
        void onEditCarPhoto(VehicleSummary car);
    }

    private static final long SWIPE_COOLDOWN_MS = 350L;
    private static final long SNAP_DELAY_MS = 60L;

    private final HorizontalScrollView scroller;
    private final LinearLayout cards;
    private final LinearLayout dots;
    private final TextView hint;

    private final List<VehicleSummary> cars = new ArrayList<>();
    private final Set<String> expandedVins = new HashSet<>();
    private String selectedVin;
    private int cardWidthPx;
    private boolean showSwitchButton = true;
    private boolean selectOnCardClick;
    private boolean swipeHintDismissed;

    private VehicleCardBinder cardBinder;
    private OnVehicleSelectedListener selectionListener;
    private OnEditCarPhotoListener editPhotoListener;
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

    public void setOnEditCarPhotoListener(OnEditCarPhotoListener listener) {
        this.editPhotoListener = listener;
        if (!cars.isEmpty()) rebuild();
    }

    /** Whether the card for this VIN is currently expanded to the cover photo state. */
    public boolean isExpanded(String vin) {
        return vin != null && expandedVins.contains(vin.trim());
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
        Set<String> known = new HashSet<>();
        for (VehicleSummary car : cars) {
            if (car != null && car.vin != null) known.add(car.vin.trim());
        }
        expandedVins.retainAll(known);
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
            bindCover(card, photo, emoji, name, meta);
            ImageButton expandButton = card.findViewById(R.id.btnCarouselExpand);
            if (expandButton != null) {
                expandButton.setOnClickListener(v -> toggleExpanded(car.vin, card));
            }
            View editPhoto = card.findViewById(R.id.btnCarouselEditPhoto);
            if (editPhoto != null) {
                editPhoto.setVisibility(editPhotoListener != null ? VISIBLE : GONE);
                if (editPhotoListener != null) {
                    editPhoto.setOnClickListener(v -> editPhotoListener.onEditCarPhoto(car));
                }
            }
            applyExpandedState(card, isExpanded(car.vin), false);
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

    private void bindCover(View card, ImageView photo, TextView emoji,
                           TextView name, TextView meta) {
        TextView coverName = card.findViewById(R.id.tvCarouselCoverName);
        TextView coverMeta = card.findViewById(R.id.tvCarouselCoverMeta);
        if (coverName != null) coverName.setText(name != null ? name.getText() : "");
        if (coverMeta != null) coverMeta.setText(meta != null ? meta.getText() : "");
        ImageView coverPhoto = card.findViewById(R.id.ivCarouselCoverPhoto);
        TextView coverEmoji = card.findViewById(R.id.tvCarouselCoverEmoji);
        boolean hasPhoto = photo != null && photo.getVisibility() == VISIBLE && photo.getDrawable() != null;
        if (hasPhoto) {
            if (coverPhoto != null) {
                coverPhoto.setImageDrawable(photo.getDrawable());
                coverPhoto.setVisibility(VISIBLE);
            }
            if (coverEmoji != null) coverEmoji.setVisibility(GONE);
        } else {
            if (coverPhoto != null) coverPhoto.setVisibility(GONE);
            if (coverEmoji != null) {
                CharSequence text = emoji != null ? emoji.getText() : VehicleIconStore.DEFAULT_EMOJI;
                coverEmoji.setText(text);
                coverEmoji.setVisibility(VISIBLE);
            }
        }
    }

    private void toggleExpanded(String vin, View card) {
        if (vin == null) return;
        String key = vin.trim();
        boolean expand = !expandedVins.contains(key);
        if (expand) expandedVins.add(key);
        else expandedVins.remove(key);
        applyExpandedState(card, expand, true);
    }

    private void applyExpandedState(View card, boolean expanded, boolean animate) {
        View cover = card.findViewById(R.id.vCarouselCover);
        View avatar = card.findViewById(R.id.flCarouselAvatar);
        ImageButton arrow = card.findViewById(R.id.btnCarouselExpand);
        if (cover == null) return;

        int coverHeight = getResources().getDimensionPixelSize(R.dimen.carousel_cover_height);
        int avatarBig = getResources().getDimensionPixelSize(R.dimen.carousel_avatar_size);
        int avatarSmall = getResources().getDimensionPixelSize(R.dimen.carousel_avatar_expanded_size);
        int avatarFrom = avatar != null && avatar.getLayoutParams() != null
                && avatar.getLayoutParams().width > 0
                ? avatar.getLayoutParams().width : avatarBig;
        int avatarTo = expanded ? avatarBig : avatarSmall;

        if (arrow != null) {
            arrow.setContentDescription(getContext().getString(
                    expanded ? R.string.carousel_collapse_desc : R.string.carousel_expand_desc));
            arrow.animate().cancel();
            if (animate) {
                arrow.animate().rotation(expanded ? 180f : 0f).setDuration(260).start();
            } else {
                arrow.setRotation(expanded ? 180f : 0f);
            }
        }

        boolean canAnimate = animate && isLaidOut() && getWidth() > 0;
        if (!canAnimate) {
            setCoverState(cover, expanded, coverHeight);
            setAvatarSize(avatar, avatarTo);
            return;
        }

        int startHeight = expanded ? 0 : coverHeight;
        int endHeight = expanded ? coverHeight : 0;
        if (expanded) cover.setVisibility(VISIBLE);
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(280);
        animator.setInterpolator(new AccelerateDecelerateInterpolator());
        animator.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            ViewGroup.LayoutParams lp = cover.getLayoutParams();
            lp.height = Math.round(startHeight + (endHeight - startHeight) * f);
            cover.setLayoutParams(lp);
            cover.setAlpha(expanded ? f : 1f - f);
            setAvatarSize(avatar, Math.round(avatarFrom + (avatarTo - avatarFrom) * f));
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                setCoverState(cover, expanded, coverHeight);
                setAvatarSize(avatar, avatarTo);
            }
        });
        animator.start();
    }

    private static void setCoverState(View cover, boolean expanded, int coverHeight) {
        ViewGroup.LayoutParams lp = cover.getLayoutParams();
        lp.height = expanded ? coverHeight : 0;
        cover.setLayoutParams(lp);
        cover.setAlpha(expanded ? 1f : 0f);
        cover.setVisibility(expanded ? VISIBLE : GONE);
    }

    private static void setAvatarSize(View avatar, int sizePx) {
        if (avatar == null || avatar.getLayoutParams() == null) return;
        ViewGroup.LayoutParams lp = avatar.getLayoutParams();
        if (lp.width == sizePx && lp.height == sizePx) return;
        lp.width = sizePx;
        lp.height = sizePx;
        avatar.setLayoutParams(lp);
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
