# Step 5E Risk and JEV Guardrails

## Migrated rules

- Portfolio circuit breaker at realized daily loss <= -3%.
- Persistent 24-hour buy lock.
- Trading window Monday-Friday, 09:45-15:00 Asia/Kolkata.
- Active-position focus cap at eight.
- Candidate confidence threshold at 70%.
- Allocation cap validation and equal-weight abundance allocation.
- Scarce-cash prioritization of unheld sectors before confidence.
- Candidate validation, duplicate handling, missing values, and boundary behavior.

## Scope

No Turso, broker, AI, market-data provider, scheduled job, or trading execution
is used.

## Validation

- Backend Maven `clean test`: 24 tests, 0 failures, 0 errors.
- Angular production build: passed.
- Angular Vitest: 8 test files, 10 tests, 0 failures.
- REST risk contract: passed.

## Unresolved parity gaps

- The live broker execution guard is exposed as a domain method but not yet
  connected to an authenticated execution endpoint.
- Sector mappings preserve the verified Python reference set; live ticker
  allow-list and sector discovery remain external.
- Full portfolio DataFrame and session-state integration remain deferred.
