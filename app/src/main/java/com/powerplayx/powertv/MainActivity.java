package com.powerplayx.powertv;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Bundle;
import android.os.PowerManager;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

/**
 * PowerTV native shell.
 *
 * The whole UI lives at https://powerplayx.com/PowerTV/ — this activity only
 * provides a full-screen WebView, media/fullscreen support and the remote
 * Back button bridge. A native loading/error layer makes startup failures
 * visible on TVs where the WebView component is missing or outdated.
 */
public class MainActivity extends Activity {

    private static final String TAG = "PowerTV";
    private static final String START_URL = "https://powerplayx.com/PowerTV/";
    private static final String INTERNAL_HOST = "powerplayx.com";
    private static final String FAV_KEY = "powertv.favs.v1";
    private static final String PREFS_NAME = "powertv_native";
    private static final String PREF_FAVORITES = "favorites";

    /**
     * Keep the web player's favourites in native storage as well as in the
     * WebView's localStorage. Restoring native favourites has to happen before
     * the page's own scripts read localStorage, so the page reloads once after
     * the value is put back.
     */
    private static final String FAV_SYNC_JS =
            "(function(){try{"
                    + "var K='" + FAV_KEY + "';"
                    + "var P=Storage.prototype;"
                    + "function put(v){try{PowerTVNative.saveFavorites(String(v));}catch(e){}}"
                    + "if(!window.__powertvFavHook){"
                    + "window.__powertvFavHook=true;"
                    + "var s=P.setItem;"
                    + "P.setItem=function(k,v){s.call(this,k,v);if(this===localStorage&&k===K)put(v);};"
                    + "var r=P.removeItem;"
                    + "P.removeItem=function(k){r.call(this,k);if(this===localStorage&&k===K)put('{}');};"
                    + "var c=P.clear;"
                    + "P.clear=function(){c.call(this);if(this===localStorage)put('{}');};"
                    + "}"
                    + "var n='';try{n=PowerTVNative.getFavorites()||'';}catch(e){}"
                    + "var l=localStorage.getItem(K)||'';"
                    + "if(!l&&n){localStorage.setItem(K,n);return 'reload';}"
                    + "if(l&&l!==n){put(l);}"
                    + "return 'ok';"
                    + "}catch(e){return 'error';}})()";

    private static final String FAV_SAVE_JS =
            "(function(){try{"
                    + "var v=localStorage.getItem('" + FAV_KEY + "');"
                    + "if(v!==null&&window.PowerTVNative)PowerTVNative.saveFavorites(v);"
                    + "}catch(e){}})()";

    private FrameLayout root;
    private WebView webView;
    private View loadingView;
    private LinearLayout errorPanel;
    private TextView errorTitle;
    private TextView errorMessage;
    private Button retryButton;
    private Button browserButton;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private boolean backPending;
    private boolean inputFocused;
    private AlertDialog exitDialog;
    private PowerManager.WakeLock playbackWakeLock;
    private boolean pagePlaying;
    private SharedPreferences nativePrefs;
    private boolean favoritesReloaded;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Log.i(TAG, "onCreate");
        nativePrefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        enterImmersive();

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        setContentView(root);

        loadingView = buildLoadingView();
        loadingView.setVisibility(View.GONE);
        root.addView(loadingView, match());

        errorPanel = buildErrorPanel();
        errorPanel.setVisibility(View.GONE);
        root.addView(errorPanel, match());

        try {
            webView = new WebView(this);
        } catch (Throwable t) {
            Log.e(TAG, "WebView creation failed", t);
            showFatal(t);
            return;
        }

        webView.setBackgroundColor(Color.BLACK);
        webView.setFocusable(true);
        webView.setFocusableInTouchMode(true);
        root.addView(webView, 0, match());

        configureWebView();
        loadStart();
        webView.requestFocus();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWebView() {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        settings.setUserAgentString(settings.getUserAgentString() + " PowerTV/2.0");

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(webView, true);
        webView.addJavascriptInterface(new NativeBridge(), "PowerTVNative");

        logWebViewPackage();

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleUri(request.getUrl());
            }

            @Override
            @SuppressWarnings("deprecation")
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUri(Uri.parse(url));
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                Log.i(TAG, "page started: " + url);
                inputFocused = false;
                setPlaybackAwake(false);
                showLoading(true);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                Log.i(TAG, "page finished: " + url);
                hideLoading();
                if (errorPanel.getVisibility() != View.VISIBLE) view.requestFocus();
                syncFavorites();
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        WebResourceError error) {
                if (!request.isForMainFrame()) return;
                String description = error == null ? "Unknown network error"
                        : String.valueOf(error.getDescription());
                Log.e(TAG, "page error: " + description);
                showError("Can't load PowerTV",
                        "The page could not be reached.\n\n" + description
                                + "\n\nCheck the TV's internet connection and try again.");
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.cancel();
                String failedUrl = error == null || error.getUrl() == null ? "" : error.getUrl();
                Log.e(TAG, "ssl error: " + failedUrl + " / " + (error == null ? "unknown" : String.valueOf(error)));
                if (failedUrl.contains(INTERNAL_HOST)) {
                    showError("Secure connection failed",
                            "The TV could not verify the certificate for powerplayx.com."
                                    + "\n\nCheck the date and time on the TV, then try again.");
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                customView = view;
                customViewCallback = callback;
                root.addView(view, match());
                webView.setVisibility(View.GONE);
                enterImmersive();
            }

            @Override
            public void onHideCustomView() {
                hideCustomView();
            }
        });
    }

    private void loadStart() {
        if (errorPanel != null) errorPanel.setVisibility(View.GONE);
        if (webView == null) {
            showFatal(new IllegalStateException("WebView is not available"));
            return;
        }
        webView.setVisibility(View.VISIBLE);
        showLoading(true);
        webView.loadUrl(START_URL);
        webView.requestFocus();
    }

    private void showLoading(boolean show) {
        if (loadingView != null) {
            loadingView.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) loadingView.bringToFront();
        }
        if (show) {
            if (errorPanel != null) errorPanel.setVisibility(View.GONE);
            if (webView != null) webView.setVisibility(View.VISIBLE);
        }
    }

    private void hideLoading() {
        if (loadingView != null) loadingView.setVisibility(View.GONE);
    }

    private void syncFavorites() {
        if (webView == null) return;
        webView.evaluateJavascript(FAV_SYNC_JS, value -> {
            if (webView == null || value == null) return;
            if (value.contains("reload")) {
                if (favoritesReloaded) return;
                favoritesReloaded = true;
                webView.reload();
            } else if (value.contains("ok")) {
                favoritesReloaded = false;
            }
        });
    }

    private void showError(String title, String message) {
        hideLoading();
        if (errorPanel == null) return;
        errorTitle.setText(title);
        errorMessage.setText(message);
        retryButton.setText("Try again");
        retryButton.setOnClickListener(v -> loadStart());
        errorPanel.setVisibility(View.VISIBLE);
        errorPanel.bringToFront();
        retryButton.requestFocus();
        Log.e(TAG, "shown error: " + title);
    }

    private void showFatal(Throwable t) {
        hideLoading();
        if (errorPanel == null) return;
        errorTitle.setText("PowerTV can't start");
        StringBuilder message = new StringBuilder();
        message.append("The Android System WebView is missing, disabled, or failed to start on this TV.\n\n");
        message.append("Update \u201cAndroid System WebView\u201d or Chrome from the Play Store, then try again.\n\n");
        message.append(t.getClass().getSimpleName()).append(": ").append(String.valueOf(t.getMessage()));
        errorMessage.setText(message.toString());
        retryButton.setText("Restart app");
        retryButton.setOnClickListener(v -> recreate());
        browserButton.setVisibility(View.VISIBLE);
        errorPanel.setVisibility(View.VISIBLE);
        errorPanel.bringToFront();
        retryButton.requestFocus();
        if (webView != null) webView.setVisibility(View.GONE);
        Log.e(TAG, "fatal startup error", t);
    }

    private View buildLoadingView() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(0xE606090D);
        box.setFocusable(false);
        box.setClickable(false);

        ProgressBar spinner = new ProgressBar(this);
        LinearLayout.LayoutParams spinnerParams =
                new LinearLayout.LayoutParams(dp(44), dp(44));
        spinnerParams.gravity = Gravity.CENTER_HORIZONTAL;
        spinnerParams.bottomMargin = dp(18);
        box.addView(spinner, spinnerParams);

        TextView title = new TextView(this);
        title.setText("PowerTV");
        title.setTextColor(0xFFEEF4FA);
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        box.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Loading powerplayx.com/PowerTV/\u2026");
        sub.setTextColor(0xFF93A4B8);
        sub.setTextSize(13);
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subParams =
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        subParams.topMargin = dp(8);
        box.addView(sub, subParams);
        return box;
    }

    private LinearLayout buildErrorPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);
        panel.setBackgroundColor(0xF206090D);
        panel.setPadding(dp(56), dp(30), dp(56), dp(30));

        errorTitle = new TextView(this);
        errorTitle.setText("PowerTV can't start");
        errorTitle.setTextSize(26);
        errorTitle.setTextColor(0xFFEEF4FA);
        errorTitle.setTypeface(Typeface.DEFAULT_BOLD);
        errorTitle.setGravity(Gravity.CENTER);
        panel.addView(errorTitle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        errorMessage = new TextView(this);
        errorMessage.setTextSize(13.5f);
        errorMessage.setTextColor(0xFF93A4B8);
        errorMessage.setGravity(Gravity.CENTER);
        errorMessage.setLineSpacing(dp(3), 1f);
        errorMessage.setMaxLines(14);
        errorMessage.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams messageParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        messageParams.topMargin = dp(12);
        panel.addView(errorMessage, messageParams);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams buttonsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        buttonsParams.topMargin = dp(26);
        panel.addView(buttons, buttonsParams);

        retryButton = makeButton("Try again");
        retryButton.setOnClickListener(v -> loadStart());
        LinearLayout.LayoutParams retryParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        retryParams.rightMargin = dp(12);
        buttons.addView(retryButton, retryParams);

        browserButton = makeButton("Open in browser");
        browserButton.setOnClickListener(v -> openExternal(START_URL));
        buttons.addView(browserButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return panel;
    }

    private Button makeButton(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(15);
        button.setTextColor(0xFF04121A);
        button.setMinWidth(0);
        button.setMinHeight(0);
        button.setPadding(dp(24), dp(10), dp(24), dp(10));
        button.setFocusable(true);
        button.setBackground(buttonBackground(false));
        button.setOnFocusChangeListener((v, hasFocus) -> v.setBackground(buttonBackground(hasFocus)));
        return button;
    }

    private GradientDrawable buttonBackground(boolean focused) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(focused ? 0xFF8FF5E6 : 0xFF5EEAD4);
        drawable.setCornerRadius(dp(24));
        return drawable;
    }

    private boolean handleUri(Uri uri) {
        if (uri == null) return false;
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();

        if ("http".equals(scheme) || "https".equals(scheme)) {
            if (host.equals(INTERNAL_HOST) || host.endsWith("." + INTERNAL_HOST)) {
                return false;
            }
            openExternal(uri.toString());
            return true;
        }
        return true;
    }

    private void openExternal(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException ignored) {
            Toast.makeText(this, R.string.no_browser, Toast.LENGTH_SHORT).show();
        }
    }

    private void hideCustomView() {
        if (customView == null) return;
        root.removeView(customView);
        customView = null;
        webView.setVisibility(View.VISIBLE);
        if (customViewCallback != null) {
            customViewCallback.onCustomViewHidden();
            customViewCallback = null;
        }
        webView.requestFocus();
        enterImmersive();
    }

    private void enterImmersive() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    private void logWebViewPackage() {
        try {
            Object pkg = WebView.class.getMethod("getCurrentWebViewPackage").invoke(null);
            if (pkg instanceof PackageInfo) {
                PackageInfo info = (PackageInfo) pkg;
                Log.i(TAG, "WebView package: " + info.packageName + " " + info.versionName);
            } else {
                Log.i(TAG, "WebView package: unknown");
            }
        } catch (Throwable t) {
            Log.i(TAG, "WebView package: unavailable");
        }
    }

    private FrameLayout.LayoutParams match() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /**
     * Route hardware keys straight to the web player instead of relying on
     * WebView spatial navigation. The page receives a normal keydown event, so
     * its filter bar, pickers, help dialog and guide all behave exactly as they
     * do with a keyboard. Back is handled separately because it needs to know
     * whether the page consumed it.
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int keyCode = event.getKeyCode();

        // While a page input (search) is focused, let WebView/IME own the
        // keyboard for typing. Back closes the keyboard; Down and OK hand
        // control back to the player's own focus model.
        if (inputFocused) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    inputFocused = false;
                    closePageInput(null);
                }
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    inputFocused = false;
                    closePageInput("ArrowDown");
                }
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                    || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    inputFocused = false;
                    closePageInput("Enter");
                }
                return true;
            }
            return super.dispatchKeyEvent(event);
        }

        // Let the native loading/error screen use the D-pad normally.
        if (errorPanel != null && errorPanel.getVisibility() == View.VISIBLE) {
            return super.dispatchKeyEvent(event);
        }

        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (customView != null) hideCustomView();
                else handleBack();
            }
            return true;
        }

        String key = remoteKeyName(keyCode);
        if (key != null) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (!"Enter".equals(key) || event.getRepeatCount() == 0) {
                    sendKey(key);
                }
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private static String remoteKeyName(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP: return "ArrowUp";
            case KeyEvent.KEYCODE_DPAD_DOWN: return "ArrowDown";
            case KeyEvent.KEYCODE_DPAD_LEFT: return "ArrowLeft";
            case KeyEvent.KEYCODE_DPAD_RIGHT: return "ArrowRight";
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER: return "Enter";
            case KeyEvent.KEYCODE_CHANNEL_UP:
            case KeyEvent.KEYCODE_PAGE_UP: return "ChannelUp";
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
            case KeyEvent.KEYCODE_PAGE_DOWN: return "ChannelDown";
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE: return "MediaPlayPause";
            default: return null;
        }
    }

    private void sendKey(String key) {
        if (webView == null) return;
        // Use a plain Event with a key property. This works on older Android
        // System WebView versions where the KeyboardEvent constructor is absent.
        String js = "(function(){try{"
                + "var e=document.createEvent('Event');"
                + "e.initEvent('keydown',true,true);"
                + "e.key='" + key + "';e.code='" + key + "';"
                + "document.dispatchEvent(e);return true;}catch(err){return false;}})()";
        webView.evaluateJavascript(js, null);
    }

    /**
     * Leave a page input (the guide's search box) and hand remote navigation
     * back to the player. Only blurring and focusing #list is wrong: the player
     * keeps its own "filter bar focus" state, and a stale value there leaves the
     * guide stuck on the top bar with no way down into the channel list. So blur
     * first, then let the page process a normal key so it clears that state
     * itself — the same code path a physical keyboard takes.
     */
    private void closePageInput(String followUpKey) {
        if (webView == null) return;
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(webView.getWindowToken(), 0);

        StringBuilder js = new StringBuilder("(function(){try{")
                .append("var a=document.activeElement;if(a&&a.blur)a.blur();");
        if (followUpKey != null) {
            js.append("var e=document.createEvent('Event');e.initEvent('keydown',true,true);")
                    .append("e.key='").append(followUpKey).append("';e.code='").append(followUpKey).append("';")
                    .append("document.dispatchEvent(e);")
                    .append("var l=document.getElementById('list');")
                    .append("if(l&&!l.contains(document.activeElement)){")
                    .append("try{l.focus({preventScroll:true});}catch(x){try{l.focus();}catch(y){}}}");
        }
        js.append("return true;}catch(err){return false;}})()");
        webView.evaluateJavascript(js.toString(), null);
    }

    @Override
    public void onBackPressed() {
        handleBack();
    }

    private void handleBack() {
        if (exitDialog != null && exitDialog.isShowing()) {
            exitDialog.dismiss();
            return;
        }
        if (customView != null) {
            hideCustomView();
            return;
        }
        if (errorPanel != null && errorPanel.getVisibility() == View.VISIBLE) {
            requestExit();
            return;
        }
        if (webView == null) {
            requestExit();
            return;
        }
        if (backPending) return;
        backPending = true;
        webView.evaluateJavascript(
                "(function(){try{"
                        + "if(window.powerplayxHandleRemoteKey)return !!window.powerplayxHandleRemoteKey('back');"
                        + "if(window.powerplayxHandleBack)return !!window.powerplayxHandleBack();"
                        + "return false;}catch(e){return false;}})()",
                value -> {
                    backPending = false;
                    if ("true".equals(value)) return;
                    if (webView != null && webView.canGoBack()) webView.goBack();
                    else requestExit();
                });
    }

    private void requestExit() {
        if (isFinishing() || (exitDialog != null && exitDialog.isShowing())) return;
        AlertDialog.Builder builder = new AlertDialog.Builder(
                this, android.R.style.Theme_DeviceDefault_Dialog_Alert);
        builder.setTitle("Exit PowerTV?");
        builder.setMessage("Do you want to close the application?");
        builder.setNegativeButton("Cancel", (dialog, which) -> dialog.dismiss());
        builder.setPositiveButton("Exit", (dialog, which) -> finish());
        builder.setOnDismissListener(dialog -> exitDialog = null);
        exitDialog = builder.create();
        exitDialog.setCanceledOnTouchOutside(false);
        exitDialog.show();
        Button cancel = exitDialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        if (cancel != null) cancel.requestFocus();
    }

    public class NativeBridge {
        @JavascriptInterface
        public String getFavorites() {
            if (nativePrefs == null) return "";
            String value = nativePrefs.getString(PREF_FAVORITES, "");
            return value == null ? "" : value;
        }

        @JavascriptInterface
        public void saveFavorites(String json) {
            if (nativePrefs == null || json == null) return;
            String value = json.trim();
            if (value.isEmpty() || value.length() > 512 * 1024) return;
            nativePrefs.edit().putString(PREF_FAVORITES, value).apply();
        }

        @JavascriptInterface
        public void setInputFocused(boolean focused) {
            inputFocused = focused;
            if (!focused && webView != null) {
                webView.post(() -> {
                    InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                    if (imm != null) imm.hideSoftInputFromWindow(webView.getWindowToken(), 0);
                });
            }
        }

        @JavascriptInterface
        public void setPlaying(boolean playing) {
            runOnUiThread(() -> setPlaybackAwake(playing));
        }

        @JavascriptInterface
        public void openExternal(String url) {
            if (url == null) return;
            final String target = url.trim();
            if (!target.matches("(?i)^https?://.+")) return;
            runOnUiThread(() -> {
                try {
                    Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(target));
                    intent.addCategory(Intent.CATEGORY_BROWSABLE);
                    startActivity(intent);
                } catch (ActivityNotFoundException e) {
                    Log.w("PowerTV", "No browser available for external URL", e);
                } catch (Exception e) {
                    Log.w("PowerTV", "Could not open external URL", e);
                }
            });
        }

        @JavascriptInterface
        public void showKeyboard() {
            if (webView == null) return;
            webView.post(() -> {
                InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(webView, InputMethodManager.SHOW_IMPLICIT);
            });
        }
    }

    private void setPlaybackAwake(boolean playing) {
        pagePlaying = playing;
        if (playing) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                if (playbackWakeLock == null) {
                    playbackWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PowerTV:playback");
                    playbackWakeLock.setReferenceCounted(false);
                }
                if (!playbackWakeLock.isHeld()) playbackWakeLock.acquire();
            }
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            if (playbackWakeLock != null && playbackWakeLock.isHeld()) playbackWakeLock.release();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        enterImmersive();
        if (pagePlaying) setPlaybackAwake(true);
        if (webView != null) {
            webView.onResume();
            if (errorPanel == null || errorPanel.getVisibility() != View.VISIBLE) {
                webView.requestFocus();
            }
        }
    }

    @Override
    protected void onPause() {
        if (webView != null) {
            webView.evaluateJavascript(FAV_SAVE_JS, null);
            webView.onPause();
        }
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (webView != null) webView.saveState(outState);
    }

    @Override
    protected void onDestroy() {
        setPlaybackAwake(false);
        if (webView != null) {
            root.removeView(webView);
            webView.loadUrl("about:blank");
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
