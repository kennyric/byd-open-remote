package com.bydwatch.companion.ui;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;

import com.bydwatch.companion.R;
import com.bydwatch.companion.data.InstallAttribution;

/**
 * The Android Auto install attribution block, shared by the Preferences page and Advanced settings
 * so both render identically. It is informational only: never dismissible.
 */
public final class AndroidAutoAttributionView extends FrameLayout {

    static final String GUIDE_URL =
            "https://github.com/kennyric/byd-open-remote/blob/main/README.md#android-auto";

    private TextView stateView;
    private TextView shortView;
    private TextView linkView;

    public AndroidAutoAttributionView(Context context) {
        this(context, null);
    }

    public AndroidAutoAttributionView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        LayoutInflater.from(context).inflate(R.layout.view_android_auto_attribution, this, true);
        stateView = findViewById(R.id.tvAaAttributionState);
        shortView = findViewById(R.id.tvAaAttributionShort);
        linkView = findViewById(R.id.tvAaAttributionLink);
        if (linkView != null) {
            linkView.setOnClickListener(v -> openGuide());
        }
        bind();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        bind();
    }

    /** Reads the install source and shows the fix guidance only when it is not Play. */
    private void bind() {
        if (stateView == null) return;
        InstallAttribution.State state = InstallAttribution.read(getContext());
        if (state == InstallAttribution.State.ATTRIBUTED) {
            stateView.setText(R.string.advanced_aa_state_attributed);
        } else if (state == InstallAttribution.State.NOT_ATTRIBUTED) {
            stateView.setText(R.string.advanced_aa_state_not_attributed);
        } else {
            stateView.setText(R.string.advanced_aa_state_unknown);
        }
        boolean showFix = state != InstallAttribution.State.ATTRIBUTED;
        if (shortView != null) {
            shortView.setVisibility(showFix ? View.VISIBLE : View.GONE);
        }
        if (linkView != null) {
            linkView.setVisibility(showFix ? View.VISIBLE : View.GONE);
        }
    }

    /** ACTION_VIEW is guarded so a device with no browser cannot crash the screen. */
    private void openGuide() {
        try {
            getContext().startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(GUIDE_URL)));
        } catch (RuntimeException e) {
            Toast.makeText(getContext(), R.string.advanced_aa_link_failed, Toast.LENGTH_SHORT).show();
        }
    }
}
