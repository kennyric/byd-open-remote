package com.bydwatch.companion.lab;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;

import com.bydwatch.companion.ui.ChargingActivity;

/**
 * Legacy shortcut entry kept for intent compatibility.
 * Redirects straight to the unified {@link ChargingActivity} with OverDrive expanded.
 */
public class OverdriveControlActivity extends AppCompatActivity {

    public static final String EXTRA_VIN = "overdrive_vin";

    public static Intent intent(Context context) {
        return intent(context, null);
    }

    public static Intent intent(Context context, String vin) {
        Intent intent = new Intent(context, OverdriveControlActivity.class);
        if (vin != null && !vin.trim().isEmpty()) {
            intent.putExtra(EXTRA_VIN, OverdriveSession.normalizeVin(vin));
        }
        return intent;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String vin = getIntent() != null ? getIntent().getStringExtra(EXTRA_VIN) : null;
        startActivity(ChargingActivity.intentForOverdrive(this, vin));
        finish();
    }
}
