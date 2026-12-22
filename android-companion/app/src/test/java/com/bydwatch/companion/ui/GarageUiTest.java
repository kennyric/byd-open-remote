package com.bydwatch.companion.ui;

import android.app.Dialog;
import android.view.View;
import android.widget.TextView;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.BydRepositoryTest;
import com.bydwatch.companion.model.VehicleSummary;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * The garage UI: header switcher and the Account page's Garage card. Both read the vehicle list
 * that Fetch VIN stored, so the user can see how many cars the account actually returned.
 */
@RunWith(RobolectricTestRunner.class)
public class GarageUiTest {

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

    private void openGarageSheet() {
        activity.showGarageSheet();
        ShadowLooper.idleMainLooper();
    }

    @Test
    public void demoRandomizerVariesBatteryAndChargeState() throws Exception {
        java.lang.reflect.Method method = MainActivity.class.getDeclaredMethod(
                "randomizeDemoStatus", com.bydwatch.companion.model.VehicleStatus.class,
                String.class, String.class, java.util.Random.class);
        method.setAccessible(true);
        com.bydwatch.companion.model.VehicleStatus base =
                new com.bydwatch.companion.model.VehicleStatus.Builder(70, 240, true, true, 24, 20, 1L)
                        .vin(VIN_ATTO).modelName("BYD Atto 1")
                        .chargingState(com.bydwatch.companion.model.VehicleStatus.CHARGING_ACTIVE)
                        .chargePowerKw(7.2)
                        .build();
        java.util.Set<Integer> states = new java.util.HashSet<>();
        java.util.Set<Integer> socs = new java.util.HashSet<>();
        java.util.Random random = new java.util.Random(42);
        for (int i = 0; i < 60; i++) {
            com.bydwatch.companion.model.VehicleStatus s =
                    (com.bydwatch.companion.model.VehicleStatus) method.invoke(
                            null, base, VIN_ATTO, "BYD Atto 1", random);
            assertNotNull(s);
            states.add(s.chargingState);
            socs.add(s.soc);
            if (s.chargingState != com.bydwatch.companion.model.VehicleStatus.CHARGING_ACTIVE) {
                assertFalse("power must clear when not charging", s.hasChargePowerKw());
            }
        }
        assertTrue("expected all three charge states, got " + states, states.size() == 3);
        assertTrue("expected varied SOC, got " + socs, socs.size() > 10);
    }

    @Test
    public void carouselIsQuietAndFullWidthWithOneCar() {
        launch();
        android.widget.HorizontalScrollView scroller =
                activity.findViewById(R.id.scrollVehicle);
        assertNotNull(scroller);
        assertFalse("single car must not swipe", scroller.isEnabled());
        assertEquals(View.GONE, activity.findViewById(R.id.layoutVehicleDots).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.tvVehicleSwipeHint).getVisibility());
    }

    @Test
    public void carouselShowsPeekDotsAndHintWithTwoCars() {
        seedTwoCars();
        launch();
        android.widget.HorizontalScrollView scroller =
                activity.findViewById(R.id.scrollVehicle);
        assertTrue(scroller.isEnabled());
        android.widget.LinearLayout dots = activity.findViewById(R.id.layoutVehicleDots);
        assertEquals(View.VISIBLE, dots.getVisibility());
        assertEquals(2, dots.getChildCount());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.tvVehicleSwipeHint).getVisibility());
    }

    @Test
    public void garageCardHiddenUntilVehiclesAreFetched() {
        launch();
        activity.findViewById(R.id.btnHamburger).performClick();
        activity.showPage(R.id.nav_account);
        ShadowLooper.idleMainLooper();
        assertEquals(View.GONE, activity.findViewById(R.id.cardGarage).getVisibility());
    }

    @Test
    public void garageCardListsEveryFetchedVehicle() {
        seedTwoCars();
        launch();
        activity.findViewById(R.id.btnHamburger).performClick();
        activity.showPage(R.id.nav_account);
        ShadowLooper.idleMainLooper();

        View card = activity.findViewById(R.id.cardGarage);
        assertEquals(View.VISIBLE, card.getVisibility());

        TextView count = activity.findViewById(R.id.tvGarageCount);
        assertTrue("count should advertise both cars, was: " + count.getText(),
                count.getText().toString().contains("2"));

        android.widget.LinearLayout rows = activity.findViewById(R.id.layoutGarageRows);
        assertEquals(2, rows.getChildCount());

        List<String> names = new ArrayList<>();
        for (int i = 0; i < rows.getChildCount(); i++) {
            TextView name = rows.getChildAt(i).findViewById(R.id.tvGarageRowName);
            names.add(name.getText().toString());
        }
        assertTrue("expected Atto row, got " + names, names.get(0).toUpperCase().contains("ATTO"));
        assertTrue("expected Seal row, got " + names, names.get(1).toUpperCase().contains("SEAL"));
    }

    @Test
    public void garageRowsMarkTheActiveCarWithACheckedRadio() {
        seedTwoCars();
        launch();
        activity.showPage(R.id.nav_account);
        ShadowLooper.idleMainLooper();

        android.widget.LinearLayout rows = activity.findViewById(R.id.layoutGarageRows);
        android.widget.RadioButton first = rows.getChildAt(0).findViewById(R.id.rbGarageRow);
        android.widget.RadioButton second = rows.getChildAt(1).findViewById(R.id.rbGarageRow);
        assertNotNull(first);
        assertNotNull(second);
        assertTrue("active car's radio should be checked", first.isChecked());
        assertFalse("inactive car's radio should be unchecked", second.isChecked());
    }

    @Test
    public void renamingOneGarageCarStoresItPerVinWithoutTouchingTheOther() {
        seedTwoCars();
        launch();
        activity.showPage(R.id.nav_account);
        ShadowLooper.idleMainLooper();

        android.widget.LinearLayout rows = activity.findViewById(R.id.layoutGarageRows);
        View renameSeal = rows.getChildAt(1).findViewById(R.id.btnGarageRowRename);
        assertNotNull(renameSeal);
        assertEquals(View.VISIBLE, renameSeal.getVisibility());
        renameSeal.performClick();
        ShadowLooper.idleMainLooper();

        Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        android.widget.EditText input = dialog.findViewById(R.id.etGarageRename);
        assertNotNull(input);
        input.setText("My Seal");
        dialog.findViewById(R.id.btnSaveVehicle).performClick();
        ShadowLooper.idleMainLooper();

        assertEquals("My Seal", configStore.getVehicleCustomName(VIN_SEAL));
        assertEquals("", configStore.getVehicleCustomName(VIN_ATTO));

        TextView header = activity.findViewById(R.id.tvHeaderTitle);
        assertFalse("renaming the inactive car must not change the app bar",
                header.getText().toString().contains("My Seal"));
    }

    @Test
    public void headerShowsTheActiveCarsOwnName() {
        configStore.setVehicleCustomName(VIN_SEAL, "My Seal");
        configStore.setVin(VIN_SEAL);
        seedTwoCars();
        launch();
        TextView drawerName = activity.findViewById(R.id.tvDrawerCarModel);
        assertNotNull(drawerName);
        assertEquals("My Seal", drawerName.getText().toString());
    }

    @Test
    public void pickingAnEmojiStoresItPerVin() {
        seedTwoCars();
        launch();
        activity.showPage(R.id.nav_account);
        ShadowLooper.idleMainLooper();

        android.widget.LinearLayout rows = activity.findViewById(R.id.layoutGarageRows);
        rows.getChildAt(0).findViewById(R.id.btnGarageRowRename).performClick();
        ShadowLooper.idleMainLooper();

        Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        android.widget.GridLayout grid = dialog.findViewById(R.id.gridEditEmoji);
        assertNotNull(grid);
        View sealEmoji = null;
        for (int i = 0; i < grid.getChildCount(); i++) {
            View child = grid.getChildAt(i);
            if (child instanceof TextView && "🚙".equals(((TextView) child).getText().toString())) {
                sealEmoji = child;
                break;
            }
        }
        assertNotNull(sealEmoji);
        sealEmoji.performClick();
        dialog.findViewById(R.id.btnSaveVehicle).performClick();
        ShadowLooper.idleMainLooper();

        assertEquals("🚙", configStore.getVehicleIconEmoji(VIN_ATTO));
        assertEquals("", configStore.getVehicleIconEmoji(VIN_SEAL));
    }

    @Test
    public void resetClearsTheCarsCustomName() {
        configStore.setVehicleCustomName(VIN_ATTO, "Old Name");
        seedTwoCars();
        launch();
        activity.showPage(R.id.nav_account);
        ShadowLooper.idleMainLooper();

        android.widget.LinearLayout rows = activity.findViewById(R.id.layoutGarageRows);
        rows.getChildAt(0).findViewById(R.id.btnGarageRowRename).performClick();
        ShadowLooper.idleMainLooper();

        Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        dialog.findViewById(R.id.btnResetVehicle).performClick();
        ShadowLooper.idleMainLooper();

        assertEquals("", configStore.getVehicleCustomName(VIN_ATTO));
    }

    @Test
    public void perCarPlateChoiceShowsPlateInGarageRowAndCarouselMeta() {
        seedTwoCarsWithPlates();
        launch();
        activity.showPage(R.id.nav_account);
        ShadowLooper.idleMainLooper();

        android.widget.LinearLayout rows = activity.findViewById(R.id.layoutGarageRows);
        rows.getChildAt(0).findViewById(R.id.btnGarageRowRename).performClick();
        ShadowLooper.idleMainLooper();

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
    public void resetClearsThePlateChoiceBackToMaskedVin() {
        seedTwoCarsWithPlates();
        configStore.setVehicleShowPlate(VIN_ATTO, true);
        launch();
        activity.showPage(R.id.nav_account);
        ShadowLooper.idleMainLooper();

        android.widget.LinearLayout rows = activity.findViewById(R.id.layoutGarageRows);
        rows.getChildAt(0).findViewById(R.id.btnGarageRowRename).performClick();
        ShadowLooper.idleMainLooper();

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
        View avatar = carousel.findViewById(R.id.flCarouselAvatar);
        assertNotNull(avatar);
        assertEquals("circular avatar must be visible when collapsed", View.VISIBLE, avatar.getVisibility());

        android.widget.ImageButton expand =
                activity.findViewById(R.id.btnCarouselExpand);
        assertNotNull(expand);
        expand.performClick();
        ShadowLooper.idleMainLooper();

        assertTrue("arrow must expand the card", carousel.isExpanded(VIN_ATTO));
        View cover = activity.findViewById(R.id.vCarouselCover);
        assertEquals(View.VISIBLE, cover.getVisibility());
        assertEquals("circular avatar must hide when expanded", View.GONE, avatar.getVisibility());

        expand.performClick();
        ShadowLooper.idleMainLooper();
        assertFalse("second tap must collapse the card", carousel.isExpanded(VIN_ATTO));
        assertEquals(View.GONE, cover.getVisibility());
        assertEquals("circular avatar must reappear when collapsed", View.VISIBLE, avatar.getVisibility());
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
        View avatar = carousel.findViewById(R.id.flCarouselAvatar);
        assertNotNull(avatar);
        assertEquals("circular avatar must stay hidden after rebuild", View.GONE, avatar.getVisibility());
    }

    @Test
    public void smallCarAvatarsAreClippedToCircles() {
        seedTwoCarsWithPlates();
        launch();
        View carouselAvatar = activity.findViewById(R.id.flCarouselAvatar);
        assertNotNull(carouselAvatar);
        assertTrue("carousel avatar must clip its photo to a circle", carouselAvatar.getClipToOutline());
        assertTrue("carousel avatar background must be an oval",
                isOvalBackground(carouselAvatar));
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

    private static boolean isOvalBackground(View view) {
        android.graphics.drawable.Drawable bg = view.getBackground();
        return bg instanceof android.graphics.drawable.GradientDrawable
                && ((android.graphics.drawable.GradientDrawable) bg).getShape()
                == android.graphics.drawable.GradientDrawable.OVAL;
    }

    @Test
    public void carouselIsVisibleOnTheControlsPage() {
        seedTwoCars();
        launch();
        assertEquals(View.VISIBLE, activity.findViewById(R.id.layoutVehicleCarousel).getVisibility());
        activity.showPage(R.id.nav_account);
        ShadowLooper.idleMainLooper();
        assertEquals(View.GONE, activity.findViewById(R.id.layoutVehicleCarousel).getVisibility());
    }

    @Test
    public void tappingHeaderOpensGarageSheetWithAllCars() {
        seedTwoCars();
        launch();
        openGarageSheet();

        Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        android.widget.LinearLayout rows = dialog.findViewById(R.id.layoutGarageSheetRows);
        assertNotNull(rows);
        assertEquals(2, rows.getChildCount());
    }

    @Test
    public void tappingSecondCarInSheetSwitchesActiveVehicle() {
        seedTwoCars();
        launch();
        openGarageSheet();

        Dialog dialog = ShadowDialog.getLatestDialog();
        android.widget.LinearLayout rows = dialog.findViewById(R.id.layoutGarageSheetRows);
        rows.getChildAt(1).performClick();
        ShadowLooper.idleMainLooper();
        try {
            repository.getExecutor().submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        ShadowLooper.idleMainLooper();

        assertEquals(VIN_SEAL, configStore.getVin());
    }
}
