package com.deltabasealerts.app;

import android.app.*;
import android.content.*;
import android.os.*;
import android.webkit.*;
import android.Manifest;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.media.AudioAttributes;

public class MarketMonitorService extends Service {
    private static final String STATUS = "market_monitor_status";
    private static final String ALERTS = "base_strategy_alerts_silent_v150";
    private static final String[] ALERT_TIMEFRAMES = {"10m"};
    private WebView monitor;
    private PowerManager.WakeLock wakeLock;
    private Handler handler;
    private Runnable renewWakeLock;

    @Override public void onCreate() {
        super.onCreate();
        createChannels();
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 900, open,
            PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, STATUS) : new Notification.Builder(this);
        startForeground(900, builder.setSmallIcon(android.R.drawable.ic_menu_view).setContentTitle("Delta Base Alerts")
            .setContentText("Background monitoring • Alerts: 10m only").setContentIntent(pi).setOngoing(true).build());
        PowerManager pm = (PowerManager)getSystemService(POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, getPackageName() + ":MarketMonitor");
            wakeLock.setReferenceCounted(false); acquireWakeLock();
            handler = new Handler(Looper.getMainLooper());
            renewWakeLock = new Runnable() { @Override public void run() { acquireWakeLock(); if (handler != null) handler.postDelayed(this, 8 * 60 * 1000L); } };
            handler.postDelayed(renewWakeLock, 8 * 60 * 1000L);
        }
        monitor = new WebView(getApplicationContext());
        WebSettings settings = monitor.getSettings();
        settings.setJavaScriptEnabled(true); settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true); settings.setAllowFileAccessFromFileURLs(true); settings.setAllowUniversalAccessFromFileURLs(true);
        monitor.setWebViewClient(new WebViewClient());
        monitor.addJavascriptInterface(new Bridge(), "MonitorBridge");
        monitor.onResume(); monitor.resumeTimers(); monitor.loadUrl("file:///android_asset/monitor.html");
    }

    private void acquireWakeLock() { if (wakeLock != null && !wakeLock.isHeld()) wakeLock.acquire(9 * 60 * 1000L); }

    private void createChannels() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager)getSystemService(NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(STATUS, "Market monitoring", NotificationManager.IMPORTANCE_LOW));
            if (BuildConfig.APP_MODE.equals("notifications")) {
            NotificationChannel alerts = new NotificationChannel(ALERTS, "Base Strategy Alerts (silent, 10m only)", NotificationManager.IMPORTANCE_HIGH);
            alerts.setDescription("Bullish and bearish Base retest notifications from completed 10-minute candles only.");
            alerts.enableVibration(false);
            alerts.setSound(null, null);
            nm.createNotificationChannel(alerts);
            }
        }
    }

    class Bridge {
        @JavascriptInterface public String getAppMode() { return BuildConfig.APP_MODE; }
        @JavascriptInterface public boolean shouldMonitorAutoTrading(String environment, String symbol, String timeframe) {
            try {
                AutoTradingEngine engine = AutoTradingEngine.get(getApplicationContext());
                return engine.isEnabled(environment) || engine.hasActiveState(environment, symbol, timeframe);
            } catch (Exception e) { return false; }
        }
        @JavascriptInterface public boolean hasDemoTradingCredentials() {
            return DeltaApiClient.hasCredentials(getApplicationContext(), DeltaApiClient.DEMO);
        }
        @JavascriptInterface public void loadTradingProducts(String environment) {
            if (!DeltaApiClient.DEMO.equals(environment)) return;
            // Public Demo product catalogue: independent from private trading credentials.
            DeltaApiClient.requestPublicAsync(environment, "/v2/products", (json, error) -> {
                deliverTradingProducts(environment, json, error);
            });
        }
        private void deliverTradingProducts(String environment, String json, String error) {
                if (monitor == null) return;
                String env = org.json.JSONObject.quote(environment);
                String payload = json == null ? "null" : org.json.JSONObject.quote(json);
                String err = error == null ? "null" : org.json.JSONObject.quote(error);
                monitor.post(() -> {
                    if (monitor != null) monitor.evaluateJavascript("window.onTradingProducts && window.onTradingProducts(" + env + "," + payload + "," + err + ")", null);
                });
        }
        @JavascriptInterface public void onMarketSnapshot(String payload) {
            if (BuildConfig.APP_MODE.equals("trader")) AutoTradingEngine.get(getApplicationContext()).onMarketSnapshot(payload);
        }
        @JavascriptInterface public void reportScanStatus(int products, int tradingProducts, int errors, String demoError) {
            org.json.JSONObject status;
            try { status = new org.json.JSONObject(getSharedPreferences("market_monitor", MODE_PRIVATE).getString("scan_status", "{}")); } catch (Exception ignored) { status = new org.json.JSONObject(); }
            try { status.put("liveNotificationProducts", products); status.put("demoTradingProducts", tradingProducts); status.put("products", tradingProducts); status.put("errors", errors); status.put("demoError", demoError == null ? "" : demoError); status.put("updatedAt", System.currentTimeMillis()); }
            catch (Exception ignored) { }
            getSharedPreferences("market_monitor", MODE_PRIVATE).edit().putString("scan_status", status.toString()).apply();
        }
        @JavascriptInterface public void reportDemoCatalogueStatus(int raw, int eligible, int rejected, String error) {
            org.json.JSONObject status;
            try { status = new org.json.JSONObject(getSharedPreferences("market_monitor", MODE_PRIVATE).getString("scan_status", "{}")); } catch (Exception ignored) { status = new org.json.JSONObject(); }
            try { status.put("demoRawProducts", raw); status.put("demoTradingProducts", eligible); status.put("demoRejectedProducts", rejected); status.put("demoError", error == null ? "" : error); status.put("updatedAt", System.currentTimeMillis()); }
            catch (Exception ignored) { }
            getSharedPreferences("market_monitor", MODE_PRIVATE).edit().putString("scan_status", status.toString()).apply();
        }
        @JavascriptInterface public void showAlert(String symbol, String timeframe, String side, double price) {
            if (!BuildConfig.APP_MODE.equals("notifications") || symbol == null || timeframe == null || side == null || !"10m".equals(timeframe)) return;
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
            Intent i = new Intent(MarketMonitorService.this, MainActivity.class);
            i.putExtra("symbol", symbol); i.putExtra("timeframe", timeframe);
            i.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int id = (symbol + timeframe + side).hashCode() & 0x7fffffff;
            PendingIntent pi = PendingIntent.getActivity(MarketMonitorService.this, id, i,
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
            String title = (side.equals("bullish") ? "Bullish Base retest • " : "Bearish Base retest • ") + timeframe;
            String body = symbol + " • " + timeframe + " • Price: " + price;
            Notification n = new Notification.Builder(MarketMonitorService.this, ALERTS)
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title).setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body)).setContentIntent(pi).setAutoCancel(true)
                .setDefaults(0).setSound(null).build();
            ((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).notify(id, n);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) { return START_STICKY; }
    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public void onTaskRemoved(Intent rootIntent) { super.onTaskRemoved(rootIntent); }
    @Override public void onDestroy() {
        if (handler != null && renewWakeLock != null) handler.removeCallbacks(renewWakeLock);
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (monitor != null) { monitor.stopLoading(); monitor.removeJavascriptInterface("MonitorBridge"); monitor.destroy(); monitor = null; }
        super.onDestroy();
    }
}