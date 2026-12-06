package com.bydwatch.companion.ui;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.bydwatch.companion.BuildConfig;
import com.bydwatch.companion.R;
import com.bydwatch.companion.backup.BackupCrypto;
import com.bydwatch.companion.backup.BackupManager;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.AEADBadTagException;

/**
 * Dialog-only activity for the one-file encrypted backup.
 *
 * <p>Two entry points via {@link #EXTRA_ACTION}: export asks for a new passphrase, restore
 * decrypts a picked file and applies it after an explicit confirmation. All collection,
 * crypto and database work runs on {@link #io}; only dialog updates touch the main thread.
 */
public class BackupActivity extends AppCompatActivity {

    public static final String EXTRA_ACTION = "com.bydwatch.companion.extra.BACKUP_ACTION";
    public static final String ACTION_EXPORT = "export";
    public static final String ACTION_RESTORE = "restore";

    private static final int MIN_PASSPHRASE_LENGTH = 8;
    /** Let the user read the restored counts before the process relaunches. */
    private static final long RESTART_DELAY_MS = 1500L;

    private final ExecutorService io = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "byd-backup");
        thread.setDaemon(true);
        return thread;
    });
    private final Handler restartHandler = new Handler(Looper.getMainLooper());

    private ActivityResultLauncher<Intent> createDocumentLauncher;
    private ActivityResultLauncher<Intent> openDocumentLauncher;

    private char[] pendingPassphrase;
    private String pendingBackupText;
    private JSONObject pendingPayload;

    private AlertDialog progressDialog;
    private ProgressBar progressBar;
    private TextView progressText;
    private boolean destroying;
    private boolean restarting;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        if (BuildConfig.DEMO_BUILD) {
            super.onCreate(savedInstanceState);
            finish();
            return;
        }
        super.onCreate(savedInstanceState);

        createDocumentLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), this::onDocumentCreated);
        openDocumentLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), this::onDocumentPicked);

        String action = getIntent() != null ? getIntent().getStringExtra(EXTRA_ACTION) : null;
        if (ACTION_RESTORE.equals(action)) {
            startRestorePicker();
        } else if (ACTION_EXPORT.equals(action)) {
            showExportWarning();
        } else {
            finish();
        }
    }

    @Override
    protected void onDestroy() {
        destroying = true;
        dismissProgress();
        wipe(pendingPassphrase);
        pendingPassphrase = null;
        pendingBackupText = null;
        pendingPayload = null;
        io.shutdownNow();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- export

    private void showExportWarning() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.backup_warning_title)
                .setMessage(R.string.backup_warning_message)
                .setNegativeButton(R.string.backup_cancel, (dialog, which) -> finish())
                .setPositiveButton(R.string.backup_continue,
                        (dialog, which) -> promptExportPassphrases())
                .setOnCancelListener(dialog -> finish())
                .show();
    }

    private void promptExportPassphrases() {
        TextInputLayout firstField = passphraseField(R.string.backup_passphrase_hint);
        TextInputLayout secondField = passphraseField(R.string.backup_passphrase_confirm_hint);
        LinearLayout column = dialogColumn();
        column.addView(firstField, fieldParams());
        column.addView(secondField, fieldParams());

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.backup_passphrase_title)
                .setMessage(R.string.backup_passphrase_message)
                .setView(column)
                .setNegativeButton(R.string.backup_cancel, (d, which) -> finish())
                .setPositiveButton(R.string.backup_continue, null)
                .create();
        dialog.setOnShowListener(ignored -> {
            Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            positive.setOnClickListener(view -> {
                EditText first = firstField.getEditText();
                EditText second = secondField.getEditText();
                String passphrase = first != null && first.getText() != null
                        ? first.getText().toString() : "";
                String repeated = second != null && second.getText() != null
                        ? second.getText().toString() : "";
                if (passphrase.length() < MIN_PASSPHRASE_LENGTH) {
                    firstField.setError(getString(R.string.backup_passphrase_short));
                    return;
                }
                if (!passphrase.equals(repeated)) {
                    secondField.setError(getString(R.string.backup_passphrase_mismatch));
                    return;
                }
                firstField.setError(null);
                secondField.setError(null);
                if (first != null) first.setText("");
                if (second != null) second.setText("");
                char[] secret = passphrase.toCharArray();
                dialog.dismiss();
                launchCreateDocument(secret);
            });
        });
        dialog.setOnCancelListener(d -> finish());
        dialog.show();
    }

    private void launchCreateDocument(char[] passphrase) {
        pendingPassphrase = passphrase;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE, BackupManager.suggestedFileName());
        createDocumentLauncher.launch(intent);
    }

    private void onDocumentCreated(ActivityResult result) {
        Uri uri = result.getData() != null ? result.getData().getData() : null;
        char[] passphrase = pendingPassphrase;
        pendingPassphrase = null;
        if (result.getResultCode() != RESULT_OK || uri == null || passphrase == null) {
            wipe(passphrase);
            finish();
            return;
        }
        runExport(uri, passphrase);
    }

    private void runExport(Uri uri, char[] passphrase) {
        showProgress(R.string.backup_progress_export_title);
        io.execute(() -> {
            try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                if (out == null) {
                    throw new IOException("No output stream for " + uri);
                }
                BackupManager.ExportSummary summary = BackupManager.export(
                        this, out, passphrase,
                        percent -> runOnUiThread(() -> updateProgress(percent)));
                runOnUiThread(() -> {
                    if (destroying) return;
                    dismissProgress();
                    showExportDone(summary);
                });
            } catch (Throwable failure) {
                runOnUiThread(() -> {
                    if (destroying) return;
                    dismissProgress();
                    showError(R.string.backup_export_failed_title, describe(failure));
                });
            } finally {
                wipe(passphrase);
            }
        });
    }

    private void showExportDone(BackupManager.ExportSummary summary) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.backup_export_done_title)
                .setMessage(getString(R.string.backup_export_done_message,
                        summary.settingsKeys, summary.pings, summary.photos))
                .setPositiveButton(android.R.string.ok, (dialog, which) -> finish())
                .setOnCancelListener(dialog -> finish())
                .show();
    }

    // --------------------------------------------------------------- restore

    private void startRestorePicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        openDocumentLauncher.launch(intent);
    }

    private void onDocumentPicked(ActivityResult result) {
        Uri uri = result.getData() != null ? result.getData().getData() : null;
        if (result.getResultCode() != RESULT_OK || uri == null) {
            finish();
            return;
        }
        pendingBackupText = null;
        showProgress(R.string.backup_progress_reading_title);
        io.execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    throw new IOException("No input stream for " + uri);
                }
                String text = BackupManager.readText(in);
                // Validate the cleartext header before asking for the passphrase.
                BackupCrypto.readHeader(text);
                runOnUiThread(() -> {
                    if (destroying) return;
                    dismissProgress();
                    pendingBackupText = text;
                    promptRestorePassphrase();
                });
            } catch (Throwable failure) {
                runOnUiThread(() -> {
                    if (destroying) return;
                    dismissProgress();
                    showError(R.string.backup_restore_failed_title, describe(failure));
                });
            }
        });
    }

    private void promptRestorePassphrase() {
        TextInputLayout field = passphraseField(R.string.backup_passphrase_hint);
        LinearLayout column = dialogColumn();
        column.addView(field, fieldParams());

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.backup_enter_passphrase_title)
                .setMessage(R.string.backup_enter_passphrase_message)
                .setView(column)
                .setNegativeButton(R.string.backup_cancel, (d, which) -> finish())
                .setPositiveButton(R.string.backup_restore_action, null)
                .create();
        dialog.setOnShowListener(ignored -> {
            Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            positive.setOnClickListener(view -> {
                EditText edit = field.getEditText();
                String passphrase = edit != null && edit.getText() != null
                        ? edit.getText().toString() : "";
                if (passphrase.length() < MIN_PASSPHRASE_LENGTH) {
                    field.setError(getString(R.string.backup_passphrase_short));
                    return;
                }
                field.setError(null);
                if (edit != null) edit.setText("");
                char[] secret = passphrase.toCharArray();
                String text = pendingBackupText;
                pendingBackupText = null;
                dialog.dismiss();
                if (text == null) {
                    wipe(secret);
                    finish();
                    return;
                }
                runRestoreDecrypt(text, secret);
            });
        });
        dialog.setOnCancelListener(d -> finish());
        dialog.show();
    }

    private void runRestoreDecrypt(String text, char[] passphrase) {
        showProgress(R.string.backup_progress_restore_title);
        io.execute(() -> {
            try {
                byte[] gzipped = BackupCrypto.open(text, passphrase);
                byte[] jsonBytes = BackupManager.gunzip(gzipped);
                JSONObject payload = new JSONObject(
                        new String(jsonBytes, StandardCharsets.UTF_8));
                runOnUiThread(() -> {
                    if (destroying) return;
                    dismissProgress();
                    pendingPayload = payload;
                    showRestoreConfirm(BackupManager.preview(payload));
                });
            } catch (Throwable failure) {
                runOnUiThread(() -> {
                    if (destroying) return;
                    dismissProgress();
                    showError(R.string.backup_restore_failed_title, describe(failure));
                });
            } finally {
                wipe(passphrase);
            }
        });
    }

    private void showRestoreConfirm(BackupManager.RestorePreview preview) {
        String when = preview.createdAt > 0L
                ? new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                        .format(new Date(preview.createdAt))
                : "?";
        String version = preview.appVersionName.isEmpty() ? "?" : preview.appVersionName;
        new AlertDialog.Builder(this)
                .setTitle(R.string.backup_restore_confirm_title)
                .setMessage(getString(R.string.backup_restore_confirm_message,
                        when, version, preview.settingsKeys, preview.vehicles,
                        preview.pings, preview.photos))
                .setNegativeButton(R.string.backup_cancel, (dialog, which) -> finish())
                .setPositiveButton(R.string.backup_restore_action,
                        (dialog, which) -> runRestoreApply())
                .setOnCancelListener(dialog -> finish())
                .show();
    }

    private void runRestoreApply() {
        JSONObject payload = pendingPayload;
        pendingPayload = null;
        if (payload == null) {
            finish();
            return;
        }
        showProgress(R.string.backup_progress_applying_title);
        io.execute(() -> {
            try {
                BackupManager.RestoreResult restored = BackupManager.apply(this, payload);
                runOnUiThread(() -> {
                    if (destroying) return;
                    dismissProgress();
                    VehicleWidgetProvider.refreshWidgets(this);
                    showRestoreDone(restored);
                });
            } catch (Throwable failure) {
                runOnUiThread(() -> {
                    if (destroying) return;
                    dismissProgress();
                    showError(R.string.backup_restore_failed_title, describe(failure));
                });
            } finally {
                // Best effort: drop credential-bearing keys from the in-memory payload.
                payload.remove("securePrefs");
                payload.remove("widgetPrefs");
            }
        });
    }

    private void showRestoreDone(BackupManager.RestoreResult result) {
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.backup_restore_done_title)
                .setMessage(getString(R.string.backup_restore_done_message,
                        result.settingsRestored, result.pingsInserted,
                        result.pingsSkipped, result.photosRestored))
                .setPositiveButton(android.R.string.ok, (d, which) -> restartApp())
                .create();
        // Dismissing the dialog early (back, tap outside) also restarts, so the user is never
        // left in a stale process after the counts were shown.
        dialog.setOnDismissListener(d -> restartApp());
        dialog.show();
        restartHandler.postDelayed(this::restartApp, RESTART_DELAY_MS);
    }

    /** Launch intent for whichever launcher this flavor declares, on a fresh task stack. */
    Intent buildRestartIntent() {
        Intent intent = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        }
        return intent;
    }

    /**
     * Relaunch from a brand-new process: cached singletons and the EncryptedSharedPreferences
     * backed ConfigStore must be rebuilt, so recreate() would not be enough. Guarded so the
     * dialog's OK, its dismiss listener and the delayed runnable relaunch at most once.
     */
    private void restartApp() {
        if (restarting) return;
        restarting = true;
        restartHandler.removeCallbacksAndMessages(null);
        Intent intent = buildRestartIntent();
        if (intent != null) {
            startActivity(intent);
        }
        finishAffinity();
        Runtime.getRuntime().exit(0);
    }

    // ----------------------------------------------------------------- utils

    private void showError(int titleRes, String message) {
        new AlertDialog.Builder(this)
                .setTitle(titleRes)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> finish())
                .setOnCancelListener(dialog -> finish())
                .show();
    }

    private String describe(Throwable failure) {
        if (failure instanceof AEADBadTagException) {
            return getString(R.string.backup_wrong_passphrase);
        }
        if (failure instanceof BackupCrypto.UnsupportedFormatException) {
            return ((BackupCrypto.UnsupportedFormatException) failure).newerVersion
                    ? getString(R.string.backup_future_format)
                    : getString(R.string.backup_bad_format);
        }
        if (failure instanceof JSONException) {
            return getString(R.string.backup_bad_format);
        }
        String message = failure != null ? failure.getMessage() : null;
        return message != null && !message.trim().isEmpty()
                ? message
                : getString(R.string.backup_read_failed);
    }

    private TextInputLayout passphraseField(int hintRes) {
        TextInputLayout layout = new TextInputLayout(this);
        layout.setHint(getString(hintRes));
        layout.setBoxBackgroundMode(TextInputLayout.BOX_BACKGROUND_OUTLINE);
        newPassphraseEditText(this, layout);
        return layout;
    }

    /**
     * The single passphrase field used by every backup dialog.
     *
     * <p>The edit text must be attached to its {@link TextInputLayout} before the input type is
     * set: TextInputLayout re-applies its own transformation when a child is attached, which
     * silently drops {@code TYPE_TEXT_VARIATION_PASSWORD} if the type was set first and leaves
     * the field rendering plaintext. The explicit {@link PasswordTransformationMethod} keeps the
     * value masked until the user deliberately reveals it with the end-icon toggle.
     */
    static TextInputEditText newPassphraseEditText(Context context, TextInputLayout parent) {
        TextInputEditText edit = new TextInputEditText(context);
        parent.addView(edit);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        edit.setSingleLine(true);
        edit.setTransformationMethod(PasswordTransformationMethod.getInstance());
        parent.setEndIconMode(TextInputLayout.END_ICON_PASSWORD_TOGGLE);
        return edit;
    }

    private LinearLayout dialogColumn() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        int horizontal = dp(20);
        column.setPadding(horizontal, dp(4), horizontal, 0);
        return column;
    }

    private LinearLayout.LayoutParams fieldParams() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(8);
        return params;
    }

    private void showProgress(int titleRes) {
        if (destroying) return;
        LinearLayout column = dialogColumn();
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        progressBar.setIndeterminate(false);
        progressText = new TextView(this);
        progressText.setText(getString(R.string.backup_progress_percent, 0));
        progressText.setPadding(0, dp(8), 0, 0);
        column.addView(progressBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        column.addView(progressText);

        progressDialog = new AlertDialog.Builder(this)
                .setTitle(titleRes)
                .setView(column)
                .setCancelable(false)
                .create();
        progressDialog.show();
    }

    private void updateProgress(int percent) {
        if (progressBar != null) progressBar.setProgress(percent);
        if (progressText != null) {
            progressText.setText(getString(R.string.backup_progress_percent, percent));
        }
    }

    private void dismissProgress() {
        AlertDialog dialog = progressDialog;
        progressDialog = null;
        progressBar = null;
        progressText = null;
        if (dialog != null && dialog.isShowing()) {
            dialog.dismiss();
        }
    }

    private void wipe(char[] secret) {
        if (secret != null) {
            Arrays.fill(secret, '\0');
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
