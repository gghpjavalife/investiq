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

OAuth callback state validation is implemented for Upstox, Zerodha, and Dhan,
including owner/broker binding, rejection, expiry, and one-time use. A valid
callback is explicitly reported as `ACCEPTED_EXCHANGE_DEFERRED`; it does not
mark an account connected because no provider code exchange or secure token
vault is enabled. Angel One credential/TOTP and custom operator authentication
remain not configured. These are integration blockers, not parity claims.
