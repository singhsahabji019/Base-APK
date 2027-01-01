"use strict";
const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");
const path = require("node:path");
const root = path.resolve(__dirname, "../../..");
function read(p) { return fs.readFileSync(path.join(root, p), "utf8"); }
function checkInlineScripts(file) {
  const html = read(file);
  const scripts = [...html.matchAll(/<script(?:\\s[^>]*)?>([\\s\\S]*?)<\\/script>/gi)]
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
assert.ok(java.includes('file:///android_asset/index.html'), "Main chart asset not loaded");
assert.ok(java.includes('"10m".equals(timeframe) || "30m".equals(timeframe)'), "Notification timeframe guard missing");
const api = read("app/src/main/java/com/deltabasealerts/app/DeltaApiClient.java");
for (const token of ["AndroidKeyStore","AES/GCM/NoPadding","HmacSHA256","cdn-ind.testnet.deltaex.org","api.india.delta.exchange"])
  assert.ok(api.includes(token), "API client security/environment contract missing: " + token);
assert.ok(!/class\\s+AutoTradingEngine/.test(java), "Unexpected engine in MainActivity source");
console.log("App contract checks passed (UI, JS syntax, 10m/30m alerts, manifest, secure API transport).");
