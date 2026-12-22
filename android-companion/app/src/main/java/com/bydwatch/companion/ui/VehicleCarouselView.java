package com.bydwatch.companion.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Shader;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.RectShape;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.bydwatch.companion.R;
import com.bydwatch.companion.model.VehicleSummary;
import com.google.android.material.card.MaterialCardView;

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
    static final int[] COVER_SCRIM_COLORS = new int[] {
            0x99000000,
            0x6B000000,
            0x1A000000,
            0x00000000,
            0x00000000
    };
    static final float[] COVER_SCRIM_STOPS = new float[] {
            0.00f, 0.23f, 0.45f, 0.58f, 1.00f
    };

    static ShapeDrawable createCoverTopScrimDrawable() {
        ShapeDrawable drawable = new ShapeDrawable(new RectShape());
        drawable.setShaderFactory(new ShapeDrawable.ShaderFactory() {
            @Override
            public Shader resize(int width, int height) {
                return new LinearGradient(
                        0f, 0f, 0f, Math.max(1, height),
                        COVER_SCRIM_COLORS, COVER_SCRIM_STOPS,
                        Shader.TileMode.CLAMP);
            }
        });
        return drawable;
    }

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

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED
                && MeasureSpec.getSize(widthMeasureSpec) > 0
                && cards.getChildCount() > 0) {
            int available = availableCarouselWidth(MeasureSpec.getSize(widthMeasureSpec));
            int targetWidth = resolveCardWidth(available, cars.size() > 1);
            if (targetWidth > 0) {
                cardWidthPx = targetWidth;
                for (int i = 0; i < cards.getChildCount(); i++) {
                    View child = cards.getChildAt(i);
                    ViewGroup.LayoutParams lp = child.getLayoutParams();
                    if (lp != null && lp.width != targetWidth) {
                        lp.width = targetWidth;
                    }
                    if (i < cars.size() && isExpanded(cars.get(i).vin)) {
                        View cover = child.findViewById(R.id.vCarouselCover);
                        if (cover != null && cover.getVisibility() == VISIBLE
                                && !isCoverAnimating(cover)) {
                            int expectedCoverWidth = expectedCoverWidthForCard(child, cover, targetWidth);
                            ViewGroup.LayoutParams coverLp = cover.getLayoutParams();
                            if (expectedCoverWidth > 0 && coverLp != null
                                    && coverLp.height != expectedCoverWidth) {
                                coverLp.height = expectedCoverWidth;
                            }
                        }
                    }
                }
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        if (syncExpandedCoversToMeasuredWidth()) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }

    private boolean syncExpandedCoversToMeasuredWidth() {
        boolean changed = false;
        int count = Math.min(cards.getChildCount(), cars.size());
        for (int i = 0; i < count; i++) {
            VehicleSummary car = cars.get(i);
            if (car == null || !isExpanded(car.vin)) continue;
            View card = cards.getChildAt(i);
            View cover = card.findViewById(R.id.vCarouselCover);
            if (cover == null || cover.getVisibility() != VISIBLE || isCoverAnimating(cover)) {
                continue;
            }
            int measuredW = cover.getMeasuredWidth();
            ViewGroup.LayoutParams coverLp = cover.getLayoutParams();
            if (measuredW > 0 && coverLp != null && coverLp.height != measuredW) {
                coverLp.height = measuredW;
                changed = true;
            }
        }
        return changed;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && w != oldw && !cars.isEmpty()) {
            scrollToIndex(indexOfVehicle(cars, selectedVin), false);
        }
    }

    private int availableCarouselWidth(int measuredCarouselWidth) {
        int padding = getPaddingLeft() + getPaddingRight()
                + scroller.getPaddingLeft() + scroller.getPaddingRight()
                + cards.getPaddingLeft() + cards.getPaddingRight();
        if (measuredCarouselWidth > 0) {
            return Math.max(0, measuredCarouselWidth - padding);
        }
        int screenPadding = getResources().getDimensionPixelSize(R.dimen.screen_padding);
        return Math.max(0,
                getResources().getDisplayMetrics().widthPixels - screenPadding * 2 - padding);
    }

    private int resolveCardWidth(int availableWidth, boolean multi) {
        if (!multi) return availableWidth;
        int peek = getResources().getDimensionPixelSize(R.dimen.carousel_peek);
        int minWidth = getResources().getDimensionPixelSize(R.dimen.carousel_card_min_width);
        return Math.max(minWidth, availableWidth - peek * 2);
    }

    private void rebuild() {
        cards.removeAllViews();
        int gap = getResources().getDimensionPixelSize(R.dimen.carousel_card_gap);
        boolean multi = cars.size() > 1;
        int available = availableCarouselWidth(getWidth());
        cardWidthPx = resolveCardWidth(available, multi);
        int lpWidth = cardWidthPx > 0 ? cardWidthPx : ViewGroup.LayoutParams.MATCH_PARENT;

        for (VehicleSummary car : cars) {
            View card = LayoutInflater.from(getContext())
                    .inflate(R.layout.item_vehicle_card, cards, false);
            View coverView = card.findViewById(R.id.vCarouselCover);
            if (coverView != null) {
                final float cornerRadius = card instanceof MaterialCardView
                        ? ((MaterialCardView) card).getRadius()
                        : getResources().getDimension(R.dimen.charging_card_radius);
                coverView.setOutlineProvider(new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), cornerRadius);
                    }
                });
                coverView.setClipToOutline(true);
            }
            View scrimView = card.findViewById(R.id.vCarouselCoverScrim);
            if (scrimView != null) {
                scrimView.setBackground(createCoverTopScrimDrawable());
            }
            ImageView photo = card.findViewById(R.id.ivCarouselIcon);
            TextView emoji = card.findViewById(R.id.tvCarouselIconEmoji);
            TextView name = card.findViewById(R.id.tvCarouselName);
            TextView meta = card.findViewById(R.id.tvCarouselMeta);
            TextView switchButton = card.findViewById(R.id.btnCarouselSwitch);
            if (cardBinder != null) cardBinder.bind(car, photo, emoji, name, meta);
            bindCover(card, photo, emoji);
            ImageButton expandButton = card.findViewById(R.id.btnCarouselExpand);
            if (expandButton != null) {
                expandButton.setOnClickListener(v -> toggleExpanded(car.vin, card));
            }
            View editPhoto = card.findViewById(R.id.btnCarouselEditPhoto);
            if (editPhoto != null) {
                editPhoto.setOnClickListener(editPhotoListener != null
                        ? v -> editPhotoListener.onEditCarPhoto(car)
                        : null);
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
                    lpWidth,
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

    private void bindCover(View card, ImageView photo, TextView emoji) {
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
        View editPhoto = card.findViewById(R.id.btnCarouselEditPhoto);
        ImageButton arrow = card.findViewById(R.id.btnCarouselExpand);
        if (cover == null) return;

        if (avatar != null) {
            avatar.setVisibility(expanded ? GONE : VISIBLE);
        }

        if (editPhoto != null) {
            editPhoto.setVisibility(expanded && editPhotoListener != null ? VISIBLE : GONE);
        }

        TextView name = card.findViewById(R.id.tvCarouselName);
        TextView meta = card.findViewById(R.id.tvCarouselMeta);
        if (name != null) {
            Object saved = name.getTag(R.id.tvCarouselName);
            if (!(saved instanceof ColorStateList)) {
                saved = name.getTextColors();
                name.setTag(R.id.tvCarouselName, saved);
            }
            if (expanded) {
                name.setTextColor(Color.WHITE);
            } else {
                name.setTextColor((ColorStateList) saved);
            }
        }
        if (meta != null) {
            Object saved = meta.getTag(R.id.tvCarouselMeta);
            if (!(saved instanceof ColorStateList)) {
                saved = meta.getTextColors();
                meta.setTag(R.id.tvCarouselMeta, saved);
            }
            if (expanded) {
                meta.setTextColor(0xD9FFFFFF);
            } else {
                meta.setTextColor((ColorStateList) saved);
            }
        }

        cancelCoverAnimator(cover);
        int coverHeight = expanded ? resolveCoverHeight(card, cover) : 0;
        View header = card.findViewById(R.id.layoutVehicleCardTop);
        int headerHeight = header != null
                ? (header.getHeight() > 0 ? header.getHeight() : header.getMeasuredHeight())
                : 0;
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

        int startHeight = cover.getVisibility() == VISIBLE
                ? (cover.getHeight() > 0 ? cover.getHeight()
                : Math.max(0, cover.getLayoutParams().height))
                : Math.min(coverHeight, headerHeight);
        int endHeight = expanded ? coverHeight : Math.min(startHeight, headerHeight);
        if (expanded) cover.setVisibility(VISIBLE);
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(280);
        animator.setInterpolator(new AccelerateDecelerateInterpolator());
        cover.setTag(R.id.vCarouselCover, animator);
        animator.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            ViewGroup.LayoutParams lp = cover.getLayoutParams();
            lp.height = Math.round(startHeight + (endHeight - startHeight) * f);
            cover.setLayoutParams(lp);
            cover.setAlpha(expanded ? f : 1f - f);
            setAvatarSize(avatar, Math.round(avatarFrom + (avatarTo - avatarFrom) * f));
        });
        animator.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (cancelled) return;
                cover.setTag(R.id.vCarouselCover, null);
                int finalHeight = expanded ? resolveCoverHeight(card, cover) : 0;
                setCoverState(cover, expanded, finalHeight);
                setAvatarSize(avatar, avatarTo);
            }
        });
        animator.start();
    }

    private int resolveCoverHeight(View card, View cover) {
        if (cover.getWidth() > 0) return cover.getWidth();
        if (cover.getMeasuredWidth() > 0) return cover.getMeasuredWidth();
        if (cover.getParent() instanceof View) {
            View parent = (View) cover.getParent();
            int pw = parent.getWidth() > 0 ? parent.getWidth() : parent.getMeasuredWidth();
            if (pw > 0) {
                int w = pw - parent.getPaddingLeft() - parent.getPaddingRight()
                        - horizontalMargins(cover);
                if (w > 0) return w;
            }
        }
        int cw = card.getWidth() > 0 ? card.getWidth() : card.getMeasuredWidth();
        if (cw > 0) {
            int w = expectedCoverWidthForCard(card, cover, cw);
            if (w > 0) return w;
        }
        if (cardWidthPx > 0) {
            int w = cardWidthPx - horizontalMargins(cover);
            if (w > 0) return w;
        }
        return getResources().getDimensionPixelSize(R.dimen.carousel_cover_height);
    }

    private static int expectedCoverWidthForCard(View card, View cover, int cardWidth) {
        return cardWidth - card.getPaddingLeft() - card.getPaddingRight()
                - innerParentHorizontalPadding(cover) - horizontalMargins(cover);
    }

    private static int innerParentHorizontalPadding(View cover) {
        if (cover.getParent() instanceof View) {
            View parent = (View) cover.getParent();
            return parent.getPaddingLeft() + parent.getPaddingRight();
        }
        return 0;
    }

    private static int horizontalMargins(View view) {
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            int margins = mlp.leftMargin + mlp.rightMargin;
            if (margins != 0) return margins;
            return mlp.getMarginStart() + mlp.getMarginEnd();
        }
        return 0;
    }

    private static boolean isCoverAnimating(View cover) {
        Object tag = cover.getTag(R.id.vCarouselCover);
        return tag instanceof ValueAnimator && ((ValueAnimator) tag).isRunning();
    }

    private static void cancelCoverAnimator(View cover) {
        Object tag = cover.getTag(R.id.vCarouselCover);
        if (tag instanceof ValueAnimator) {
            cover.setTag(R.id.vCarouselCover, null);
            ((ValueAnimator) tag).cancel();
        }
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
