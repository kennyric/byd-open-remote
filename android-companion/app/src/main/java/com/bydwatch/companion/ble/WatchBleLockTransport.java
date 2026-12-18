package com.bydwatch.companion.ble;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.VisibleForTesting;
import androidx.core.content.ContextCompat;

import com.bydwatch.companion.data.BleLockTransport;
import com.bydwatch.companion.data.ConfigStore;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * App-scoped BLE lock/unlock session backed by the watch-style key flow.
 *
 * <p>Authentication is warmed proactively in the background and the connection is kept alive
 * after it succeeds, so an authenticated lock/unlock goes straight to the vehicle. Commands are
 * never blocked waiting for discovery, connect, or authentication: until the session is ready the
 * repository uses the cloud and asks this transport to authenticate after the send.
 */
public final class WatchBleLockTransport implements BleLockTransport {
    /** Hard deadline for one connect + authenticate attempt. */
    static final long AUTH_TIMEOUT_MS = 3000L;
    /** Cap for waiting on the vehicle's confirmation of an authenticated command. */
    static final long COMMAND_TIMEOUT_MS = 3000L;

    @FunctionalInterface
    interface FlowManagerFactory {
        WatchBleKeyFlowManager create(Context context, BydConfig config,
                                      WatchBleKeyFlowManager.FlowListener listener);
    }

    private final Context context;
    private final ConfigStore configStore;
    private final Handler mainHandler;
    private final Object stateLock = new Object();
    private final AtomicBoolean authenticationQueued = new AtomicBoolean(false);
    private final CopyOnWriteArrayList<SessionStateListener> sessionStateListeners =
            new CopyOnWriteArrayList<>();
    private BleCredentialStore credentialStore;
    private FlowManagerFactory flowManagerFactory = WatchBleKeyFlowManager::new;

    private WatchBleKeyFlowManager activeManager;
    private Runnable authTimeoutRunnable;
    private int generationCounter;
    private int attemptIdCounter;
    private int currentAttemptId;
    private boolean authenticated;
    private boolean authenticating;

    public WatchBleLockTransport(Context context, ConfigStore configStore) {
        this.context = context.getApplicationContext();
        this.configStore = configStore;
        this.mainHandler = new Handler(Looper.getMainLooper());
    }

    @Override
    public boolean isPaired() {
        try {
            return credentialStore().isPaired();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    @Override
    public String getPairedVin() {
        try {
            return credentialStore().getWatchVin();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    @Override
    public boolean canUseBluetooth() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            boolean scan = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN)
                    == PackageManager.PERMISSION_GRANTED;
            boolean connect = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
                    == PackageManager.PERMISSION_GRANTED;
            if (!scan || !connect) return false;
        }
        try {
            BluetoothManager manager = (BluetoothManager) context.getSystemService(
                    Context.BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = manager != null ? manager.getAdapter() : null;
            return adapter != null && adapter.isEnabled();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    @Override
    public boolean isAuthenticated() {
        if (!isPaired() || !canUseBluetooth()) {
            dropSessionIfActive();
            return false;
        }
        synchronized (stateLock) {
            return authenticated && activeManager != null;
        }
    }

    @Override
    public SessionState getSessionState() {
        if (!isPaired()) return SessionState.NOT_PAIRED;
        if (!canUseBluetooth()) return SessionState.NOT_CONNECTED;
        synchronized (stateLock) {
            if (authenticated && activeManager != null) return SessionState.CONNECTED;
            if (authenticating) return SessionState.AUTHENTICATING;
            return SessionState.NOT_CONNECTED;
        }
    }

    @Override
    public void addSessionStateListener(SessionStateListener listener) {
        if (listener != null) sessionStateListeners.addIfAbsent(listener);
    }

    @Override
    public void removeSessionStateListener(SessionStateListener listener) {
        if (listener != null) sessionStateListeners.remove(listener);
    }

    @Override
    public int getAuthenticationAttemptId() {
        synchronized (stateLock) {
            return currentAttemptId;
        }
    }

    @VisibleForTesting
    void setFlowManagerFactoryForTesting(FlowManagerFactory factory) {
        this.flowManagerFactory = factory != null ? factory : WatchBleKeyFlowManager::new;
    }

    @Override
    public void requestAuthentication() {
        if (!isPaired() || !canUseBluetooth() || configStore == null) {
            if (!dropSessionIfActive()) notifySessionStateChanged();
            return;
        }
        boolean started = false;
        synchronized (stateLock) {
            if (authenticated || authenticating || activeManager != null) return;
            authenticating = true;
            currentAttemptId = ++attemptIdCounter;
            started = true;
        }
        if (started) notifySessionStateChanged();
        if (!authenticationQueued.compareAndSet(false, true)) return;
        mainHandler.post(() -> {
            authenticationQueued.set(false);
            startAuthentication();
        });
    }

    @Override
    public boolean execute(boolean targetLocked) {
        if (!isPaired() || !canUseBluetooth() || configStore == null) return false;

        final int generation;
        final WatchBleKeyFlowManager manager;
        synchronized (stateLock) {
            if (!authenticated || activeManager == null || authenticating) return false;
            generation = generationCounter;
            manager = activeManager;
        }

        final int functionId = targetLocked
                ? VehicleBleCommand.LOCK_DOORS : VehicleBleCommand.UNLOCK_ALL_DOORS;
        final CountDownLatch commandLatch = new CountDownLatch(1);
        final AtomicBoolean confirmed = new AtomicBoolean(false);
        boolean success = false;
        try {
            manager.sendCommand(functionId, new WatchBleKeyFlowManager.CommandCallback() {
                @Override
                public void onVehicleConfirmed(int resultCode, int doorStates) {
                    confirmed.set(true);
                    commandLatch.countDown();
                }

                @Override
                public void onVehicleRejected(int resultCode, int doorStates) {
                    commandLatch.countDown();
                }

                @Override
                public void onResponseTimeout() {
                    commandLatch.countDown();
                }

                @Override
                public void onWriteFailed() {
                    commandLatch.countDown();
                }
            });

            if (commandLatch.await(COMMAND_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                success = confirmed.get();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            success = false;
        } catch (RuntimeException failure) {
            success = false;
        }
        if (!success) {
            failSession(generation, manager);
        }
        return success;
    }

    @Override
    public void disconnect() {
        WatchBleKeyFlowManager toCancel;
        synchronized (stateLock) {
            clearAuthTimeoutLocked();
            authenticated = false;
            authenticating = false;
            currentAttemptId = 0;
            toCancel = activeManager;
            activeManager = null;
            generationCounter++;
        }
        if (toCancel != null) cancelOnMain(toCancel);
        notifySessionStateChanged();
    }

    private void startAuthentication() {
        WatchBleKeyFlowManager manager = null;
        int generation = 0;
        boolean stateChanged = false;
        synchronized (stateLock) {
            if (!authenticating || authenticated || activeManager != null) return;
            if (!isPaired() || !canUseBluetooth() || configStore == null) {
                authenticating = false;
                currentAttemptId = 0;
                stateChanged = true;
            } else {
                generation = ++generationCounter;
                try {
                    manager = flowManagerFactory.create(context,
                            BleRegionConfig.fromConfigStore(configStore),
                            createListener(generation));
                    activeManager = manager;
                    scheduleAuthTimeoutLocked(generation, manager);
                } catch (RuntimeException unavailable) {
                    authenticating = false;
                    currentAttemptId = 0;
                    manager = null;
                    stateChanged = true;
                }
            }
        }
        if (stateChanged) {
            notifySessionStateChanged();
            return;
        }
        if (manager == null) return;
        try {
            manager.resumeWithCachedKey();
        } catch (RuntimeException failure) {
            failSession(generation, manager);
        }
    }

    private void scheduleAuthTimeoutLocked(final int generation,
                                           final WatchBleKeyFlowManager manager) {
        Runnable timeout = () -> {
            synchronized (stateLock) {
                if (generation != generationCounter || !authenticating
                        || activeManager != manager) {
                    return;
                }
            }
            failSession(generation, manager);
        };
        authTimeoutRunnable = timeout;
        mainHandler.postDelayed(timeout, AUTH_TIMEOUT_MS);
    }

    private void clearAuthTimeoutLocked() {
        Runnable timeout = authTimeoutRunnable;
        authTimeoutRunnable = null;
        if (timeout != null) mainHandler.removeCallbacks(timeout);
    }

    private WatchBleKeyFlowManager.FlowListener createListener(final int generation) {
        return new WatchBleKeyFlowManager.FlowListener() {
            @Override
            public void onStateChanged(WatchBleKeyFlowManager.FlowState state, String message) {
                // State transitions are handled by onFlowComplete/onFlowError below.
            }

            @Override
            public void onQrCodeReady(String uuid) {
            }

            @Override
            public void onBleKeyReady(WatchBlueToothKeyStatInfo info) {
            }

            @Override
            public void onFlowComplete(String message) {
                // Fired once for authentication success and again for a confirmed command.
                boolean changed = false;
                synchronized (stateLock) {
                    if (generation != generationCounter) return;
                    if (!authenticating || activeManager == null) return;
                    clearAuthTimeoutLocked();
                    authenticating = false;
                    authenticated = true;
                    changed = true;
                }
                if (changed) notifySessionStateChanged();
            }

            @Override
            public void onFlowError(WatchBleKeyFlowManager.FlowState failedState, String error) {
                failSession(generation, null);
            }
        };
    }

    /** Invalidate the session once and disconnect its manager; safe to call from any thread. */
    private void failSession(int generation, WatchBleKeyFlowManager expected) {
        WatchBleKeyFlowManager toCancel = null;
        boolean changed = false;
        synchronized (stateLock) {
            if (generation != generationCounter) return;
            if (expected != null && activeManager != null && activeManager != expected) {
                return;
            }
            clearAuthTimeoutLocked();
            authenticated = false;
            authenticating = false;
            toCancel = activeManager;
            activeManager = null;
            generationCounter++;
            changed = true;
        }
        if (toCancel != null) cancelOnMain(toCancel);
        if (changed) notifySessionStateChanged();
    }

    private boolean dropSessionIfActive() {
        boolean active;
        synchronized (stateLock) {
            active = authenticated || authenticating || activeManager != null;
        }
        if (active) disconnect();
        return active;
    }

    private void notifySessionStateChanged() {
        if (sessionStateListeners.isEmpty()) return;
        Runnable dispatch = () -> {
            final SessionState state = getSessionState();
            for (SessionStateListener listener : sessionStateListeners) {
                listener.onSessionStateChanged(state);
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dispatch.run();
        } else {
            mainHandler.post(dispatch);
        }
    }

    private void cancelOnMain(WatchBleKeyFlowManager manager) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            manager.cancel();
            return;
        }
        mainHandler.post(manager::cancel);
    }

    private BleCredentialStore credentialStore() {
        if (credentialStore == null) {
            credentialStore = new BleCredentialStore(context);
        }
        return credentialStore;
    }
}
