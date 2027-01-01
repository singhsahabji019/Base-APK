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

    @Test public void roundsLimitPriceToTick() {
        assertEquals("100", AutoTradingEngine.priceString(100.24, 0.5));
        assertEquals("100.5", AutoTradingEngine.priceString(100.26, 0.5));
        assertEquals("101", AutoTradingEngine.priceString(100.75, 0.5));
    }
}