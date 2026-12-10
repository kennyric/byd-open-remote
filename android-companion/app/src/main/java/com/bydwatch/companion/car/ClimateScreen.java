package com.bydwatch.companion.car;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.car.app.CarContext;
import androidx.car.app.Screen;
import androidx.car.app.model.Action;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.GridItem;
import androidx.car.app.model.GridTemplate;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.MessageTemplate;
import androidx.car.app.model.OnClickListener;
import androidx.car.app.model.Template;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.drawable.IconCompat;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.model.VehicleStatus;
import com.bydwatch.companion.protocol.WatchResponse;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.concurrent.Executor;

/**
 * Fan panel shown on Android Auto.
 *
 * <p>Four grid cells — fan minus, the level, fan plus, apply — with the temperature and A/C state
 * in the title. Apply shows the host's loading state on its own cell while a command is in flight;
 * failures use a {@link MessageTemplate} with the car's real error text.
 */
public final class ClimateScreen extends Screen {

    private final BydRepository repository;
    private final ConfigStore configStore;
    private final ClimateDraft draft;
    private final Executor mainExecutor;

    private boolean applying;
    @Nullable
    private String errorText;

    private final BydRepository.StatusListener statusListener;

    ClimateScreen(@NonNull CarContext carContext, @NonNull BydRepository repository) {
        super(carContext);
        this.repository = repository;
        this.configStore = repository.getConfigStore();
        this.mainExecutor = ContextCompat.getMainExecutor(carContext);

        VehicleStatus cached = repository.getCachedStatus();
        int initialLevel = cached != null && cached.fanLevel != null
                ? cached.fanLevel
                : configStore.getDefaultFanLevel();
        this.draft = new ClimateDraft(initialLevel);

        this.statusListener = status -> {
            if (status == null) return;
            if (!draft.isDirty() && status.fanLevel != null) {
                draft.sync(status.fanLevel);
            }
            mainExecutor.execute(this::invalidate);
        };
        repository.addStatusListener(statusListener);
        getLifecycle().addObserver(new DefaultLifecycleObserver() {
            @Override
            public void onDestroy(@NonNull LifecycleOwner owner) {
                repository.removeStatusListener(statusListener);
            }
        });
    }

    @NonNull
    @Override
    public Template onGetTemplate() {
        if (errorText != null) {
            return messageTemplate();
        }
        return buildTemplate(getCarContext(), repository.getCachedStatus(), configStore, draft,
                applying, this::onFanMinus, this::onFanPlus, this::onApply);
    }

    private void onFanMinus() {
        draft.minus();
        invalidate();
    }

    private void onFanPlus() {
        draft.plus();
        invalidate();
    }

    /** Starts (or updates) the climate at the drafted fan level. */
    private void onApply() {
        if (applying) return;
        ClimateCommand command = ClimateCommand.forApply(draft, repository.getCachedStatus(),
                configStore);
        try {
            dispatch(command.toJson(newCommandId()));
        } catch (JSONException e) {
            showFailure(null);
        }
    }

    private void dispatch(JSONObject payload) {
        applying = true;
        invalidate();
        // The same entry point the phone's AC popup uses.
        try {
            repository.handleWatchJson(payload.toString(),
                    responseJson -> mainExecutor.execute(() -> onCommandResponse(responseJson)));
        } catch (RuntimeException e) {
            applying = false;
            errorText = e.getMessage() != null && !e.getMessage().trim().isEmpty()
                    ? e.getMessage()
                    : getCarContext().getString(R.string.car_climate_error_fallback);
            invalidate();
        }
    }

    private void onCommandResponse(@Nullable String responseJson) {
        applying = false;
        WatchResponse response = parseResponse(responseJson);
        if (response != null && response.ok) {
            errorText = null;
            draft.applied();
        } else {
            errorText = realErrorText(response);
        }
        invalidate();
    }

    private void showFailure(@Nullable String message) {
        applying = false;
        errorText = message != null && !message.trim().isEmpty()
                ? message
                : getCarContext().getString(R.string.car_climate_error_fallback);
        invalidate();
    }

    /** The car's own failure text, then the repository detail, then a last-resort line. */
    private String realErrorText(@Nullable WatchResponse response) {
        if (response != null && !response.msg.trim().isEmpty()) return response.msg;
        String detail = repository.getLastErrorDetail();
        if (detail != null && !detail.trim().isEmpty()) return detail;
        return getCarContext().getString(R.string.car_climate_error_fallback);
    }

    @Nullable
    private static WatchResponse parseResponse(@Nullable String responseJson) {
        if (responseJson == null) return null;
        try {
            return WatchResponse.fromJson(new JSONObject(responseJson));
        } catch (JSONException e) {
            return null;
        }
    }

    private Template messageTemplate() {
        Context context = getCarContext();
        String message = errorText != null
                ? errorText
                : context.getString(R.string.car_climate_error_fallback);
        return new MessageTemplate.Builder(message)
                .setTitle(context.getString(R.string.car_climate_error_title))
                .addAction(new Action.Builder()
                        .setTitle(context.getString(R.string.car_climate_dismiss))
                        .setOnClickListener(() -> {
                            errorText = null;
                            invalidate();
                        })
                        .build())
                .build();
    }

    private static String newCommandId() {
        return "car_" + System.currentTimeMillis();
    }

    /**
     * The layout contract: four grid cells — fan minus, the level, fan plus, apply — with the
     * temperature and A/C state in the title. Kept static and context-only so a unit test can
     * inspect the real template without a host.
     */
    static GridTemplate buildTemplate(Context context, @Nullable VehicleStatus status,
                                      ConfigStore configStore, ClimateDraft draft,
                                      boolean applying, OnClickListener minusClick,
                                      OnClickListener plusClick, OnClickListener applyClick) {
        GridItem levelItem = new GridItem.Builder()
                .setTitle(String.valueOf(draft.fanLevel()))
                .setText(context.getString(R.string.car_climate_fan_label))
                .setImage(icon(context, R.drawable.ic_car_fan))
                .build();

        ItemList.Builder items = new ItemList.Builder()
                .addItem(titledItem(context, R.string.car_climate_fan_down,
                        R.drawable.ic_car_minus, minusClick))
                .addItem(levelItem)
                .addItem(titledItem(context, R.string.car_climate_fan_up,
                        R.drawable.ic_car_plus, plusClick));

        if (applying) {
            // A loading grid item must not carry an image or a click listener.
            items.addItem(new GridItem.Builder()
                    .setTitle(context.getString(R.string.car_climate_apply))
                    .setLoading(true)
                    .build());
        } else {
            items.addItem(titledItem(context, R.string.car_climate_apply,
                    R.drawable.ic_byd_temp_snow, applyClick));
        }

        return new GridTemplate.Builder()
                .setTitle(headerTitle(context, status, configStore))
                .setSingleList(items.build())
                .build();
    }

    /** Temperature (gear in manual climate, Celsius in auto) and A/C state. */
    private static String headerTitle(Context context, @Nullable VehicleStatus status,
                                      ConfigStore configStore) {
        boolean acOn = status != null && status.acOn;
        String temp = ClimateDisplay.temperature(context, status, configStore);
        String ac = context.getString(acOn
                ? R.string.car_climate_ac_on
                : R.string.car_climate_ac_off);
        return context.getString(R.string.car_climate_header, temp, ac);
    }

    private static GridItem titledItem(Context context, int titleRes, int iconRes,
                                       OnClickListener click) {
        return new GridItem.Builder()
                .setTitle(context.getString(titleRes))
                .setImage(icon(context, iconRes))
                .setOnClickListener(click)
                .build();
    }

    private static CarIcon icon(Context context, int drawableRes) {
        return new CarIcon.Builder(IconCompat.createWithResource(context, drawableRes)).build();
    }
}
