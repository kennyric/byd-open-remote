package com.bydwatch.companion.car;

import androidx.annotation.NonNull;
import androidx.car.app.CarAppService;
import androidx.car.app.Session;
import androidx.car.app.SessionInfo;
import androidx.car.app.validation.HostValidator;

import com.bydwatch.companion.BydWatchApp;

/**
 * Android Auto entry point for the climate fan panel. Declared in the manifest as an exported
 * {@code androidx.car.app.CarAppService} in the IOT category.
 */
public final class ClimateCarAppService extends CarAppService {

    @NonNull
    @Override
    public HostValidator createHostValidator() {
        // Sideloaded app: the desktop head unit and aftermarket hosts are not on a fixed allowlist.
        return HostValidator.ALLOW_ALL_HOSTS_VALIDATOR;
    }

    @NonNull
    @Override
    public Session onCreateSession(@NonNull SessionInfo sessionInfo) {
        return new ClimateSession(((BydWatchApp) getApplication()).getRepository());
    }
}
