package com.bydwatch.companion.ble;

import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * End-to-end orchestrator for the watch-style BLE key flow.
 *
 * <p>Ported from PoorGrammerA/BydBleAutoLock (MIT) and adapted to the companion app's
 * encrypted {@link BleCredentialStore}. Pairing stops after credentials are stored;
 * BLE connect/auth is started explicitly by {@link #resumeWithCachedKey()}.
 */
public class WatchBleKeyFlowManager {
    private static final String TAG = "WatchBleKeyFlow";
    private static final long QR_POLL_INTERVAL_MS = 3000;
    private static final long QR_POLL_TIMEOUT_MS = 150000;
    private static final long COMMAND_RESPONSE_TIMEOUT_MS = 3000L;
    private static final int CONTROL_RESULT_SUCCESS = 0x01;

    public enum FlowState {
        IDLE,
        SYNCING_TIME,
        CREATING_QR,
        WAITING_QR_SCAN,
        GETTING_TOKEN,
        GETTING_BLE_KEY,
        CONNECTING_BLE,
        AUTHENTICATING,
        READY,
        SENDING_COMMAND,
        DONE,
        ERROR
    }

    public interface FlowListener {
        void onStateChanged(FlowState state, String message);
        void onQrCodeReady(String uuid);
        void onBleKeyReady(WatchBlueToothKeyStatInfo info);
        void onFlowComplete(String message);
        void onFlowError(FlowState failedState, String error);
    }

    /** Reports the vehicle control response separately from a local GATT write failure or timeout. */
    public interface CommandCallback {
        void onVehicleConfirmed(int resultCode, int doorStates);
        void onVehicleRejected(int resultCode, int doorStates);
        void onResponseTimeout();
        void onWriteFailed();
    }

    private final Context context;
    private final BydWatchKeyService watchService;
    private final BleCredentialStore storage;
    private final Handler mainHandler;
    private final FlowListener listener;

    private volatile FlowState currentState = FlowState.IDLE;
    private String qrUuid;
    private TokenInfoBean tokenInfo;
    private WatchBlueToothKeyStatInfo bleKeyInfo;
    private long qrPollStartTime;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private Runnable qrPollRunnable;

    private GattSessionManager gattSession;
    private BleVehicleAuthSession authSession;
    private WatchStyleBleFrameAssembler.BleFramePayloadListener commandResponseListener;
    private Runnable commandResponseTimeout;
    private long pendingCommandId;
    private long nextCommandId;

    public WatchBleKeyFlowManager(Context context, BydConfig config, FlowListener listener) {
        this.context = context.getApplicationContext();
        this.watchService = new BydWatchKeyService(this.context, config);
        this.storage = new BleCredentialStore(this.context);
        this.mainHandler = new Handler(Looper.getMainLooper());
        this.listener = listener;
    }

    /** Test seam for subclasses that override the flow entry points. */
    WatchBleKeyFlowManager() {
        this.context = null;
        this.watchService = null;
        this.storage = null;
        this.mainHandler = new Handler(Looper.getMainLooper());
        this.listener = new FlowListener() {
            @Override
            public void onStateChanged(FlowState state, String message) {
            }

            @Override
            public void onQrCodeReady(String uuid) {
            }

            @Override
            public void onBleKeyReady(WatchBlueToothKeyStatInfo info) {
            }

            @Override
            public void onFlowComplete(String message) {
            }

            @Override
            public void onFlowError(FlowState failedState, String error) {
            }
        };
    }

    public FlowState getCurrentState() {
        return currentState;
    }

    public String buildQrCodeContent(String uuid) {
        return watchService.buildQrCodeContent(uuid, watchService.getWatchImei());
    }

    public void cancel() {
        cancelled.set(true);
        if (qrPollRunnable != null) {
            mainHandler.removeCallbacks(qrPollRunnable);
        }
        if (authSession != null) {
            authSession.cancel();
        }
        clearPendingCommandResponse();
        if (gattSession != null) {
            gattSession.disconnect();
        }
        setState(FlowState.IDLE, "Cancelled");
    }

    // ── Public API ──────────────────────────────────────────────

    /** Start QR provisioning (server time -> create QR -> poll -> token -> vehicle -> bluetooth key). */
    public void startFlow() {
        cancelled.set(false);
        step1_syncTime();
    }

    private void step1_syncTime() {
        setState(FlowState.SYNCING_TIME, "Synchronizing server time...");
        watchService.getServerCurrentTime(new BydWatchKeyService.Callback<String>() {
            @Override
            public void onSuccess(String serverTime) {
                if (cancelled.get()) return;
                try {
                    long st = Long.parseLong(serverTime);
                    watchService.updateTimeDifference(st);
                } catch (NumberFormatException ignored) {
                    // Local clock remains usable when the server time payload is not numeric.
                }
                mainHandler.post(() -> step2_createQr());
            }

            @Override
            public void onError(String msg, Throwable t) {
                if (cancelled.get()) return;
                // Best effort: create QR still proceeds if the time endpoint rejects the request.
                mainHandler.post(() -> step2_createQr());
            }
        });
    }

    /** Resume BLE connect + authentication using the stored BLE key material (no network). */
    public void resumeWithCachedKey() {
        if (!storage.hasBleKey()) {
            listener.onFlowError(FlowState.IDLE, "No saved BLE key. Pair the Bluetooth key first.");
            return;
        }
        cancelled.set(false);

        bleKeyInfo = new WatchBlueToothKeyStatInfo();
        bleKeyInfo.setDk(storage.getBleDk());
        bleKeyInfo.setBlueToothPassword(storage.getBlePassword());
        String cachedMac = storage.getBleMacAddress();
        if (cachedMac == null || cachedMac.isEmpty()) cachedMac = storage.getDeviceMac();
        bleKeyInfo.setBluetoothMacAddress(cachedMac);
        if (storage.getBleKeyNo() >= 0) {
            bleKeyInfo.setEmpowerBluetoothKeyNo(storage.getBleKeyNo());
        }
        bleKeyInfo.setAuthBluetoothProtocol(storage.getBleAuthProtocol());

        if (storage.hasWatchToken()) {
            tokenInfo = storage.restoreToken();
        }

        step6_connectBle();
    }

    public void sendCommand(int functionId, CommandCallback commandCallback) {
        if (currentState != FlowState.READY) {
            String message = "BLE connection is not ready. Current state: " + currentState;
            listener.onFlowError(currentState, message);
            if (commandCallback != null) commandCallback.onWriteFailed();
            return;
        }

        byte[] frame = VehicleBleCommand.createFrame(functionId);
        if (frame == null) {
            setState(FlowState.ERROR, "Unknown function ID: " + functionId);
            listener.onFlowError(FlowState.SENDING_COMMAND, "Unknown function ID: " + functionId);
            if (commandCallback != null) commandCallback.onWriteFailed();
            return;
        }

        String functionName = getFunctionName(functionId);
        int expectedControlCode = BydBleCodec.getControlCode(functionId) & 0xFF;
        if (expectedControlCode == 0xFF) {
            setState(FlowState.ERROR, "Unknown control code for function ID: " + functionId);
            listener.onFlowError(FlowState.SENDING_COMMAND, "Unknown control code for function ID: " + functionId);
            if (commandCallback != null) commandCallback.onWriteFailed();
            return;
        }
        setState(FlowState.SENDING_COMMAND, "Sending command: " + functionName);

        clearPendingCommandResponse();
        long commandId = ++nextCommandId;
        pendingCommandId = commandId;
        commandResponseListener = payload -> mainHandler.post(() -> handleCommandResponse(
                commandId, payload, expectedControlCode, functionName, commandCallback));
        WatchStyleBleFrameAssembler.INSTANCE.addListener(commandResponseListener);

        WatchStyleDataSendRecv.INSTANCE.sendFrameData(frame, new WatchStyleDataSendRecv.OnWriteResultListener() {
            @Override
            public void onWriteSuccess() {
                mainHandler.post(() -> {
                    if (pendingCommandId != commandId) return;
                    commandResponseTimeout = () -> handleCommandResponseTimeout(
                            commandId, expectedControlCode, functionName, commandCallback);
                    mainHandler.postDelayed(commandResponseTimeout, COMMAND_RESPONSE_TIMEOUT_MS);
                });
            }

            @Override
            public void onWriteFailed() {
                mainHandler.post(() -> {
                    if (pendingCommandId != commandId) return;
                    clearPendingCommandResponse();
                    if (commandCallback != null) commandCallback.onWriteFailed();
                    setState(FlowState.ERROR, functionName + " command send failed");
                    listener.onFlowError(FlowState.SENDING_COMMAND, functionName + " send failed");
                });
            }
        });
    }

    private void handleCommandResponse(long commandId, byte[] payload, int expectedControlCode,
                                       String functionName, CommandCallback commandCallback) {
        if (pendingCommandId != commandId || currentState != FlowState.SENDING_COMMAND) return;

        int responseType = BydBleCodec.parseResponseType(payload);
        int commandType = BydBleCodec.parseResponseCommandType(payload);
        int controlCode = BydBleCodec.parseControlCode(payload);
        if (responseType != BydBleCodec.RESPONSE_CONTROL
                || commandType != BydBleCodec.CONTROL_COMMAND_TYPE
                || controlCode != expectedControlCode) {
            return;
        }

        int resultCode = BydBleCodec.parseControlResult(payload);
        int doorStates = BydBleCodec.parseDoorStates(payload);
        clearPendingCommandResponse();
        if (resultCode == CONTROL_RESULT_SUCCESS) {
            setState(FlowState.READY, functionName + " confirmed by vehicle");
            if (commandCallback != null) commandCallback.onVehicleConfirmed(resultCode, doorStates);
            listener.onFlowComplete(functionName + " was confirmed by the vehicle.");
        } else {
            setState(FlowState.READY, functionName + " rejected by vehicle (result 0x"
                    + hexByte(resultCode) + ")");
            if (commandCallback != null) commandCallback.onVehicleRejected(resultCode, doorStates);
        }
    }

    private void handleCommandResponseTimeout(long commandId, int expectedControlCode,
                                              String functionName, CommandCallback commandCallback) {
        if (pendingCommandId != commandId || currentState != FlowState.SENDING_COMMAND) return;
        clearPendingCommandResponse();
        setState(FlowState.READY, functionName + " response not received");
        if (commandCallback != null) commandCallback.onResponseTimeout();
    }

    private void clearPendingCommandResponse() {
        Runnable timeout = commandResponseTimeout;
        commandResponseTimeout = null;
        if (timeout != null) mainHandler.removeCallbacks(timeout);
        WatchStyleBleFrameAssembler.BleFramePayloadListener responseListener = commandResponseListener;
        commandResponseListener = null;
        if (responseListener != null) {
            WatchStyleBleFrameAssembler.INSTANCE.removeListener(responseListener);
        }
        pendingCommandId = 0L;
    }

    private static String hexByte(int value) {
        return String.format(java.util.Locale.ROOT, "%02X", value & 0xFF);
    }

    // ── Step 2: Create QR code ──────────────────────────────────

    private void step2_createQr() {
        setState(FlowState.CREATING_QR, "Creating QR code...");

        watchService.createQrCode(new BydWatchKeyService.Callback<QrCodeInfo>() {
            @Override
            public void onSuccess(QrCodeInfo info) {
                if (cancelled.get()) return;
                qrUuid = info != null ? info.getUuid() : null;
                if (qrUuid == null || qrUuid.isEmpty()) {
                    mainHandler.post(() -> {
                        setState(FlowState.ERROR, "QR UUID is empty.");
                        listener.onFlowError(FlowState.CREATING_QR, "QR UUID is empty.");
                    });
                    return;
                }
                mainHandler.post(() -> {
                    setState(FlowState.WAITING_QR_SCAN,
                            "Scan the QR code with the official BYD app");
                    listener.onQrCodeReady(qrUuid);
                    step3_pollQrStatus();
                });
            }

            @Override
            public void onError(String msg, Throwable t) {
                if (cancelled.get()) return;
                mainHandler.post(() -> {
                    setState(FlowState.ERROR, "QR creation failed: " + msg);
                    listener.onFlowError(FlowState.CREATING_QR, msg);
                });
            }
        });
    }

    // ── Step 3: Poll QR code scan status ────────────────────────

    private void step3_pollQrStatus() {
        qrPollStartTime = System.currentTimeMillis();
        scheduleQrPoll();
    }

    private void scheduleQrPoll() {
        qrPollRunnable = () -> {
            if (cancelled.get()) return;

            if (System.currentTimeMillis() - qrPollStartTime > QR_POLL_TIMEOUT_MS) {
                setState(FlowState.ERROR, "QR scan timed out (150 seconds)");
                listener.onFlowError(FlowState.WAITING_QR_SCAN, "QR code expired. Try again.");
                return;
            }

            watchService.getQrCodeStatus(qrUuid, new BydWatchKeyService.Callback<QrCodeState>() {
                @Override
                public void onSuccess(QrCodeState state) {
                    if (cancelled.get()) return;

                    String status = state != null ? state.getCodeStatus() : null;
                    if ("2".equals(status)) {
                        String appChannel = state.getAppChannel();
                        mainHandler.post(() -> step4_getToken(appChannel));
                    } else if ("4".equals(status) || "3".equals(status)) {
                        mainHandler.post(() -> {
                            setState(FlowState.ERROR, "QR code expired or was rejected.");
                            listener.onFlowError(FlowState.WAITING_QR_SCAN, "QR code expired.");
                        });
                    } else {
                        mainHandler.postDelayed(() -> scheduleQrPoll(), QR_POLL_INTERVAL_MS);
                    }
                }

                @Override
                public void onError(String msg, Throwable t) {
                    if (cancelled.get()) return;
                    mainHandler.postDelayed(() -> scheduleQrPoll(), QR_POLL_INTERVAL_MS);
                }
            });
        };
        mainHandler.post(qrPollRunnable);
    }

    // ── Step 4: Get auth token ──────────────────────────────────

    private void step4_getToken(String appChannel) {
        setState(FlowState.GETTING_TOKEN, "Getting authentication token...");

        watchService.getToken(qrUuid, appChannel, new BydWatchKeyService.Callback<TokenInfoBean>() {
            @Override
            public void onSuccess(TokenInfoBean token) {
                if (cancelled.get()) return;
                tokenInfo = token;

                if (tokenInfo == null || tokenInfo.getEncryToken() == null) {
                    mainHandler.post(() -> {
                        setState(FlowState.ERROR, "Token is empty.");
                        listener.onFlowError(FlowState.GETTING_TOKEN, "Token is empty.");
                    });
                    return;
                }

                storage.saveToken(tokenInfo);
                mainHandler.post(() -> step5a_getVehicleConfig());
            }

            @Override
            public void onError(String msg, Throwable t) {
                if (cancelled.get()) return;
                mainHandler.post(() -> {
                    setState(FlowState.ERROR, "Token request failed: " + msg);
                    listener.onFlowError(FlowState.GETTING_TOKEN, msg);
                });
            }
        });
    }

    // ── Step 5a: Get vehicle config ─────────────────────────────

    private void step5a_getVehicleConfig() {
        setState(FlowState.GETTING_BLE_KEY, "Getting vehicle information (gain/vehicle)...");

        watchService.getVehicleConfig(tokenInfo, new BydWatchKeyService.Callback<JSONObject>() {
            @Override
            public void onSuccess(JSONObject result) {
                if (cancelled.get()) return;
                storage.saveVehicle(result);
                mainHandler.post(() -> step5b_getBleKey());
            }

            @Override
            public void onError(String msg, Throwable t) {
                if (cancelled.get()) return;
                // Some vehicles only return supplemental key data from gain/bluetooth.
                mainHandler.post(() -> step5b_getBleKey());
            }
        });
    }

    // ── Step 5b: Get BLE key material ────────────────────────────

    private void step5b_getBleKey() {
        setState(FlowState.GETTING_BLE_KEY, "Getting BLE key information (gain/bluetooth)...");

        watchService.getWatchBlueInfo(tokenInfo, new BydWatchKeyService.Callback<WatchBlueToothKeyStatInfo>() {
            @Override
            public void onSuccess(WatchBlueToothKeyStatInfo info) {
                if (cancelled.get()) return;
                bleKeyInfo = info;

                if (bleKeyInfo == null) {
                    mainHandler.post(() -> {
                        setState(FlowState.ERROR, "BLE key information is empty.");
                        listener.onFlowError(FlowState.GETTING_BLE_KEY,
                                "BLE key information is empty.");
                    });
                    return;
                }

                storage.saveBluetoothKey(bleKeyInfo);
                if (!storage.hasBleKey()) {
                    mainHandler.post(() -> {
                        setState(FlowState.ERROR, "BLE key material has no dkey.");
                        listener.onFlowError(FlowState.GETTING_BLE_KEY,
                                "Gain Vehicle and Gain Bluetooth Key returned no dkey.");
                    });
                    return;
                }

                mainHandler.post(() -> {
                    listener.onBleKeyReady(bleKeyInfo);
                    setState(FlowState.DONE, "Bluetooth key stored.");
                    listener.onFlowComplete("Bluetooth key stored.");
                });
            }

            @Override
            public void onError(String msg, Throwable t) {
                if (cancelled.get()) return;
                mainHandler.post(() -> {
                    setState(FlowState.ERROR, "BLE key request failed: " + msg);
                    listener.onFlowError(FlowState.GETTING_BLE_KEY, msg);
                });
            }
        });
    }

    // ── Step 6: BLE connect + authenticate ──────────────────────

    private void step6_connectBle() {
        String mac = null;
        if (bleKeyInfo != null && bleKeyInfo.getBluetoothMacAddress() != null
                && !bleKeyInfo.getBluetoothMacAddress().isEmpty()) {
            mac = bleKeyInfo.getBluetoothMacAddress();
        }
        if (mac == null || mac.isEmpty()) mac = storage.getBleMacAddress();
        if (mac == null || mac.isEmpty()) mac = storage.getDeviceMac();

        if (mac == null || mac.isEmpty()) {
            setState(FlowState.ERROR, "No BLE MAC address. Pair the Bluetooth key again.");
            listener.onFlowError(FlowState.CONNECTING_BLE,
                    "No BLE MAC address. Pair the Bluetooth key again.");
            return;
        }

        setState(FlowState.CONNECTING_BLE, "Connecting BLE...");

        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            setState(FlowState.ERROR, "Bluetooth is disabled.");
            listener.onFlowError(FlowState.CONNECTING_BLE, "Turn on Bluetooth.");
            return;
        }

        gattSession = new GattSessionManager(
                context,
                mainHandler,
                line -> Log.d(TAG, "[GATT] " + line),
                status -> listener.onStateChanged(currentState, "BLE: " + status),
                bleManager -> {
                    WatchStyleDataSendRecv.INSTANCE.registerDataWriteChannel(
                            new BleGattDataWriteChannel(
                                    () -> gattSession != null ? gattSession.getBleManager() : null)
                    );
                    startAuthentication();
                },
                endMsg -> {
                    if (currentState != FlowState.IDLE && !cancelled.get()) {
                        setState(FlowState.ERROR, "BLE disconnected: " + endMsg);
                        listener.onFlowError(FlowState.CONNECTING_BLE,
                                "BLE disconnected: " + endMsg);
                    }
                },
                (name, addr) -> Log.d(TAG, "[GATT] device discovered"),
                bondStatus -> Log.d(TAG, "[GATT] bond: " + bondStatus),
                data -> WatchStyleBleFrameAssembler.INSTANCE.processReceiveFrames(data)
        );

        gattSession.connect(adapter, mac);
    }

    private void startAuthentication() {
        setState(FlowState.AUTHENTICATING, "Authenticating vehicle...");

        authSession = new BleVehicleAuthSession(
                mainHandler,
                line -> Log.d(TAG, "[AUTH] " + line),
                (phase, detail) -> {
                    if (phase == BleAuthPhase.AUTH_PASS) {
                        setState(FlowState.READY,
                                "Authentication complete. Ready to send commands.");
                        listener.onFlowComplete(
                                "BLE authentication succeeded. Vehicle control is available.");
                    } else if (phase == BleAuthPhase.FAILED) {
                        setState(FlowState.ERROR, "Authentication failed: " + detail);
                        listener.onFlowError(FlowState.AUTHENTICATING,
                                "Authentication failed: " + detail);
                    }
                }
        );

        authSession.start(bleKeyInfo);
    }

    // ── Helpers ─────────────────────────────────────────────────

    private void setState(FlowState state, String message) {
        this.currentState = state;
        Log.i(TAG, "State -> " + state);
        listener.onStateChanged(state, message);
    }

    private String getFunctionName(int functionId) {
        switch (functionId) {
            case VehicleBleCommand.UNLOCK_ALL_DOORS: return "Unlock all doors";
            case VehicleBleCommand.LOCK_DOORS: return "Lock doors";
            case VehicleBleCommand.START_CLIMATE: return "Turn on air conditioning";
            case VehicleBleCommand.STOP_CLIMATE: return "Turn off air conditioning";
            case VehicleBleCommand.FIND_VEHICLE: return "Find vehicle";
            case VehicleBleCommand.FLASH_LIGHTS: return "Flash lights";
            case VehicleBleCommand.UNLOCK_TRUNK: return "Open rear door";
            case VehicleBleCommand.OPEN_POWER_TRUNK: return "Open power trunk";
            case VehicleBleCommand.CLOSE_POWER_TRUNK: return "Close power trunk";
            case VehicleBleCommand.ONE_KEY_SHUTDOWN: return "One-key shutdown";
            default: return "Command " + functionId;
        }
    }
}
