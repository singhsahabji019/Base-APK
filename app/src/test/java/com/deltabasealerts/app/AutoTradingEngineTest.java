package com.deltabasealerts.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class AutoTradingEngineTest {
    @Test public void sizesPositionAtTenPercentAvailableBalanceAtOneX() {
        // 10% of INR 10,000 = INR 1,000; each contract notional = 2 INR.
        assertEquals(5L, AutoTradingEngine.calculateContracts(10000, 2000, 0.001, 85, 10000));
    }

    @Test public void readsAvailableBalanceFromProductSettlementCurrency() throws Exception {
        org.json.JSONArray wallets = new org.json.JSONArray()
                .put(new org.json.JSONObject().put("asset_symbol", "USD").put("available_balance", "100"))
                .put(new org.json.JSONObject().put("asset_symbol", "INR").put("available_balance", "0"));
        assertEquals(100.0, AutoTradingEngine.findAvailableBalance(wallets, "USD"), 0.000001);
        assertEquals(0.0, AutoTradingEngine.findAvailableBalance(wallets, "INR"), 0.000001);
        assertTrue(Double.isNaN(AutoTradingEngine.findAvailableBalance(wallets, "BTC")));
    }

    @Test public void acceptsUsdSettledVanillaPerpetualProducts() throws Exception {
        org.json.JSONObject product = new org.json.JSONObject()
                .put("id", 123).put("state", "live").put("trading_status", "operational")
                .put("contract_type", "perpetual_futures").put("notional_type", "vanilla")
                .put("is_quanto", false)
                .put("contract_unit_currency", "BTC").put("contract_value", "0.001").put("tick_size", "0.5")
                .put("quoting_asset", new org.json.JSONObject().put("symbol", "USD"))
                .put("settling_asset", new org.json.JSONObject().put("symbol", "USD"));
        assertTrue(AutoTradingEngine.isSupportedProduct(product));
    }

    @Test public void acceptsDeltaIndiaUsdQuotedInrSettledPerpetualProducts() throws Exception {
        org.json.JSONObject product = new org.json.JSONObject()
                .put("id", 27).put("state", "live").put("trading_status", "operational")
                .put("contract_type", "perpetual_futures").put("notional_type", "vanilla")
                .put("is_quanto", false).put("contract_unit_currency", "BTC")
                .put("contract_value", "0.001").put("tick_size", "0.5")
                .put("quoting_asset", new org.json.JSONObject().put("symbol", "USD"))
                .put("settling_asset", new org.json.JSONObject().put("symbol", "INR"));
        assertTrue(AutoTradingEngine.isSupportedProduct(product));
        assertEquals(85.0, AutoTradingEngine.settlementConversionRate("USD", "INR"), 0.000001);
    }

    @Test public void rejectsUnsupportedCurrencyPairOrQuantoProducts() throws Exception {
        org.json.JSONObject product = new org.json.JSONObject()
                .put("id", 123).put("state", "live").put("trading_status", "operational")
                .put("contract_type", "perpetual_futures").put("notional_type", "vanilla")
                .put("is_quanto", false).put("contract_unit_currency", "BTC")
                .put("contract_value", "0.001").put("tick_size", "0.5")
                .put("quoting_asset", new org.json.JSONObject().put("symbol", "BUSD"))
                .put("settling_asset", new org.json.JSONObject().put("symbol", "USD"));
        assertFalse(AutoTradingEngine.isSupportedProduct(product));
        product.put("quoting_asset", new org.json.JSONObject().put("symbol", "USD"));
        product.put("is_quanto", true);
        assertFalse(AutoTradingEngine.isSupportedProduct(product));
    }

    @Test public void sizesTenPercentInrBalanceViaFixedUsdEquivalent() {
        // ₹8,500 available is represented as USD 100 by Delta India; 10% = USD 10 = ₹850.
        assertEquals(50L, AutoTradingEngine.calculateContracts(100, 200, 0.001, 1, 10000));
        assertEquals(1.0, AutoTradingEngine.settlementConversionRate("USD", "USD"), 0.000001);
        assertTrue(Double.isNaN(AutoTradingEngine.settlementConversionRate("BTC", "INR")));
    }

    @Test public void rejectsZeroOrInvalidSizingInputs() {
        assertEquals(0L, AutoTradingEngine.calculateContracts(0, 100, 1, 1, 100));
        assertEquals(0L, AutoTradingEngine.calculateContracts(10000, 0, 1, 1, 100));
        assertEquals(0L, AutoTradingEngine.calculateContracts(10000, 100, 0, 1, 100));
        assertEquals(0L, AutoTradingEngine.calculateContracts(Double.NaN, 100, 1, 1, 100));
    }

    @Test public void capsOrderAtProductPositionLimit() {
        assertEquals(12L, AutoTradingEngine.calculateContracts(1000000, 100, 0.001, 1, 12));
    }

    @Test public void cancelsEntryOnlyAfterThirdCompletedCandle() {
        assertFalse(AutoTradingEngine.shouldCancelEntry(1));
        assertFalse(AutoTradingEngine.shouldCancelEntry(2));
        assertTrue(AutoTradingEngine.shouldCancelEntry(3));
    }

    @Test public void bullishStopLossUsesExactEntryBaseLow() {
        String reason = AutoTradingEngine.evaluateExitReason("bullish", 94, 100, 95,
                new String[0], new double[0], new double[0], new long[0], 1000);
        assertTrue(reason.startsWith("STOP_LOSS"));
    }

    @Test public void bearishStopLossUsesExactEntryBaseHigh() {
        String reason = AutoTradingEngine.evaluateExitReason("bearish", 106, 105, 100,
                new String[0], new double[0], new double[0], new long[0], 1000);
        assertTrue(reason.startsWith("STOP_LOSS"));
    }

    @Test public void bullishTradeBooksProfitOnNewBearishBaseAboveEntry() {
        String reason = AutoTradingEngine.evaluateExitReason("bullish", 110, 100, 95,
                new String[]{"bearish"}, new double[]{115}, new double[]{108}, new long[]{1200}, 1000);
        assertTrue(reason.startsWith("PROFIT_BOOKING"));
    }

    @Test public void ignoresOppositeBaseThatPredatesEntryOrIsNotAbove() {
        assertNull(AutoTradingEngine.evaluateExitReason("bullish", 110, 100, 95,
                new String[]{"bearish"}, new double[]{115}, new double[]{108}, new long[]{900}, 1000));
        assertNull(AutoTradingEngine.evaluateExitReason("bullish", 110, 100, 95,
                new String[]{"bearish"}, new double[]{99}, new double[]{98}, new long[]{1200}, 1000));
    }

    @Test public void bearishTradeBooksProfitOnNewBullishBaseBelowEntry() {
        String reason = AutoTradingEngine.evaluateExitReason("bearish", 90, 105, 100,
                new String[]{"bullish"}, new double[]{97}, new double[]{92}, new long[]{1200}, 1000);
        assertTrue(reason.startsWith("PROFIT_BOOKING"));
    }

    @Test public void roundsLimitPriceToTick() {
        assertEquals("100", AutoTradingEngine.priceString(100.24, 0.5));
        assertEquals("100.5", AutoTradingEngine.priceString(100.26, 0.5));
        assertEquals("101", AutoTradingEngine.priceString(100.75, 0.5));
    }
}