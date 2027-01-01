package com.deltabasealerts.app;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.Manifest;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.net.Uri;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private WebView web;
    private static final String CHANNEL = "base_strategy_alerts";
    private String pendingSymbol = "";
    private String pendingTimeframe = "";

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        createChannel();
        readAlertIntent(getIntent());
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 41);
        }
        requestBatteryExemptionIfNeeded();
        Intent monitor = new Intent(this, MarketMonitorService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(monitor);
        else startService(monitor);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) { dispatchPendingChart(); }
        });
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(this), "AndroidBridge");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
    }

    private void requestBatteryExemptionIfNeeded() {
        if (Build.VERSION.SDK_INT < 23) return;
        PowerManager pm = (PowerManager)getSystemService(POWER_SERVICE);
        if (pm == null || pm.isIgnoringBatteryOptimizations(getPackageName())) return;
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
            catch (Exception ignored) { }
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel c = new NotificationChannel(CHANNEL, "Base Strategy Alerts", NotificationManager.IMPORTANCE_HIGH);
            c.setDescription("Delta Base Alerts strategy notifications");
            c.enableVibration(true);
            c.setSound(Settings.System.DEFAULT_NOTIFICATION_URI, new android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            ((NotificationManager)getSystemService(Context.NOTIFICATION_SERVICE)).createNotificationChannel(c);
        }
    }

    private void readAlertIntent(Intent intent) {
        if (intent == null) return;
        String symbol = intent.getStringExtra("symbol"), timeframe = intent.getStringExtra("timeframe");
        if (symbol != null && timeframe != null) { pendingSymbol = symbol; pendingTimeframe = timeframe; }
    }

    private void dispatchPendingChart() {
        if (web == null || pendingSymbol.isEmpty() || pendingTimeframe.isEmpty()) return;
        String js = "window.handleNotificationIntent && window.handleNotificationIntent(" +
            JSONObject.quote(pendingSymbol) + "," + JSONObject.quote(pendingTimeframe) + ");";
        web.evaluateJavascript(js, null);
        pendingSymbol = ""; pendingTimeframe = "";
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent); setIntent(intent); readAlertIntent(intent); dispatchPendingChart();
    }

    public class Bridge {
        private final Context ctx;
        Bridge(Context c) { ctx = c; }
        @JavascriptInterface public void showMessage(String msg) {
            runOnUiThread(() -> Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show());
        }
        @JavascriptInterface public String apiBase() { return "https://api.india.delta.exchange"; }
        @JavascriptInterface public boolean hasTradingCredentials(String environment) {
            try { return DeltaApiClient.hasCredentials(getApplicationContext(), environment); }
            catch (Exception e) { return false; }
        }
        @JavascriptInterface public boolean saveTradingCredentials(String environment, String key, String secret) {
            try {
                DeltaApiClient.saveCredentials(getApplicationContext(), environment, key, secret);
                return true;
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(ctx, "Credential save failed: " + e.getMessage(), Toast.LENGTH_LONG).show());
                return false;
            }
        }
        @JavascriptInterface public boolean clearTradingCredentials(String environment) {
            try {
                AutoTradingEngine engine = AutoTradingEngine.get(getApplicationContext());
                if (engine.isEnabled(environment) || engine.hasAnyActiveState(environment)) {
                    runOnUiThread(() -> Toast.makeText(ctx,
                        "Turn Auto Trading OFF and close/reconcile its tracked position before clearing API credentials.",
                        Toast.LENGTH_LONG).show());
                    return false;
                }
                DeltaApiClient.clearCredentials(getApplicationContext(), environment);
                return true;
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(ctx, e.getMessage(), Toast.LENGTH_LONG).show());
                return false;
            }
        }
        @JavascriptInterface public void loadTradingAccount(String environment) {
            if (!hasTradingCredentials(environment)) {
                runOnUiThread(() -> { if (web != null) web.evaluateJavascript("window.onTradingAccount && window.onTradingAccount(null, 'API credentials not configured')", null); });
                return;
            }
            DeltaApiClient.requestAsync(getApplicationContext(), environment, "GET", "/v2/wallet/balances", "", "", (balances, error) -> {
                if (error != null) {
                    runOnUiThread(() -> { if (web != null) web.evaluateJavascript("window.onTradingAccount && window.onTradingAccount(null, " + JSONObject.quote(error) + ")", null); });
                    return;
                }
                DeltaApiClient.requestAsync(getApplicationContext(), environment, "GET", "/v2/positions", "", "", (positions, positionError) -> {
                    try {
                        JSONObject result = new JSONObject();
                        result.put("balances", new JSONObject(balances));
                        if (positionError == null) result.put("positions", new JSONObject(positions));
                        else result.put("positionsError", positionError);
                        String json = result.toString();
                        runOnUiThread(() -> { if (web != null) web.evaluateJavascript("window.onTradingAccount && window.onTradingAccount(" + JSONObject.quote(json) + ", null)", null); });
                    } catch (Exception e) {
                        String message = e.getMessage();
                        runOnUiThread(() -> { if (web != null) web.evaluateJavascript("window.onTradingAccount && window.onTradingAccount(null, " + JSONObject.quote(message) + ")", null); });
                    }
                });
            });
        }
        @JavascriptInterface public boolean setAutoTradingEnabled(String environment, boolean enabled) {
            try { return AutoTradingEngine.get(getApplicationContext()).setEnabled(environment, enabled); }
            catch (Exception e) { return false; }
        }
        @JavascriptInterface public boolean isAutoTradingEnabled(String environment) {
            try { return AutoTradingEngine.get(getApplicationContext()).isEnabled(environment); }
            catch (Exception e) { return false; }
        }
        @JavascriptInterface public String getAutoTradingHistory(String environment) {
            try { return AutoTradingEngine.get(getApplicationContext()).getHistory(environment); }
            catch (Exception e) { return "[]"; }
        }
        @JavascriptInterface public void showAlert(String symbol, String timeframe, String side, double price) {
            if (symbol == null || timeframe == null || side == null || !("10m".equals(timeframe) || "30m".equals(timeframe))) return;
            runOnUiThread(() -> postAlert(symbol, timeframe, side, price));
        }
    }

    private void postAlert(String symbol, String timeframe, String side, double price) {
        if (!("10m".equals(timeframe) || "30m".equals(timeframe))) return;
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
        Intent open = new Intent(this, MainActivity.class);
        open.putExtra("symbol", symbol); open.putExtra("timeframe", timeframe);
        open.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int requestCode = (symbol + timeframe).hashCode() & 0x7fffffff;
        PendingIntent pi = PendingIntent.getActivity(this, requestCode, open,
            PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        String label = side.equals("bullish") ? "Bullish Base retest" : "Bearish Base retest";
        String text = symbol + " • " + timeframe + " • Price: " + price;
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        Notification notification = builder.setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(label)
            .setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text)).setContentIntent(pi)
            .setAutoCancel(true).setPriority(Notification.PRIORITY_HIGH)
            .setDefaults(Notification.DEFAULT_SOUND | Notification.DEFAULT_VIBRATE).build();
        ((NotificationManager)getSystemService(Context.NOTIFICATION_SERVICE)).notify(requestCode, notification);
    }

    @Override public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack(); else super.onBackPressed();
    }
}