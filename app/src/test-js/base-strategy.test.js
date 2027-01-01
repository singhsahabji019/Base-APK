"use strict";
const assert = require("node:assert/strict");
require("../main/assets/base-strategy.js");
const { findBases, closedCandles } = globalThis.BaseStrategy;
const c = (time, open, high, low, close) => ({time, open, high, low, close});

// Most recent completed candle can confirm a breakout; no extra bar is required.
{
  const bars = [c(0,10,11,8,9), c(300,11,13,9,12)];
  const zones = findBases(bars, "bullish");
  assert.ok(zones.some(z => z.baseIndex === 0 && z.breakoutIndex === 1));
}
// A pre-breakout low through the bullish base invalidates that candidate.
{
  const bars = [c(0,10,11,8,9), c(300,9,10,7.9,9), c(600,11,13,9,12)];
  assert.equal(findBases(bars, "bullish").some(z => z.baseIndex === 0), false);
}
// Bearish breakout is the exact inverse and uses Open-to-High as its zone.
{
  const bars = [c(0,10,12,9,11), c(300,9,10,7,8)];
  const z = findBases(bars, "bearish").find(x => x.baseIndex === 0);
  assert.ok(z);
  assert.equal(z.top, 12);
  assert.equal(z.bottom, 10);
  assert.equal(z.breakoutIndex, 1);
}
// The lowest bullish breakout is selected; reaction must occur after it.
{
  const bars = [
    c(0,10,11,8,9),
    c(300,11,13,9.5,12),
    c(600,11,13,8.5,12),
    c(900,9,10,8.8,9.5)
  ];
  const z = findBases(bars, "bullish").find(x => x.baseIndex === 0);
  assert.ok(z);
  assert.equal(z.breakoutIndex, 2);
  assert.equal(z.reactionIndex, 3);
}
// An unfinished candle is excluded until its full interval has elapsed.
{
  const bars = [c(0,1,2,0.5,1.5), c(300,1.5,2,1,1.8)];
  assert.equal(closedCandles(bars, 300, 599).length, 1);
  assert.equal(closedCandles(bars, 300, 600).length, 2);
}
console.log("Base Strategy tests passed (5 cases).");
