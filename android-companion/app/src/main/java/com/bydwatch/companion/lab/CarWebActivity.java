package com.bydwatch.companion.lab;

import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.bydwatch.companion.BuildConfig;
import com.bydwatch.companion.R;

import org.json.JSONObject;

/**
 * WebView bridge to one vehicle's OverDrive server.
 *
 * <p>Bound explicitly to {@link #EXTRA_VIN}. A missing VIN, blank address, or ambiguous
 * same-origin/duplicate-device binding leaves the WebView closed rather than falling back
 * to another car's URL or session.
 */
public class CarWebActivity extends AppCompatActivity {

    public static final String EXTRA_VIN = "overdrive_vin";
    public static final String EXTRA_PAGE = "overdrive_page";
    public static final String EXTRA_SCROLL_ID = "overdrive_scroll_id";

    static final int VIEW_MODE_GRID = 0;
    static final int VIEW_MODE_RAW = 5;
    private static final long RAW_POLL_INTERVAL_MS = 150L;
    private static final int RAW_POLL_MAX_ATTEMPTS = 20;
    private static final long AUTO_FULL_POLL_INTERVAL_MS = 250L;
    private static final int AUTO_FULL_POLL_MAX_ATTEMPTS = 20;

    private WebView webView;
    private EditText etUrl;
    private ProgressBar progress;
    private View rowUrl;
    private View emptyState;
    private TextView btnRaw;
    private String scrollTarget = "";
    private String boundVin = "";
    private String currentUrl = "";
    private boolean rawActive = false;
    private boolean rawSwitchInFlight = false;
    private boolean autoFullAttemptedForLoad = false;
    private int rawSwitchGeneration = 0;

    public static Intent intent(Context context, String page, String scrollId) {
        return intent(context, null, page, scrollId);
    }

    public static Intent intent(Context context, String vin, String page, String scrollId) {
        Intent intent = new Intent(context, CarWebActivity.class);
        if (vin != null && !vin.trim().isEmpty()) {
            intent.putExtra(EXTRA_VIN, OverdriveSession.normalizeVin(vin));
        }
        if (page != null) intent.putExtra(EXTRA_PAGE, page);
        if (scrollId != null) intent.putExtra(EXTRA_SCROLL_ID, scrollId);
        return intent;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        if (BuildConfig.DEMO_BUILD) {
            super.onCreate(savedInstanceState);
            finish();
            return;
        }
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_car_web);

        webView = findViewById(R.id.webCar);
        etUrl = findViewById(R.id.etCarWebUrl);
        progress = findViewById(R.id.pbCarWeb);
        rowUrl = findViewById(R.id.rowCarWebUrl);
        emptyState = findViewById(R.id.layoutOverdriveEmpty);
        btnRaw = findViewById(R.id.btnCarWebRaw);

        ImageButton back = findViewById(R.id.btnCarWebBack);
        if (back != null) back.setOnClickListener(v -> finish());
        if (btnRaw != null) btnRaw.setOnClickListener(v -> toggleRawView());
        View reload = findViewById(R.id.btnCarWebReload);
        if (reload != null) reload.setOnClickListener(v -> {
            if (webView != null) webView.reload();
        });
        View open = findViewById(R.id.btnCarWebLoad);
        if (open != null) open.setOnClickListener(v -> loadFromField());
        View advanced = findViewById(R.id.btnOverdriveAdvanced);
        if (advanced != null) advanced.setOnClickListener(v ->
                startActivity(AdvancedActivity.intent(this, boundVin)));
        if (etUrl != null) {
            etUrl.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    loadFromField();
                    return true;
                }
                return false;
            });
        }

        configureWebView();
        openDefaultPage();
    }

    private void configureWebView() {
        if (webView == null) return;
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setSafeBrowsingEnabled(true);

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(webView, false);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                if (progress != null) progress.setVisibility(View.VISIBLE);
                if (etUrl != null && url != null) etUrl.setText(url);
                // Navigation is allowed so a changed car address still works, but the origin is
                // never hidden while a page outside the configured scheme/host/port is on screen.
                if (rowUrl != null && url != null) {
                    boolean crossOrigin =
                            !CarWebUrl.sameOrigin(url, OverdriveSession.baseUrl(CarWebActivity.this, boundVin));
                    rowUrl.setVisibility(!CarWebPrefs.hideUrlBar(CarWebActivity.this) || crossOrigin
                            ? View.VISIBLE : View.GONE);
                }
                if (url != null) {
                    autoFullAttemptedForLoad = false;
                    resetRawState();
                    currentUrl = url;
                    updateRawButtonVisibility(url);
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (progress != null) progress.setVisibility(View.GONE);
                if (url != null) {
                    currentUrl = url;
                    updateRawButtonVisibility(url);
                    maybeAutoApplyFullView(url);
                }
                if (!scrollTarget.isEmpty()) {
                    scrollToTarget();
                    if (webView != null) webView.postDelayed(CarWebActivity.this::scrollToTarget, 300);
                }
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                if (url == null) return;
                if (isReload) {
                    autoFullAttemptedForLoad = false;
                    resetRawState();
                }
                currentUrl = url;
                updateRawButtonVisibility(url);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        WebResourceError error) {
                if (progress != null) progress.setVisibility(View.GONE);
                if (request != null && request.isForMainFrame()) {
                    Toast.makeText(CarWebActivity.this,
                            R.string.overdrive_error, Toast.LENGTH_LONG).show();
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String scheme = request.getUrl() != null ? request.getUrl().getScheme() : "";
                return !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme));
            }
        });
    }

    private void openDefaultPage() {
        boolean hideBar = CarWebPrefs.hideUrlBar(this);
        if (rowUrl != null) rowUrl.setVisibility(hideBar ? View.GONE : View.VISIBLE);

        boundVin = OverdriveSession.normalizeVin(getIntent().getStringExtra(EXTRA_VIN));
        String pageExtra = getIntent().getStringExtra(EXTRA_PAGE);
        String rawScroll = getIntent().getStringExtra(EXTRA_SCROLL_ID);
        scrollTarget = rawScroll != null
                ? rawScroll.replaceAll("[^A-Za-z0-9_-]", "") : "";

        boolean blocked = boundVin.isEmpty()
                || OverdriveSession.isBindingAmbiguous(this, boundVin)
                || !OverdriveSession.isAccountValid(this, boundVin);
        String url;
        if (blocked) {
            url = "";
        } else if (pageExtra != null && !pageExtra.trim().isEmpty()) {
            // Explicit page (for example the login button): resolve it against the server root.
            url = CarWebUrl.resolve(OverdriveSession.baseUrl(this, boundVin), pageExtra);
        } else {
            // A pasted page URL opens exactly as entered; a bare address uses the page setting.
            url = CarWebUrl.entry(
                    OverdriveSession.entryUrl(this, boundVin),
                    OverdriveSession.defaultPage(this, boundVin));
        }
        url = CarWebUrl.withFragment(url, scrollTarget);
        if (url.isEmpty()) {
            if (webView != null) webView.setVisibility(View.GONE);
            if (emptyState != null) emptyState.setVisibility(View.VISIBLE);
            if (btnRaw != null) btnRaw.setVisibility(View.GONE);
            if (etUrl != null && !hideBar) etUrl.setText("");
            return;
        }

        if (emptyState != null) emptyState.setVisibility(View.GONE);
        if (webView != null) webView.setVisibility(View.VISIBLE);
        if (etUrl != null) etUrl.setText(url);
        load(url);
    }

    private void loadFromField() {
        String raw = etUrl != null ? etUrl.getText().toString() : "";
        load(CarWebUrl.normalize(raw));
    }

    private void load(String url) {
        if (url == null || url.isEmpty()) {
            Toast.makeText(this, R.string.car_web_no_url, Toast.LENGTH_SHORT).show();
            return;
        }
        if (etUrl != null) etUrl.setText(url);
        if (webView != null) webView.loadUrl(url);
    }

    private void scrollToTarget() {
        if (webView == null || scrollTarget.isEmpty()) return;
        String js = "(function(){var e=document.getElementById('" + scrollTarget
                + "');if(e){e.scrollIntoView({block:'start'});}})()";
        webView.evaluateJavascript(js, null);
    }

    private boolean isOnLiveView(String url) {
        return url != null
                && CarWebUrl.sameOrigin(url, OverdriveSession.baseUrl(this, boundVin))
                && CarWebUrl.isLiveView(url);
    }

    private void updateRawButtonVisibility(String url) {
        if (btnRaw == null) return;
        boolean show = isOnLiveView(url);
        btnRaw.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) {
            resetRawState();
        } else {
            renderRawButtonState();
        }
    }

    private void resetRawState() {
        rawActive = false;
        rawSwitchInFlight = false;
        rawSwitchGeneration++;
        renderRawButtonState();
    }

    private void renderRawButtonState() {
        if (btnRaw == null) return;
        int bgAttr = rawActive
                ? com.google.android.material.R.attr.colorPrimary
                : com.google.android.material.R.attr.colorSurfaceContainerHigh;
        int fgAttr = rawActive
                ? com.google.android.material.R.attr.colorOnPrimary
                : com.google.android.material.R.attr.colorOnSurface;
        btnRaw.setBackgroundTintList(ColorStateList.valueOf(resolveColorAttr(bgAttr)));
        btnRaw.setTextColor(resolveColorAttr(fgAttr));
        btnRaw.setAlpha(rawSwitchInFlight ? 0.6f : 1.0f);
    }

    private int resolveColorAttr(int attr) {
        TypedValue tv = new TypedValue();
        return getTheme().resolveAttribute(attr, tv, true) ? tv.data : 0;
    }

    private void toggleRawView() {
        if (webView == null || rawSwitchInFlight || !isOnLiveView(currentUrl)) return;
        final int targetMode = rawActive ? VIEW_MODE_GRID : VIEW_MODE_RAW;
        startStreamViewSwitch(targetMode, true);
    }

    private void maybeAutoApplyFullView(String url) {
        if (autoFullAttemptedForLoad || webView == null) return;
        if (!isOnLiveView(url)) return;
        if (!CarWebPrefs.LIVE_VIEW_FULL.equals(CarWebPrefs.defaultLiveView(this))) return;
        autoFullAttemptedForLoad = true;
        final int generation = rawSwitchGeneration;
        waitForStreamReadyThenApplyFull(generation, 0);
    }

    private void waitForStreamReadyThenApplyFull(int generation, int attempt) {
        if (webView == null || generation != rawSwitchGeneration || !isOnLiveView(currentUrl)) {
            return;
        }
        webView.postDelayed(() -> {
            if (webView == null || generation != rawSwitchGeneration || !isOnLiveView(currentUrl)) {
                return;
            }
            webView.evaluateJavascript(
                    "(function(){return !!(window.BYD&&BYD.stream&&typeof BYD.stream.confirmedViewMode==='number'&&BYD.stream.confirmedViewMode>=0);})()",
                    value -> {
                        if (webView == null || generation != rawSwitchGeneration || !isOnLiveView(currentUrl)) {
                            return;
                        }
                        if ("true".equals(value) || attempt + 1 >= AUTO_FULL_POLL_MAX_ATTEMPTS) {
                            if (!rawActive && !rawSwitchInFlight) {
                                startStreamViewSwitch(VIEW_MODE_RAW, false);
                            }
                            return;
                        }
                        waitForStreamReadyThenApplyFull(generation, attempt + 1);
                    });
        }, AUTO_FULL_POLL_INTERVAL_MS);
    }

    private void startStreamViewSwitch(int targetMode, boolean showToast) {
        if (webView == null || rawSwitchInFlight || !isOnLiveView(currentUrl)) return;
        final int generation = ++rawSwitchGeneration;
        rawSwitchInFlight = true;
        renderRawButtonState();
        webView.evaluateJavascript(streamViewSwitchJs(targetMode), null);
        pollRawSwitchResult(generation, targetMode, showToast, 0);
    }

    static String streamViewSwitchJs(int mode) {
        return "(function(){window.__bydRawResult=null;try{"
                + "fetch('/api/stream/view/" + mode + "',{credentials:'same-origin'})"
                + ".then(function(r){return r.json();})"
                + ".then(function(d){window.__bydRawResult={mode:" + mode + ",ok:!!(d&&d.success)};})"
                + ".catch(function(){window.__bydRawResult={mode:" + mode + ",ok:false};});"
                + "}catch(e){window.__bydRawResult={mode:" + mode + ",ok:false};}})()";
    }

    private void pollRawSwitchResult(int generation, int targetMode, boolean showToast, int attempt) {
        if (webView == null || generation != rawSwitchGeneration) return;
        webView.postDelayed(() -> {
            if (webView == null || generation != rawSwitchGeneration) return;
            webView.evaluateJavascript("window.__bydRawResult||null", value -> {
                if (webView == null || generation != rawSwitchGeneration) return;
                if (value == null || "null".equals(value) || value.isEmpty()) {
                    if (attempt + 1 < RAW_POLL_MAX_ATTEMPTS) {
                        pollRawSwitchResult(generation, targetMode, showToast, attempt + 1);
                    } else {
                        finishRawSwitch(false, targetMode, showToast);
                    }
                    return;
                }
                webView.evaluateJavascript("window.__bydRawResult=null", null);
                boolean ok = false;
                try {
                    JSONObject obj = new JSONObject(value);
                    ok = obj.optBoolean("ok", false) && obj.optInt("mode", -1) == targetMode;
                } catch (Exception ignored) {
                    ok = false;
                }
                finishRawSwitch(ok, targetMode, showToast);
            });
        }, RAW_POLL_INTERVAL_MS);
    }

    private void finishRawSwitch(boolean ok, int targetMode, boolean showToast) {
        rawSwitchInFlight = false;
        if (ok) {
            rawActive = (targetMode == VIEW_MODE_RAW);
            if (showToast) {
                Toast.makeText(this,
                        rawActive ? R.string.car_web_raw_on : R.string.car_web_raw_off,
                        Toast.LENGTH_SHORT).show();
            }
        } else if (showToast) {
            Toast.makeText(this, R.string.car_web_raw_failed, Toast.LENGTH_SHORT).show();
        }
        renderRawButtonState();
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        rawSwitchGeneration++;
        if (webView != null) {
            webView.stopLoading();
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
