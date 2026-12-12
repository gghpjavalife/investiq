# Python reference migration

This document identifies migration considerations for the existing Python
GGHP application without copying or modifying that repository.

InvestIQ is independent and must not import the Python implementation.

## Required migration work

- Catalog existing financial calculations and source behavior.
- Define Java and TypeScript representations for preserved calculations.
- Build Python-to-Java parity fixtures for material financial scenarios.
- Identify public API behavior that may require compatibility.
- Separate reusable business rules from Python infrastructure.
- Ensure one authoritative financial implementation in InvestIQ.
- Add regression tests before changing or replacing calculation behavior.

No migration implementation or Python repository changes are included in
Step 1.

## Portfolio Holdings parity status

The Step 5A Portfolio module was characterized against the real GGHP Python
implementation in `C:\Users\GuruswamyChinnaKrish\PycharmProjects\WH_AI`.

Verified rules include:

- Tickers are trimmed and uppercased; blank values are skipped.
- Missing or non-finite numeric values normalize to zero.
- Gross equity/trading exposure uses absolute quantity times price.
- Equity and trading P&L uses signed quantity times price-minus-cost.
- Mutual-fund P&L uses absolute units times price-minus-cost.
- Return percentage uses P&L divided by absolute cost basis.
- Allocation uses holding gross exposure divided by positive total gross exposure.
- Holding output preserves input DataFrame order.
- Zero cost basis or zero gross exposure yields zero percentage.

Repository fixture coverage includes the allocation fixture producing
316 gross exposure, 280 invested amount, 516 portfolio value, and 56 total P&L,
plus signed short and mutual-fund P&L behavior.

The Java contract uses `BigDecimal` inputs limited by the Portfolio REST DTO
to 18 integer and 8 fractional digits. Calculated monetary values,
percentages, and allocations use scale 8 with `HALF_UP`. Percentage outputs
round only after multiplying P&L by 100 and dividing by cost basis, avoiding
an earlier intermediate rounding step. Python's unrounded floating-point
results can still differ beyond the Java eight-decimal output scale.

## Portfolio Dashboard aggregation

The Dashboard uses the existing Portfolio summary and does not duplicate
holdings or P&L calculations. It adds invested value by reusing the
calculation service's absolute cost-basis aggregation.

## Equity Scanner migration

Step 5C migrated the verified deterministic scanner filter and ranking
contracts. Live Stage 0–1 universes and quotes, Stage 3 enrichment, and Stage 4
AI thesis generation remain external and are not inferred or mocked with live
financial values.

## Risk and JEV migration

Step 5E migrated the verified Python risk rules and forward-chaining JEV
guardrails. The implementation preserves the circuit-breaker, trading-window,
position-cap, confidence, allocation, and scarce-cash boundaries. Live broker
state remains an input; no order execution or external provider is introduced.

## Scanner Stage 0–4 migration

Step 5D introduced typed, fixture-backed Stage 0–4 orchestration. Stage 0
canonicalizes listings, Stage 1 tracks quote availability, Stage 2 applies
verified deterministic gate thresholds, Stage 3 reports deferred enrichment,
and Stage 4 consumes fixture theses only. No scheduling or live provider is
activated. Partial and missing-stage behavior is represented in explicit stage
result statuses.

## Trading research migration

Step 5F migrated verified Home rebalance sizing, cart quantity validation,
AI trade-target geometry, and calculated risk/reward behavior. Whole-share
sizing reuses the Risk module's single sizing implementation. No order
placement or execution is included.

## Read-only broker integration foundation

Step 5G adds provider-specific read-only adapters for Upstox, Zerodha, Angel
One, Dhan, and the custom adapter. Each maps account/holdings/positions payloads
to the existing Portfolio input and delegates all calculations to
`PortfolioCalculationService`. Mapping tests use the response field shapes
present in the Python broker implementation and its mocked tests; they never
call a broker.

Verified mapping behavior includes Upstox's trading symbol/quantity/average
price/last price fields; Zerodha's NSE-only positions and holdings; Dhan's
`NSE_EQ`, `netQty`, `buyAvg`/`costPrice`, `totalQty`, and `avgCostPrice` fields;
Angel One's net quantity, average-price aliases, `-EQ` symbol suffix, and LTP;
and the custom adapter's canonical and legacy portfolio field names. Required
numeric values are rejected when missing or invalid; symbols and prices are
normalized/validated consistently with the Python portfolio-frame boundary.

No real provider authentication, HTTP request, market quote, or token exchange
was verified. Dhan and Angel One require quote enrichment before their mapped
holdings/positions can be calculated. Dhan's instrument-universe filtering
must be supplied by a future provider client. Custom endpoint policy is
validated as operator configuration; no custom HTTP client is enabled.

## AI response processing and presentation

Step 5H migrates `services.ai_response.normalize_portfolio_analysis_response`
using fixture content and expected outputs from
`tests/test_ai_response_processing.py`; the Python repository is unchanged.
Java preserves the accepted top-level and assessment keys, provider-prefixed
validation messages, legacy cautious assessment defaults, removal of optional
`scenarios`, category validation, and ordered target normalization. Targets
are filtered for missing quotes, disallowed candidates, and duplicates;
valid entries retain Python's numeric behavior and calculated risk/reward.
Known sectors come from the existing Risk module mapping. Excluded-target
count and warning text are added without changing the normalized Python
result shape.

Presentation follows `features.analysis.panel`: assessment summary remains
visible, detailed narrative is collapsed, category lists and target rationale
are shown, analysis times are rendered in `Asia/Kolkata`, and loading, empty,
error, and stale-result states are represented. The API is authenticated and
stateless. It uses only a local Python-parity fixture adapter; provider
prompts, live provider integrations, credential acceptance/storage, and
analysis persistence are not implemented. Angular has no credential input or
credential-bearing NgRx state.

Verification: the Java backend suite passed 52 tests, the Angular suite passed
18 tests across 13 files, the backend Maven package build succeeded, and the
Angular production build succeeded. The Python reference tests were not run:
the available Python 3.14 environment does not have `pytest`, and no
dependencies were installed. The Java parity tests use the fixtures and
expected behavior from the Python test source. Live-provider output and
provider-specific behavior remain intentionally unverified.

## Mutual-fund holdings and valuation

Step 5I characterizes `features.mutual_funds.validation.validate_mutual_funds`,
`core.constants.MutualFundColumn`, the mutual-fund branch of
`features.portfolio.metrics.calculate_allocation`, and the display calculation
in `features.home.workspace`. Python's canonical columns are `Fund`, `Folio`,
`ISIN`, `Units`, `Avg_NAV`, `Latest_NAV`, and `NAV_Date`. Fund, units, average
NAV, and latest NAV are required. Fund names are trimmed and cannot be blank;
units and average NAV must be finite and nonnegative; latest NAV must be finite
and positive. Missing Folio, ISIN, and NAV_Date values normalize to empty
strings. Rows and duplicate fund names retain their input order.

Verified formulas are `invested = units × average NAV`, `current = units ×
latest NAV`, `P&L = current − invested`, and `return = P&L / invested × 100`,
with zero return when invested value is zero. Python fixture values include
2 units at average NAV 100/latest NAV 110 (invested 200, current 220, P&L 20,
return 10%) and 10 units at average NAV 50/latest NAV 60 (invested 500,
current 600, P&L 100, return 20%). Java reuses Portfolio valuation/P&L and
rounds to the existing eight-decimal `HALF_UP` contract; mutual-fund
percentages are rounded after multiplying by 100 to avoid intermediate
percentage truncation. The mutual-fund request currently does not impose the
Portfolio DTO's 18/8 input digit limit; outputs still use the shared
eight-decimal contract.

The protected `POST /api/v1/mutual-funds/valuation` contract is stateless.
Personal rows are stored only in browser IndexedDB; the UI holds detailed
rows locally and shares only the aggregate valuation summary through NgRx.
NAV values are manually supplied. Broker refresh, live NAV data, Turso/JPA
persistence, and scheduling remain disabled.

Verification: the full backend suite passed **63 tests** and the Angular suite
passed **25 tests across 15 files**; the Maven package and Angular production
builds both succeeded. Reference-specific parity tests use the
Python fixtures in `tests/test_portfolio_features.py` and
`tests/test_portfolio_holdings_analysis.py`; the Python test runner is not
available in the installed environment, so those Python test modules were not
run directly. No-cache checks against the Python source verified optional
metadata defaults, the 200/220/20 valuation fixture, accepted zero units,
rejected missing/negative/non-finite NAV inputs, and the 20% return fixture.
Values requiring more than the established eight-decimal Java calculation
precision remain a numeric representation gap versus Python's unrounded
floating-point outputs.

OAuth callback state validation is implemented for Upstox, Zerodha, and Dhan,
including owner/broker binding, rejection, expiry, and one-time use. A valid
callback is explicitly reported as `ACCEPTED_EXCHANGE_DEFERRED`; it does not
mark an account connected because no provider code exchange or secure token
vault is enabled. Angel One credential/TOTP and custom operator authentication
remain not configured. These are integration blockers, not parity claims.

## Watchlists and research cart

Step 5J uses the Python equity scanner's ordered default symbols:
`RELIANCE`, `HDFCBANK`, `ICICIBANK`, `SBIN`, `TCS`, `INFY`, `BHARTIARTL`,
and `ITC`. User-added symbols come from scanner results, are trimmed and
uppercased, and are de-duplicated without changing existing order. The
personal watchlist is stored in IndexedDB and submitted as the Stage 0
universe; quote, feature, fundamental, enrichment, and thesis inputs remain
empty, so the existing pipeline reports missing quote data instead of
requesting live data.

The cart follows `features.equities.scan_table._add_rows_to_cart` and
`features.cart.workspace`: symbol IDs are uppercase; selected duplicate rows
are skipped; re-adding an existing symbol refreshes its signal and saved row
snapshot while retaining its signed edited quantity. With no holding quantity
in the migrated scanner result, new entries use one share, negative for
`SELL`/`STRONG SELL`, otherwise positive. Invalid or non-positive scanner
prices are unavailable; prices are snapshots, never refreshed from a provider.
Totals are shown only when every active item has a usable price and all
currencies are known and equal. The only inferred currency is INR for `.NS`
and `.BO` tickers; no conversion is applied.

Cart quantity checks reuse the existing authenticated Trading
`POST /api/v1/trading/quantity-validation` contract. The review state follows
Python's nonzero and whole-share validation behavior but is explicitly
display-only; no order is submitted. The browser converts its numeric
quantity/price inputs to their shortest decimal strings, then uses integer
decimal arithmetic for products and aggregation. Estimates are formatted to
two places with half-away-from-zero display rounding, and no currency
conversion is applied. They remain approximate research values: JSON/API
values have already crossed JavaScript's IEEE-754 `Number` boundary and are
not authoritative financial calculations. Backend quantity validation
continues to use the established Trading service behavior.

Parity boundary: the migrated UI can add symbols from scanner results but does
not yet expose Python's full active NSE/BSE instrument-master picker, which
requires the deferred market-data/catalog integration. Current scanner DTOs
also do not carry Python's optional display label, explicit quote currency,
holding quantity, or custom `cartQuantity`; currency inference is therefore
limited to `.NS`/`.BO` tickers, and Python's home rebalance-suggestion-to-cart
flow is not represented. These inputs remain unavailable rather than being
guessed. No broker, Turso, or external market-data access is introduced.

Verification at Step 5J: the Angular suite passed **33 tests across 20 files**
and the production build succeeded. IndexedDB regression coverage has since
been expanded to verify transaction commit/abort results, named-store
upgrades, reopening from a new store instance, and separation between test
database namespaces. The historical Step 5J backend test counts above were
not rerun at that step. Python pytest was not run; parity assertions were
taken from the verified Python scanner/cart source and tests.

## Settings and notification-management foundation

The verified Python dashboard maintains a per-ticker running high-water
price, computes `high_water − atr_multiplier × daily_ATR`, and displays an
exit warning only when LTP is strictly below that boundary. The multiplier
defaults to 3.0. Failed market-risk data does not infer a warning. Python
tracks successfully delivered email/WhatsApp notifications by ticker and
channel while the ticker remains breached; it removes delivery keys when the
breach clears. The Python UI can also initiate a manual live sell order, which
is intentionally outside this migration.

InvestIQ reuses the Risk service for exact `BigDecimal` high-water and strict
boundary calculations. The authenticated request accepts the previous
high-water, LTP, and daily ATR; omitted high-water starts at current LTP.
Required prices and ATR must be positive. Evaluation is stateless and returns
`NOT_SENT` or `NOT_APPLICABLE`; it does not fetch quotes, derive ATR from
candles, access holdings, or retain high-water state. The UI is a manual
calculation preview, not a live portfolio alert monitor. The API does not
send or deduplicate external notifications because email and WhatsApp
delivery are disabled. The UI's in-memory alert history is local to the
active application session and is not persisted or shared.

Application preferences are limited to in-app, email, and WhatsApp
notification booleans. Only these whitelisted values are written to IndexedDB;
no contact destinations or credentials are accepted. The backend settings
endpoint validates the typed preference contract but stores nothing.

Verification: Java regression and endpoint tests were added for high-water
progression, equality at the boundary, a strict breach, invalid inputs,
authenticated endpoints, disabled external channels, and typed preference
validation. They could not be executed because Maven and a Maven wrapper are
unavailable. The Angular suite passed **41 tests across 23 files**, including
local preference defaults/whitelisting and storage errors, disabled delivery
states, manual request normalization, in-memory history, and stale API status;
the Angular production build succeeded. Python pytest was not run; its
notification behavior was inspected read-only. Live quote/ATR integration,
automatic evaluation, persistent owner-scoped alert history, and external
channel delivery remain unimplemented by design.

## Market-data contracts and scheduling foundation

The Python reference uses Upstox for live-pulse quotes and daily scanner
history, and Yahoo Finance's public chart payload for delayed research history.
Upstox quote normalization keeps missing/invalid finite-number fields as null,
defaults integer volume/open-interest/depth fields to zero, selects the first
depth level, calculates spread only for a valid non-crossed book, and marks
circuit locks at either limit. Instrument keys are trimmed, uppercased, and
canonicalized from `:` to `|`.

Upstox daily candles accept timestamped OHLCV rows, interpret naive dates in
`Asia/Kolkata`, reject malformed timestamps, skip invalid price geometry and
non-integer/negative volume, resolve duplicate trade dates by last input row,
and return ascending trade dates. Yahoo chart timestamps are Unix seconds
interpreted in UTC and converted to `Asia/Kolkata` dates. Missing or
length-mismatched quote columns become nulls; rows with missing closes are
dropped, while missing Open/High/Low/Volume values remain null. The matching
Python chart fixture contains 60 rows at close 100 and volume 120,000.

The Python Stage 1 quote cache defaults to 180 seconds; age must be
nonnegative and strictly less than the TTL to be fresh. Future-dated snapshots
are not used. Stale cache entries remain readable and are labeled stale;
market-closed fallback can return stale data after a refresh failure. The
separate 3,600-second market-closed constant is not the default TTL.
The Indian cash-market check uses `Asia/Kolkata`, Monday–Friday, 09:15–15:30
inclusive. Python's completed-candle boundary is 15:30 IST and skips weekends;
it has no holiday calendar.

InvestIQ supplies Upstox-shaped and Yahoo-chart payload adapters, an in-memory
snapshot repository interface, and one deterministic mock provider. No live
market-data client, exchange master client, Turso repository, or credential
configuration is enabled. Quotes and OHLCV are exposed through authenticated
read-only endpoints with source, fetch time, age, TTL, and freshness status.
The freshness UI is available from the dashboard. Its sample ticker and values
are synthetic and must not be used for investment decisions.

The existing Python scanner jobs and their lease ownership are unchanged.
Java scheduling requires both global and per-job enablement; both default to
false, and no cron triggers or run endpoints are registered. The read-only job
status API reports this disabled state. The Java coordinator supports retry
of explicitly retryable failures, idempotency keys, and overlap prevention;
the current execution repository is in-memory and only safe for one process.
Before any shared deployment, provide durable atomic idempotency/lease
storage and explicitly transfer job ownership to avoid running Python and
Java producers concurrently. The holiday-calendar interface is present, but
the default calendar is weekday-only and does not contain exchange holidays.

Verification: Java tests were added for Upstox quote and candle normalization,
Yahoo chart normalization, freshness boundaries, future timestamps,
market-hours and configured holidays, scheduler retries/idempotency/overlap,
disabled status, and protected read-only endpoints. `mvn.cmd test` could not
run because Maven is not installed, and no Maven wrapper exists; Java test
execution and compilation therefore remain unverified. Frontend validation
passed: `npm.cmd run test -- --watch=false` (44 tests across 24 files) and
`npm.cmd run build` (production build). `git diff --check` passed, with only
Git's existing LF-to-CRLF working-copy warnings for `frontend/package.json`
and `frontend/package-lock.json`. Python tests were not run; the Python source
and deterministic test fixtures were reviewed read-only.

## Financial precision and IndexedDB reliability contract

| Area | InvestIQ contract | Remaining parity boundary |
| --- | --- | --- |
| Portfolio REST inputs and outputs | Inputs: 18 integer/8 fractional digits. Java `BigDecimal` calculations and output percentages/allocations: scale 8, `HALF_UP`. Percentages round after multiplying the numerator by 100. | Python uses unrounded floating point; values beyond eight decimal places can differ. The REST JSON number becomes a JavaScript `Number` in Angular, so arbitrary decimal precision is not preserved there. |
| Mutual-fund valuation | Java `BigDecimal`; valuation and percentages output at scale 8, `HALF_UP`. Missing/invalid NAVs are rejected; zero units and zero invested value produce zero valuation/return. | The request has no explicit 18/8 digit limit. Python outputs are unrounded; values beyond scale 8 can differ. |
| Risk allocation and Trading research | Risk cash caps/equal weights and Trading risk/reward ratios use scale 8, `HALF_UP`. Whole-share budget sizing divides with `DOWN`; quantity validation requires an exact integer and enforces the JavaScript safe-integer ceiling `2^53−1`. | Whole-share output remains a Java `int`; calculated quantities above `Integer.MAX_VALUE` now fail explicitly with a typed `QUANTITY_OUT_OF_RANGE` 400 response instead of narrowing/wrapping. Supporting larger quantities requires a future API type decision. |
| Market-data normalization | Bid/ask spread percentage uses scale 4, `HALF_EVEN`; candle volume must be integral (`UNNECESSARY`), and fractional epoch seconds are floored. | This provider-normalization contract is intentionally separate from portfolio calculation precision. |
| Watchlist/research-cart estimates | The browser converts finite number inputs to shortest decimal strings, uses integer decimal products/sums, and formats estimates at two places with half-away-from-zero rounding. | Values are display-only; input numbers may already have lost precision at the JavaScript/JSON boundary, and no currency conversion is performed. |

These are representation/rounding differences, not permission to change the
Python business formulas. Java remains authoritative for Portfolio, Risk,
Trading, and Mutual Fund calculations. Regression tests characterize existing
Python fixtures and separately pin InvestIQ's explicit decimal boundaries;
Python pytest is not run as part of this migration.

The browser stores local single-user data in the existing origin-scoped
`investiq-local` IndexedDB object stores. Authenticated OIDC users receive
separate account-scoped databases using an opaque scope derived by the backend
from the verified issuer and subject. Storage APIs do not accept a
caller-supplied account id or database name. Local data is not migrated or
deleted. This is application-level isolation only: same-origin JavaScript and
other accounts sharing the browser profile can still open the origin's
databases. Store creation is additive and preserves existing stores. Cached
database connections close and are invalidated on `versionchange`; an
unexpectedly closed cached connection is reopened on the next operation.
Writes resolve only after transaction completion, and request/transaction
errors reject instead of reporting a successful save. Tests cover external
version upgrades, record preservation, abort behavior, closed-connection
recovery, account switching, stale operations, and namespace isolation. No
application database is cleared or automatically reset. Recovery from
browser storage eviction/corruption remains unresolved.
