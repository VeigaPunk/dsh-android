package dev.veigapunk.dsh;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.pm.PackageManager;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Message;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** The one screen: DSH's own web interface, served by the agent on this phone. */
public final class Main extends Activity {
    private FrameLayout root;
    private ScrollView scroll;
    private TextView status;
    private WebView web;
    private String loaded;
    private ValueCallback<Uri[]> picker;
    private final List<Download> downloads = new ArrayList<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        root = new FrameLayout(this);
        status = new TextView(this);
        status.setGravity(Gravity.CENTER);
        status.setTypeface(Typeface.MONOSPACE);
        status.setPadding(48, 48, 48, 48);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(status, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        root.addView(scroll);
        setContentView(root);
        paint();
        if (Build.VERSION.SDK_INT <= 28
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[] {Manifest.permission.WRITE_EXTERNAL_STORAGE}, 2);
        Agent.listener = this::render;
        startForegroundService(new Intent(this, Agent.class));
        render();
    }

    private void render() {
        boolean ready = Agent.url != null;
        scroll.setVisibility(ready ? View.GONE : View.VISIBLE);
        status.setText(Agent.error != null ? Agent.error + "\n\nTap to start again"
                : Agent.unpacking ? "Setting up DSH…\nThis happens once." : "Starting DSH…");
        status.setOnClickListener(Agent.error == null ? null
                : view -> startForegroundService(new Intent(this, Agent.class)));
        if (Agent.error != null) {
            TypedValue ripple = new TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
            status.setBackgroundResource(ripple.resourceId);
        } else {
            status.setBackgroundResource(0);
        }
        if (!ready) {
            close();
        } else if (web == null || !Agent.url.equals(loaded)) {
            open();
        }
    }

    private void open() {
        close();
        loaded = Agent.url;
        web = new WebView(this);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setSupportMultipleWindows(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setTextZoom(textZoom());
        paint();
        web.setWebViewClient(new Pages());
        web.setWebChromeClient(new Windows());
        web.setDownloadListener((url, agent, disposition, type, size) -> {
            Download download = new Download(this, web, url, disposition, type);
            downloads.add(download);
            download.start();
        });
        root.addView(web, 0);
        web.loadUrl(loaded);
    }

    /** Follows the phone's dark mode. A WebView in an app for Android 9 does not do that on its own. */
    @SuppressWarnings("deprecation")
    private void paint() {
        int background = getColor(R.color.background);
        getWindow().setStatusBarColor(background);
        getWindow().setNavigationBarColor(background);
        getWindow().getDecorView().setSystemUiVisibility(getResources().getBoolean(R.bool.light)
                ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0);
        root.setBackgroundColor(background);
        status.setTextColor(getColor(R.color.text));
        if (web == null) return;
        web.getSettings().setTextZoom(textZoom());
        web.setBackgroundColor(background);
        if (Build.VERSION.SDK_INT >= 29) web.getSettings().setForceDark(getResources().getBoolean(R.bool.light)
                ? WebSettings.FORCE_DARK_OFF : WebSettings.FORCE_DARK_ON);
    }

    /** Follows the system's font size, capped so DSH's own layout still fits. */
    private int textZoom() {
        return Math.min(130, Math.round(getResources().getConfiguration().fontScale * 100));
    }

    @Override
    public void onConfigurationChanged(Configuration changed) {
        super.onConfigurationChanged(changed);
        paint();
    }

    private void close() {
        for (Download download : downloads) download.stop();
        downloads.clear();
        if (web == null) return;
        root.removeView(web);
        web.destroy();
        web = null;
    }

    private void browse(Uri uri) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException ignored) {
            // Nothing on this phone opens the link.
        }
    }

    private final class Pages extends WebViewClient {
        @Override
        public void onPageFinished(WebView view, String url) {
            view.evaluateJavascript(Download.REMEMBER_NAME, null);
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            if (Uri.parse(loaded).getAuthority().equals(request.getUrl().getAuthority())) return false;
            browse(request.getUrl());
            return true;
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            close();
            render();
            return true;
        }
    }

    private final class Windows extends WebChromeClient {
        /** Links that open a new window, such as provider sign-in, go to the real browser. */
        @Override
        public boolean onCreateWindow(WebView view, boolean dialog, boolean gesture, Message result) {
            WebView catcher = new WebView(Main.this);
            catcher.setWebViewClient(new WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(WebView popup, WebResourceRequest request) {
                    browse(request.getUrl());
                    popup.post(popup::destroy);
                    return true;
                }
            });
            ((WebView.WebViewTransport) result.obj).setWebView(catcher);
            result.sendToTarget();
            return true;
        }

        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
            if (picker != null) picker.onReceiveValue(null);
            picker = callback;
            Intent pick = new Intent(Intent.ACTION_GET_CONTENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE);
            try {
                startActivityForResult(pick, 1);
                return true;
            } catch (ActivityNotFoundException e) {
                picker = null;
                return false;
            }
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (picker == null) return;
        Uri[] files = null;
        if (result == RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                files = new Uri[data.getClipData().getItemCount()];
                for (int i = 0; i < files.length; i++) files[i] = data.getClipData().getItemAt(i).getUri();
            } else if (data.getData() != null) {
                files = new Uri[] {data.getData()};
            }
        }
        picker.onReceiveValue(files);
        picker = null;
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else moveTaskToBack(true);
    }

    @Override
    protected void onDestroy() {
        Agent.listener = null;
        close();
        super.onDestroy();
    }
}
