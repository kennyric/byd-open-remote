package com.bydwatch.companion.ui;

import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.EditText;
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
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;

import java.util.ArrayList;
import java.util.List;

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
    public void expandedCoverEditChipOpensTheCarEditor() {
        seedOneCarWithPlate();
        launch();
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

    private static boolean isOvalBackground(View view) {
        Drawable bg = view.getBackground();
        return bg instanceof GradientDrawable
                && ((GradientDrawable) bg).getShape() == GradientDrawable.OVAL;
    }
}
