package com.deltabasealerts.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Delta India perpetual-futures automation.
 * All order mutations are opt-in per environment; both switches default OFF.
 * Unknown contract specifications and mismatched quote/settlement currencies are rejected.
 */
public final class AutoTradingEngine {
    private static final String TAG = "DeltaAutoTrading";
    private static final String PREFS = "delta_auto_trading";
    private static final String HISTORY = "history_";
    private static final String STATE = "state_";
    private static final String ENABLED = "enabled_";
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private static volatile AutoTradingEngine instance;

    private final Context app;
    private final SharedPreferences prefs;

    private AutoTradingEngine(Context context) {
        app = context.getApplicationContext();
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static AutoTradingEngine get(Context context) {
        if (instance == null) synchronized (AutoTradingEngine.class) {
            if (instance == null) instance = new AutoTradingEngine(context);
        }
        return instance;
    }

    public boolean isEnabled(String environment) {
        validateEnvironment(environment);
        return prefs.getBoolean(ENABLED + environment, false);
    }

    public boolean setEnabled(String environment, boolean enabled) {
        validateEnvironment(environment);
        if (enabled && !DeltaApiClient.hasCredentials(app, environment)) return false;
        prefs.edit().putBoolean(ENABLED + environment, enabled).commit();
        if (!enabled) WORK.execute(() -> cancelPendingForEnvironment(environment));
        return true;
    }

    public String getHistory(String environment) {
        validateEnvironment(environment);
        return prefs.getString(HISTORY + environment, "[]");
    }
    public String getDiagnostics(String environment) {
        validateEnvironment(environment);
        return prefs.getString("diagnostics_" + environment, "{}");
    }
    private void diagnostic(String env, String symbol, String timeframe, String stage, String detail) {
        try {
            JSONObject d = new JSONObject();
            d.put("environment", env); d.put("symbol", symbol); d.put("timeframe", timeframe);
            d.put("stage", stage); d.put("detail", detail); d.put("updatedAt", System.currentTimeMillis());
            prefs.edit().putString("diagnostics_" + env, d.toString()).apply();
        } catch (Exception ignored) { }
    }

    public boolean hasActiveState(String environment, String symbol, String timeframe) {
        validateEnvironment(environment);
        return loadState(stateKey(environment, symbol, timeframe)) != null;
    }

    public boolean hasAnyActiveState(String environment) {
        validateEnvironment(environment);
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith(STATE + environment + "_") && loadState(key) != null) return true;
        }
        return false;
    }

    public void onMarketSnapshot(String json) {
        if (json == null || json.length() > 300000) return;
        WORK.execute(() -> {
            try {
                JSONObject event = new JSONObject(json);
                String environment = event.optString("environment", "");
                if (!DeltaApiClient.DEMO.equals(environment) && !DeltaApiClient.LIVE.equals(environment)) return;
                processSnapshot(environment, event);
            } catch (Exception e) {
                try {
                    JSONObject failed = new JSONObject(json);
                    diagnostic(failed.optString("environment", ""), failed.optJSONObject("product") == null ? "" : failed.optJSONObject("product").optString("symbol", ""),
                            failed.optString("timeframe", ""), "ENGINE_ERROR", safeMessage(e));
                } catch (Exception ignored) { }
                Log.w(TAG, "Snapshot rejected: " + safeMessage(e));
            }
        });
    }

    private void processSnapshot(String env, JSONObject event) throws Exception {
        JSONObject product = event.getJSONObject("product");
        JSONObject candle = event.getJSONObject("candle");
        String symbol = product.optString("symbol", "");
        String timeframe = event.optString("timeframe", "");
        long candleTime = candle.optLong("time", 0);
        double close = candle.optDouble("close", Double.NaN);
        if (symbol.isEmpty() || candleTime <= 0 || !Double.isFinite(close) || close <= 0) { diagnostic(env,symbol,timeframe,"DATA_INVALID","Product/candle data is incomplete"); return; }
        if (!("10m".equals(timeframe) || "30m".equals(timeframe))) { diagnostic(env,symbol,timeframe,"TIMEFRAME_SKIPPED","Auto Trading scans only 10m and 30m"); return; }
        int productId = product.optInt("id", 0);
        if (productId <= 0) { diagnostic(env,symbol,timeframe,"PRODUCT_INVALID","Exchange product ID is missing"); return; }
        diagnostic(env,symbol,timeframe,"SCANNING","Checking closed candle, Base reaction and account rules");
        String key = stateKey(env, symbol, timeframe);
        JSONObject state = loadState(key);
        if (state != null) {
            manageExisting(env, key, state, product, candle, event.optJSONArray("zones"), candleTime);
            return;
        }
        if (!isEnabled(env)) { diagnostic(env,symbol,timeframe,"AUTO_OFF","Enable "+env.toUpperCase(Locale.US)+" Auto Trading"); return; }
        if (!isSupportedProduct(product)) { diagnostic(env,symbol,timeframe,"UNSUPPORTED_CONTRACT","Not an operational vanilla perpetual future with matching quote/settlement assets"); return; }
        JSONArray zones = event.optJSONArray("zones");
        if (zones == null) { diagnostic(env,symbol,timeframe,"NO_BASE_DATA","No Base Strategy zones were supplied"); return; }
        JSONObject signal = findEntrySignal(zones, event.optInt("lastIndex", -1));
        if (signal == null) { diagnostic(env,symbol,timeframe,"NO_ENTRY_SIGNAL","No qualifying closed reaction candle inside the Base zone on this 10m/30m candle"); return; }
        if (hasAnyStateForProduct(env, productId)) { diagnostic(env,symbol,timeframe,"EXISTING_TRADE","A tracked trade already exists for this product"); return; }
        // Never take over a manually opened position or an unrelated open order.
        JSONObject existingPosition = fetchPosition(env, productId);
        if (existingPosition != null && existingPosition.optInt("size", 0) != 0) { diagnostic(env,symbol,timeframe,"EXISTING_POSITION","Manual/existing exchange position detected; not taking over"); return; }
        if (hasOpenOrders(env, productId)) { diagnostic(env,symbol,timeframe,"EXISTING_ORDER","An unrelated open order exists for this product"); return; }
        String side = signal.optString("side", "");
        if (!"bullish".equals(side) && !"bearish".equals(side)) { diagnostic(env,symbol,timeframe,"INVALID_SIDE","Signal direction is invalid"); return; }
        double top = signal.optDouble("top", Double.NaN);
        double bottom = signal.optDouble("bottom", Double.NaN);
        if (!Double.isFinite(top) || !Double.isFinite(bottom) || top <= bottom) { diagnostic(env,symbol,timeframe,"INVALID_BASE","Base zone price range is invalid"); return; }

        JSONObject balanceResponse = new JSONObject(DeltaApiClient.request(app, env, "GET", "/v2/wallet/balances", "", ""));
        JSONArray wallets = balanceResponse.optJSONArray("result");
        String marginAsset = product.optJSONObject("settling_asset") == null ? "" : product.optJSONObject("settling_asset").optString("symbol", "");
        String quoteAsset = product.optJSONObject("quoting_asset") == null ? "" : product.optJSONObject("quoting_asset").optString("symbol", "");
        double available = findAvailableBalance(wallets, marginAsset);
        if (!Double.isFinite(available) || available <= 0) { diagnostic(env,symbol,timeframe,"NO_SETTLEMENT_BALANCE","No available balance found in settlement asset: "+marginAsset); return; }
        double contractValue = number(product, "contract_value");
        double tick = number(product, "tick_size");
        double settlementRate = settlementConversionRate(quoteAsset, marginAsset);
        if (contractValue <= 0 || tick <= 0 || !Double.isFinite(settlementRate)) {
            diagnostic(env,symbol,timeframe,"CONTRACT_SPEC_MISSING","Unsupported/missing contract specification or quote-to-settlement conversion: quote="+quoteAsset+", settlement="+marginAsset+", contract_value="+contractValue+", tick_size="+tick); return;
        }
        int sizeLimit = product.optInt("position_size_limit", Integer.MAX_VALUE);
        long size = calculateContracts(available, close, contractValue, settlementRate, sizeLimit);
        if (size < 1 || size > Integer.MAX_VALUE) {
            diagnostic(env,symbol,timeframe,"SIZE_BELOW_MINIMUM","10% of available "+marginAsset+" balance is below one whole contract at 1x; available="+available+" "+marginAsset+", quote="+quoteAsset+", price="+close+", contract_value="+contractValue+", quote_to_settlement_rate="+settlementRate); return;
        }

        String clientId = clientId(env + "|" + symbol + "|" + timeframe + "|" + side + "|" +
                candleTime + "|" + signal.optLong("baseTime", candleTime));
        JSONObject next = new JSONObject();
        next.put("environment", env);
        next.put("symbol", symbol);
        next.put("timeframe", timeframe);
        next.put("productId", productId);
        next.put("side", side);
        next.put("baseTop", top);
        next.put("baseBottom", bottom);
        next.put("baseTime", signal.optLong("baseTime", candleTime));
        next.put("signalTime", candleTime);
        next.put("lastCandleTime", candleTime);
        next.put("entryPrice", close);
        next.put("entrySize", size);
        next.put("waitedCandles", 0);
        next.put("clientOrderId", clientId);
        next.put("status", "ENTRY_SUBMITTING");
        saveState(key, next); // Persist before POST; recover by client_order_id after a timeout.

        try {
            DeltaApiClient.request(app, env, "POST", "/v2/products/" + productId + "/orders/leverage", "",
                    new JSONObject().put("leverage", 1).toString());
        } catch (Exception leverageError) {
            clearState(key);
            diagnostic(env,symbol,timeframe,"LEVERAGE_REJECTED","Exchange rejected 1x leverage: "+safeMessage(leverageError));
            throw leverageError;
        }
        JSONObject orderBody = new JSONObject();
        orderBody.put("product_id", productId);
        orderBody.put("size", size);
        orderBody.put("side", "bullish".equals(side) ? "buy" : "sell");
        orderBody.put("order_type", "limit_order");
        orderBody.put("limit_price", priceString(close, tick));
        orderBody.put("time_in_force", "gtc");
        orderBody.put("post_only", false);
        orderBody.put("reduce_only", false);
        orderBody.put("client_order_id", clientId);
        try {
            JSONObject response = new JSONObject(DeltaApiClient.request(app, env, "POST", "/v2/orders", "", orderBody.toString()));
            JSONObject order = response.optJSONObject("result");
            if (order == null) throw new IllegalStateException("Order response missing result");
            next.put("orderId", order.optLong("id", 0));
            next.put("status", order.optString("state", "open"));
            next.put("entryOrderStatus", order.optString("state", "open"));
            next.put("lastStatus", "Limit entry submitted");
            saveState(key, next);
            diagnostic(env,symbol,timeframe,"ORDER_ACCEPTED","Exchange accepted "+("bullish".equals(side)?"BUY":"SELL")+" LIMIT order. Order ID: "+order.optLong("id",0)+", size: "+size+", price: "+priceString(close,tick));
        } catch (Exception postError) {
            if (isDefinitiveRejection(postError)) {
                clearState(key);
                Log.w(TAG, "Entry order rejected by exchange: " + safeMessage(postError));
                diagnostic(env,symbol,timeframe,"ORDER_REJECTED","Exchange rejected "+("bullish".equals(side)?"BUY":"SELL")+" order: "+safeMessage(postError));
                return;
            }
            try {
                JSONObject recovered = new JSONObject(DeltaApiClient.request(app, env, "GET",
                        "/v2/orders/client_order_id/" + clientId, "", ""));
                JSONObject order = recovered.optJSONObject("result");
                if (order != null) {
                    next.put("orderId", order.optLong("id", 0));
                    next.put("status", order.optString("state", "open"));
                    next.put("lastStatus", "Entry recovered by client order ID");
                    saveState(key, next);
                    return;
                }
            } catch (Exception ignored) { }
            next.put("status", "ENTRY_UNKNOWN");
            next.put("lastStatus", "Entry response uncertain; reconciliation required");
            saveState(key, next);
            diagnostic(env,symbol,timeframe,"ORDER_UNKNOWN","Order uncertain; duplicate prevented and reconciliation pending: "+safeMessage(postError));
            Log.w(TAG, "Entry result uncertain for " + symbol + ": " + safeMessage(postError));
        }
    }

    private void manageExisting(String env, String key, JSONObject state, JSONObject product,
                                JSONObject candle, JSONArray zones, long candleTime) throws Exception {
        int productId = state.optInt("productId", 0);
        if (productId <= 0) return;
        JSONObject position = fetchPosition(env, productId);
        int signedPosition = position == null ? 0 : position.optInt("size", 0);
        String status = state.optString("status", "");
        if ("ENTRY_SUBMITTING".equals(status) || "ENTRY_UNKNOWN".equals(status) ||
                "open".equals(status) || "pending".equals(status) || "closed".equals(status) ||
                "ENTRY_PENDING".equals(status) || "ENTRY_RECONCILE".equals(status)) {
            managePendingEntry(env, key, state, product, candle, zones, candleTime, position, signedPosition);
            return;
        }
        if (signedPosition == 0) {
            if ("EXIT_PENDING".equals(status) || "OPEN".equals(status) || "PARTIAL_OPEN".equals(status)) {
                finishTrade(env, key, state, position);
            } else if ("ENTRY_RECONCILE".equals(status)) {
                state.put("lastStatus", "Filled entry awaiting exchange position reconciliation");
                saveState(key, state);
            } else {
                clearState(key);
            }
            return;
        }
        String side = state.optString("side", "");
        if (("bullish".equals(side) && signedPosition < 0) || ("bearish".equals(side) && signedPosition > 0)) {
            state.put("status", "POSITION_MISMATCH");
            state.put("lastStatus", "Exchange position direction differs; automation paused for this contract");
            saveState(key, state);
            return;
        }
        state.put("actualPositionSize", signedPosition);
        state.put("entryAveragePrice", position.optString("entry_price", state.optString("entryAveragePrice", "")));
        long actualEntryTime = parseExchangeTime(position.optString("created_at", ""));
        if (actualEntryTime > 0) state.put("actualEntryTime", actualEntryTime);
        if ("EXIT_PENDING".equals(status)) {
            if (candleTime > state.optLong("lastExitAttemptCandle", 0)) {
                if (!exitOrderOpenOrUnknown(env, state))
                    submitMarketExit(env, key, state, product, signedPosition, candleTime, state.optString("exitReason", "Exit retry"));
                else {
                    state.put("lastStatus", "Waiting for prior reduce-only market exit to reconcile");
                    saveState(key, state);
                }
            } else saveState(key, state);
            return;
        }
        state.put("status", "OPEN");
        String reason = exitReason(state, candle, zones);
        if (reason != null) {
            submitMarketExit(env, key, state, product, signedPosition, candleTime, reason);
        } else {
            state.put("lastCandleTime", candleTime);
            state.put("lastStatus", "Position reconciled; exit conditions monitored");
            saveState(key, state);
        }
    }

    private void managePendingEntry(String env, String key, JSONObject state, JSONObject product,
                                    JSONObject candle, JSONArray zones, long candleTime,
                                    JSONObject position, int signedPosition) throws Exception {
        if (signedPosition != 0) {
            String side = state.optString("side", "");
            if (("bullish".equals(side) && signedPosition < 0) || ("bearish".equals(side) && signedPosition > 0)) {
                state.put("status", "POSITION_MISMATCH");
                saveState(key, state);
                return;
            }
            state.put("actualPositionSize", signedPosition);
            state.put("entryAveragePrice", position.optString("entry_price", state.optString("entryAveragePrice", "")));
            long actualEntryTime = parseExchangeTime(position.optString("created_at", ""));
            if (actualEntryTime > 0) state.put("actualEntryTime", actualEntryTime);
            String exitReason = exitReason(state, candle, zones);
            if (exitReason != null) {
                if (!cancelEntryIfOpen(env, state)) {
                    state.put("lastStatus", "Exit condition met; cancelling remaining entry quantity before market exit");
                    saveState(key, state);
                    return;
                }
                submitMarketExit(env, key, state, product, signedPosition, candleTime, exitReason);
                return;
            }
        }

        long orderId = state.optLong("orderId", 0);
        JSONObject order = null;
        if (orderId > 0) {
            try {
                JSONObject response = new JSONObject(DeltaApiClient.request(app, env, "GET", "/v2/orders/" + orderId, "", ""));
                order = response.optJSONObject("result");
            } catch (Exception e) {
                // Keep persisted state. A temporary network failure must never trigger a duplicate order.
                state.put("lastStatus", "Order status unavailable; waiting to reconcile");
                saveState(key, state);
                return;
            }
        } else {
            String clientId = state.optString("clientOrderId", "");
            if (!clientId.isEmpty()) {
                try {
                    JSONObject response = new JSONObject(DeltaApiClient.request(app, env, "GET",
                            "/v2/orders/client_order_id/" + clientId, "", ""));
                    order = response.optJSONObject("result");
                    if (order != null) {
                        orderId = order.optLong("id", 0);
                        state.put("orderId", orderId);
                    }
                } catch (Exception e) {
                    state.put("lastStatus", "Recovering entry by client order ID");
                    saveState(key, state);
                    return;
                }
            }
        }

        if (order == null) {
            if (signedPosition != 0 && cancelEntryIfOpen(env, state)) {
                state.put("status", "OPEN");
                state.put("lastStatus", "Position detected; remaining entry cancellation verified");
                saveState(key, state);
            }
            return;
        }
        String orderState = order.optString("state", "");
        state.put("entryOrderStatus", orderState);
        int unfilled = order.optInt("unfilled_size", 0);
        if (unfilled <= 0 || "closed".equals(orderState)) {
            if (signedPosition != 0) {
                state.put("status", "OPEN");
                state.put("lastStatus", "Entry fill verified from exchange position");
                state.put("entryAveragePrice", order.optString("average_fill_price", ""));
                saveState(key, state);
            } else {
                int checks = state.optInt("reconcileChecks", 0);
                if (candleTime > state.optLong("lastCandleTime", 0)) {
                    checks++;
                    state.put("reconcileChecks", checks);
                    state.put("lastCandleTime", candleTime);
                }
                if (checks >= 3) {
                    addHistory(env, state, "ENTRY_FILLED_NO_POSITION",
                            "Order is closed but no open exchange position appeared after three completed candles",
                            Double.NaN, String.valueOf(state.optLong("orderId", 0)));
                    clearState(key);
                } else {
                    state.put("status", "ENTRY_RECONCILE");
                    state.put("lastStatus", "Entry order closed; waiting for exchange position reconciliation " + checks + "/3");
                    saveState(key, state);
                }
            }
            return;
        }
        if ("cancelled".equals(orderState)) {
            if (signedPosition != 0) {
                state.put("status", "OPEN");
                saveState(key, state);
            } else clearState(key);
            return;
        }

        if (!isEnabled(env)) {
            if (!cancelEntryIfOpen(env, state)) {
                state.put("lastStatus", "Auto Trading OFF; pending entry cancellation not yet confirmed");
                saveState(key, state);
                return;
            }
            JSONObject after = fetchPosition(env, state.optInt("productId", 0));
            int afterSize = after == null ? 0 : after.optInt("size", 0);
            if (afterSize != 0) {
                state.put("status", "OPEN");
                state.put("lastStatus", "Entry cancelled after Auto Trading was switched OFF; partial position still managed");
                saveState(key, state);
            } else clearState(key);
            return;
        }

        if (candleTime <= state.optLong("lastCandleTime", 0)) return;
        int waited = state.optInt("waitedCandles", 0) + 1;
        state.put("waitedCandles", waited);
        state.put("lastCandleTime", candleTime);
        if (shouldCancelEntry(waited)) {
            if (!cancelEntryIfOpen(env, state)) {
                state.put("lastStatus", "Three candles elapsed; cancellation not confirmed, retaining state and retrying safely");
                saveState(key, state);
                return;
            }
            JSONObject after = fetchPosition(env, state.optInt("productId", 0));
            int afterSize = after == null ? 0 : after.optInt("size", 0);
            if (afterSize != 0) {
                state.put("status", "OPEN");
                state.put("actualPositionSize", afterSize);
                state.put("lastStatus", "Three completed candles elapsed; unfilled remainder cancelled; filled quantity managed");
                saveState(key, state);
            } else {
                addHistory(env, state, "ENTRY_CANCELLED", "Unfilled after three completed candles", 0, "");
                clearState(key);
            }
            return;
        }
        double close = candle.optDouble("close", Double.NaN);
        double tick = number(product, "tick_size");
        if (!Double.isFinite(close) || close <= 0 || tick <= 0) {
            state.put("lastStatus", "Invalid candle or tick size; entry edit skipped");
            saveState(key, state);
            return;
        }
        JSONObject edit = new JSONObject();
        edit.put("id", orderId);
        edit.put("product_id", state.optInt("productId"));
        edit.put("limit_price", priceString(close, tick));
        edit.put("size", order.optInt("size", state.optInt("entrySize")));
        try {
            DeltaApiClient.request(app, env, "PUT", "/v2/orders", "", edit.toString());
            state.put("lastStatus", "Entry limit updated after completed candle " + waited + "/3");
        } catch (Exception e) {
            state.put("lastStatus", "Entry edit not confirmed; reconciling before next action");
        }
        saveState(key, state);
    }

    private String exitReason(JSONObject state, JSONObject candle, JSONArray zones) {
        String[] sides = new String[zones == null ? 0 : zones.length()];
        double[] tops = new double[sides.length], bottoms = new double[sides.length];
        long[] breakoutTimes = new long[sides.length];
        for (int i = 0; i < sides.length; i++) {
            JSONObject z = zones.optJSONObject(i);
            if (z == null) continue;
            sides[i] = z.optString("side", "");
            tops[i] = z.optDouble("top", Double.NaN);
            bottoms[i] = z.optDouble("bottom", Double.NaN);
            breakoutTimes[i] = z.optLong("breakoutTime", 0);
        }
        return evaluateExitReason(state.optString("side", ""),
                candle.optDouble("close", Double.NaN),
                state.optDouble("baseTop", Double.NaN),
                state.optDouble("baseBottom", Double.NaN),
                sides, tops, bottoms, breakoutTimes, state.optLong("signalTime", 0));
    }

    static String evaluateExitReason(String side, double close, double baseTop, double baseBottom,
                                     String[] zoneSides, double[] zoneTops, double[] zoneBottoms,
                                     long[] breakoutTimes, long signalTime) {
        if (!Double.isFinite(close)) return null;
        if ("bullish".equals(side) && close < baseBottom)
            return "STOP_LOSS: candle closed below the entry Bullish Base low";
        if ("bearish".equals(side) && close > baseTop)
            return "STOP_LOSS: candle closed above the entry Bearish Base high";
        if (zoneSides == null || zoneTops == null || zoneBottoms == null || breakoutTimes == null) return null;
        int count = Math.min(Math.min(zoneSides.length, zoneTops.length),
                Math.min(zoneBottoms.length, breakoutTimes.length));
        for (int i = 0; i < count; i++) {
            if (breakoutTimes[i] <= signalTime) continue;
            if ("bullish".equals(side) && "bearish".equals(zoneSides[i]) && zoneBottoms[i] > baseTop)
                return "PROFIT_BOOKING: a Bearish Base formed above the entry Bullish Base";
            if ("bearish".equals(side) && "bullish".equals(zoneSides[i]) && zoneTops[i] < baseBottom)
                return "PROFIT_BOOKING: a Bullish Base formed below the entry Bearish Base";
        }
        return null;
    }

    static boolean shouldCancelEntry(int completedCandles) { return completedCandles >= 3; }

    private void submitMarketExit(String env, String key, JSONObject state, JSONObject product,
                                  int signedPosition, long candleTime, String reason) throws Exception {
        if (signedPosition == 0) return;
        int productId = state.optInt("productId");
        String exitSide = signedPosition > 0 ? "sell" : "buy";
        String client = clientId("exit|" + env + "|" + productId + "|" + state.optString("signalTime") + "|" + candleTime);
        JSONObject body = new JSONObject();
        body.put("product_id", productId);
        body.put("size", Math.abs(signedPosition));
        body.put("side", exitSide);
        body.put("order_type", "market_order");
        body.put("reduce_only", true);
        body.put("client_order_id", client);
        state.put("status", "EXIT_PENDING");
        state.put("exitReason", reason);
        state.put("lastExitAttemptCandle", candleTime);
        state.put("exitClientOrderId", client);
        saveState(key, state);
        try {
            JSONObject response = new JSONObject(DeltaApiClient.request(app, env, "POST", "/v2/orders", "", body.toString()));
            JSONObject order = response.optJSONObject("result");
            if (order != null) {
                state.put("exitOrderId", order.optLong("id", 0));
                state.put("exitAveragePrice", order.optString("average_fill_price", ""));
            }
            state.put("exitOrderStatus", order == null ? "unknown" : order.optString("state", "unknown"));
            state.put("lastStatus", "Reduce-only Market Exit submitted; fill verification pending");
            saveState(key, state);
        } catch (Exception e) {
            state.put("lastStatus", "Market Exit response uncertain; position reconciliation required");
            saveState(key, state);
            Log.w(TAG, "Exit response uncertain: " + safeMessage(e));
        }
    }

    private boolean exitOrderOpenOrUnknown(String env, JSONObject state) {
        try {
            long id = state.optLong("exitOrderId", 0);
            JSONObject response;
            if (id > 0) {
                response = new JSONObject(DeltaApiClient.request(app, env, "GET", "/v2/orders/" + id, "", ""));
            } else {
                String client = state.optString("exitClientOrderId", "");
                if (client.isEmpty()) return true;
                response = new JSONObject(DeltaApiClient.request(app, env, "GET",
                        "/v2/orders/client_order_id/" + client, "", ""));
            }
            JSONObject order = response.optJSONObject("result");
            if (order == null) return true;
            if (state.optLong("exitOrderId", 0) <= 0) state.put("exitOrderId", order.optLong("id", 0));
            state.put("exitAveragePrice", order.optString("average_fill_price", state.optString("exitAveragePrice", "")));
            saveState(stateKey(env, state.optString("symbol"), state.optString("timeframe")), state);
            String current = order.optString("state", "");
            state.put("exitOrderStatus", current);
            saveState(stateKey(env, state.optString("symbol"), state.optString("timeframe")), state);
            return "open".equals(current) || "pending".equals(current);
        } catch (Exception e) {
            if (isNotFound(e)) return false;
            return true; // Do not duplicate an exit when the previous result is uncertain.
        }
    }

    private boolean cancelEntryIfOpen(String env, JSONObject state) {
        long id = state.optLong("orderId", 0);
        try {
            JSONObject order = null;
            if (id <= 0) {
                String client = state.optString("clientOrderId", "");
                if (client.isEmpty()) return false;
                JSONObject lookup = new JSONObject(DeltaApiClient.request(app, env, "GET",
                        "/v2/orders/client_order_id/" + client, "", ""));
                order = lookup.optJSONObject("result");
                if (order == null) return false;
                id = order.optLong("id", 0);
                state.put("orderId", id);
                saveState(stateKey(env, state.optString("symbol"), state.optString("timeframe")), state);
            }
            if (id <= 0) return false;
            if (order == null) {
                JSONObject lookup = new JSONObject(DeltaApiClient.request(app, env, "GET", "/v2/orders/" + id, "", ""));
                order = lookup.optJSONObject("result");
            }
            if (order == null) return false;
            String current = order.optString("state", "");
            if ("cancelled".equals(current)) return true;
            if ("closed".equals(current) && order.optInt("unfilled_size", 0) <= 0) return false;
            if ("closed".equals(current)) return true;
            JSONObject body = new JSONObject();
            body.put("id", id);
            body.put("product_id", state.optInt("productId"));
            DeltaApiClient.request(app, env, "DELETE", "/v2/orders", "", body.toString());
            JSONObject verify = new JSONObject(DeltaApiClient.request(app, env, "GET", "/v2/orders/" + id, "", ""));
            JSONObject checked = verify.optJSONObject("result");
            return checked != null && ("cancelled".equals(checked.optString("state")) ||
                    "closed".equals(checked.optString("state")));
        } catch (Exception e) {
            if (isNotFound(e)) return true;
            Log.w(TAG, "Entry cancel not confirmed: " + safeMessage(e));
            return false;
        }
    }

    private static boolean isNotFound(Exception e) {
        String message = e.getMessage();
        return message != null && (message.contains("HTTP 404") || message.toLowerCase(Locale.US).contains("not_found"));
    }

    private static boolean isDefinitiveRejection(Exception e) {
        String message = e.getMessage();
        return message != null && (message.contains("HTTP 400") || message.contains("HTTP 401") ||
                message.contains("HTTP 403") || message.contains("HTTP 422"));
    }

    private void cancelPendingForEnvironment(String env) {
        for (String key : prefs.getAll().keySet()) {
            if (!key.startsWith(STATE + env + "_")) continue;
            JSONObject state = loadState(key);
            if (state == null) continue;
            try {
                String status = state.optString("status", "");
                if (status.startsWith("ENTRY_") || "open".equals(status) || "pending".equals(status)) {
                    if (!cancelEntryIfOpen(env, state)) {
                        state.put("lastStatus", "Auto Trading OFF; entry cancellation not confirmed. Position closure is waiting.");
                        saveState(key, state);
                        continue;
                    }
                }
                int productId = state.optInt("productId", 0);
                JSONObject position = fetchPosition(env, productId);
                int signedSize = position == null ? 0 : position.optInt("size", 0);
                if (signedSize == 0) {
                    addHistory(env, state, "CLOSED", "Auto Trading switched OFF; no open position remained", 0, "");
                    clearState(key);
                    continue;
                }
                // Reuse the same reduce-only Market Order path used by strategy exits.
                JSONObject productResponse = new JSONObject(DeltaApiClient.request(app, env, "GET",
                        "/v2/products/" + productId, "", ""));
                JSONObject product = productResponse.optJSONObject("result");
                if (product == null) throw new IllegalStateException("Exchange product details unavailable; position remains open");
                submitMarketExit(env, key, state, product, signedSize, System.currentTimeMillis(),
                        "Background Trading switched OFF");
                state.put("lastStatus", "Trading OFF; reduce-only Market Order submitted. Waiting for exchange confirmation before service shutdown.");
                saveState(key, state);
            } catch (Exception e) {
                try {
                    state.put("lastStatus", "Trading OFF; position NOT confirmed closed: " + safeMessage(e));
                    saveState(key, state);
                } catch (Exception ignored) { }
                Log.e(TAG, "Could not close position after Auto Trading OFF", e);
            }
        }
    }

    private boolean hasAnyStateForProduct(String env, int productId) {
        for (String key : prefs.getAll().keySet()) {
            if (!key.startsWith(STATE + env + "_")) continue;
            JSONObject value = loadState(key);
            if (value != null && value.optInt("productId", -1) == productId) return true;
        }
        return false;
    }

    private boolean hasOpenOrders(String env, int productId) throws Exception {
        JSONObject response = new JSONObject(DeltaApiClient.request(app, env, "GET", "/v2/orders",
                "product_id=" + productId + "&state=open", ""));
        JSONArray rows = response.optJSONArray("result");
        return rows != null && rows.length() > 0;
    }

    private JSONObject fetchPosition(String env, int productId) throws Exception {
        JSONObject response = new JSONObject(DeltaApiClient.request(app, env, "GET",
                "/v2/positions", "product_id=" + productId, ""));
        JSONArray rows = response.optJSONArray("result");
        if (rows == null) return null;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject p = rows.optJSONObject(i);
            if (p != null && p.optInt("product_id", -1) == productId && p.optInt("size", 0) != 0) return p;
        }
        return null;
    }

    private void finishTrade(String env, String key, JSONObject state, JSONObject position) {
        try {
            double pnl = Double.NaN;
            long exitId = state.optLong("exitOrderId", 0);
            if (exitId <= 0 && !state.optString("exitClientOrderId", "").isEmpty()) {
                try {
                    JSONObject recovered = new JSONObject(DeltaApiClient.request(app, env, "GET",
                            "/v2/orders/client_order_id/" + state.optString("exitClientOrderId"), "", ""));
                    JSONObject found = recovered.optJSONObject("result");
                    if (found != null) {
                        exitId = found.optLong("id", 0);
                        state.put("exitOrderId", exitId);
                        state.put("exitAveragePrice", found.optString("average_fill_price", ""));
                    }
                } catch (Exception ignored) { }
            }
            if (exitId > 0) {
                try {
                    JSONObject orderResponse = new JSONObject(DeltaApiClient.request(app, env, "GET",
                            "/v2/orders/" + exitId, "", ""));
                    JSONObject order = orderResponse.optJSONObject("result");
                    if (order != null) {
                        state.put("exitAveragePrice", order.optString("average_fill_price", ""));
                        state.put("exitOrderStatus", order.optString("state", ""));
                    }
                } catch (Exception ignored) { }
                try {
                    JSONObject fillsResponse = new JSONObject(DeltaApiClient.request(app, env, "GET", "/v2/fills",
                            "product_id=" + state.optInt("productId") + "&page_size=100", ""));
                    JSONArray fills = fillsResponse.optJSONArray("result");
                    if (fills != null) for (int i = fills.length() - 1; i >= 0; i--) {
                        JSONObject fill = fills.optJSONObject(i);
                        if (fill == null || !String.valueOf(exitId).equals(fill.optString("order_id", ""))) continue;
                        JSONObject metadata = fill.optJSONObject("meta_data");
                        JSONObject newPosition = metadata == null ? null : metadata.optJSONObject("new_position");
                        if (newPosition != null) {
                            pnl = Double.parseDouble(newPosition.optString("realized_pnl", "NaN"));
                            break;
                        }
                    }
                } catch (Exception ignored) { }
            }
            addHistory(env, state, "CLOSED", state.optString("exitReason", "Position closed externally"),
                    pnl, state.optString("exitOrderId", ""));
            clearState(key);
        } catch (Exception e) {
            Log.w(TAG, "Could not archive trade: " + safeMessage(e));
        }
    }

    private void addHistory(String env, JSONObject state, String result, String reason, double pnl, String exitOrder) throws Exception {
        JSONArray old = new JSONArray(prefs.getString(HISTORY + env, "[]"));
        JSONArray next = new JSONArray();
        JSONObject row = new JSONObject();
        row.put("symbol", state.optString("symbol"));
        row.put("timeframe", state.optString("timeframe"));
        row.put("side", state.optString("side"));
        row.put("entryTime", state.optLong("actualEntryTime", state.optLong("signalTime")));
        row.put("entryPrice", state.optDouble("entryAveragePrice", state.optDouble("entryPrice", 0)));
        row.put("entryOrderId", state.optLong("orderId", 0));
        row.put("entryOrderStatus", state.optString("entryOrderStatus", state.optString("status", "")));
        row.put("exitTime", System.currentTimeMillis() / 1000L);
        row.put("exitOrderId", exitOrder);
        row.put("exitOrderStatus", state.optString("exitOrderStatus", ""));
        row.put("exitPrice", state.optString("exitAveragePrice", ""));
        row.put("result", result);
        row.put("reason", reason);
        if (Double.isFinite(pnl)) row.put("realizedPnl", pnl);
        else row.put("realizedPnl", "Unavailable");
        row.put("stopLossLevel", "bullish".equals(state.optString("side")) ?
                state.optDouble("baseBottom", 0) : state.optDouble("baseTop", 0));
        for (int i = Math.max(0, old.length() - 98); i < old.length(); i++) next.put(old.get(i));
        next.put(row);
        prefs.edit().putString(HISTORY + env, next.toString()).commit();
    }

    private JSONObject findEntrySignal(JSONArray zones, int lastIndex) {
        for (int i = 0; i < zones.length(); i++) {
            JSONObject z = zones.optJSONObject(i);
            if (z != null && lastIndex >= 0 && z.optInt("reactionIndex", -1) == lastIndex) return z;
        }
        return null;
    }

    static double findAvailableBalance(JSONArray wallets, String assetSymbol) {
        if (wallets == null || assetSymbol == null || assetSymbol.trim().isEmpty()) return Double.NaN;
        for (int i = 0; i < wallets.length(); i++) {
            JSONObject w = wallets.optJSONObject(i);
            if (w != null && assetSymbol.equalsIgnoreCase(w.optString("asset_symbol", "")))
                return w.optDouble("available_balance", Double.NaN);
        }
        return Double.NaN;
    }

    static boolean isSupportedProduct(JSONObject p) {
        JSONObject quote = p.optJSONObject("quoting_asset");
        JSONObject settle = p.optJSONObject("settling_asset");
        String quoteSymbol = quote == null ? "" : quote.optString("symbol", "").toUpperCase(Locale.US);
        String settleSymbol = settle == null ? "" : settle.optString("symbol", "").toUpperCase(Locale.US);
        boolean supportedCurrencyPair = quoteSymbol.equals(settleSymbol) ||
                ("USD".equals(quoteSymbol) && "INR".equals(settleSymbol));
        return p.optInt("id", 0) > 0 &&
                "live".equals(p.optString("state")) &&
                "operational".equals(p.optString("trading_status")) &&
                "perpetual_futures".equals(p.optString("contract_type")) &&
                "vanilla".equals(p.optString("notional_type")) &&
                !p.optBoolean("is_quanto", true) &&
                !quoteSymbol.isEmpty() && !settleSymbol.isEmpty() && supportedCurrencyPair &&
                !p.optString("contract_unit_currency", "").isEmpty() &&
                number(p, "contract_value") > 0 && number(p, "tick_size") > 0;
    }

    static double settlementConversionRate(String quoteAsset, String settlementAsset) {
        if (quoteAsset == null || settlementAsset == null) return Double.NaN;
        String quote = quoteAsset.trim().toUpperCase(Locale.US);
        String settle = settlementAsset.trim().toUpperCase(Locale.US);
        if (quote.isEmpty() || settle.isEmpty()) return Double.NaN;
        if (quote.equals(settle)) return 1.0;
        // Delta India USD-quoted perpetual contracts settle in INR. Keep the
        // previously specified display/conversion rate consistent across sizing and UI.
        if ("USD".equals(quote) && "INR".equals(settle)) return 85.0;
        return Double.NaN;
    }

    private JSONObject loadState(String key) {
        String raw = prefs.getString(key, null);
        if (raw == null) return null;
        try { return new JSONObject(raw); } catch (Exception e) { return null; }
    }
    private void saveState(String key, JSONObject state) { prefs.edit().putString(key, state.toString()).commit(); }
    private void clearState(String key) { prefs.edit().remove(key).commit(); }
    private String stateKey(String env, String symbol, String tf) {
        return STATE + env + "_" + symbol.replaceAll("[^A-Za-z0-9_-]", "_") + "_" + tf;
    }
    private static long parseExchangeTime(String value) {
        if (value == null || value.isEmpty()) return 0;
        try { return java.time.Instant.parse(value).getEpochSecond(); }
        catch (Exception e) { return 0; }
    }
    private static double number(JSONObject object, String field) {
        try { return Double.parseDouble(object.optString(field, "NaN")); }
        catch (Exception e) { return Double.NaN; }
    }
    static long calculateContracts(double availableBalance, double price, double contractValue,
                                   double quoteToSettlementRate, int positionSizeLimit) {
        if (!Double.isFinite(availableBalance) || !Double.isFinite(price) || !Double.isFinite(contractValue) ||
                !Double.isFinite(quoteToSettlementRate) || availableBalance <= 0 || price <= 0 ||
                contractValue <= 0 || quoteToSettlementRate <= 0 || positionSizeLimit < 1) return 0;
        // contract_value is expressed in contract_unit_currency; price × value
        // gives quote-asset notional. Convert that into the wallet settlement asset.
        double notionalPerContract = price * contractValue * quoteToSettlementRate;
        if (!Double.isFinite(notionalPerContract) || notionalPerContract <= 0) return 0;
        double contracts = Math.floor((availableBalance * 0.10) / notionalPerContract);
        if (!Double.isFinite(contracts) || contracts < 1) return 0;
        return (long)Math.min(contracts, positionSizeLimit);
    }

    static String priceString(double price, double tick) {
        BigDecimal p = BigDecimal.valueOf(price), t = BigDecimal.valueOf(tick);
        return p.divide(t, 0, RoundingMode.HALF_UP).multiply(t).stripTrailingZeros().toPlainString();
    }
    private static String clientId(String raw) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 16; i++) b.append(String.format(Locale.US, "%02x", hash[i] & 0xff));
        return b.toString();
    }
    private static void validateEnvironment(String env) {
        if (!DeltaApiClient.DEMO.equals(env) && !DeltaApiClient.LIVE.equals(env))
            throw new IllegalArgumentException("Unknown trading environment");
    }
    private static String safeMessage(Exception e) {
        String m = e.getMessage();
        return m == null ? e.getClass().getSimpleName() : m.replaceAll("(?i)(api.?key|signature|secret)[^, ]*", "[redacted]");
    }
}