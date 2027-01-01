/* Closed-candle Base Strategy. A base is invalidated only before its breakout. */
(function (root) {
  "use strict";
  function closedCandles(input, intervalSeconds, nowSeconds) {
    return (input || []).filter(c => Number.isFinite(c.time) &&
      Number.isFinite(c.open) && Number.isFinite(c.high) &&
      Number.isFinite(c.low) && Number.isFinite(c.close) &&
      c.time + intervalSeconds <= nowSeconds);
  }
  function findBases(input, side) {
    const out = [];
    // A base needs only one later candle to confirm its breakout. Requiring
    // two later candles silently dropped breakouts on the most recent bar.
    for (let i = 0; i < input.length - 1; i++) {
      const base = input[i];
      const isBase = side === "bullish" ? base.close < base.open : base.close > base.open;
      if (!isBase) continue;
      const edge = side === "bullish" ? base.low : base.high;
      const breakoutEdge = side === "bullish" ? base.high : base.low;
      const breaks = [];
      let invalid = false, breakoutStarted = false;
      for (let j = i + 1; j < input.length; j++) {
        const c = input[j];
        if (!breakoutStarted) {
          const invalidNow = side === "bullish"
            ? (c.low < edge || c.close < edge)
            : (c.high > edge || c.close > edge);
          if (invalidNow) { invalid = true; break; }
          const broke = side === "bullish"
            ? (c.close > breakoutEdge && c.high > breakoutEdge)
            : (c.close < breakoutEdge && c.low < breakoutEdge);
          if (broke) { breakoutStarted = true; breaks.push(j); }
        } else {
          const broke = side === "bullish"
            ? (c.close > breakoutEdge && c.high > breakoutEdge)
            : (c.close < breakoutEdge && c.low < breakoutEdge);
          if (broke) breaks.push(j);
        }
      }
      if (invalid || !breaks.length) continue;
      const chosen = breaks.reduce((best, n) => {
        return side === "bullish"
          ? (input[n].low < input[best].low ? n : best)
          : (input[n].high > input[best].high ? n : best);
      }, breaks[0]);
      const top = side === "bullish" ? base.open : base.high;
      const bottom = side === "bullish" ? base.low : base.open;
      let reaction = null;
      for (let k = chosen + 1; k < input.length; k++) {
        const c = input[k];
        const overlaps = c.high >= bottom && c.low <= top && c.close >= bottom && c.close <= top;
        const directional = side === "bullish" ? c.close > c.open : c.close < c.open;
        if (overlaps && directional) { reaction = k; break; }
      }
      out.push({ side, baseIndex:i, breakoutIndex:chosen, reactionIndex:reaction,
        top, bottom, baseTime:base.time });
    }
    return out;
  }
  function evaluate(input, intervalSeconds, nowSeconds) {
    const bars = closedCandles(input, intervalSeconds, nowSeconds);
    const all = findBases(bars, "bullish").concat(findBases(bars, "bearish"))
      .sort((a,b) => b.baseIndex - a.baseIndex);
    return { bars, zones:all, latest:all[0] || null,
      signals:all.filter(z => z.reactionIndex !== null).map(z => ({
        side:z.side, time:bars[z.reactionIndex].time,
        price:bars[z.reactionIndex].close, baseTime:z.baseTime
      })) };
  }
  root.BaseStrategy = { evaluate, closedCandles, findBases };
})(typeof window !== "undefined" ? window : globalThis);
