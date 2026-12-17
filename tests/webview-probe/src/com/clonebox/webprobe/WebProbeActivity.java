package com.clonebox.webprobe;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.http.SslError;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.Window;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** A fresh WebView for each of the local and public HTTPS checks. */
public final class WebProbeActivity extends Activity {
    private static final String TAG = "CloneBoxWebProbe";
    private static final String HTML = "<!doctype html><html lang='zh'><head><meta charset='utf-8'>"
            + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
            + "<meta http-equiv='Content-Security-Policy' content=\"default-src 'none'; style-src 'unsafe-inline'\">"
            + "<style>body{margin:0;background:#184fc1;color:white;font:20px sans-serif;text-align:center}"
            + "h1{font-size:25px;padding:28px 0;margin:0}div{background:#ffce44;color:#142348;"
            + "padding:24px 0}p{padding:18px 0}</style></head><body><h1>本地网页</h1>"
            + "<div>黄色色块 · WebView</div><p>蓝色背景和文字可见</p></body></html>";
    private final Handler main = new Handler(Looper.getMainLooper());
    private Dialog dialog;
    private LinearLayout box;
    private TextView status;
    private WebView web;
    private String stage;
    private int sequence;
    private final int instance = TaskProbe.nextInstance();
    private boolean stackStarted;

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private void event(String text) { Log.i(TAG, stage + " " + text); }
    private void stopTimer() { main.removeCallbacksAndMessages(null); }
    private void result(String text) {
        stopTimer();
        event(text);
        status.setText(stage + " · " + text);
        if ("inline".equals(stage) && text.startsWith("postVisualStateCallback")) {
            main.postDelayed(() -> {
                if (!isFinishing() && !isDestroyed() && "inline".equals(stage)) load(true);
            }, 800);
        } else if ("https".equals(stage) && text.startsWith("postVisualStateCallback") && !stackStarted) {
            main.postDelayed(() -> {
                if (stackStarted || isFinishing() || isDestroyed()) return;
                stackStarted = true;
                dialog.dismiss();
                release();
                // Leave the dialog and renderer teardown callback before starting the task test.
                main.post(() -> {
                    if (!isFinishing() && !isDestroyed()) TaskProbe.start(this, instance);
                });
            }, 600);
        }
    }

    private void reportNetwork(WebView page) {
        int permission = checkSelfPermission(android.Manifest.permission.INTERNET);
        int calling = checkCallingOrSelfPermission(android.Manifest.permission.INTERNET);
        event("internet=" + permission + " callingOrSelf=" + calling
                + " blocked=" + page.getSettings().getBlockNetworkLoads()
                + " cacheMode=" + page.getSettings().getCacheMode());
        try {
            android.net.ConnectivityManager cm = getSystemService(android.net.ConnectivityManager.class);
            android.net.Network current = cm.getActiveNetwork();
            android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(current);
            android.net.LinkProperties link = cm.getLinkProperties(current);
            event("active=" + (current != null) + " internetCapability="
                    + (caps != null && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET))
                    + " dnsCount=" + (link == null ? -1 : link.getDnsServers().size()));
        } catch (RuntimeException e) {
            event("networkStateError " + e.getClass().getSimpleName());
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        stage = "inline";
        TextView background = new TextView(this);
        background.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        background.setPadding(0, dp(22), 0, 0);
        background.setText("网页渲染探针");
        background.setBackgroundColor(0xffe0ebf6);
        setContentView(background);
        stackStarted = TaskProbe.rootCreated(instance, getIntent(), state);
        if (stackStarted) return;
        dialog = new Dialog(this, android.R.style.Theme_Material_Light_Dialog_NoActionBar);
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setGravity(Gravity.CENTER);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        status = new TextView(this);
        status.setBackgroundColor(Color.WHITE);
        status.setGravity(Gravity.CENTER);
        status.setTextColor(0xff142348);
        box.addView(status, -1, dp(44));
        Button next = new Button(this);
        next.setText("测试公共 HTTPS 页面");
        next.setOnClickListener(v -> load(true));
        box.addView(next, -1, dp(52));
        dialog.setContentView(box);
        dialog.setOnCancelListener(d -> finish());
        dialog.show();
        window.setLayout(Math.min(dp(390), getResources().getDisplayMetrics().widthPixels * 9 / 10),
                Math.min(dp(420), getResources().getDisplayMetrics().heightPixels * 3 / 4));
        load(false);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        TaskProbe.rootIntent(instance, intent);
    }

    @Override protected void onResume() {
        super.onResume();
        TaskProbe.rootResumed(instance);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (stackStarted) state.putBoolean(TaskProbe.RETURN, true);
    }

    private void release() {
        stopTimer();
        if (web != null) {
            WebView previous = web;
            web = null;
            box.removeView(previous);
            previous.destroy();
        }
    }

    private void load(boolean online) {
        release();
        stage = online ? "https" : "inline";
        int id = ++sequence;
        event("create");
        status.setText(stage + " · 正在加载");
        try {
            WebView page = new WebView(this);
            web = page;
            reportNetwork(page);
            page.setBackgroundColor(Color.TRANSPARENT);
            box.addView(page, 1, new LinearLayout.LayoutParams(-1, 0, 1));
            page.setWebViewClient(new WebViewClient() {
                private boolean failed;
                @Override public void onPageStarted(WebView v, String url, Bitmap icon) {
                    if (v == web) event("onPageStarted");
                }
                @Override public void onPageCommitVisible(WebView v, String url) {
                    if (v == web) event("onPageCommitVisible");
                }
                @Override public void onPageFinished(WebView v, String url) {
                    if (v != web) return;
                    event("onPageFinished");
                    if (failed) return;
                    v.postVisualStateCallback(id, new WebView.VisualStateCallback() {
                        @Override public void onComplete(long request) {
                            if (web == v && request == sequence && !failed)
                                result("postVisualStateCallback " + v.getWidth() + "x" + v.getHeight());
                        }
                    });
                }
                @Override public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                    if (v == web && req.isForMainFrame()) {
                        failed = true;
                        java.util.regex.Matcher code = java.util.regex.Pattern.compile("ERR_[A-Z0-9_]+")
                                .matcher(err.getDescription());
                        result("onReceivedError " + err.getErrorCode() + (code.find() ? " " + code.group() : ""));
                    }
                }
                @Override public void onReceivedHttpError(WebView v, WebResourceRequest req, WebResourceResponse err) {
                    if (v == web && req.isForMainFrame()) {
                        failed = true;
                        result("onReceivedHttpError " + err.getStatusCode());
                    }
                }
                @Override public void onReceivedSslError(WebView v, SslErrorHandler handler, SslError error) {
                    handler.cancel();
                    if (v == web) {
                        failed = true;
                        result("onReceivedSslError " + error.getPrimaryError());
                    }
                }
                @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail detail) {
                    if (v == web) {
                        result("onRenderProcessGone crashed=" + detail.didCrash());
                        release();
                    }
                    return true;
                }
            });
            main.postDelayed(() -> {
                if (web == page) result("timeout " + page.getWidth() + "x" + page.getHeight());
            }, 15000);
            page.post(() -> {
                if (web != page) return;
                event("load " + page.getWidth() + "x" + page.getHeight()
                        + " accelerated=" + page.isHardwareAccelerated());
                try {
                    if (online) page.loadUrl("https://example.org/");
                    else page.loadDataWithBaseURL("https://webprobe.invalid/", HTML, "text/html", "UTF-8", null);
                } catch (RuntimeException error) {
                    result("loadError " + error.getClass().getSimpleName());
                }
            });
        } catch (RuntimeException | LinkageError error) {
            result("createError " + error.getClass().getSimpleName());
        }
    }

    @Override protected void onDestroy() {
        release();
        if (dialog != null) dialog.dismiss();
        super.onDestroy();
    }
}
