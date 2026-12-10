package com.bydwatch.companion.car;

import android.content.Context;

import androidx.car.app.model.GridItem;
import androidx.car.app.model.GridTemplate;
import androidx.car.app.model.Item;

import com.bydwatch.companion.data.BydRepositoryTest.InMemoryConfigStore;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.model.VehicleStatus;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The four-cell contract: fan minus, the level, fan plus, apply. These assertions check the real
 * template the screen hands to the host.
 */
@RunWith(RobolectricTestRunner.class)
public class ClimateScreenTest {

    private static final androidx.car.app.model.OnClickListener NOOP = () -> {
    };

    @Test
    public void theGridReadsMinusLevelPlusApplyInOrder() {
        GridTemplate template = build(carAcOn(), false);

        List<Item> items = template.getSingleList().getItems();

        assertEquals(4, items.size());
        assertEquals("Fan -", item(items, 0).getTitle().toString());
        assertEquals("5", item(items, 1).getTitle().toString());
        assertEquals("FAN", item(items, 1).getText().toString());
        assertEquals("Fan +", item(items, 2).getTitle().toString());
        assertEquals("Apply", item(items, 3).getTitle().toString());
    }

    @Test
    public void theLevelItemIsNotClickable() {
        GridTemplate template = build(carAcOn(), false);

        assertNull(item(template.getSingleList().getItems(), 1).getOnClickDelegate());
    }

    @Test
    public void theHeaderShowsTemperatureAndAcStateOnly() {
        GridTemplate template = build(carAcOn(), false);

        String title = template.getTitle().toString();

        assertTrue("temperature is missing from " + title, title.contains("22°C"));
        assertTrue("AC state is missing from " + title, title.contains("AC on"));
        assertFalse("the header must not repeat the fan level: " + title, title.contains("Fan"));
        assertNull("there is no action strip", template.getActionStrip());
        assertNull("there is no header action", template.getHeaderAction());

        String off = build(carAcOff(), false).getTitle().toString();
        assertTrue("AC off must read as off: " + off, off.contains("AC off"));

        String manual = build(carManualOn(), false).getTitle().toString();
        assertTrue("manual mode shows the gear the car uses: " + manual, manual.contains("Lvl 6"));
        assertFalse("manual mode must not show Celsius", manual.contains("22°C"));
    }

    @Test
    public void applyingMarksOnlyTheApplyItemAsLoading() {
        GridTemplate template = build(carAcOn(), true);

        List<Item> items = template.getSingleList().getItems();

        assertEquals(4, items.size());
        assertFalse(item(items, 0).isLoading());
        assertFalse(item(items, 1).isLoading());
        assertFalse(item(items, 2).isLoading());
        assertTrue(item(items, 3).isLoading());
    }

    private static GridTemplate build(VehicleStatus status, boolean applying) {
        return ClimateScreen.buildTemplate(context(), status, new InMemoryConfigStore(),
                new ClimateDraft(5), applying, NOOP, NOOP, NOOP);
    }

    private static GridItem item(List<Item> items, int index) {
        return (GridItem) items.get(index);
    }

    private static Context context() {
        return RuntimeEnvironment.getApplication();
    }

    private static VehicleStatus carAcOn() {
        return new VehicleStatus.Builder(80, 400, true, true, 24, 22, 1_000L)
                .acPreset(6, 3, ConfigStore.WIND_MODE_FEET)
                .build();
    }

    private static VehicleStatus carAcOff() {
        return new VehicleStatus.Builder(80, 400, true, false, null, 0, 1_000L)
                .build();
    }

    private static VehicleStatus carManualOn() {
        return new VehicleStatus.Builder(80, 400, true, true, 24, 22, 1_000L)
                .manualAc(true)
                .acPreset(6, 3, ConfigStore.WIND_MODE_FEET)
                .build();
    }
}
