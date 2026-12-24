# InvestIQ Java Data Pipeline — Step 3 Status

## Readiness

**Status: implemented in part; not production-ready.** Java owns the disabled
scheduled source-sync paths, technical calculation, JEV classification, and
versioned equity publication. Source jobs write only InvestIQ-owned tables and
the application has not switched its normal reads to those tables.

No Python job, live provider request, production Turso operation, schema
migration, schedule, backend restart, or read cutover was performed. All
provider and database validation described below uses synthetic fixtures or
mocked statement execution.

## Python-to-Java behavior mapping

| Python behavior | Java implementation | Status and known difference |
| --- | --- | --- |
| Upstox NSE/BSE instrument master and BSE-only fallback | `UpstoxYahooMarketDataSource` → `investiq_instruments` | Implemented; source records and provider IDs are retained. Python-only F&O-underlying enrichment is not reproduced. |
| Upstox live market pulse | `UpstoxYahooMarketDataSource` → `investiq_equity_prices` | Implemented using the same quote endpoint and bounded instrument-key batches; partial batches fail rather than publish a partial successful checkpoint. |
| Upstox history sync | `MarketDataPipelineService` → `investiq_equity_history` | Implemented as one source-owned JSON-array row per instrument; first fetch looks back 380 calendar days, later fetches overlap the last stored date by three days and merge by trade date. Incomplete histories fail. Provider requests are sequential rather than Python's five-request concurrency. |
| Yahoo macro context | `UpstoxYahooMarketDataSource` → `investiq_market_context` | Implemented for the same five symbols. Java currently performs five chart requests instead of Python's grouped download. |
| Yahooquery fundamentals queue | `YahooFinanceHttpClient` / `UpstoxYahooMarketDataSource` → `investiq_equity_fundamentals` | Java requests Yahoo quote-summary modules one ticker at a time in 15-instrument pages, preserves full provider JSON, uses seven-day freshness, and applies bounded retries with delta/date `Retry-After` parsing. Successful records in a partially failed page are checkpointed and skipped on retry. Python makes a multi-symbol `yahooquery` batch call and persists a completed missing-data status; Java deliberately fails an empty/missing result to avoid replacing prior valid data. Wire-level batching and Python's exact 60-second retry queue semantics are not identical. |
| Lazy Stage 3 option, news, profile, analyst, and consensus enrichment | `UpstoxYahooMarketDataSource` → `investiq_equity_enrichment` | Mapping, nearest-expiry option-chain metrics, Yahoo fields/news, source separation, seven-day freshness, 500 ms Upstox request pacing, bounded 429/5xx/network retries, and delta/date `Retry-After` parsing are implemented. Successful instruments are checkpointed and skipped on retry. Python Stage 3 is on-demand, runs Yahoo and options concurrently, and uses up to ten workers; Java provider sync is scheduled and serial per page. This remains a provider orchestration parity gap. |
| Stage 2 technical features | `TechnicalIndicatorCalculator` | Calculates the Python 22-indicator feature set plus last-price/VWAP fields. Flat and rising synthetic fixtures assert exact rounded outputs for SMA/EMA, MACD, RSI, Bollinger bands, ATR, ADX, choppiness, MFI, relative volume, stochastic, ROC, and 52-week distance. This validates representative deterministic inputs, not a full differential corpus for irregular/missing candle series. |
| Stage 2 JEV / investment horizons | `JevEligibilityPolicy` | Eligibility, score, verdict, missing inputs, lender-specific gates, horizon classification, and NIFTY regime inputs are implemented. The NIFTY close/200-DMA is read once per publication and included in the publication input hash. A Python behavior mismatch was corrected: technical score is zeroed for core-gate rejection, while horizon/history/positive-check rejection retains the calculated score. Deterministic policy fixtures pass; full fixture-by-fixture differential parity is not established. |
| Snapshot publication | `EquitySummaryPublicationService` and `TursoEquityPublicationStore` | Deterministic content-addressed staging, hash-guarded summary/decision writes, row-count validation, upstream-checkpoint revalidation, READY status, then a single-statement active-pointer switch. The prior active pointer is untouched until the switch. |
| Python/browser/shared cache behavior | `MarketDataCache` | A bounded Spring singleton cache is implemented with per-key TTL, LRU/byte bounds, source/market/instrument/version/scope keys, concurrent-load deduplication, hit/miss/load/eviction counters, and race-safe invalidation. Publication input pages and market-regime reads use it; source JSON records are primed into independent cache categories and successful source writes invalidate affected/dependent categories. Legacy application read services are not yet cache-driven and no read cutover was made. Cache is process-local, not distributed. |

## Tables and update behavior

| Dataset | InvestIQ-owned table(s) | Key/update strategy |
| --- | --- | --- |
| Instrument catalog | `investiq_instruments` | Stable exchange-aware instrument key; source JSON and provider IDs; content-hash guarded UPSERT. |
| Quotes | `investiq_equity_prices` | One row per instrument/source; exact decimal text plus complete quote JSON; hash-aware UPSERT. |
| History | `investiq_equity_history` | One complete candle-array row per instrument/source; date merge and hash-aware UPSERT, not one row per candle. |
| Fundamentals | `investiq_equity_fundamentals` | One row per provider symbol/source; complete provider JSON and hash-aware persistence. |
| Enrichment | `investiq_equity_enrichment` | Separate provider/source-owned records with fetched/expiry timestamps and content hashes. |
| Macro context | `investiq_market_context` | One row per source/context key, including NIFTY close and 200-day average. |
| Derived publication | `investiq_equity_publications`, `investiq_equity_decisions`, `investiq_equity_summary`, `investiq_equity_publication_pointer` | Deterministic publication ID, bounded writes, validation before activation, immutable prior versions retained. |

The store uses keyset pagination and bounded multi-row writes. Publication
input reads are limited to 25 instruments per page; each page joins quote and
history and performs indexed source-key lookups for fundamentals/enrichment.
The history JSON is still read and recalculated as a complete instrument
history during publication, so large histories remain a network/read-cost risk.
Hash guards avoid unchanged destination updates but do not avoid provider
responses or source JSON reads when a sync is due.

The legacy migration summary UPSERT now uses the V001 composite key
`(universe_key, publication_id, instrument_key)`. A failed deterministic
publication can reuse a matching STAGING record and idempotently complete its
rows; mismatched staged content is rejected.
After migration verification, legacy pointer initialization validates the
source publication, expected decision/summary row counts, and per-row hashes.
It inserts a pointer only when none exists, then revalidates the active
publication; an existing valid pointer is not overwritten. Inconsistent
snapshots are rejected. This was fixture-tested only; no production migration
or pointer initialization was run.

## Dependencies, schedules, and consistency

Source jobs remain independently configurable. Catalog, history, quotes, and
fundamentals must have fresh successful checkpoints before publication.
Publication captures their completion versions and rechecks them before
activation; a source that changes during calculation prevents pointer
activation. Market regime is loaded once and included in the snapshot hash.
Enrichment syncs independently and valid, unexpired rows are joined when
available. Publication holds a universe-keyed durable lease, verifies lease
ownership in the active-pointer SQL statement, and retains the prior active
pointer until all staged rows validate. Lease timestamps use the same fixed
UTC precision as the durable execution repository.

This is **freshness/version validation**, not a complete automatic dependency
orchestration graph. Publication rejects missing/stale source checkpoints,
but the configured cron jobs are still independent triggers. Technical and
JEV calculations occur inside the atomic publication step; there are no
separately persisted calculation stages. Operators must not assume cron timing
alone guarantees upstream completion.

The global scheduler switch and individual job switches default to disabled.
Schedules are configuration defaults only; no trigger was activated. The
coordinator retries classified transient provider failures with bounded
attempts and honors bounded provider `Retry-After` delays. Durable job leases
are required outside the local profile. The publication pointer is changed
only after validation; no read endpoint has been switched to the new tables.

## Cache integration

The Spring `MarketDataCache` is wired into publication input-page and
market-regime loads. It also stores parsed source records under independent
source keys and receives source-scoped invalidations after changed commits;
quote/history changes invalidate technical and publication-input caches,
fundamental/enrichment changes invalidate publication inputs, and catalog or
macro changes invalidate dependent calculations. It remains an in-process
cache, so separate backend instances do not share cache entries. Equities,
Dashboard, Explore, and Portfolio legacy read services are not yet switched to
this cache or to the new tables; this remains an explicit integration blocker.

## Credential configuration

Tracked configuration now uses environment-backed blank fallbacks for Turso,
Upstox analytics, OIDC, and broker client secrets; no plaintext secret default
is intentionally retained. The Turso auth token, Upstox analytics token, and
OIDC client secret formerly present as tracked defaults require manual review
and rotation by the credential owners. No rotation or secret-management
deployment was performed. Authentication flow behavior was not changed.

## Validation performed

Focused tests use synthetic provider fixtures, fake stores, Mockito statement
responses, and isolated SQLite schema/migration fixtures. Latest focused run:

- Clean compile of **239 main and 48 test source files** succeeded.
- Final focused run: **60 tests, 0 failures, 0 errors, 0 skipped**.
- Backend package build (`mvn -f backend\investiq-backend\pom.xml
  -DskipTests package`): **BUILD SUCCESS**.
- Isolated SQLite tests execute V001, legacy migration behavior, and the
  publication store's staging writes, foreign-key-linked decision/summary
  writes, row-count validation, active-pointer switch, and rollback.
- The market-regime lookup and provider pipeline statements are still tested
  through mocked Turso statement execution rather than a live Turso service.
- No live provider parity, production Turso billing, or scheduler execution
  was measured.

## Remaining blockers / production decision

1. Align Yahoo fundamentals wire-level multi-symbol batching and per-symbol
   retry/status behavior with Python; Java currently uses bounded pages but
   one Yahoo quote-summary HTTP request per ticker.
2. Confirm Stage 3's scheduled serial provider orchestration is acceptable
   versus Python's on-demand, concurrent worker behavior.
3. Full numerical differential corpus for irregular/missing candle histories,
   JEV boundary cases, and all configured gate combinations remains incomplete.
4. Use the new cache from existing Equities, Dashboard, Explore, and Portfolio
   read services only after the read-side integration is separately approved;
   keep current application reads unchanged.
5. Measure real rows-read/written, network, and storage impact only against a
   separately approved non-production Turso database.
6. Manually review/rotate the Turso auth, Upstox analytics, and OIDC client
   secret values whose tracked defaults were removed; no credential value is
   reproduced.

**Production readiness: NO-GO.** Keep all jobs disabled until the blockers
above are resolved, V001 is separately reviewed/applied, non-production
provider/database validation is complete, and activation is explicitly
approved.
