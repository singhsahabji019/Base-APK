package com.deltabasealerts.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class AutoTradingEngineTest {
    @Test public void sizesPositionAtTenPercentAvailableBalanceAtOneX() {
        // 10% of INR 10,000 = INR 1,000; each contract notional = 2 INR.
        assertEquals(500L, AutoTradingEngine.calculateContracts(10000, 2000, 0.001, 10000));
    }

    @Test public void rejectsZeroOrInvalidSizingInputs() {
        assertEquals(0L, AutoTradingEngine.calculateContracts(0, 100, 1, 100));
        assertEquals(0L, AutoTradingEngine.calculateContracts(10000, 0, 1, 100));
        assertEquals(0L, AutoTradingEngine.calculateContracts(10000, 100, 0, 100));
        assertEquals(0L, AutoTradingEngine.calculateContracts(Double.NaN, 100, 1, 100));
    }

    @Test public void capsOrderAtProductPositionLimit() {
        assertEquals(12L, AutoTradingEngine.calculateContracts(1000000, 100, 0.001, 12));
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