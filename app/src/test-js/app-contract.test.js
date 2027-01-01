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
for (const id of ["chart","prev","next","play","tf","ema","flip","apiSetup","apiPanel","apiEnvironment","saveApi","checkApi","clearApi"])
  assert.ok(html.includes('id="' + id + '"'), "Missing UI element: " + id);
const monitor = read("app/src/main/assets/monitor.html");
assert.ok(monitor.includes("emit(p.symbol,'10m',600"), "10m alert scan missing");
assert.ok(monitor.includes("emit(p.symbol,'30m',1800"), "30m alert scan missing");
assert.ok(monitor.includes("last.close<=e50"), "Bullish EMA50 filter missing");
assert.ok(monitor.includes("last.close>=e50"), "Bearish EMA50 filter missing");
const manifest = read("app/src/main/AndroidManifest.xml");
assert.ok(manifest.includes("FOREGROUND_SERVICE_DATA_SYNC"), "Foreground service permission missing");
assert.ok(manifest.includes("MarketMonitorService"), "Market monitor service not declared");
const java = read("app/src/main/java/com/deltabasealerts/app/MainActivity.java");
assert.ok(java.includes("file:///android_asset/index.html"), "Main chart asset not loaded");
assert.ok(java.includes('"10m".equals(timeframe) || "30m".equals(timeframe)'), "Notification timeframe guard missing");
const engine = read("app/src/main/java/com/deltabasealerts/app/AutoTradingEngine.java");
for (const token of ["setEnabled","ENTRY_UNKNOWN","shouldCancelEntry","reduce_only","market_order","hasAnyStateForProduct","availableBalance * 0.10","leverage","EXIT_PENDING","STOP_LOSS","PROFIT_BOOKING","realizedPnl"])
  assert.ok(engine.includes(token), "Auto Trading engine contract missing: " + token);
const activity = read("app/src/main/java/com/deltabasealerts/app/MainActivity.java");
for (const token of ["setAutoTradingEnabled","isAutoTradingEnabled","getAutoTradingHistory"])
  assert.ok(activity.includes(token), "Auto Trading UI bridge missing: " + token);
const service = read("app/src/main/java/com/deltabasealerts/app/MarketMonitorService.java");
assert.ok(service.includes("onMarketSnapshot") && service.includes("shouldMonitorAutoTrading"), "Market monitor to engine bridge missing");
assert.ok(html.includes('id="demoAuto"') && html.includes('id="liveAuto"') && html.includes('id="tradeHistory"'), "Demo/Live controls or history UI missing");
assert.ok(monitor.includes("MonitorBridge.onMarketSnapshot") && monitor.includes("breakoutTime"), "Completed candle snapshots missing");
assert.ok(monitor.includes("candleCache") && monitor.includes("SCAN_WORKERS=5"), "Cached higher-concurrency market scan missing");
assert.ok(monitor.includes("contract_unit_currency:p.contract_unit_currency"), "Contract unit currency must reach the trading engine");
assert.ok(!monitor.includes("await sleep(250)"), "Per-symbol scanner delay should be removed");
assert.ok(engine.includes('"USD".equals(quoteSymbol) && "INR".equals(settleSymbol)'), "Delta India USD-quoted/INR-settled contracts must be eligible");
assert.ok(engine.includes("settlementConversionRate") && engine.includes("quoteToSettlementRate"), "INR settlement conversion must be applied to contract sizing");
const gradle = read("app/build.gradle");
assert.ok(gradle.includes("com.deltabasealerts.app.v3") && gradle.includes("versionName '1.0.6'"), "New APK must have unique package/version");
assert.ok(manifest.includes("v1.0.6 - Speed &amp; Order Fix") || manifest.includes("v1.0.6 - Speed & Order Fix"), "New APK display name missing");
const api = read("app/src/main/java/com/deltabasealerts/app/DeltaApiClient.java");
for (const token of ["AndroidKeyStore","AES/GCM/NoPadding","HmacSHA256","cdn-ind.testnet.deltaex.org","api.india.delta.exchange"])
  assert.ok(api.includes(token), "API client security/environment contract missing: " + token);
console.log("App contract checks passed (UI, JavaScript syntax, 10m/30m alerts, manifest, secure API transport).");
