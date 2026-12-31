/* Base Strategy engine. All decisions are made on fully closed candles only. */
(function (root) {
  "use strict";
  function closedCandles(input, intervalSeconds, nowSeconds) {
    return (input || []).filter(c => Number.isFinite(c.time) && c.time + intervalSeconds <= nowSeconds);
  }
  function findBases(input, side) {
    const out = [];
    for (let i = 0; i < input.length - 2; i++) {
      const base = input[i];
      const isBaseCandle = side === "bullish" ? base.close < base.open : base.close > base.open;
      if (!isBaseCandle) continue;
      const edge = side === "bullish" ? base.low : base.high;
      const breakoutEdge = side === "bullish" ? base.high : base.low;
      const breaks = [];
      let invalid = false;
      for (let j = i + 1; j < input.length; j++) {
        const c = input[j];
        if (side === "bullish") {
          if (c.low < edge || c.close < edge) { invalid = true; break; }
          if (c.high > breakoutEdge && c.close > breakoutEdge) breaks.push(j);
        } else {
          if (c.high > edge || c.close > edge) { invalid = true; break; }
          if (c.low < breakoutEdge && c.close < breakoutEdge) breaks.push(j);
        }
      }
      if (invalid || !breaks.length) continue;
      const chosen = breaks.reduce((best, n) => {
        const a = input[n], b = input[best];
        return side === "bullish" ? (a.low < b.low ? n : best) : (a.high > b.high ? n : best);
      }, breaks[0]);
      const zoneTop = side === "bullish" ? base.open : base.high;
      const zoneBottom = side === "bullish" ? base.low : base.open;
      let reaction = null;
      for (let k = chosen + 1; k < input.length; k++) {
        const c = input[k];
        const inZone = side === "bullish"
          ? c.low <= zoneTop && c.low >= zoneBottom && c.close > c.open
          : c.high >= zoneBottom && c.high <= zoneTop && c.close < c.open;
        if (inZone) { reaction = k; break; }
      }
      out.push({
        side, baseIndex: i, breakoutIndex: chosen, reactionIndex: reaction,
        top: zoneTop, bottom: zoneBottom, baseTime: base.time
      });
    }
    return out;
  }
  function evaluate(input, intervalSeconds, nowSeconds) {
    const bars = closedCandles(input, intervalSeconds, nowSeconds);
    const bullish = findBases(bars, "bullish");
    const bearish = findBases(bars, "bearish");
    const all = bullish.concat(bearish).sort((a,b) => b.baseIndex - a.baseIndex);
    return { bars, zones: all, latest: all[0] || null,
      signals: all.filter(z => z.reactionIndex !== null).map(z => ({
        side: z.side, time: bars[z.reactionIndex].time, price: bars[z.reactionIndex].close,
        baseTime: z.baseTime
      })) };
  }
  root.BaseStrategy = { evaluate, closedCandles, findBases };
})(typeof window !== "undefined" ? window : globalThis);
