package com.bydwatch.companion.data;

import android.content.Context;
import android.content.pm.InstallSourceInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.annotation.Nullable;

/**
 * Whether Android Auto can believe this install came from Play. Only packages installed by
 * {@code com.android.vending} are attributed; a missing installer is unknown, never a failure.
 */
public final class InstallAttribution {

    public static final String PLAY_STORE_PACKAGE = "com.android.vending";

    public enum State {
        ATTRIBUTED, NOT_ATTRIBUTED, UNKNOWN
    }

    private InstallAttribution() {
    }

    public static State fromInstallerPackage(@Nullable String installerPackage) {
        if (installerPackage == null) return State.UNKNOWN;
        return PLAY_STORE_PACKAGE.equals(installerPackage)
                ? State.ATTRIBUTED
                : State.NOT_ATTRIBUTED;
    }

    /** Reads the installer package with the API-level-correct PackageManager call. */
    public static State read(Context context) {
        if (context == null) return State.UNKNOWN;
        return fromInstallerPackage(installerPackage(context));
    }

    @Nullable
    private static String installerPackage(Context context) {
        PackageManager manager = context.getPackageManager();
        String packageName = context.getPackageName();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                InstallSourceInfo info = manager.getInstallSourceInfo(packageName);
                return info != null ? info.getInstallingPackageName() : null;
            }
            return manager.getInstallerPackageName(packageName);
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            // No answer is "unknown", never a failure path.
            return null;
        }
    }
}
