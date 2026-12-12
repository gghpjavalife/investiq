# Step 5D Scanner Stage 0–4 Pipeline

## Responsibilities

- Stage 0: canonicalize and deduplicate the equity universe.
- Stage 1: normalize fixture quote snapshots and track missing/partial quotes.
- Stage 2: apply deterministic JEV-style price, spread, volume, ADX,
  choppiness, and fundamental rejection rules.
- Stage 3: report enrichment availability only; providers remain deferred.
- Stage 4: accept governed thesis fixtures and rank finite confidence values.

## Scheduling

A `ScannerSchedulingPort` interface defines the future Java-owned scheduling
boundary. No implementation or background scheduler is activated.

## Validation

The pipeline uses only request-supplied fixture maps and contains no Turso,
broker, market-data, or AI calls.

## Validation

- Backend Maven `clean test`: 18 tests, 0 failures, 0 errors.
- Angular production build: passed.
- Angular Vitest: 6 test files, 8 tests, 0 failures.
- Stage pipeline contract and stage transition tests passed.

## Unresolved parity gaps

- Full Stage 0 Upstox universe refresh and F&O tagging remain external.
- Full Stage 1 quote batching/cache/market-open behavior is not live-tested.
- Stage 2 technical indicators are not fully migrated beyond the verified
  gate inputs in this step.
- Stage 3 options/news/consensus providers remain deferred.
- Stage 4 live governed Gemini thesis generation remains deferred.
- Scheduling is designed only through an inactive Java interface.
