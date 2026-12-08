package com.bydwatch.companion.data;

import com.overdrive.app.byd.cloud.BydCloudClient;

import java.io.IOException;
import java.util.Locale;

/**
 * Typed smart-charging failure so the UI can show a specific message instead of one generic toast.
 */
public class ChargingException extends IOException {

    public enum Kind {
        UNSUPPORTED,
        UNREACHABLE,
        AUTH,
        UNKNOWN_VEHICLE,
        GENERIC
    }

    private final Kind kind;

    public ChargingException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public ChargingException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }

    public static ChargingException from(Throwable failure) {
        Kind kind = classify(failure);
        String message = failure != null ? failure.getMessage() : null;
        return new ChargingException(kind, message, failure);
    }

    /** Maps the cloud's typed exceptions and the remaining failures to the four UI states. */
    public static Kind classify(Throwable failure) {
        if (failure instanceof BydCloudClient.SmartChargeNotSupportedException) {
            return Kind.UNSUPPORTED;
        }
        if (failure instanceof BydCloudClient.SmartChargeVehicleUnreachableException) {
            return Kind.UNREACHABLE;
        }
        String message = failure != null && failure.getMessage() != null
                ? failure.getMessage().toLowerCase(Locale.US) : "";
        if (message.contains("auth") || message.contains("login")
                || message.contains("session") || message.contains("token")
                || message.contains("unauthor") || message.contains("401")) {
            return Kind.AUTH;
        }
        return Kind.GENERIC;
    }
}
