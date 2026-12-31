package com.deltabasealerts.app;

import android.app.Activity;
import android.os.Bundle;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.JavascriptInterface;
import android.content.Context;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.os.Build;
import android.Manifest;
import android.content.pm.PackageManager;
import android.widget.Toast;

public class MainActivity extends Activity {
    private WebView web;
    private static final String CHANNEL = "base_strategy_alerts";
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        createChannel();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 41);
        web = new WebView(this);
        WebSettings s = web.getSettings(); s.setJavaScriptEnabled(true); s.setDomStorageEnabled(true);
        web.setWebViewClient(new WebViewClient()); web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(this), "AndroidBridge");
        setContentView(web); web.loadUrl("file:///android_asset/index.html");
    }
    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel c = new NotificationChannel(CHANNEL, "Base Strategy Alerts", NotificationManager.IMPORTANCE_HIGH);
            c.setDescription("Delta Base Alerts strategy notifications"); c.enableVibration(true);
            ((NotificationManager)getSystemService(Context.NOTIFICATION_SERVICE)).createNotificationChannel(c);
        }
    }
    public class Bridge {
        private final Context ctx; Bridge(Context c) { ctx = c; }
        @JavascriptInterface public void showMessage(String msg) { runOnUiThread(() -> Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()); }
        @JavascriptInterface public String apiBase() { return "https://api.india.delta.exchange"; }
    }
    @Override public void onBackPressed() { if (web != null && web.canGoBack()) web.goBack(); else super.onBackPressed(); }
}
