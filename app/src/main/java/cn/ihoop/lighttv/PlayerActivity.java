package cn.ihoop.lighttv;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.app.Activity;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;

public final class PlayerActivity extends Activity {
    private final Uri playerUri = Uri.parse(BuildConfig.PLAYER_URL);
    private FrameLayout root;
    private WebView webView;
    private Button retry;
    private View fullscreenView;
    private WebChromeClient.CustomViewCallback fullscreenCallback;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        webView = new WebView(this);
        webView.setBackgroundColor(Color.BLACK);
        webView.setFocusableInTouchMode(true);
        webView.getSettings().setJavaScriptEnabled(true);
        webView.getSettings().setDomStorageEnabled(true);
        webView.getSettings().setMediaPlaybackRequiresUserGesture(false);
        webView.getSettings().setAllowFileAccess(false);
        webView.getSettings().setAllowContentAccess(false);
        webView.getSettings().setUserAgentString(webView.getSettings().getUserAgentString()
                + " LightTV/0.1 Android TV");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return request.isForMainFrame() && !isPlayerOrigin(request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return !isPlayerOrigin(Uri.parse(url));
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        WebResourceError error) {
                if (request.isForMainFrame()) showRetry();
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                            WebResourceResponse response) {
                if (request.isForMainFrame()) showRetry();
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (fullscreenView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                fullscreenView = view;
                fullscreenCallback = callback;
                root.addView(view, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
                webView.setVisibility(View.INVISIBLE);
                hideSystemBars();
            }

            @Override
            public void onHideCustomView() {
                closeVideoFullscreen();
            }
        });
        root.addView(webView, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        retry = new Button(this);
        retry.setText(R.string.retry);
        retry.setOnClickListener(view -> openPlayer());
        root.addView(retry, new FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER));
        setContentView(root);
        openPlayer();
    }

    private boolean isPlayerOrigin(Uri uri) {
        return playerUri.getScheme().equalsIgnoreCase(uri.getScheme())
                && playerUri.getHost().equalsIgnoreCase(uri.getHost())
                && effectivePort(playerUri) == effectivePort(uri);
    }

    private static int effectivePort(Uri uri) {
        if (uri.getPort() != -1) return uri.getPort();
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private void openPlayer() {
        retry.setVisibility(View.GONE);
        webView.setVisibility(View.VISIBLE);
        webView.requestFocus();
        webView.loadUrl(BuildConfig.PLAYER_URL);
    }

    private void showRetry() {
        closeVideoFullscreen();
        webView.setVisibility(View.INVISIBLE);
        retry.setVisibility(View.VISIBLE);
        retry.requestFocus();
    }

    private void closeVideoFullscreen() {
        if (fullscreenView == null) return;
        root.removeView(fullscreenView);
        fullscreenView = null;
        WebChromeClient.CustomViewCallback callback = fullscreenCallback;
        fullscreenCallback = null;
        callback.onCustomViewHidden();
        webView.setVisibility(View.VISIBLE);
        webView.requestFocus();
        hideSystemBars();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        // The built-in player uses Enter for OK when the page itself has focus.
        if (webView.hasFocus() && event.getKeyCode() == KeyEvent.KEYCODE_DPAD_CENTER) {
            event = new KeyEvent(event.getDownTime(), event.getEventTime(), event.getAction(),
                    KeyEvent.KEYCODE_ENTER, event.getRepeatCount(), event.getMetaState(),
                    event.getDeviceId(), 0, event.getFlags(), event.getSource());
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    private void hideSystemBars() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override
    public void onBackPressed() {
        if (fullscreenView != null) {
            closeVideoFullscreen();
        } else {
            finish();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Stop live audio and network activity when the user returns to the launcher.
        webView.onPause();
        webView.stopLoading();
        webView.loadUrl("about:blank");
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        webView.onResume();
        openPlayer();
    }

    @Override
    protected void onDestroy() {
        closeVideoFullscreen();
        root.removeView(webView);
        webView.destroy();
        super.onDestroy();
    }
}
