# Delta Base Alerts v1.0.6 – Speed & Order Fix

- Background scanner uses incremental candle caching and four bounded workers.
- Product metadata is cached for 15 minutes; scan cycle is 30 seconds.
- Scanner health counters are exposed in the dashboard.
- Contract sizing converts INR collateral to USD notional at the configured ₹85/USD reference rate and accepts supported USD/INR settlement assets.
- App ID: `com.deltabasealerts.app.v3`; version: `1.0.6`.
- Demo and Live Auto Trading remain OFF by default.

This build is not approved for live trading until the CI build, Android tests, and Demo exchange order verification pass.
