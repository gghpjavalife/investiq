# Step 5F Trading Research and Position Sizing

## Migrated formulas

- Whole-share position quantity: `floor(allocatableCash / entryPrice)`.
- ADD rebalance quantity: `floor(perAddBudget / price)` for positive price.
- TRIM rebalance quantity: `-min(max(1, floor(held * 0.25)), held)`.
- Quantity validation: whole, finite, within JavaScript-safe integer range,
  and sell quantity cannot exceed held whole shares.
- Risk/reward: `(targetPrice-entryPrice)/(entryPrice-stopLoss)`.
- Trade geometry: stop loss > 0, entry > stop, target > entry,
  supplied risk/reward > 0, confidence 0–100.

## Scope

No order placement, live broker/AI/market-data call, Turso access, or
background scheduling is used.

## Validation

- Backend Maven `clean test`: 29 tests, 0 failures, 0 errors.
- Angular production build: passed.
- Angular Vitest: 10 test files, 12 tests, 0 failures.
- REST trade research contract: passed.

## Unresolved parity gaps

- Live-broker position sizing and order-price revalidation remain deferred.
- AI trade-target extraction is represented only through deterministic fixture
  geometry; live provider normalization is not called.
- JavaScript-safe whole-number quantity boundaries mirror the cart contract;
  exact 64-bit broker quantity behavior is not live-verified.
