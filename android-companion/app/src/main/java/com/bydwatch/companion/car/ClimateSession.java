package com.bydwatch.companion.car;

import android.content.Intent;

import androidx.annotation.NonNull;
import androidx.car.app.Screen;
import androidx.car.app.Session;

import com.bydwatch.companion.data.BydRepository;

/** One car session; the screen owns the draft and the repository call. */
public final class ClimateSession extends Session {

    private final BydRepository repository;

    ClimateSession(@NonNull BydRepository repository) {
        this.repository = repository;
    }

    @NonNull
    @Override
    public Screen onCreateScreen(@NonNull Intent intent) {
        return new ClimateScreen(getCarContext(), repository);
    }
}
