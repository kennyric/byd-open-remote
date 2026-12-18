package com.bydwatch.companion;

import android.app.Application;

import androidx.annotation.VisibleForTesting;

import com.bydwatch.companion.ble.WatchBleLockTransport;
import com.bydwatch.companion.data.BleLockTransport;
import com.bydwatch.companion.data.BydGateway;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.CloudBydGateway;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.data.SecureConfigStore;
import com.bydwatch.companion.ui.VehicleLocationHelper;
import com.bydwatch.companion.ui.VehicleWidgetProvider;
import com.bydwatch.companion.update.AppUpdateChecker;
import com.bydwatch.companion.wear.HuaweiWearP2pTransport;
import com.bydwatch.companion.wear.PeerTransport;
import com.bydwatch.companion.wear.WearEngineBridge;
import com.bydwatch.companion.wear.WearEngineConfig;

import com.google.android.material.color.DynamicColors;
import java.io.IOException;

/**
 * Android Application singleton providing access to repository, gateway, and secure config store.
 */
public class BydWatchApp extends Application {

    private static BydWatchApp instance;

    private static ConfigStore testConfigStore;
    private static BydGateway testGateway;
    private static BydRepository testRepository;
    private static WearEngineConfig testWearEngineConfig;
    private static PeerTransport testPeerTransport;
    private static WearEngineBridge testWearEngineBridge;
    private static AppUpdateChecker testAppUpdateChecker;

    private ConfigStore configStore;
    private BydGateway gateway;
    private BydRepository repository;
    private BleLockTransport bleLockTransport;
    private boolean bleSessionListenerRegistered;
    private boolean bleSessionLastConnected;
    private WearEngineConfig wearEngineConfig;
    private PeerTransport peerTransport;
    private WearEngineBridge wearEngineBridge;
    private AppUpdateChecker appUpdateChecker;

    public static BydWatchApp getInstance() {
        return instance;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        installCrashRecorder();
        if (BuildConfig.DEBUG
                && !"robolectric".equalsIgnoreCase(android.os.Build.FINGERPRINT)
                && !"robolectric".equalsIgnoreCase(android.os.Build.BRAND)) {
            com.bydwatch.companion.data.DebugLogStore.init(this);
        }
        DynamicColors.applyToActivitiesIfAvailable(this);
        // NOTE: Hardware keystore-backed SecureConfigStore and network gateway are
        // initialized lazily upon first getter access so JVM tests without hardware
        // KeyStore do not crash Application.onCreate().
    }

    /**
     * Keeps the last crash on disk so the app can show it after the fact. A crash that happens on
     * the map screen otherwise leaves the user with nothing to report.
     */
    private void installCrashRecorder() {
        // Robolectric reports its own exceptions; recording them would leak a fake crash into the
        // next test's app data folder.
        if ("robolectric".equalsIgnoreCase(android.os.Build.FINGERPRINT)
                || "robolectric".equalsIgnoreCase(android.os.Build.BRAND)) {
            return;
        }
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                java.io.StringWriter stack = new java.io.StringWriter();
                throwable.printStackTrace(new java.io.PrintWriter(stack));
                String report = stack.toString();
                try (java.io.FileWriter writer = new java.io.FileWriter(
                        new java.io.File(getFilesDir(), "last-crash.txt"))) {
                    writer.write(report);
                }
                if (BuildConfig.DEBUG) {
                    // Best effort: the clipboard usually survives the process death, and if it does
                    // not, the next launch copies the same report.
                    android.content.ClipboardManager clipboard =
                            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText(
                                "BYD Open Remote crash", report));
                    }
                }
            } catch (Throwable ignored) {
                // Never let the recorder replace the real crash.
            }
            if (previous != null) previous.uncaughtException(thread, throwable);
        });
    }

    public synchronized ConfigStore getConfigStore() {
        if (testConfigStore != null) {
            return testConfigStore;
        }
        if (configStore == null) {
            configStore = new SecureConfigStore(this);
            com.bydwatch.companion.lab.OverdriveMenuMigration.migrate(this, configStore);
        }
        return configStore;
    }

    public synchronized BydGateway getGateway() {
        if (testGateway != null) {
            return testGateway;
        }
        if (gateway == null) {
            try {
                gateway = new CloudBydGateway(this, getConfigStore());
            } catch (IOException e) {
                throw new IllegalStateException("Failed to initialize CloudBydGateway", e);
            }
        }
        return gateway;
    }

    public synchronized BydRepository getRepository() {
        if (testRepository != null) {
            return testRepository;
        }
        if (repository == null) {
            bleLockTransport = BuildConfig.DEMO_BUILD
                    ? null : new WatchBleLockTransport(this, getConfigStore());
            repository = new BydRepository(getGateway(), getConfigStore(), bleLockTransport);
            registerBleSessionListener();
        }
        return repository;
    }

    private void registerBleSessionListener() {
        if (bleSessionListenerRegistered || bleLockTransport == null) return;
        bleSessionListenerRegistered = true;
        bleSessionLastConnected = bleLockTransport.getSessionState()
                == BleLockTransport.SessionState.CONNECTED;
        bleLockTransport.addSessionStateListener(state -> {
            boolean connected = state == BleLockTransport.SessionState.CONNECTED;
            boolean flipped;
            synchronized (BydWatchApp.this) {
                flipped = connected != bleSessionLastConnected;
                bleSessionLastConnected = connected;
            }
            if (flipped) {
                VehicleWidgetProvider.refreshWidgets(this);
            }
        });
    }

    /** Drop the app-scoped BLE key session when the user unpaired the Bluetooth key. */
    public synchronized void disconnectBleKey() {
        BleLockTransport transport = bleLockTransport;
        if (transport == null) return;
        try {
            transport.disconnect();
        } catch (RuntimeException ignored) {
            // Best effort.
        }
    }

    public synchronized WearEngineConfig getWearEngineConfig() {
        if (testWearEngineConfig != null) {
            return testWearEngineConfig;
        }
        if (wearEngineConfig == null) {
            wearEngineConfig = WearEngineConfig.forTarget(getConfigStore().getWatchTarget());
        }
        return wearEngineConfig;
    }

    public synchronized void refreshWatchTarget() {
        if (testWearEngineConfig != null) {
            return;
        }
        wearEngineConfig = WearEngineConfig.forTarget(getConfigStore().getWatchTarget());
        if (peerTransport != null) {
            try {
                peerTransport.stopListening();
            } catch (Exception ignored) {}
            peerTransport = null;
        }
        if (wearEngineBridge != null) {
            try {
                wearEngineBridge.stop();
            } catch (Exception ignored) {}
            wearEngineBridge = null;
        }
    }

    public synchronized PeerTransport getPeerTransport() {
        if (testPeerTransport != null) {
            return testPeerTransport;
        }
        if (peerTransport == null) {
            peerTransport = new HuaweiWearP2pTransport(this, getWearEngineConfig());
        }
        return peerTransport;
    }

    public synchronized WearEngineBridge getWearEngineBridge() {
        if (testWearEngineBridge != null) {
            return testWearEngineBridge;
        }
        if (wearEngineBridge == null) {
            wearEngineBridge = new WearEngineBridge(getRepository(), getPeerTransport());
        }
        return wearEngineBridge;
    }

    public synchronized AppUpdateChecker getAppUpdateChecker() {
        if (testAppUpdateChecker != null) {
            return testAppUpdateChecker;
        }
        if (appUpdateChecker == null) {
            appUpdateChecker = new AppUpdateChecker();
        }
        return appUpdateChecker;
    }

    public static synchronized boolean hasTestAppUpdateChecker() {
        return testAppUpdateChecker != null;
    }

    @VisibleForTesting
    public static synchronized void setTestAppUpdateChecker(AppUpdateChecker checker) {
        if (!BuildConfig.DEBUG) return;
        testAppUpdateChecker = checker;
    }

    @VisibleForTesting
    public static synchronized void setTestDependencies(ConfigStore configStore, BydRepository repository) {
        setTestDependencies(configStore, repository != null ? repository.getGateway() : null, repository);
    }

    @VisibleForTesting
    public static synchronized void setTestDependencies(ConfigStore configStore, BydGateway gateway, BydRepository repository) {
        if (!BuildConfig.DEBUG) return;
        testConfigStore = configStore;
        testGateway = gateway;
        testRepository = repository;
    }

    @VisibleForTesting
    public static synchronized void setTestWearDependencies(WearEngineConfig config, PeerTransport transport, WearEngineBridge bridge) {
        if (!BuildConfig.DEBUG) return;
        testWearEngineConfig = config;
        testPeerTransport = transport;
        testWearEngineBridge = bridge;
    }

    @VisibleForTesting
    public static synchronized void resetForTesting() {
        if (!BuildConfig.DEBUG) return;
        testConfigStore = null;
        testGateway = null;
        testRepository = null;
        testWearEngineConfig = null;
        testPeerTransport = null;
        testWearEngineBridge = null;
        testAppUpdateChecker = null;
        VehicleLocationHelper.clearCacheForTesting();
    }
}
