package com.bydwatch.companion.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.TextView;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.BydRepositoryTest;
import com.bydwatch.companion.model.VehicleSummary;
import com.google.android.material.card.MaterialCardView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** Per-car photo expansion, circle clipping and VIN/plate badge choice. */
@RunWith(RobolectricTestRunner.class)
public class CarImageCustomizationTest {

    private static final String VIN_ATTO = "LC0TESTVIN1234567";
    private static final String VIN_SEAL = "LC0TESTVIN7654321";

    private BydRepositoryTest.InMemoryConfigStore configStore;
    private BydRepositoryTest.FakeBydGateway gateway;
    private BydRepository repository;
    private ActivityController<MainActivity> controller;
    private MainActivity activity;

    @Before
    public void setUp() {
        configStore = new BydRepositoryTest.InMemoryConfigStore();
        configStore.setUsername("testuser@byd.id");
        configStore.setPassword("ValidPass123");
        configStore.setPin("123456");
        configStore.setVin(VIN_ATTO);
        configStore.setRegion("id");
        gateway = new BydRepositoryTest.FakeBydGateway();
        repository = new BydRepository(gateway, configStore);
        BydWatchApp.setTestDependencies(configStore, gateway, repository);
    }

    @After
    public void tearDown() {
        if (controller != null) {
            try {
                controller.destroy();
            } catch (Exception ignored) {}
            controller = null;
        }
        if (repository != null) {
            repository.shutdown();
        }
        BydWatchApp.resetForTesting();
    }

    private void launch() {
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        try {
            repository.getExecutor().submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        ShadowLooper.idleMainLooper();
    }

    private void seedTwoCars() {
        List<VehicleSummary> cars = new ArrayList<>();
        cars.add(new VehicleSummary(VIN_ATTO, "BYD Atto 1", "", "EV"));
        cars.add(new VehicleSummary(VIN_SEAL, "BYD Seal", "", "EV"));
        configStore.setVehicles(cars);
    }

    private void seedTwoCarsWithPlates() {
        List<VehicleSummary> cars = new ArrayList<>();
        cars.add(new VehicleSummary(VIN_ATTO, "BYD Atto 1", "B 1234 XYZ", "EV"));
        cars.add(new VehicleSummary(VIN_SEAL, "BYD Seal", "B 9876 ABC", "EV"));
        configStore.setVehicles(cars);
    }

    private void seedOneCarWithPlate() {
        List<VehicleSummary> cars = new ArrayList<>();
        cars.add(new VehicleSummary(VIN_ATTO, "BYD Atto 1", "B 1234 XYZ", "EV"));
        configStore.setVehicles(cars);
    }

    private void openEditRow(int index) {
        activity.showPage(R.id.nav_account);
        ShadowLooper.idleMainLooper();
        android.widget.LinearLayout rows = activity.findViewById(R.id.layoutGarageRows);
        rows.getChildAt(index).findViewById(R.id.btnGarageRowRename).performClick();
        ShadowLooper.idleMainLooper();
    }

    @Test
    public void perCarPlateChoiceShowsPlateInGarageRowAndCarouselMeta() {
        seedTwoCarsWithPlates();
        launch();
        openEditRow(0);

        Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        dialog.findViewById(R.id.btnMetaPlate).performClick();
        dialog.findViewById(R.id.btnSaveVehicle).performClick();
        ShadowLooper.idleMainLooper();

        assertTrue(configStore.isVehicleShowPlate(VIN_ATTO));
        assertFalse("choice must stay per car", configStore.isVehicleShowPlate(VIN_SEAL));

        android.widget.LinearLayout after = activity.findViewById(R.id.layoutGarageRows);
        TextView firstMeta = after.getChildAt(0).findViewById(R.id.tvGarageRowMeta);
        TextView secondMeta = after.getChildAt(1).findViewById(R.id.tvGarageRowMeta);
        assertTrue("first car meta should show its plate, was: " + firstMeta.getText(),
                firstMeta.getText().toString().contains("B 1234 XYZ"));
        assertTrue("second car meta should keep masked VIN, was: " + secondMeta.getText(),
                secondMeta.getText().toString().contains("••••4321"));

        TextView carouselMeta = activity.findViewById(R.id.tvCarouselMeta);
        assertNotNull(carouselMeta);
        assertTrue("carousel meta should show the plate, was: " + carouselMeta.getText(),
                carouselMeta.getText().toString().contains("B 1234 XYZ"));
    }

    @Test
    public void plateChoiceFallsBackToMaskedVinWhenCarHasNoPlate() {
        seedTwoCars();
        configStore.setVehicleShowPlate(VIN_ATTO, true);
        launch();
        activity.showPage(R.id.nav_account);
        ShadowLooper.idleMainLooper();

        android.widget.LinearLayout rows = activity.findViewById(R.id.layoutGarageRows);
        TextView meta = rows.getChildAt(0).findViewById(R.id.tvGarageRowMeta);
        assertTrue("missing plate must fall back to masked VIN, was: " + meta.getText(),
                meta.getText().toString().contains("••••4567"));
        assertFalse(meta.getText().toString().contains("null"));
    }

    @Test
    public void editingManualPlatePrefillsSavesTrimmedAndRefreshesCarouselAndGarage() {
        seedTwoCars();
        configStore.setVehicleShowPlate(VIN_ATTO, true);
        configStore.setVehiclePlate(VIN_ATTO, "B 0000 OLD");
        launch();

        TextView carouselMeta = activity.findViewById(R.id.tvCarouselMeta);
        assertNotNull(carouselMeta);
        assertTrue("carousel should show the saved plate, was: " + carouselMeta.getText(),
                carouselMeta.getText().toString().contains("B 0000 OLD"));

        openEditRow(0);
        Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        EditText plate = dialog.findViewById(R.id.etVehiclePlate);
        assertNotNull("edit sheet must have a manual plate field", plate);
        assertEquals("B 0000 OLD", plate.getText().toString());

        plate.setText("  B 1234 NEW  ");
        dialog.findViewById(R.id.btnSaveVehicle).performClick();
        ShadowLooper.idleMainLooper();

        assertEquals("B 1234 NEW", configStore.getVehiclePlate(VIN_ATTO));
        assertEquals("", configStore.getVehiclePlate(VIN_SEAL));

        android.widget.LinearLayout rows = activity.findViewById(R.id.layoutGarageRows);
        TextView rowMeta = rows.getChildAt(0).findViewById(R.id.tvGarageRowMeta);
        assertTrue("garage row should show the edited plate, was: " + rowMeta.getText(),
                rowMeta.getText().toString().contains("B 1234 NEW"));
        assertFalse(rowMeta.getText().toString().contains("B 0000 OLD"));
        TextView refreshedCarouselMeta = activity.findViewById(R.id.tvCarouselMeta);
        assertTrue("carousel cache must refresh for a plate-only edit, was: "
                        + refreshedCarouselMeta.getText(),
                refreshedCarouselMeta.getText().toString().contains("B 1234 NEW"));
        assertFalse(refreshedCarouselMeta.getText().toString().contains("B 0000 OLD"));
    }

    @Test
    public void resetClearsTheManualPlate() {
        seedTwoCars();
        configStore.setVehicleShowPlate(VIN_ATTO, true);
        configStore.setVehiclePlate(VIN_ATTO, "B 1234 MAN");
        launch();
        openEditRow(0);

        Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        dialog.findViewById(R.id.btnResetVehicle).performClick();
        ShadowLooper.idleMainLooper();

        assertEquals("", configStore.getVehiclePlate(VIN_ATTO));
        android.widget.LinearLayout rows = activity.findViewById(R.id.layoutGarageRows);
        TextView meta = rows.getChildAt(0).findViewById(R.id.tvGarageRowMeta);
        assertTrue("reset should fall back to masked VIN, was: " + meta.getText(),
                meta.getText().toString().contains("••••4567"));
        assertFalse(meta.getText().toString().contains("B 1234 MAN"));
    }

    @Test
    public void resetClearsThePlateChoiceBackToMaskedVin() {
        seedTwoCarsWithPlates();
        configStore.setVehicleShowPlate(VIN_ATTO, true);
        launch();
        openEditRow(0);

        Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        dialog.findViewById(R.id.btnResetVehicle).performClick();
        ShadowLooper.idleMainLooper();

        assertFalse(configStore.isVehicleShowPlate(VIN_ATTO));
        android.widget.LinearLayout after = activity.findViewById(R.id.layoutGarageRows);
        TextView meta = after.getChildAt(0).findViewById(R.id.tvGarageRowMeta);
        assertTrue("reset should restore masked VIN, was: " + meta.getText(),
                meta.getText().toString().contains("••••4567"));
    }

    @Test
    public void carouselCardStartsCollapsedAndExpandsWithArrowButton() {
        seedOneCarWithPlate();
        launch();
        VehicleCarouselView carousel = activity.findViewById(R.id.layoutVehicleCarousel);
        assertNotNull(carousel);
        assertFalse("cards must start collapsed", carousel.isExpanded(VIN_ATTO));

        android.widget.ImageButton expand =
                activity.findViewById(R.id.btnCarouselExpand);
        assertNotNull(expand);
        expand.performClick();
        ShadowLooper.idleMainLooper();

        assertTrue("arrow must expand the card", carousel.isExpanded(VIN_ATTO));
        View cover = activity.findViewById(R.id.vCarouselCover);
        assertEquals(View.VISIBLE, cover.getVisibility());

        expand.performClick();
        ShadowLooper.idleMainLooper();
        assertFalse("second tap must collapse the card", carousel.isExpanded(VIN_ATTO));
        assertEquals(View.GONE, cover.getVisibility());
    }

    @Test
    public void expandedStateSurvivesCarouselRebuild() {
        seedOneCarWithPlate();
        launch();
        VehicleCarouselView carousel = activity.findViewById(R.id.layoutVehicleCarousel);
        activity.findViewById(R.id.btnCarouselExpand).performClick();
        ShadowLooper.idleMainLooper();
        assertTrue(carousel.isExpanded(VIN_ATTO));

        carousel.setCars(configStore.getVehicles(), VIN_ATTO);
        ShadowLooper.idleMainLooper();

        assertTrue("rebuild for rename/telemetry must keep the card expanded",
                carousel.isExpanded(VIN_ATTO));
    }

    @Test
    public void expandedCoverInsetsMatchHeaderInnerContentWidth() {
        seedOneCarWithPlate();
        launch();
        VehicleCarouselView carousel = activity.findViewById(R.id.layoutVehicleCarousel);
        ViewGroup cards = activity.findViewById(R.id.layoutVehicleCards);
        ViewGroup outerCard = (ViewGroup) cards.getChildAt(0);
        View header = outerCard.findViewById(R.id.layoutVehicleCardTop);
        ViewGroup cover = outerCard.findViewById(R.id.vCarouselCover);
        assertNotNull(carousel);
        assertNotNull(cards);
        assertNotNull(outerCard);
        assertNotNull(header);
        assertNotNull(cover);

        int screenPadding = activity.getResources().getDimensionPixelSize(R.dimen.screen_padding);
        int fallbackWidth = Math.max(300,
                activity.getResources().getDisplayMetrics().widthPixels - screenPadding * 2);
        int carouselWidth = carousel.getWidth() > 0 ? carousel.getWidth() : fallbackWidth;

        layoutCarousel(carousel, carouselWidth);
        int collapsedOuterWidth = outerCard.getWidth();
        assertTrue("collapsed outer card must have positive width", collapsedOuterWidth > 0);

        outerCard.findViewById(R.id.btnCarouselExpand).performClick();
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertTrue("arrow must expand the card", carousel.isExpanded(VIN_ATTO));
        assertEquals(View.VISIBLE, cover.getVisibility());

        layoutCarousel(carousel, carouselWidth);
        assertEquals("outer card width must stay unchanged when expanded",
                collapsedOuterWidth, outerCard.getWidth());

        Rect coverBounds = new Rect(0, 0, cover.getWidth(), cover.getHeight());
        outerCard.offsetDescendantRectToMyCoords(cover, coverBounds);
        Rect headerBounds = new Rect(0, 0, header.getWidth(), header.getHeight());
        outerCard.offsetDescendantRectToMyCoords(header, headerBounds);

        assertEquals("left cover inset must be zero", 0, coverBounds.left);
        assertEquals("right cover inset must be zero", 0, outerCard.getWidth() - coverBounds.right);
        assertEquals("top cover inset must be zero", 0, coverBounds.top);
        assertEquals("cover must fill to bottom of card", outerCard.getHeight(), coverBounds.bottom);
        assertEquals("cover width must match full card width", outerCard.getWidth(), coverBounds.width());
        assertEquals("cover height must match full card width (1:1)", outerCard.getWidth(), coverBounds.height());

        ViewGroup cardContent = (ViewGroup) cover.getParent();
        assertEquals("header must share parent with cover to overlay it", cardContent, header.getParent());
        assertTrue("header must be drawn above cover",
                cardContent.indexOfChild(header) > cardContent.indexOfChild(cover));
        assertTrue("cover must sit behind the entire header (cover=" + coverBounds
                        + ", header=" + headerBounds + ")",
                coverBounds.contains(headerBounds));
        assertEquals("edit photo pill must remain visible when expanded",
                View.VISIBLE, outerCard.findViewById(R.id.btnCarouselEditPhoto).getVisibility());
    }

    private static void layoutCarousel(View carousel, int widthPx) {
        carousel.measure(
                View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        carousel.layout(0, 0, carousel.getMeasuredWidth(), carousel.getMeasuredHeight());
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void expandedSingleCarPhotoCardFitsInsideCarouselViewportAndCanCollapse() {
        Bitmap photo = Bitmap.createBitmap(
                VehicleIconStore.TARGET_PX, VehicleIconStore.TARGET_PX, Bitmap.Config.ARGB_8888);
        photo.eraseColor(Color.BLUE);
        String path = VehicleIconStore.saveSquareBitmap(
                RuntimeEnvironment.getApplication(), VIN_ATTO, photo);
        assertFalse("test car photo must be saved", path.isEmpty());
        configStore.setVehicleIconPhoto(VIN_ATTO, path);
        try {
            seedOneCarWithPlate();
            launch();

            VehicleCarouselView carousel = activity.findViewById(R.id.layoutVehicleCarousel);
            HorizontalScrollView scroller = activity.findViewById(R.id.scrollVehicle);
            ViewGroup cards = activity.findViewById(R.id.layoutVehicleCards);
            ViewGroup outerCard = (ViewGroup) cards.getChildAt(0);
            View chevron = outerCard.findViewById(R.id.btnCarouselExpand);
            ViewGroup header = outerCard.findViewById(R.id.layoutVehicleCardTop);
            ViewGroup coverGroup = outerCard.findViewById(R.id.vCarouselCover);
            View coverPhoto = outerCard.findViewById(R.id.ivCarouselCoverPhoto);
            View editChip = outerCard.findViewById(R.id.btnCarouselEditPhoto);
            TextView headerName = outerCard.findViewById(R.id.tvCarouselName);
            TextView headerMeta = outerCard.findViewById(R.id.tvCarouselMeta);
            assertNotNull(carousel);
            assertNotNull(scroller);
            assertNotNull(cards);
            assertNotNull(outerCard);
            assertNotNull(header);
            assertNotNull(chevron);
            assertNotNull(coverGroup);
            assertNotNull(coverPhoto);
            assertNotNull(editChip);
            assertNotNull(headerName);
            assertNotNull(headerMeta);

            int displayWidth = activity.getResources().getDisplayMetrics().widthPixels;
            int screenPadding = activity.getResources().getDimensionPixelSize(R.dimen.screen_padding);
            int viewportWidth = scroller.getWidth();
            float expectedRadiusPx = 18f * activity.getResources().getDisplayMetrics().density;
            int collapsedCardHeight = outerCard.getHeight();
            ColorStateList collapsedNameColors = headerName.getTextColors();
            ColorStateList collapsedMetaColors = headerMeta.getTextColors();
            assertEquals("scroller width must equal display width minus screen_padding*2",
                    displayWidth - screenPadding * 2, viewportWidth);
            assertTrue("collapsed card must fit inside viewport (card=" + outerCard.getWidth()
                            + ", viewport=" + viewportWidth + ")",
                    outerCard.getWidth() > 0 && outerCard.getWidth() <= viewportWidth);
            assertEquals("cover must be hidden while collapsed",
                    View.GONE, coverGroup.getVisibility());
            assertEquals("edit photo pill must be hidden while collapsed",
                    View.GONE, editChip.getVisibility());
            assertEquals("header name must be visible while collapsed",
                    View.VISIBLE, headerName.getVisibility());
            assertEquals("header meta must be visible while collapsed",
                    View.VISIBLE, headerMeta.getVisibility());

            chevron.performClick();
            ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);

            assertTrue("arrow must expand the card", carousel.isExpanded(VIN_ATTO));
            assertEquals("cover must be VISIBLE when expanded",
                    View.VISIBLE, coverGroup.getVisibility());
            assertEquals("cover photo must be VISIBLE when expanded",
                    View.VISIBLE, coverPhoto.getVisibility());
            assertEquals("expanded cover photo must use FIT_CENTER",
                    ImageView.ScaleType.FIT_CENTER, ((ImageView) coverPhoto).getScaleType());
            assertEquals("header name must remain visible when expanded",
                    View.VISIBLE, headerName.getVisibility());
            assertEquals("header meta must remain visible when expanded",
                    View.VISIBLE, headerMeta.getVisibility());
            assertTrue("header name must stay populated when expanded, was: " + headerName.getText(),
                    headerName.getText().toString().toUpperCase().contains("ATTO"));
            assertTrue("header meta must stay populated when expanded",
                    headerMeta.getText().length() > 0);

            assertEquals("expanded photo cover must contain photo, emoji fallback, and top scrim",
                    3, coverGroup.getChildCount());
            assertEquals("first cover child must be the photo",
                    R.id.ivCarouselCoverPhoto, coverGroup.getChildAt(0).getId());
            assertEquals("second cover child must be the emoji fallback",
                    R.id.tvCarouselCoverEmoji, coverGroup.getChildAt(1).getId());
            assertEquals("emoji fallback must be GONE when photo is present",
                    View.GONE, coverGroup.findViewById(R.id.tvCarouselCoverEmoji).getVisibility());
            View scrim = coverGroup.getChildAt(2);
            assertEquals("third cover child must be the top scrim",
                    R.id.vCarouselCoverScrim, scrim.getId());
            assertEquals("scrim must match cover width", coverGroup.getWidth(), scrim.getWidth());
            assertEquals("scrim must match cover height", coverGroup.getHeight(), scrim.getHeight());
            assertTopScrimMatchesApprovedStops(scrim);

            Rect cardInScroller = new Rect(0, 0, outerCard.getWidth(), outerCard.getHeight());
            scroller.offsetDescendantRectToMyCoords(outerCard, cardInScroller);
            assertTrue("expanded card right edge (" + cardInScroller.right
                            + ") must stay inside viewport (" + viewportWidth
                            + ", cardWidth=" + outerCard.getWidth() + ")",
                    cardInScroller.right <= viewportWidth);
            assertEquals("expanded single card width must match viewport width",
                    viewportWidth, outerCard.getWidth());
            assertTrue("expanded card must be taller than collapsed card",
                    outerCard.getHeight() > collapsedCardHeight);
            assertEquals("expanded card must be square (height == width)",
                    outerCard.getWidth(), outerCard.getHeight());

            Rect headerInCard = new Rect(0, 0, header.getWidth(), header.getHeight());
            outerCard.offsetDescendantRectToMyCoords(header, headerInCard);
            Rect coverInCard = new Rect(0, 0, coverGroup.getWidth(), coverGroup.getHeight());
            outerCard.offsetDescendantRectToMyCoords(coverGroup, coverInCard);

            assertEquals("left cover inset must be zero", 0, coverInCard.left);
            assertEquals("right cover inset must be zero", outerCard.getWidth(), coverInCard.right);
            assertEquals("top cover inset must be zero", 0, coverInCard.top);
            assertEquals("cover must fill to card bottom", outerCard.getHeight(), coverInCard.bottom);
            assertEquals("cover width must equal card width", outerCard.getWidth(), coverGroup.getWidth());
            assertEquals("cover height must equal cover width (1:1)",
                    coverGroup.getWidth(), coverGroup.getHeight());
            assertTrue("cover height must be less than display width",
                    coverGroup.getHeight() < displayWidth);
            assertEquals("cover photo width must match cover", coverGroup.getWidth(), coverPhoto.getWidth());
            assertEquals("cover photo height must match cover", coverGroup.getHeight(), coverPhoto.getHeight());

            ViewGroup cardContent = (ViewGroup) coverGroup.getParent();
            assertEquals("header must share parent with cover to overlay it", cardContent, header.getParent());
            assertTrue("header must be drawn above cover",
                    cardContent.indexOfChild(header) > cardContent.indexOfChild(coverGroup));
            assertTrue("cover must sit behind the whole header (cover=" + coverInCard
                            + ", header=" + headerInCard + ")",
                    coverInCard.contains(headerInCard));
            assertEquals("avatar must be hidden while expanded",
                    View.GONE, outerCard.findViewById(R.id.flCarouselAvatar).getVisibility());

            assertRoundedCoverClipping(outerCard, coverGroup, expectedRadiusPx);

            Rect chevronInScroller = new Rect(0, 0, chevron.getWidth(), chevron.getHeight());
            scroller.offsetDescendantRectToMyCoords(chevron, chevronInScroller);
            Rect chevronInCard = new Rect(0, 0, chevron.getWidth(), chevron.getHeight());
            outerCard.offsetDescendantRectToMyCoords(chevron, chevronInCard);
            assertTrue("chevron must have positive width", chevronInScroller.width() > 0);
            assertTrue("chevron right edge (" + chevronInScroller.right
                            + ") must stay inside viewport (" + viewportWidth + ")",
                    chevronInScroller.right <= viewportWidth);
            assertTrue("chevron right edge (" + chevronInCard.right
                            + ") must stay inside card (" + outerCard.getWidth() + ")",
                    chevronInCard.right <= outerCard.getWidth());

            assertEquals("edit photo pill must be in the header", header, editChip.getParent());
            assertEquals("chevron must be in the header", header, chevron.getParent());
            assertEquals("edit photo pill must be immediately left of the collapse chevron",
                    header.indexOfChild(chevron) - 1, header.indexOfChild(editChip));
            assertEquals("edit photo pill must be VISIBLE when expanded",
                    View.VISIBLE, editChip.getVisibility());
            Rect editChipInScroller = new Rect(0, 0, editChip.getWidth(), editChip.getHeight());
            scroller.offsetDescendantRectToMyCoords(editChip, editChipInScroller);
            Rect editChipInCard = new Rect(0, 0, editChip.getWidth(), editChip.getHeight());
            outerCard.offsetDescendantRectToMyCoords(editChip, editChipInCard);
            assertTrue("edit pill must have positive width", editChipInScroller.width() > 0);
            assertTrue("edit pill right edge (" + editChipInCard.right
                            + ") must be left of chevron (" + chevronInCard.left + ")",
                    editChipInCard.right <= chevronInCard.left);
            assertTrue("edit pill vertical bounds (" + editChipInCard.top + ".." + editChipInCard.bottom
                            + ") must stay inside header (" + headerInCard.top + ".." + headerInCard.bottom + ")",
                    editChipInCard.top >= headerInCard.top && editChipInCard.bottom <= headerInCard.bottom);
            assertTrue("edit pill right edge (" + editChipInScroller.right
                            + ") must stay inside viewport (" + viewportWidth + ")",
                    editChipInScroller.right <= viewportWidth);
            assertTrue("edit pill right edge (" + editChipInCard.right
                            + ") must stay inside card (" + outerCard.getWidth() + ")",
                    editChipInCard.right <= outerCard.getWidth());

            editChip.performClick();
            ShadowLooper.idleMainLooper();
            Dialog dialog = ShadowDialog.getLatestDialog();
            assertNotNull("edit pill must open the car editor dialog", dialog);
            assertNotNull(dialog.findViewById(R.id.btnMetaPlate));
            dialog.dismiss();
            ShadowLooper.idleMainLooper();

            chevron.performClick();
            ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
            assertFalse("second tap must collapse the card", carousel.isExpanded(VIN_ATTO));
            assertEquals("cover must be GONE after collapse",
                    View.GONE, coverGroup.getVisibility());
            assertEquals("collapsing via chevron must hide the edit photo pill",
                    View.GONE, editChip.getVisibility());
            assertEquals("collapse must restore collapsed card height",
                    collapsedCardHeight, outerCard.getHeight());
            assertEquals("collapse must restore header name text color",
                    collapsedNameColors.getDefaultColor(),
                    headerName.getTextColors().getDefaultColor());
            assertEquals("collapse must restore header meta text color",
                    collapsedMetaColors.getDefaultColor(),
                    headerMeta.getTextColors().getDefaultColor());
            assertEquals("avatar must be visible again after collapse",
                    View.VISIBLE, outerCard.findViewById(R.id.flCarouselAvatar).getVisibility());
        } finally {
            VehicleIconStore.deletePhoto(RuntimeEnvironment.getApplication(), VIN_ATTO);
        }
    }

    @Test
    public void smallCarAvatarsAreClippedToCircles() {
        seedTwoCarsWithPlates();
        launch();
        View carouselAvatar = activity.findViewById(R.id.flCarouselAvatar);
        assertNotNull(carouselAvatar);
        assertTrue("carousel avatar must clip its photo to a circle", carouselAvatar.getClipToOutline());
        assertTrue("carousel avatar background must be an oval", isOvalBackground(carouselAvatar));
        View carouselPhoto = activity.findViewById(R.id.ivCarouselIcon);
        assertEquals("photo must fill the circle without an inner padding gap",
                0, carouselPhoto.getPaddingLeft());

        activity.showPage(R.id.nav_account);
        ShadowLooper.idleMainLooper();
        android.widget.LinearLayout rows = activity.findViewById(R.id.layoutGarageRows);
        View row = rows.getChildAt(0);
        View rowAvatar = row.findViewById(R.id.flGarageRowIcon);
        assertNotNull(rowAvatar);
        assertTrue("garage row avatar must clip to a circle", rowAvatar.getClipToOutline());
        assertTrue("garage row avatar background must be an oval", isOvalBackground(rowAvatar));

        row.findViewById(R.id.btnGarageRowRename).performClick();
        ShadowLooper.idleMainLooper();
        Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        View editAvatar = dialog.findViewById(R.id.flEditIconPreview);
        assertNotNull(editAvatar);
        assertTrue("edit preview must clip to a circle", editAvatar.getClipToOutline());
        assertTrue("edit preview background must be an oval", isOvalBackground(editAvatar));
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void expandedTwoCarHeaderKeepsSwitchEditPhotoAndChevronInsideCardAndAccessible() {
        Bitmap photo = Bitmap.createBitmap(
                VehicleIconStore.TARGET_PX, VehicleIconStore.TARGET_PX, Bitmap.Config.ARGB_8888);
        photo.eraseColor(Color.BLUE);
        String path = VehicleIconStore.saveSquareBitmap(
                RuntimeEnvironment.getApplication(), VIN_ATTO, photo);
        assertFalse("test car photo must be saved", path.isEmpty());
        configStore.setVehicleIconPhoto(VIN_ATTO, path);
        try {
            seedTwoCarsWithPlates();
            launch();

            VehicleCarouselView carousel = activity.findViewById(R.id.layoutVehicleCarousel);
            HorizontalScrollView scroller = activity.findViewById(R.id.scrollVehicle);
            ViewGroup cards = activity.findViewById(R.id.layoutVehicleCards);
            ViewGroup outerCard = (ViewGroup) cards.getChildAt(0);
            ViewGroup header = outerCard.findViewById(R.id.layoutVehicleCardTop);
            View switchBtn = outerCard.findViewById(R.id.btnCarouselSwitch);
            View editPill = outerCard.findViewById(R.id.btnCarouselEditPhoto);
            View chevron = outerCard.findViewById(R.id.btnCarouselExpand);
            ViewGroup coverGroup = outerCard.findViewById(R.id.vCarouselCover);
            TextView headerName = outerCard.findViewById(R.id.tvCarouselName);
            TextView headerMeta = outerCard.findViewById(R.id.tvCarouselMeta);
            assertNotNull(carousel);
            assertNotNull(scroller);
            assertNotNull(outerCard);
            assertNotNull(header);
            assertNotNull(switchBtn);
            assertNotNull(editPill);
            assertNotNull(chevron);
            assertNotNull(coverGroup);
            assertNotNull(headerName);
            assertNotNull(headerMeta);

            int collapsedCardHeight = outerCard.getHeight();
            float expectedRadiusPx = 18f * activity.getResources().getDisplayMetrics().density;

            assertEquals("switch button must be visible while collapsed",
                    View.VISIBLE, switchBtn.getVisibility());
            assertEquals("edit photo pill must be hidden while collapsed",
                    View.GONE, editPill.getVisibility());
            assertEquals("chevron must be visible while collapsed",
                    View.VISIBLE, chevron.getVisibility());

            chevron.performClick();
            ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);

            assertTrue("arrow must expand the card", carousel.isExpanded(VIN_ATTO));
            assertEquals("cover must be VISIBLE when expanded",
                    View.VISIBLE, coverGroup.getVisibility());
            assertEquals("expanded photo cover must contain photo, emoji fallback, and top scrim",
                    3, coverGroup.getChildCount());
            assertEquals("emoji fallback must be GONE when photo is present",
                    View.GONE, coverGroup.findViewById(R.id.tvCarouselCoverEmoji).getVisibility());
            View scrim = coverGroup.getChildAt(2);
            assertEquals("third cover child must be the top scrim",
                    R.id.vCarouselCoverScrim, scrim.getId());
            assertEquals("scrim must match cover width", coverGroup.getWidth(), scrim.getWidth());
            assertEquals("scrim must match cover height", coverGroup.getHeight(), scrim.getHeight());
            assertTopScrimMatchesApprovedStops(scrim);
            assertEquals("header name must remain visible when expanded",
                    View.VISIBLE, headerName.getVisibility());
            assertEquals("header meta must remain visible when expanded",
                    View.VISIBLE, headerMeta.getVisibility());

            assertEquals("switch button must remain visible when expanded",
                    View.VISIBLE, switchBtn.getVisibility());
            assertEquals("edit photo pill must be visible when expanded",
                    View.VISIBLE, editPill.getVisibility());
            assertEquals("chevron must remain visible when expanded",
                    View.VISIBLE, chevron.getVisibility());

            assertEquals("switch button must be a direct header child", header, switchBtn.getParent());
            assertEquals("edit photo pill must be a direct header child", header, editPill.getParent());
            assertEquals("chevron must be a direct header child", header, chevron.getParent());
            assertTrue("switch button must appear before edit photo pill",
                    header.indexOfChild(switchBtn) < header.indexOfChild(editPill));
            assertEquals("edit photo pill must be immediately left of chevron",
                    header.indexOfChild(chevron) - 1, header.indexOfChild(editPill));

            int viewportWidth = scroller.getWidth();
            Rect cardInScroller = new Rect(0, 0, outerCard.getWidth(), outerCard.getHeight());
            scroller.offsetDescendantRectToMyCoords(outerCard, cardInScroller);
            assertTrue("card must have positive width", outerCard.getWidth() > 0);
            assertTrue("two-car card must be narrower than viewport due to peek",
                    outerCard.getWidth() < viewportWidth);
            assertTrue("expanded card right edge (" + cardInScroller.right
                            + ") must stay inside viewport (" + viewportWidth + ")",
                    cardInScroller.right <= viewportWidth);

            Rect coverInCard = new Rect(0, 0, coverGroup.getWidth(), coverGroup.getHeight());
            outerCard.offsetDescendantRectToMyCoords(coverGroup, coverInCard);
            Rect headerInCard = new Rect(0, 0, header.getWidth(), header.getHeight());
            outerCard.offsetDescendantRectToMyCoords(header, headerInCard);
            assertEquals("left cover inset must be zero", 0, coverInCard.left);
            assertEquals("right cover inset must be zero", outerCard.getWidth(), coverInCard.right);
            assertEquals("top cover inset must be zero", 0, coverInCard.top);
            assertEquals("cover must fill to card bottom", outerCard.getHeight(), coverInCard.bottom);
            assertEquals("cover width must equal measured card width",
                    outerCard.getWidth(), coverGroup.getWidth());
            assertEquals("cover height must equal measured card width (1:1)",
                    outerCard.getWidth(), coverGroup.getHeight());
            ImageView coverPhoto = coverGroup.findViewById(R.id.ivCarouselCoverPhoto);
            assertEquals(ImageView.ScaleType.FIT_CENTER, coverPhoto.getScaleType());

            ViewGroup cardContent = (ViewGroup) coverGroup.getParent();
            assertEquals("header must share parent with cover to overlay it", cardContent, header.getParent());
            assertTrue("header must be drawn above cover",
                    cardContent.indexOfChild(header) > cardContent.indexOfChild(coverGroup));
            assertTrue("cover must sit behind the whole header (cover=" + coverInCard
                            + ", header=" + headerInCard + ")",
                    coverInCard.contains(headerInCard));
            assertRoundedCoverClipping(outerCard, coverGroup, expectedRadiusPx);

            Rect switchInCard = new Rect(0, 0, switchBtn.getWidth(), switchBtn.getHeight());
            outerCard.offsetDescendantRectToMyCoords(switchBtn, switchInCard);
            Rect switchInScroller = new Rect(0, 0, switchBtn.getWidth(), switchBtn.getHeight());
            scroller.offsetDescendantRectToMyCoords(switchBtn, switchInScroller);

            Rect editInCard = new Rect(0, 0, editPill.getWidth(), editPill.getHeight());
            outerCard.offsetDescendantRectToMyCoords(editPill, editInCard);
            Rect editInScroller = new Rect(0, 0, editPill.getWidth(), editPill.getHeight());
            scroller.offsetDescendantRectToMyCoords(editPill, editInScroller);

            Rect chevronInCard = new Rect(0, 0, chevron.getWidth(), chevron.getHeight());
            outerCard.offsetDescendantRectToMyCoords(chevron, chevronInCard);
            Rect chevronInScroller = new Rect(0, 0, chevron.getWidth(), chevron.getHeight());
            scroller.offsetDescendantRectToMyCoords(chevron, chevronInScroller);

            assertTrue("switch must fit inside card and viewport (card=" + switchInCard
                            + ", scroller=" + switchInScroller
                            + ", cardW=" + outerCard.getWidth() + ", viewportW=" + viewportWidth + ")",
                    switchInCard.width() > 0 && switchInCard.height() > 0
                            && switchInCard.left >= 0 && switchInCard.right <= outerCard.getWidth()
                            && switchInScroller.right <= viewportWidth);
            assertTrue("edit pill must fit between switch and chevron inside card and viewport (switch="
                            + switchInCard + ", edit=" + editInCard + ", chevron=" + chevronInCard
                            + ", scroller=" + editInScroller
                            + ", cardW=" + outerCard.getWidth() + ", viewportW=" + viewportWidth + ")",
                    editInCard.width() > 0 && editInCard.height() > 0
                            && editInCard.left >= switchInCard.right
                            && editInCard.right <= chevronInCard.left
                            && editInCard.right <= outerCard.getWidth()
                            && editInScroller.right <= viewportWidth);
            assertTrue("chevron must fit inside card and viewport (card=" + chevronInCard
                            + ", scroller=" + chevronInScroller
                            + ", cardW=" + outerCard.getWidth() + ", viewportW=" + viewportWidth + ")",
                    chevronInCard.width() > 0 && chevronInCard.height() > 0
                            && chevronInCard.right <= outerCard.getWidth()
                            && chevronInScroller.right <= viewportWidth);

            switchBtn.performClick();
            ShadowLooper.idleMainLooper();
            Dialog garageDialog = ShadowDialog.getLatestDialog();
            assertNotNull("switch button must open garage sheet", garageDialog);
            assertNotNull(garageDialog.findViewById(R.id.layoutGarageSheetRows));
            garageDialog.dismiss();
            ShadowLooper.idleMainLooper();

            editPill.performClick();
            ShadowLooper.idleMainLooper();
            Dialog editDialog = ShadowDialog.getLatestDialog();
            assertNotNull("edit photo pill must open car editor dialog", editDialog);
            assertNotNull(editDialog.findViewById(R.id.btnMetaPlate));
            editDialog.dismiss();
            ShadowLooper.idleMainLooper();

            chevron.performClick();
            ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
            assertFalse("second tap must collapse the card", carousel.isExpanded(VIN_ATTO));
            assertEquals("cover must be GONE after collapse",
                    View.GONE, coverGroup.getVisibility());
            assertEquals("edit photo pill must be GONE after collapse",
                    View.GONE, editPill.getVisibility());
            assertEquals("switch button must remain visible after collapse",
                    View.VISIBLE, switchBtn.getVisibility());
            assertEquals("collapse must restore collapsed card height",
                    collapsedCardHeight, outerCard.getHeight());
        } finally {
            VehicleIconStore.deletePhoto(RuntimeEnvironment.getApplication(), VIN_ATTO);
        }
    }

    @Test
    public void expandedCoverEditChipOpensTheCarEditor() {
        seedOneCarWithPlate();
        launch();
        assertEquals("edit photo pill must be hidden while collapsed",
                View.GONE, activity.findViewById(R.id.btnCarouselEditPhoto).getVisibility());
        activity.findViewById(R.id.btnCarouselExpand).performClick();
        ShadowLooper.idleMainLooper();

        View editChip = activity.findViewById(R.id.btnCarouselEditPhoto);
        assertNotNull(editChip);
        assertEquals(View.VISIBLE, editChip.getVisibility());
        editChip.performClick();
        ShadowLooper.idleMainLooper();

        Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        assertNotNull(dialog.findViewById(R.id.btnMetaPlate));
    }

    @Test
    public void existingPhotoOpensInCropPreviewAndMetaDefaultsToVin() {
        Bitmap photo = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888);
        photo.eraseColor(Color.BLUE);
        String path = VehicleIconStore.saveSquareBitmap(
                org.robolectric.RuntimeEnvironment.getApplication(), VIN_ATTO, photo);
        configStore.setVehicleIconPhoto(VIN_ATTO, path);
        seedOneCarWithPlate();
        launch();
        openEditRow(0);

        Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        CropImageView crop = dialog.findViewById(R.id.ivEditCropPreview);
        assertNotNull(crop);
        assertTrue("saved car photo should be editable in the crop preview", crop.hasSource());
        assertEquals(View.VISIBLE, crop.getVisibility());
        assertEquals(View.GONE, dialog.findViewById(R.id.tvEditIconEmoji).getVisibility());
        assertTrue("default meta choice must stay masked VIN",
                configStore.isVehicleShowPlate(VIN_ATTO) == false);
        com.google.android.material.button.MaterialButtonToggleGroup meta =
                dialog.findViewById(R.id.toggleVehicleMeta);
        assertNotNull(meta);
        assertEquals(R.id.btnMetaVin, meta.getCheckedButtonId());

        VehicleIconStore.deletePhoto(
                org.robolectric.RuntimeEnvironment.getApplication(), VIN_ATTO);
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void expandedCoverIsSquareAndShowsFullPhotoWithoutCroppingAtPhoneWidth() {
        Bitmap photo = Bitmap.createBitmap(
                VehicleIconStore.TARGET_PX, VehicleIconStore.TARGET_PX, Bitmap.Config.ARGB_8888);
        photo.eraseColor(Color.BLUE);
        String path = VehicleIconStore.saveSquareBitmap(
                RuntimeEnvironment.getApplication(), VIN_ATTO, photo);
        assertFalse("test car photo must be saved", path.isEmpty());
        configStore.setVehicleIconPhoto(VIN_ATTO, path);
        try {
            seedOneCarWithPlate();
            launch();

            VehicleCarouselView carousel = activity.findViewById(R.id.layoutVehicleCarousel);
            HorizontalScrollView scroller = activity.findViewById(R.id.scrollVehicle);
            ViewGroup cards = activity.findViewById(R.id.layoutVehicleCards);
            ViewGroup outerCard = (ViewGroup) cards.getChildAt(0);
            ViewGroup header = outerCard.findViewById(R.id.layoutVehicleCardTop);
            View chevron = outerCard.findViewById(R.id.btnCarouselExpand);
            View editChip = outerCard.findViewById(R.id.btnCarouselEditPhoto);
            ViewGroup coverGroup = outerCard.findViewById(R.id.vCarouselCover);
            ImageView coverPhoto = outerCard.findViewById(R.id.ivCarouselCoverPhoto);

            int displayWidth = activity.getResources().getDisplayMetrics().widthPixels;
            int screenPadding = activity.getResources().getDimensionPixelSize(R.dimen.screen_padding);
            int viewportWidth = scroller.getWidth();
            float expectedRadiusPx = 18f * activity.getResources().getDisplayMetrics().density;
            int collapsedCardHeight = outerCard.getHeight();
            assertEquals("scroller width must equal display width minus screen_padding*2",
                    displayWidth - screenPadding * 2, viewportWidth);
            assertTrue("collapsed card must have positive height", collapsedCardHeight > 0);

            chevron.performClick();
            ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);

            assertTrue("arrow must expand the card", carousel.isExpanded(VIN_ATTO));
            assertEquals(View.VISIBLE, coverGroup.getVisibility());
            assertEquals(View.VISIBLE, coverPhoto.getVisibility());

            // Full-bleed square cover sized from measured card width (not fixed 160dp, not screen width).
            assertTrue("expanded cover must have positive width", coverGroup.getWidth() > 0);
            assertEquals("expanded cover width must equal card width (zero insets)",
                    outerCard.getWidth(), coverGroup.getWidth());
            assertEquals("expanded cover height must equal its measured width",
                    coverGroup.getWidth(), coverGroup.getHeight());
            assertTrue("expanded cover height must be less than screen width",
                    coverGroup.getHeight() < displayWidth);

            Rect coverInCard = new Rect(0, 0, coverGroup.getWidth(), coverGroup.getHeight());
            outerCard.offsetDescendantRectToMyCoords(coverGroup, coverInCard);
            Rect headerInCard = new Rect(0, 0, header.getWidth(), header.getHeight());
            outerCard.offsetDescendantRectToMyCoords(header, headerInCard);
            assertEquals("left cover inset must be zero", 0, coverInCard.left);
            assertEquals("right cover inset must be zero", outerCard.getWidth(), coverInCard.right);
            assertEquals("top cover inset must be zero", 0, coverInCard.top);
            assertEquals("cover must fill to card bottom", outerCard.getHeight(), coverInCard.bottom);

            // Full photo displayed with FIT_CENTER (no CENTER_CROP).
            assertEquals("expanded cover photo must use FIT_CENTER to show full image",
                    ImageView.ScaleType.FIT_CENTER, coverPhoto.getScaleType());
            assertEquals(coverGroup.getWidth(), coverPhoto.getWidth());
            assertEquals(coverGroup.getHeight(), coverPhoto.getHeight());

            // Card may grow taller while staying inside the viewport.
            assertTrue("expanded card must be taller than collapsed card",
                    outerCard.getHeight() > collapsedCardHeight);
            assertEquals(viewportWidth, outerCard.getWidth());
            Rect cardInScroller = new Rect(0, 0, outerCard.getWidth(), outerCard.getHeight());
            scroller.offsetDescendantRectToMyCoords(outerCard, cardInScroller);
            assertTrue("expanded card right edge must stay inside viewport",
                    cardInScroller.right <= viewportWidth);

            // Header overlays photo with approved fading top scrim and rounded clipping.
            ViewGroup cardContent = (ViewGroup) coverGroup.getParent();
            assertEquals("header must share parent with cover to overlay it", cardContent, header.getParent());
            assertTrue("header must be drawn above cover",
                    cardContent.indexOfChild(header) > cardContent.indexOfChild(coverGroup));
            assertTrue("cover must sit behind the whole header", coverInCard.contains(headerInCard));
            assertEquals(3, coverGroup.getChildCount());
            View scrim = coverGroup.getChildAt(2);
            assertEquals("third cover child must be the top scrim",
                    R.id.vCarouselCoverScrim, scrim.getId());
            assertTopScrimMatchesApprovedStops(scrim);
            assertRoundedCoverClipping(outerCard, coverGroup, expectedRadiusPx);
            assertEquals(View.VISIBLE, editChip.getVisibility());
            assertEquals(header, editChip.getParent());
            assertEquals(header.indexOfChild(chevron) - 1, header.indexOfChild(editChip));
            Rect chevronInScroller = new Rect(0, 0, chevron.getWidth(), chevron.getHeight());
            scroller.offsetDescendantRectToMyCoords(chevron, chevronInScroller);
            assertTrue(chevronInScroller.right <= viewportWidth);

            // Collapse still works and restores collapsed height.
            chevron.performClick();
            ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
            assertFalse("second tap must collapse the card", carousel.isExpanded(VIN_ATTO));
            assertEquals(View.GONE, coverGroup.getVisibility());
            assertEquals(View.GONE, editChip.getVisibility());
            assertEquals(collapsedCardHeight, outerCard.getHeight());
        } finally {
            VehicleIconStore.deletePhoto(RuntimeEnvironment.getApplication(), VIN_ATTO);
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void expandedTwoCarCoverSizesFromMeasuredCardWidthNotScreenWidth() {
        Bitmap photo = Bitmap.createBitmap(
                VehicleIconStore.TARGET_PX, VehicleIconStore.TARGET_PX, Bitmap.Config.ARGB_8888);
        photo.eraseColor(Color.BLUE);
        String path = VehicleIconStore.saveSquareBitmap(
                RuntimeEnvironment.getApplication(), VIN_ATTO, photo);
        assertFalse("test car photo must be saved", path.isEmpty());
        configStore.setVehicleIconPhoto(VIN_ATTO, path);
        try {
            seedTwoCarsWithPlates();
            launch();

            VehicleCarouselView carousel = activity.findViewById(R.id.layoutVehicleCarousel);
            HorizontalScrollView scroller = activity.findViewById(R.id.scrollVehicle);
            ViewGroup cards = activity.findViewById(R.id.layoutVehicleCards);
            ViewGroup outerCard = (ViewGroup) cards.getChildAt(0);
            View chevron = outerCard.findViewById(R.id.btnCarouselExpand);
            ViewGroup header = outerCard.findViewById(R.id.layoutVehicleCardTop);
            View switchBtn = outerCard.findViewById(R.id.btnCarouselSwitch);
            View editChip = outerCard.findViewById(R.id.btnCarouselEditPhoto);
            ViewGroup coverGroup = outerCard.findViewById(R.id.vCarouselCover);
            ImageView coverPhoto = outerCard.findViewById(R.id.ivCarouselCoverPhoto);
            float expectedRadiusPx = 18f * activity.getResources().getDisplayMetrics().density;

            chevron.performClick();
            ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);

            assertTrue(carousel.isExpanded(VIN_ATTO));
            assertTrue("two-car card must be narrower than viewport due to peek",
                    outerCard.getWidth() < scroller.getWidth());
            assertEquals("cover width must match full measured card width (zero insets)",
                    outerCard.getWidth(), coverGroup.getWidth());
            assertEquals("cover height must equal its measured width (not screen width or 160dp)",
                    coverGroup.getWidth(), coverGroup.getHeight());
            assertEquals(ImageView.ScaleType.FIT_CENTER, coverPhoto.getScaleType());

            Rect coverInCard = new Rect(0, 0, coverGroup.getWidth(), coverGroup.getHeight());
            outerCard.offsetDescendantRectToMyCoords(coverGroup, coverInCard);
            Rect headerInCard = new Rect(0, 0, header.getWidth(), header.getHeight());
            outerCard.offsetDescendantRectToMyCoords(header, headerInCard);
            assertEquals("left cover inset must be zero", 0, coverInCard.left);
            assertEquals("right cover inset must be zero", outerCard.getWidth(), coverInCard.right);
            assertEquals("top cover inset must be zero", 0, coverInCard.top);
            assertEquals("cover must fill to card bottom", outerCard.getHeight(), coverInCard.bottom);

            ViewGroup cardContent = (ViewGroup) coverGroup.getParent();
            assertEquals("header must share parent with cover to overlay it", cardContent, header.getParent());
            assertTrue("header must be drawn above cover",
                    cardContent.indexOfChild(header) > cardContent.indexOfChild(coverGroup));
            assertTrue("cover must sit behind the whole header", coverInCard.contains(headerInCard));
            assertEquals(3, coverGroup.getChildCount());
            assertEquals("third cover child must be the top scrim",
                    R.id.vCarouselCoverScrim, coverGroup.getChildAt(2).getId());
            assertTopScrimMatchesApprovedStops(coverGroup.getChildAt(2));
            assertRoundedCoverClipping(outerCard, coverGroup, expectedRadiusPx);
            assertEquals(View.VISIBLE, switchBtn.getVisibility());
            assertEquals(View.VISIBLE, editChip.getVisibility());
            assertEquals(View.VISIBLE, chevron.getVisibility());
        } finally {
            VehicleIconStore.deletePhoto(RuntimeEnvironment.getApplication(), VIN_ATTO);
        }
    }

    @Test
    public void photoPickerIsSquareShows1To1HintAndSavesNonSquareInputAs1024Square() throws Exception {
        File inFile = new File(RuntimeEnvironment.getApplication().getCacheDir(),
                "non-square-picker-test.png");
        Bitmap wide = Bitmap.createBitmap(1600, 900, Bitmap.Config.ARGB_8888);
        wide.eraseColor(Color.GREEN);
        try (FileOutputStream out = new FileOutputStream(inFile)) {
            wide.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        try {
            seedOneCarWithPlate();
            launch();
            openEditRow(0);

            Dialog dialog = ShadowDialog.getLatestDialog();
            assertNotNull(dialog);
            View previewFrame = dialog.findViewById(R.id.flEditIconPreview);
            assertNotNull(previewFrame);
            assertTrue("preview frame must have positive width", previewFrame.getWidth() > 0);
            assertEquals("preview frame must be square",
                    previewFrame.getWidth(), previewFrame.getHeight());

            dialog.findViewById(R.id.btnEditIconPhoto).performClick();
            ShadowLooper.idleMainLooper();

            ViewGroup photoLayout = dialog.findViewById(R.id.layoutEditPhoto);
            assertEquals(View.VISIBLE, photoLayout.getVisibility());
            String expectedHint = activity.getString(R.string.edit_icon_photo_hint);
            boolean foundHint = false;
            for (int i = 0; i < photoLayout.getChildCount(); i++) {
                View child = photoLayout.getChildAt(i);
                if (child instanceof TextView && expectedHint.equals(((TextView) child).getText().toString())) {
                    foundHint = true;
                    break;
                }
            }
            assertTrue("photo section must show edit_icon_photo_hint", foundHint);
            assertTrue("photo hint must explicitly mention 1:1 crop, was: " + expectedHint,
                    expectedHint.contains("1:1"));
            assertFalse("photo hint must omit drag gesture wording, was: " + expectedHint,
                    expectedHint.toLowerCase(Locale.ROOT).contains("drag to move"));
            assertFalse("photo hint must omit pinch gesture wording, was: " + expectedHint,
                    expectedHint.toLowerCase(Locale.ROOT).contains("pinch to zoom"));
            assertEquals("1:1 square crop · JPG/PNG", expectedHint);

            dialog.findViewById(R.id.btnEditPickPhoto).performClick();
            ShadowActivity.IntentForResult started =
                    Shadows.shadowOf(activity).getNextStartedActivityForResult();
            assertNotNull("pick photo button must launch document picker", started);
            Shadows.shadowOf(activity).receiveResult(
                    started.intent, Activity.RESULT_OK, new Intent().setData(Uri.fromFile(inFile)));
            ShadowLooper.idleMainLooper();

            CropImageView crop = dialog.findViewById(R.id.ivEditCropPreview);
            assertNotNull(crop);
            assertEquals(View.VISIBLE, crop.getVisibility());
            assertTrue(crop.hasSource());
            assertTrue("crop view must have positive width", crop.getWidth() > 0);
            assertEquals("crop view must be square", crop.getWidth(), crop.getHeight());

            dialog.findViewById(R.id.btnSaveVehicle).performClick();
            ShadowLooper.idleMainLooper();

            String savedPath = configStore.getVehicleIconPhoto(VIN_ATTO);
            assertFalse("saved vehicle photo path must not be empty", savedPath.isEmpty());
            Bitmap saved = BitmapFactory.decodeFile(savedPath);
            assertNotNull("saved vehicle photo must be readable", saved);
            assertEquals("saved width must be 1024", VehicleIconStore.TARGET_PX, saved.getWidth());
            assertEquals("saved height must be 1024", VehicleIconStore.TARGET_PX, saved.getHeight());
        } finally {
            inFile.delete();
            VehicleIconStore.deletePhoto(RuntimeEnvironment.getApplication(), VIN_ATTO);
        }
    }

    @Test
    public void photoCropHintInIndonesianOmitsGestureWording() {
        Context base = RuntimeEnvironment.getApplication();
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.setLocale(new Locale("in", "ID"));
        Context idContext = base.createConfigurationContext(config);

        String idHint = idContext.getString(R.string.edit_icon_photo_hint);
        assertTrue("Indonesian photo hint must explicitly mention 1:1, was: " + idHint,
                idHint.contains("1:1"));
        assertFalse("Indonesian photo hint must omit drag gesture wording, was: " + idHint,
                idHint.toLowerCase(Locale.ROOT).contains("seret untuk menggeser"));
        assertFalse("Indonesian photo hint must omit pinch gesture wording, was: " + idHint,
                idHint.toLowerCase(Locale.ROOT).contains("cubit untuk zoom"));
        assertEquals("Potong persegi 1:1 · JPG/PNG", idHint);
    }

    @Test
    public void photoPickerDoesNotBypassCropWithRawSourceWhenCropViewIsMissing() throws Exception {
        File inFile = new File(RuntimeEnvironment.getApplication().getCacheDir(),
                "non-square-bypass-test.png");
        Bitmap wide = Bitmap.createBitmap(1600, 900, Bitmap.Config.ARGB_8888);
        wide.eraseColor(Color.RED);
        try (FileOutputStream out = new FileOutputStream(inFile)) {
            wide.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        try {
            seedOneCarWithPlate();
            launch();
            openEditRow(0);

            Dialog dialog = ShadowDialog.getLatestDialog();
            assertNotNull(dialog);
            dialog.findViewById(R.id.btnEditIconPhoto).performClick();
            ShadowLooper.idleMainLooper();

            dialog.findViewById(R.id.btnEditPickPhoto).performClick();
            ShadowActivity.IntentForResult started =
                    Shadows.shadowOf(activity).getNextStartedActivityForResult();
            assertNotNull("pick photo button must launch document picker", started);
            Shadows.shadowOf(activity).receiveResult(
                    started.intent, Activity.RESULT_OK, new Intent().setData(Uri.fromFile(inFile)));
            ShadowLooper.idleMainLooper();

            CropImageView crop = dialog.findViewById(R.id.ivEditCropPreview);
            assertNotNull(crop);
            assertTrue(crop.hasSource());
            ((ViewGroup) crop.getParent()).removeView(crop);

            dialog.findViewById(R.id.btnSaveVehicle).performClick();
            ShadowLooper.idleMainLooper();

            assertEquals("must not save raw uncropped photo when crop view is missing",
                    "", configStore.getVehicleIconPhoto(VIN_ATTO));
            assertTrue("dialog must remain open when crop export is unavailable",
                    dialog.isShowing());
        } finally {
            inFile.delete();
            VehicleIconStore.deletePhoto(RuntimeEnvironment.getApplication(), VIN_ATTO);
        }
    }

    private static void assertTopScrimMatchesApprovedStops(View scrim) {
        assertNotNull("top scrim view must exist", scrim);
        assertEquals("top scrim must be VISIBLE", View.VISIBLE, scrim.getVisibility());
        Drawable bg = scrim.getBackground();
        assertNotNull("top scrim must have a background drawable", bg);
        Bitmap bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        bg.setBounds(0, 0, 200, 200);
        bg.draw(canvas);

        int p0 = bitmap.getPixel(100, 0);
        int p23 = bitmap.getPixel(100, 46);
        int p45 = bitmap.getPixel(100, 90);
        int p58 = bitmap.getPixel(100, 116);
        int p85 = bitmap.getPixel(100, 170);

        int a0 = Color.alpha(p0);
        int a23 = Color.alpha(p23);
        int a45 = Color.alpha(p45);
        int a58 = Color.alpha(p58);
        int a85 = Color.alpha(p85);

        assertEquals("scrim at 0% must be black", 0, Color.red(p0));
        assertEquals("scrim at 0% must be black", 0, Color.green(p0));
        assertEquals("scrim at 0% must be black", 0, Color.blue(p0));
        assertEquals("scrim at 23% must be black", 0, Color.red(p23));
        assertEquals("scrim at 23% must be black", 0, Color.green(p23));
        assertEquals("scrim at 23% must be black", 0, Color.blue(p23));
        assertEquals("scrim at 45% must be black", 0, Color.red(p45));
        assertEquals("scrim at 45% must be black", 0, Color.green(p45));
        assertEquals("scrim at 45% must be black", 0, Color.blue(p45));

        assertTrue("scrim alpha at 0% should be ~153 (0.60), was " + a0, Math.abs(a0 - 153) <= 4);
        assertTrue("scrim alpha at 23% should be ~107 (0.42), was " + a23, Math.abs(a23 - 107) <= 4);
        assertTrue("scrim alpha at 45% should be ~26 (0.10), was " + a45, Math.abs(a45 - 26) <= 4);
        assertEquals("scrim at 58% must be clear", 0, a58);
        assertEquals("scrim at 85% must be clear", 0, a85);
        assertTrue("scrim alpha must fade monotonically (" + a0 + "," + a23 + "," + a45 + "," + a58 + ")",
                a0 > a23 && a23 > a45 && a45 > a58);
    }

    private static void assertRoundedCoverClipping(View outerCard, View coverGroup, float expectedRadiusPx) {
        assertTrue("outer card must be MaterialCardView", outerCard instanceof MaterialCardView);
        MaterialCardView card = (MaterialCardView) outerCard;
        assertEquals("card corner radius must remain 18dp", expectedRadiusPx, card.getRadius(), 0.5f);
        assertFalse("card must not prevent corner overlap", card.getPreventCornerOverlap());
        assertTrue("cover must clip to rounded outline", coverGroup.getClipToOutline());
        Outline outline = new Outline();
        coverGroup.getOutlineProvider().getOutline(coverGroup, outline);
        assertEquals("cover outline radius must match 18dp card radius",
                expectedRadiusPx, outline.getRadius(), 0.5f);
    }

    private static boolean isOvalBackground(View view) {
        Drawable bg = view.getBackground();
        return bg instanceof GradientDrawable
                && ((GradientDrawable) bg).getShape() == GradientDrawable.OVAL;
    }
}
