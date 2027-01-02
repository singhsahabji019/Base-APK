"use strict";
const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");
const path = require("node:path");
const root = path.resolve(__dirname, "../../..");
function read(p) { return fs.readFileSync(path.join(root, p), "utf8"); }
function checkInlineScripts(file) {
  const html = read(file);
  const scripts = [...html.matchAll(/<script(?:\s[^>]*)?>([\s\S]*?)<\/script>/gi)]
    .map(m => m[1]).filter(s => s.trim());
  assert.ok(scripts.length, file + " should contain inline JavaScript");
  scripts.forEach((source, i) => new vm.Script(source, { filename: file + "#script" + i }));
}
checkInlineScripts("app/src/main/assets/index.html");
checkInlineScripts("app/src/main/assets/monitor.html");
const html = read("app/src/main/assets/index.html");
for (const id of ["chart","tf","ema","reset","coinSearch","suggestions","apiSetup","apiPanel","apiEnvironment","saveApi","checkApi","clearApi"])
  assert.ok(html.includes('id="' + id + '"'), "Missing UI element: " + id);
const monitor = read("app/src/main/assets/monitor.html");
assert.ok(monitor.includes("emit(p.symbol,'10m',600"), "10m alert scan missing");
assert.ok(!monitor.includes("emit(p.symbol,'30m',1800"), "30m alerts must be disabled");
assert.ok(monitor.includes("last.close<=e50"), "Bullish EMA50 filter missing");
assert.ok(monitor.includes("last.close>=e50"), "Bearish EMA50 filter missing");
assert.ok(monitor.includes("bullishEmaStack=e9>e21&&e21>e50"), "Buy alerts must require EMA9 > EMA21 > EMA50");
assert.ok(monitor.includes("bearishEmaStack=e9<e21&&e21<e50"), "Sell alerts must require EMA9 < EMA21 < EMA50");
assert.ok(monitor.includes("!bullishEmaStack||last.close<=e50"), "Buy EMA stack and EMA50 price filters must both apply");
assert.ok(monitor.includes("!bearishEmaStack||last.close>=e50"), "Sell EMA stack and EMA50 price filters must both apply");
const manifest = read("app/src/main/AndroidManifest.xml");
assert.ok(manifest.includes("FOREGROUND_SERVICE_DATA_SYNC"), "Foreground service permission missing");
assert.ok(manifest.includes("MarketMonitorService"), "Market monitor service not declared");
const java = read("app/src/main/java/com/deltabasealerts/app/MainActivity.java");
assert.ok(java.includes("file:///android_asset/index.html"), "Main chart asset not loaded");
assert.ok(java.includes("setDefaults(0).setSound(null)"), "MainActivity notifications must be silent");
assert.ok(java.includes('!"10m".equals(timeframe)'), "Notification timeframe must be restricted to 10m");
const engine = read("app/src/main/java/com/deltabasealerts/app/AutoTradingEngine.java");
for (const token of ["setEnabled","ENTRY_UNKNOWN","shouldCancelEntry","reduce_only","market_order","hasAnyStateForProduct","availableBalance * 0.10","leverage","EXIT_PENDING","STOP_LOSS","PROFIT_BOOKING","realizedPnl"])
  assert.ok(engine.includes(token), "Auto Trading engine contract missing: " + token);
const activity = read("app/src/main/java/com/deltabasealerts/app/MainActivity.java");
for (const token of ["setAutoTradingEnabled","isAutoTradingEnabled","getAutoTradingHistory"])
  assert.ok(activity.includes(token), "Auto Trading UI bridge missing: " + token);
const service = read("app/src/main/java/com/deltabasealerts/app/MarketMonitorService.java");
assert.ok(service.includes("onMarketSnapshot") && service.includes("shouldMonitorAutoTrading"), "Market monitor to engine bridge missing");
assert.ok(service.includes("alerts.enableVibration(false)") && service.includes("setDefaults(0).setSound(null)"), "Strategy notifications must have no sound or vibration");
for (const id of ["prev","next","playPause","ema","reset","flip","tf","coinSearch"])
  assert.ok(html.includes('id="' + id + '"'), "Missing chart control: " + id);
assert.ok(html.includes('id="tradebar"'), "Trading control container must be identifiable and hidden in Notifications mode");
assert.ok(html.includes("body[data-app-mode='notifications'] .tradebar"), "Trading controls must be hidden in Notifications mode");
assert.ok(html.includes("transition:transform .26s cubic-bezier"), "Chart toggles must animate when pressed");
assert.ok(html.includes("tf='10m'"), "Chart must open at 10m by default");
for (const period of [200,100,50,31,21,9,5]) assert.ok(html.includes("period:"+period), "Missing EMA "+period);
assert.ok(html.includes("period:5,color:'#f44336'"), "5 EMA must be red");
assert.ok(html.includes("function selectCoin") && html.includes("chart.timeScale().fitContent()"), "Coin search selection and chart reset missing");
assert.ok(monitor.includes("MonitorBridge.onMarketSnapshot") && monitor.includes("breakoutTime"), "Completed candle snapshots missing");
const api = read("app/src/main/java/com/deltabasealerts/app/DeltaApiClient.java");
for (const token of ["AndroidKeyStore","AES/GCM/NoPadding","HmacSHA256","cdn-ind.testnet.deltaex.org","api.india.delta.exchange"])
  assert.ok(api.includes(token), "API client security/environment contract missing: " + token);
assert.ok(monitor.includes("loopDemoTrading") && monitor.includes("loopLiveNotifications"), "Demo and Live scanners must run independently");
assert.ok(monitor.includes("publishDemoStatus") && monitor.includes("demoRejectedProducts"), "Demo catalogue diagnostics must publish raw/eligible/rejected counts");
assert.ok(monitor.includes("demoRequestWatchdog") && monitor.includes("no response from testnet /v2/products"), "Demo catalogue timeout/retry watchdog missing");
assert.ok(api.includes("PUBLIC_IO") && api.includes("PUBLIC_IO.execute"), "Public Demo catalogue requests must not be blocked by private trading API queue");
assert.ok(api.includes("attempt <= 3") && api.includes("Demo catalogue failed after 3 attempts"), "Demo catalogue must retry and report precise failure diagnostics");
assert.ok(api.includes("getResponseCode") && api.includes("HTTP "), "Demo catalogue HTTP response diagnostics missing");
assert.ok(service.includes("reportDemoCatalogueStatus"), "Native Demo catalogue diagnostics bridge missing");
console.log("App contract checks passed (UI, JavaScript syntax, 10m-only alerts, independent scanners, Demo catalogue diagnostics, manifest, secure API transport).");
