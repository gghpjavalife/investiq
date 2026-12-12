# Step 5C Equity Scanner

## Stage contracts

- Stage 0: Equity universe/listings are external and deferred.
- Stage 1: Live quotes and circuit/volume checks are external and deferred.
- Stage 2: Deterministic technical filtering and JEV-style pass/reject rules are
  server-owned. This step migrates scanner filters and result ranking.
- Stage 3: Enrichment is deferred; no external provider or Turso access.
- Stage 4: AI thesis ranking confidence bands are deterministic:
  >=0.80 HIGH, >=0.55 MEDIUM, otherwise LOW.

## Python parity

Verified Python rules include:

- Recommended and open filter defaults.
- Price, RSI, average volume, relative volume, ATR, and SMA50 checks.
- Missing or non-finite relative-volume/ATR values remain unavailable.
- Scanner sorting: passed stocks first, signal rank, positive checks, signal
  score, then ticker.
- Stage 4 ties sort by case-insensitive ticker.
- Confidence bands are HIGH at 0.80, MEDIUM at 0.55, LOW below 0.55.

## Scope boundary

No Turso, live market-data, broker, or AI provider is called in Step 5C.

## Validation

- Backend Maven `clean test`: 14 tests, 0 failures, 0 errors.
- Angular production build: passed.
- Angular Vitest suite: 6 test files, 7 tests, 0 failures.
- REST scanner contract: passed.
- Market-data Stage 0–1 and AI Stage 3–4 remain deliberately deferred.
