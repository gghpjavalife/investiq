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
| Upstox NSE/BSE instrument master and BSE-only fallback | `UpstoxYahooMarketDataSource` → `investiq_instruments` | Implemented; source records and provider IDs are retained. Current NSE_FO contracts classify eligibility by exchange-qualified underlying key, ISIN, or symbol; eligibility provenance and 12-hour freshness use the existing catalog checkpoint and `source_payload_json`. |
| Upstox live market pulse | `UpstoxYahooMarketDataSource` → `investiq_equity_prices` | Implemented using the same quote endpoint and bounded instrument-key batches; partial batches fail rather than publish a partial successful checkpoint. |
| Upstox history sync | `MarketDataPipelineService` → `investiq_equity_history` | Normal incremental refresh remains on Upstox V2: first fetch looks back 380 calendar days, later fetches overlap the last stored date by three days and merge by trade date. An explicit local-only backfill workflow reuses the provider's V3 daily-range method (available from January 2000, up to ten years per request), limits each invocation to 400 provider requests, and uses a range/selection-specific checkpoint. It reads and merges only canonical `UPSTOX` history; existing candle dates win. Normal scheduling and checkpoints are unchanged. |
| Yahoo macro context | `UpstoxYahooMarketDataSource` → `investiq_market_context` | Implemented for the same five symbols. Java currently performs five chart requests instead of Python's grouped download. |
| Yahooquery fundamentals queue | `YahooFinanceHttpClient` / `UpstoxYahooMarketDataSource` → `investiq_equity_fundamentals` | Java requests Yahoo quote-summary modules one ticker at a time in 15-instrument pages, preserves full provider JSON, uses seven-day freshness, and applies bounded retries with delta/date `Retry-After` parsing. Successful records in a partially failed page are checkpointed and skipped on retry. Python makes a multi-symbol `yahooquery` batch call and persists a completed missing-data status; Java deliberately fails an empty/missing result to avoid replacing prior valid data. Wire-level batching and Python's exact 60-second retry queue semantics are not identical. |
| Lazy Stage 3 option, news, profile, analyst, and consensus enrichment | `UpstoxYahooMarketDataSource` → `investiq_equity_enrichment` | Mapping, nearest-expiry option-chain metrics, Yahoo fields/news, source separation, freshness, 500 ms Upstox request pacing, bounded 429/5xx/network retries, and delta/date `Retry-After` parsing are implemented. Fresh per-source rows are reused; successful writes survive partial failures and stale/missing symbols remain retryable. A shared durable lease serializes priority and weekly enrichment. Java processes symbols serially; Python runs up to ten workers and fetches Yahoo/options concurrently. |
| Priority Stage 3 selection and publication | `PriorityStage3EnrichmentService` → `MarketDataPipelineService` → `EquitySummaryPublicationService` | Selects confirmed F&O names or relaxed-baseline names (`LTP >= 10`, volume `>= 25,000`, ADX `>= 14`) from the active READY publication. Uses a distinct priority checkpoint and 15-minute idempotency bucket, refreshes only expired source records, and republishes only when enrichment is pending. A failed publication leaves the pending checkpoint for recovery and the prior READY pointer unchanged. |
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

Publication enumerates active instruments with keyset pages of 25 and uses a
configurable bounded-universe limit (default 10,000); missing or duplicate
instrument keys fail before staging. Decision and summary rows are persisted
in batches of 20. Before activation, validation requires both persisted table
counts to equal the enumerated publication count, so an incomplete write
cannot replace the current READY publication.

Publication input omits a legacy GGHP identity only when its decoded key and
stored `legacy_gghp` provider ID match an active Upstox identity and MIC,
exchange, ticker, and available trading-symbol/ISIN metadata agree. Unverified
legacy-only instruments remain eligible; any remaining duplicate MIC+ticker
identity fails before staging. Legacy-only history is copied additively under
the canonical instrument key with source `LEGACY_GGHP_RECONCILED`; original
legacy and Upstox history rows remain intact. The reconciliation can be reversed
by emptying only that reconciliation-owned source row.

Reconciliation and reversal are explicit service operations with no scheduler
hook. Before reading or writing history, they require cross-process leases,
reject any RUNNING coordinator job, and acquire the coordinator job keys, shared
Stage 3 lease, publication lease, and legacy-migration lease in sorted order.
Lease ownership is rechecked before each batch; partial lease acquisition is
released on conflict.

The default upstream schedules are ordered as catalog (00:30 IST),
fundamentals (00:45), history (01:00), then intraday quotes (09:00-15:57).
Only a successful quote sync dispatches publication; source freshness and
version checks remain authoritative. Technical calculations and JEV decisions
run inside publication, so their standalone job keys are disabled. The legacy
cache-sync and market-data-refresh keys remain visible only as disabled status
entries because no execution adapters exist. Enrichment continues as its
separate scheduled sync and is consumed only while fresh. Priority Stage 3 is
registered as a separate 15-minute job (08:30-16:15 Asia/Kolkata, weekdays),
matching the effective Modal cron range; the Java service also gates execution
to that window. Its job key, idempotency bucket, checkpoint, and shared
Stage 3 lease are separate from weekly full-universe enrichment.

Source jobs remain independently configurable, with one explicit dependency:
each successful scheduled quote sync dispatches publication using that quote
run's idempotency bucket. Scheduled quote sync bypasses the quote-cache
freshness short-circuit so each three-minute scheduled bucket can refresh once;
the coordinator prevents duplicate work for the same bucket. Publication is
also scheduled as a 16:05 Asia/Kolkata fallback, after the quote window.

Catalog, quotes, and fundamentals require fresh successful checkpoints before
publication. History readiness accepts either a fresh successful Upstox history
sync or a separate successful canonical-history attestation. The attestation
uses only persisted canonical Upstox equity history and verifies catalog-bound
instrument coverage, exchange-calendar freshness, unique trade dates, OHLCV,
and stored row count/content hashes. It does not change the ordinary history
checkpoint, and history sync/backfill invalidates it before writing. Publication
captures the selected history source fingerprint and rechecks it before
activation; read-time validation also rejects an invalidated, stale, or
catalog-mismatched attestation. Market regime is loaded once and included in the
snapshot hash. Enrichment syncs independently and valid, unexpired rows are
joined when available. Publication holds a universe-keyed durable lease,
verifies lease ownership in the active-pointer SQL statement, and retains the
prior active pointer until all staged rows validate. Lease timestamps use the
same fixed UTC precision as the durable execution repository.

While an equity-quotes sync is running, its checkpoint stores
`catalog_last_succeeded_at` with the cursor so a resumed attempt can detect a
changed instrument catalog. Successful completion writes the standard
non-running checkpoint with an empty cursor and `completed_at`; it intentionally
does not retain that resume-only fingerprint. Completed quote checkpoints are
not resumed, so a later quote sync that actually runs starts from the beginning.

This is **freshness/version validation**, not a complete automatic dependency
orchestration graph for all source jobs. Technical and JEV calculations occur
inside the atomic publication step; there are no separately persisted
calculation stages. Operators must not assume timing alone guarantees other
upstream jobs have completed.

## Local one-shot operator execution

The local profile can expose `POST /api/v1/scheduling/manual-pipeline` only
when `INVESTIQ_PIPELINE_MANUAL_ENABLED=true`. It requires an
`INVESTIQ_PIPELINE_OPERATOR_TOKEN` of at least 32 characters, local loopback
authentication, and `investiq.scheduling.enabled=false`; startup rejects
enabling manual execution alongside cron scheduling. The operator token is
compared in constant time and is never included in execution results or logs.
Manual execution also requires the durable Turso execution store and
cross-process leases.

The request contains a UUID `runId` and a prefix of this strict stage order:
`instrument-catalog-sync`, `equity-fundamentals-sync`,
`equity-history-sync`, `market-quotes-sync`,
`equity-summary-publication`. Each requested stage goes through the existing
coordinator, idempotency record, retry policy, and lease. The runner stops at
the first failed or overlapping stage; publication can only run last and still
uses the existing checkpoint freshness, STAGING/validation/READY/pointer path.
Use the same `runId` to safely retrieve existing successful stage results;
use a new UUID to resume after a failed attempt, allowing durable checkpoints
to skip completed work.
The standalone manual job `equity-history-attestation` is also supported; it
validates existing canonical history without provider requests and cannot be
combined with other stages in the same request.

Example PowerShell invocation after setting the enable flag and loading the
operator token from the approved local secret source (the backend must be
started with those settings):

```powershell
$request = @{
    runId = [guid]::NewGuid().ToString()
    jobKeys = @(
        "instrument-catalog-sync",
        "equity-fundamentals-sync",
        "equity-history-sync",
        "market-quotes-sync",
        "equity-summary-publication"
    )
} | ConvertTo-Json

Invoke-RestMethod `
    -Uri "http://127.0.0.1:8080/api/v1/scheduling/manual-pipeline" `
    -Method Post `
    -Headers @{
        Origin = "http://localhost:4200"
        "X-InvestIQ-Operator-Token" = $env:INVESTIQ_PIPELINE_OPERATOR_TOKEN
    } `
    -ContentType "application/json" `
    -Body $request
```

The endpoint is opt-in and was validated with synthetic fixtures only. Do not
enable it or submit this request as part of builds/tests; no live provider call
or pipeline job has been run through this mechanism.

### Manual legacy-history reconciliation

The local manual reconciliation API reuses the same operator-token header and
requires the local profile, manual execution enabled, automatic scheduling
disabled, and the durable Turso lease store. First POST a UUID `runId` to
`/api/v1/scheduling/manual-history-reconciliation/preflight`. A safe preflight
returns an expiring confirmation code plus verified mapping/history counts,
OHLCV conflicts, active execution and lease conflicts, and the active READY
publication identity. The preflight performs reads only; it creates no durable
execution and acquires no leases.

Only after reviewing that result, POST the same `runId` and returned
`confirmationCode` to `/api/v1/scheduling/manual-history-reconciliation/confirm`
with `X-InvestIQ-Operator-Token`. Confirmation rereads the snapshot and rejects
changed inputs, conflicts, expired or reused confirmations, duplicate run IDs,
or active competing work before invoking the existing reconciler through the
durable coordinator. There is no public reversal endpoint. These endpoints
must not be used without separate approval for the actual reconciliation.

### Manual Upstox V3 daily-history backfill

The local operator controller also exposes
`POST /api/v1/scheduling/manual-history-backfill/dry-run` and
`POST /api/v1/scheduling/manual-history-backfill/execute`. Both require the
same local profile, manual enablement, operator-token header, disabled global
scheduling, and durable Turso lease configuration as the manual pipeline API.
The dry run resolves only the explicitly supplied active canonical Upstox
keys, validates the requested dates, and reports estimated requests, bounded
batching, and the checkpoint identity without calling Upstox or writing Turso.

The request shape is:

```json
{
  "runId": "<UUID>",
  "fromDate": "2025-12-03",
  "toDate": "2025-12-08",
  "instrumentKeys": ["NSE_EQ|<canonical-instrument-id>"],
  "confirmed": false
}
```

After reviewing the dry-run, use the same UUID and request on the execute route
with `"confirmed": true`. The existing `equity-history-sync` durable lease
serializes execution. Each call processes at most 400 instruments with
sequential V3 requests paced at 1.2 seconds and saves progress in a checkpoint
keyed by date range and a stable selected-key fingerprint; use a new UUID for
each later resume call. History writes use source `UPSTOX`, merge only missing
dates within the requested range, and preserve already-stored candle values.
Empty provider responses advance the range-specific cursor without creating a
global no-history marker. The workflow never reads legacy GGHP history and
does not alter normal incremental history checkpoints or scheduling.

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
responses, and isolated SQLite schema/migration fixtures. The latest clean
focused Java run recompiled **271 main and 63 test source files** and ran the
manual backfill, provider, store, controller, and operator-service suites:

- **81 tests, 0 failures, 0 errors, 0 skipped**.
- Backend package build (`mvn -f backend\investiq-backend\pom.xml
  -DskipTests package`): **BUILD SUCCESS**.
- The V3 backfill itself was not executed; no live Upstox request or Turso
  write was made.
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
2. Coordinate Python Modal and Java priority schedules before activation to
   prevent duplicate provider traffic and publication work. Java remains
   serial per symbol, while Python uses up to ten workers and concurrent
   Yahoo/options calls; validate runtime duration against the 15-minute cadence
   in an approved non-production environment.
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
