# InvestIQ Turso Schema: Step 1 Design and Verification

## Scope and evidence

This is an additive schema design, not a production migration or cutover.
The SQL is isolated from local Flyway migrations and has only been applied to
temporary SQLite test files. No Turso connection, database query, provider
request, scheduler, broker sync, or Python job was run. The Python reference
at `C:\Users\GuruswamyChinnaKrish\PycharmProjects\WH_AI` was inspected only.

The reported 111.58 MB, 2,830 instruments, 16.5 MB `/rows` response, 9.10
seconds, and cumulative Turso counters are user-provided observations; none
was remeasured in this step. The Python DDL and query paths below are
source-inspected contracts, not proof of the live Turso schema or data counts.

## Executive summary

The strongest source-level cost risks are: full scanner-batch reads carrying
rich row JSON; a post-feature backfill that retrieves candle and fundamentals
JSON for selected symbols; repeated full scanner publication writes; whole
history-document upserts; a scheduled forced enrichment refresh; runtime
legacy schema checks and timestamp-format updates; high-frequency scheduled
Stage 1/2 runs; a weekly job that can overlap manual dispatch; a Java read
cache that is local-profile-only and non-expiring; and the reported 16.5 MB
Equities response. These are risks from inspected code and supplied
observations, not measured production costs. The actual Turso rows-read and
rows-written attribution remains UNVERIFIED.

## A. Existing GGHP table inventory

`src\services\stage_cache.py` declares or creates these nine shared Turso
tables. This inventory is not a live `sqlite_master` listing.

| Legacy table | Source-defined key and data | Source-defined indexes / notes |
|---|---|---|
| `equity_universe` | `selection_key`; full `universe_snapshot_json`; `updated_at` | Generic stage-cache table; unique key index |
| `equity_stock_enrichment` | `enrichment_key`; `enrichment_json`; `fetched_at` | Generic stage-cache table; unique key index; cache key incorporates a token fingerprint, not the raw token |
| `equity_fundamentals` | `symbol`; `instrument_key`; status, attempts, retry, lease, error, timestamps, `data_json` | Primary/unique symbol key; status/lease fields support the provider queue |
| `daily_equity_history` | `instrument_key`; `candles_json`; checkpoint date, bar count, `updated_at` | One JSON-array row per instrument in the legacy contract |
| `equity_pipeline_leases` | `lease_key`; owner; expiry | Primary/unique lease key |
| `equity_ai_theses` | `thesis_key`; `instrument_key`; `thesis_json`; `created_at` | Primary/unique thesis key |
| `equity_scanner_meta` | `universe_key`; active batch; publication timestamp, total, `stats_json` | Primary/unique universe key |
| `pipeline_jobs` | `job_key`; owner/status; start/update/finish timestamps; error | Current state by job key, not an execution history |
| `equity_scanner_features` | `(batch_id, instrument_key)`; ticker/exchange, scalar features, `row_payload_json`, timestamp | Two secondary indexes on batch/universe and batch/universe/instrument, plus the composite primary key |

Other source-declared local stores are not Turso and are intentionally not
part of the shared market-data schema. The Python `sqlite_provider.py`
declares `user_settings` (owner preferences and encrypted sensitive values),
`device_metadata`, `storage_records`, and `oauth_states` (state digest,
expiry, encrypted context). InvestIQ also has an owner-scoped local encrypted
broker-credential vault. Their database contents were not opened or read.

The scanner payload contains more than a list projection. Its source writer
stores nested `row_payload_json`; the adapter also backfills returns from
history and fundamentals. `equity_scanner_features` keeps the active and one
prior batch for a universe in the Python writer. Source code also dynamically
creates/extends legacy tables and has a helper that can drop old readable
timestamp columns. That behavior was not executed; do not use it as the
InvestIQ migration mechanism.

The listed tables and their columns, constraints, and indexes have not been
compared to the live database. No production row counts, foreign keys,
historical versions, or query plans were inspected. No foreign-key
declarations were present in the inspected legacy DDL snippets.

Source-inspected read/write shapes with high cost potential:

- Scanner snapshot loading reads the active metadata and then the complete
  matching feature batch; InvestIQ's Java adapter fetches scanner rows in
  pages of up to 1,000 and allows up to 10,000. This is not equivalent to the
  UI's visible page size.
- `backfill_equity_scanner_feature_data` selects `candles_json` by batches
  of up to 400 instrument keys (eight batches for 2,830 keys), then selects
  fundamentals JSON by batches of up to 400 expanded ticker variants (up to
  15 batches for 5,660 variants). It parses those JSON documents in the
  producer process. Actual matches and query count depend on the caller.
- Stage 3 Java cache lookup issues enrichment-key `IN` queries in batches of
  up to 400. Candidate keys include token fingerprints and symbol aliases;
  no runtime query count was collected.
- Python schema initialization issues table-info/index metadata queries.
  Timestamp normalization can issue table-wide `UPDATE ... WHERE
  typeof(timestamp) IN ('integer','real')`; this only changes matching legacy
  rows but may scan a table on a cold worker.
- Scanner batch insertion uses SQLite JSON expansion (`json_each`) in
  250-row batches. No production `EXPLAIN`, full scan, or write was run.

Equities `/rows` evidence: the 16.5 MB, 319-filtered-record, 10-row-visible
figures came from the user, not a request captured here. Source confirms that
scanner records include nested `row_payload_json` and that Java's legacy
scanner adapter is configured to fetch rows in batches up to 1,000 (maximum
10,000). This makes large nested records a plausible cause; it does not prove
whether that response contained exactly 319 rows, additional hidden rows, or
which JSON fields account for the bytes. Field-by-field size, HTTP status,
returned record count, duration and Turso reads are UNVERIFIED. The new
summary/detail split is designed to avoid sending nested payloads on the list
request; no REST or UI contract was changed in Step 1.

The legacy persisted payloads are already transformed by Python before
writing (fundamentals are extracted into selected modules/fields, and
enrichment is normalized). Step 1 can preserve every value currently stored;
it cannot recover upstream fields that the old provider adapter discarded.
Future Java adapters should persist their complete captured source payload
where provider terms and data minimization permit.

## B. Python provider and scheduled-job inventory

All frequencies below are declared schedules or source TTLs, not observed
successful runs.

| Job/provider | Inputs and behavior | Legacy persistence / future Java job |
|---|---|---|
| Stage 0 instrument bootstrap | Upstox `https://assets.upstox.com/market-quote/instruments/exchange/complete.json.gz`; BSE listings are normalized into the universe. Stage 0 cache TTL is 12 hours. | `equity_universe` -> `investiq_instruments` plus one current `investiq_universe_snapshots` row; future instrument-catalog sync |
| Macro context | `yfinance.download`, five Yahoo Finance anchors, daily interval, one-year request. Macro cache TTL is five days. | Preserved inside the exact legacy universe snapshot JSON; a future sync may project it into `investiq_market_context` |
| Fundamentals | `yahooquery` modules persisted by symbol; seven-day freshness; batches of 15 with pacing. Scheduled with Stage 0. | `equity_fundamentals` -> one `investiq_equity_fundamentals` row per provider symbol |
| Daily candles | Normal Java incremental refresh uses the Upstox V2 daily endpoint; the provider also exposes an explicit V3 daily-range method. V3 daily history is available from January 2000, with a maximum ten-year range per request. The current pipeline does not invoke V3. Initial V2 lookback is 380 days; minimum history is 260 bars. Resume uses a checkpoint with a three-day overlap. | `daily_equity_history` -> one complete JSON-array row per instrument/provider in `investiq_equity_history` |
| Live quotes | Upstox v2 `/market-quote/quotes`, requests in batches of up to 500. In-process TTL is 180 seconds during market hours and 3,600 seconds while closed. | Quote fields from scanner features are preserved in the active `investiq_equity_summary`; migration does not synthesize `investiq_equity_prices` |
| Stage 2 features / JEV | Source-derived calculations combine instrument, quote, history, fundamentals and macro context; no provider API is needed for the calculation itself. | `equity_scanner_features` / `equity_scanner_meta` -> publication decisions and a summary row that contains the current indicators |
| Stage 3 enrichment | Upstox v2 `/option/contract` and `/option/chain`; Yahooquery `Ticker.get_modules` and `Ticker.news` for financial/profile/consensus/news data. Default cache TTL seven days; rate-limit records have a 30-second minimum. | `equity_stock_enrichment` -> provider-separated `investiq_equity_enrichment` rows |
| Stage 4 thesis | Gemini is invoked by the explicit thesis path, not by the inspected periodic schedules. Memory TTL 15 minutes. | `equity_ai_theses` -> `investiq_ai_theses` for shared market research only |
| Job/lease coordination | Pipeline stage leases and current job status protect some concurrent workers. | Legacy lease/current-state tables -> `investiq_job_leases`, `investiq_job_executions`, and source checkpoints |

Schedules read from source:

| Job | Declared schedule | Cost/overlap observation |
|---|---|---|
| Modal Stage 0 + fundamentals | `30 0 * * 1-5` | One weekday invocation |
| Modal full-universe Stage 1 + 2 | `*/3 3-10 * * 1-5` | Up to 160 weekday invocations if every cron slot runs; market-hours guard is commented out in the inspected worker |
| Modal priority Stage 3 | `*/15 3-10 * * 1-5` | Up to 32 weekday invocations |
| Modal full equity pipeline | `30 12 * * 1-5` | One weekday invocation; schedule is separate from the 3-minute worker |
| GitHub history backfill | `0 12 * * 1-5`, plus manual dispatch | Its 90-minute timeout can overlap the separate 12:30 pipeline; concurrency groups differ |
| GitHub weekly enrichment | `0 2 * * 0`, plus manual dispatch | Weekly full-universe provider refresh; source uses forced refresh and up to ten workers |
| GitHub keepalive | Every six hours | Keepalive only; no Turso data job found |

Those declarations total roughly 195 weekday invocations before weekly work
if every slot is executed. This is a schedule-derived upper bound, not an
observed run count. Deployed scheduler state, external/manual dispatches,
execution logs, retries, and actual overlaps are UNVERIFIED. No job was
triggered.

## C. Legacy-to-InvestIQ mapping

| Legacy source | Proposed destination |
|---|---|
| `equity_universe` | Exact source snapshot in `investiq_universe_snapshots`; embedded listings map to `investiq_instruments` |
| `daily_equity_history` | `investiq_equity_history` |
| `equity_fundamentals` | `investiq_equity_fundamentals` |
| Stage 1 quote fields in scanner payload | `investiq_equity_summary` for the active publication; the migration does not synthesize `investiq_equity_prices` rows |
| Stage 2 indicators in scanner payload | `investiq_equity_summary` current projection; historical publication data remains in `investiq_equity_decisions` |
| `equity_stock_enrichment` | `investiq_equity_enrichment` (keep the legacy composite under its original source identity; future provider records are independent) |
| `equity_scanner_meta` | `investiq_equity_publications` |
| `equity_scanner_features` | `investiq_equity_decisions` plus compact `investiq_equity_summary` |
| Yahoo macro anchors nested in Stage 0 | Exact legacy snapshot JSON in `investiq_universe_snapshots`; no separate macro rows are synthesized during migration |
| `equity_ai_theses` | `investiq_ai_theses` |
| `equity_pipeline_leases` | `investiq_job_leases` |
| `pipeline_jobs` | At most one clearly marked legacy/current-state execution record in `investiq_job_executions`; subsequent Java runs get unique execution rows |

Existing `instrument_key` values such as provider-specific `NSE_EQ|...` or
`BSE_EQ|...` are retained as provider IDs. Step 2 uses a MIC plus
base64url-encoded `LEGACY_GGHP` provider-key identity because the source data
does not provide a verified, complete ISIN crosswalk. It stores available
ISINs and provider IDs, does not merge cross-provider aliases, and blocks
unrecognized/ambiguous exchange keys instead of deriving identity from a
bare ticker. Resolving canonical ISIN identities across providers is a
separate prerequisite for a later catalog sync.

## D. Final schema and cost-oriented design

The schema creates 17 tables. It uses source-owned rows so one provider's
refresh does not replace another provider's data. It does not create a
per-candle, per-indicator or per-metric table.

| Table | Why it exists; expected data shape | Read/write and cache role |
|---|---|---|
| `investiq_schema_migrations` | One row per applied schema version | Migration control; no market-data reads |
| `investiq_instruments` | One row per canonical listing; target about 2,830 current listings | Indexed market/ticker and ISIN lookup; shared instrument cache |
| `investiq_universe_snapshots` | One current row per universe/source, including the exact legacy snapshot JSON | One point read per source refresh; archive/validation, not list rendering |
| `investiq_equity_prices` | One row per instrument/provider, not one per quote event | Quote cache key; conditional upsert only if content hash changed |
| `investiq_equity_history` | One row per instrument/provider with the complete JSON candle array | Primary-key lookup; never expand candles into rows |
| `investiq_equity_fundamentals` | One provider row per symbol/listing; status/lease/error plus the entire currently stored provider JSON | Independent seven-day cache and retry queue |
| `investiq_equity_enrichment` | One row per instrument/source/cache identity | Separate source TTL/invalidation; no provider-combined future payload |
| `investiq_market_context` | One current row per macro symbol/source (five current anchors) | Small global context cache |
| `investiq_equity_publications` | One row per retained publication/universe; preserve active and prior legacy publications | Atomic publication pointer; compact stats only |
| `investiq_equity_decisions` | One row per instrument/publication/config; retains the scanner payload and complete normalized legacy row | Lazy detail lookup by composite key; no list query should fetch this JSON |
| `investiq_equity_summary` | One current compact projection per universe/instrument, including common scanner fields and current indicator JSON | Indexed list/filter/sort and SQL pagination; projection updates only when changed |
| `investiq_ai_theses` | One row per shared thesis key | Separate manual/AI cache and retention from price data |
| `investiq_source_sync_state` | One row per source/dataset | Independent checkpoints and source-version-based invalidation |
| `investiq_job_executions` | One row per job attempt | Idempotency key and indexed job history; apply bounded retention |
| `investiq_job_leases` | One row per active lease key | Atomic single-owner lock; short-lived control data |
| `investiq_migration_tombstones` | One row per detected source deletion/key | Reconciliation evidence; does not physically delete destination data |

Source/cadence for each table (frequencies are source declarations, not
observed runs):

| Table | Source and refresh |
|---|---|
| `investiq_schema_migrations` | Manual reviewed schema deployments |
| `investiq_instruments` | Upstox/BSE catalog; Stage 0 declared daily, 12-hour cache TTL |
| `investiq_universe_snapshots` | Each source snapshot changes; Stage 0 catalog freshness is 12 hours |
| `investiq_equity_prices` | Upstox quote source; Stage 1 schedule declares 3-minute runs |
| `investiq_equity_history` | Upstox candles; GitHub workflow declares weekday refresh |
| `investiq_equity_fundamentals` | Yahooquery; Stage 0 weekdays, seven-day freshness |
| `investiq_equity_enrichment` | Upstox/Yahooquery; weekly workflow, six-day TTL and forced refresh |
| `investiq_market_context` | Yahoo Finance; five-day freshness |
| `investiq_equity_publications` | Full scanner pipeline; source declares weekday 12:30 run |
| `investiq_equity_decisions` | Stage 2 output, written per published scanner batch |
| `investiq_equity_summary` | Stage 2/current publication; conditional on changed summary hash |
| `investiq_ai_theses` | Explicit Stage 4/Gemini path; no periodic schedule found |
| `investiq_source_sync_state` | Updated by each provider/dataset attempt or checkpoint |
| `investiq_job_executions` | One append per future job attempt; bounded retention required |
| `investiq_job_leases` | Acquired/renewed/released by each independent job |

History uses one JSON-array row per instrument/provider, never one row per
candle or year. The source already stores one row per stock, and no measured
or verified evidence justified sharding. One-row storage minimizes migration
rows and point reads; changed histories may rewrite the complete retained
array. Content-hash checks prevent unchanged destination rewrites. Write-byte
trade-offs require isolated measurement; no Turso savings are claimed.

The 16-table split is driven by different owners, refresh/retention or query
patterns (prices vs history; fundamentals vs enrichment; source checkpoint
vs execution history; full decision detail vs listing projection). It is not
an API-per-table design. Market data only belongs in shared Turso. Portfolio
holdings, broker holdings, preferences and personal AI output remain
user/owner isolated under the existing browser/server boundary.

Technicals are not a separate table: their current indicator JSON, input
hashes and calculation version live with the one-row-per-universe/instrument summary.
Frequently displayed scalar features are projected there as well. Stage 2
owns those values, so this avoids one extra row per listing and a
cross-table read for the current projection. Financial source values remain
decimal text; floating point is limited to existing non-currency calculation
outputs. Versioned historical decision payloads retain the published
calculation outputs.

## E. Expected row counts and total

These are planning ranges, not observed row counts. They use the
user-provided approximate 2,830 listing universe and the source's 380-day
initial candle lookback.

| Table | Approximate initial rows | Bound / uncertainty |
|---|---:|---|
| `investiq_schema_migrations` | 1 | One V001 record |
| `investiq_instruments` | ~2,830 | Unique canonical listings after identity reconciliation |
| `investiq_universe_snapshots` | 1-3 | Existing composite snapshot plus any independently preserved current sources |
| `investiq_equity_prices` | 0-2,830 | Populate from verified current data when available; otherwise first quote sync |
| `investiq_equity_history` | ~2,830 | One complete JSON-array row per instrument/provider |
| `investiq_equity_fundamentals` | 0-2,830 | Queue/status rows may be absent or incomplete; preserve both provider and record-update timestamps |
| `investiq_equity_enrichment` | 0-5,660+ | Zero to two current source rows per listing after source-key normalization; legacy token-fingerprint variants may add rows, actual count unknown |
| `investiq_market_context` | 0 at migration | Macro data remains losslessly in the legacy snapshot JSON; a separate projection is future work |
| `investiq_equity_publications` | 2 | Active + prior only if present in legacy |
| `investiq_equity_decisions` | 0-5,660 | Up to two retained batches x 2,830; excludes unmapped/rejected only if those are not in legacy |
| `investiq_equity_summary` | 0-2,830 | Current listing projection |
| `investiq_ai_theses` | UNVERIFIED | Legacy count not queried; cache/history policy is needed |
| `investiq_source_sync_state` | 18 | Nine source tables x base and catch-up checkpoints |
| `investiq_job_executions` | 1+ | One migration execution plus one current-state record per legacy pipeline job |
| `investiq_job_leases` | 0-2 at migration | Expired leases should not be reactivated |
| `investiq_migration_tombstones` | 0+ | One per detected deleted source record/listing; destination rows are not deleted |

Assuming about 2,830 instrument rows, 2,830 fundamentals rows, two scanner
publications, and one current summary, the subtotal is approximately
**17,000-23,000 rows**, depending mainly on enrichment rows. If fundamentals
are absent, reduce this range by up to 2,830. The estimate excludes unknown
AI thesis history, tombstones, additional enrichment variants and future
providers. It includes one history row per instrument/provider and 18 source
checkpoints. This is planning arithmetic, not a production count or storage
estimate.
Execution history must have a declared
retention policy (for example, 30 days for successful attempts and 90 days
for failures) before its long-run row/storage cost is knowable.

Total bytes cannot be calculated safely from the inspected source. The
current 111.58 MB is user-reported; no data export or payload enumeration
was performed. New storage will temporarily add data while legacy tables
remain untouched, so the online migration phase can require close to an
additional copy of migrated content plus compact projections. Measure bytes
with synthetic fixtures and an isolated database; do not infer MB from row
counts.

## F. JSON and precision strategy

- Preserve source JSON as SQLite `TEXT`, guarded by `json_valid` and expected
  object/array shape checks. Direct-copy JSON and timestamps remain exact
  text. History candle arrays are copied as one unchanged JSON value; hashes
  and candle count are checked without parsing/rebuilding candle elements.
- Preserve each full scanner `row_payload_json` in the decision row.
  Frequently filtered fields are scalar projections, and the summary table
  is intentionally a compact rebuildable projection. No list query reads
  the detailed payload.
- Preserve raw price/volume decimals as decimal text. Do not use SQLite
  `REAL`/`NUMERIC` affinity for source monetary values. Existing calculated
  score/indicator projections may use `REAL` only where the current
  calculation contract is already floating point; source JSON remains the
  verification record.
- Preserve timestamp text exactly in `source_updated_at`; `synced_at` is a
  separate destination timestamp. Migration time must never overwrite source
  time.
- Keep distinct legacy update/fetch times distinct; the fundamentals table
  has both `source_updated_at` and `record_updated_at` for the legacy
  `last_updated` and `updated_at` values.
- Keep provider enrichment rows separate by `source`; use
  `source_context_hash` only as an opaque, non-secret scope discriminator.
  Never persist access tokens or account credentials.
- `content_hash` is computed over the projected source fields. The Step 2
  importer compares hashes in destination UPSERTs so unchanged records do
  not receive updates.
- Error text is copied only after checking for accidental secret/token
  disclosure. If sanitization is necessary, preserve the legacy source
  untouched and record a safe error code/redaction marker; do not copy a
  credential into the new shared database or this report.

## G. Indexing and query-cost model

The migration uses stable `instrument_key` primary keys for identity and only adds
secondary indexes for known access paths: instrument ISIN and market-active
listing; fundamentals instrument/retry queue; enrichment instrument;
publication active pointer/time; compact summary filters/sort; thesis by
instrument/time; job history by job/time. It intentionally does not index
every decision scalar, timestamp, JSON property, lease expiry, or tiny sync
table. Extra indexes cost storage and are maintained on every write.
Ticker is not unique: it is a search/display attribute, not a globally
unambiguous key. Provider IDs are retained in the instrument JSON object.

Target query shapes:

1. Equities list: `investiq_equity_summary` with MIC/status/horizon filters,
   stable order and SQL `LIMIT/OFFSET` or keyset pagination. At page size 10,
   target is 10 returned summary rows, not 2,830 rich JSON rows.
2. Expand one stock: exact `instrument_key` point reads for price,
   fundamentals, summary/calculation, enrichment, and history;
   do not load history for the list page.
3. Full detail history: exact instrument/provider point lookup; request it
   only for an expanded stock.
4. Publication read: one active publication pointer followed by summary;
   read decision JSON only for an expanded row.
5. Provider refresh: exact source key lookups and content-hash comparison.

The synthetic SQLite query-plan test confirms the summary listing index is
eligible for its target predicate. This is not a Turso Cloud plan or billing
measurement. A SQL index can reduce rows examined but rows-read cost must be
measured separately on an isolated Turso database.

### Expected operation and storage shape (not Turso billing)

| Use | Proposed rows returned/written | Cost boundary |
|---|---:|---|
| Equities page, size 10 | Target 10 summary rows, plus at most one publication pointer | No `row_payload_json`; actual rows examined and response bytes await an isolated implementation test |
| One instrument detail | Usually one price, one fundamentals row, one summary, source-specific enrichment row(s), and 2-3 history rows for a 380-day range | Point/range lookups use keys; provider row count varies |
| Changed quote refresh | 0-2,830 row writes, only for changed instruments/providers | Hash comparison is an application protocol, not yet implemented |
| Daily history refresh | One full history row per changed instrument | Minimizes rows and reads; changed histories may rewrite the full JSON array |
| Fundamentals refresh | 0-2,830 provider rows | Seven-day freshness and content hash should skip unchanged values |
| Enrichment refresh | 0-2,830 per active source in the current provider set | Independent source TTL/hash; legacy weekly force refresh remains a suspected write/API pressure point |
| New scanner publication | Up to 2,830 decision inserts and up to 2,830 summary upserts; one publication/pointer | Historical detail is retained separately; changed summary projections can be skipped |
| Schema metadata | One row per migration version | Negligible market-data storage |

The 16.5 MB HTTP body cannot be translated to Turso rows-read. It is a
user-reported response size; serialized bytes, database rows returned,
database rows examined, and billable rows-read are distinct measurements.
The current source returns rich scanner data, so the proposed bounded summary
query is a credible correction target, but no field-level payload attribution
or Turso read counter was captured. Storage bytes for each table remain
UNVERIFIED because no real payloads were read or exported.

### Ranked follow-up priorities (not implemented here)

| Rank | Root cause and affected source | Smallest correction to evaluate | Expected benefit (unmeasured) | Validation |
|---:|---|---|---|---|
| 1 | Equities listing transports/loads rich scanner payloads; `backend/investiq-backend/src/main/java/com/investiq/portfolio/repository/HttpTursoResearchRepository.java`, Python `src\services\stage_cache.py`, Equities API contract | Read only indexed summary columns with server-side filters/order/page limit; fetch decision JSON only on expand | Highest likely reduction in HTTP bytes and rows returned; Turso rows-read effect must be measured | UI parity plus response-byte and isolated Turso counter comparison for one page |
| 2 | `publish_equity_scanner_features` deletes/reinserts each incoming batch and lacks per-row hash skipping; Python `stage_cache.py` | Write immutable publication batches and skip unchanged decision/summary rows; update active pointer after count/hash validation | Lower publication writes when values repeat; exact saving depends on changed fraction | Fixture with all-unchanged and partial-change inputs; assert affected-row counts |
| 3 | History upsert serializes the full retained candle array per changed instrument; Python `stage_cache.py` / `stage0_history_sync.py` | Keep one row per instrument/source and hash-skip unchanged histories | Minimizes rows and reads; changed histories still rewrite the array | Compare row counters and bytes for one-row fixtures; production costs remain unmeasured |
| 4 | Startup/cache initialization runs table-info checks and may format legacy numeric timestamps; Python `stage_cache.py` | Future Java sync owns fixed schema; do not run DDL/data-format sweeps during request/job startup | Removes repeated metadata scans and avoids rewriting already-normalized data | Instrument query count on cold worker fixture; source-only confirmation until Java migration exists |
| 5 | Weekly enrichment job uses forced refresh across the universe; Python `equity_enrichment_job.py` and `stage3_lazy_enrichment.py` | Refresh only expired/changed provider source records where freshness policy permits | Fewer enrichment row writes and provider calls; may trade freshness | Synthetic TTL/unchanged-provider fixture; count writes and refresh decisions |
| 6 | Modal schedules declare up to 160 Stage 1/2 and 32 Stage 3 weekday slots; `modal_worker.py` | Revisit schedule cadence/market-hours guard before Java schedules are enabled | Potential reduction in repeated reads/calculations; no observed run count | Compare execution logs and per-job Turso counter deltas on isolated/staging DB |
| 7 | GitHub history job can overlap separate 12:30 pipeline; `.github\workflows\equity-data-refresh.yml`, `equity_pipeline_modal.py` | Coordinate locks/checkpoints by dataset and ensure idempotent source writes | Avoid duplicate concurrent history reads/writes | Concurrent synthetic lease test and job logs; do not infer from cron alone |
| 8 | Java Turso local read cache has no TTL/invalidation and only works under the local profile; `HttpTursoResearchRepository.java` | Use explicit versioned cache keys/invalidation when new readers are implemented | Prevents stale reads and repeated reads within the defined cache scope | Unit tests for hit, expiry, invalidation and in-flight dedup; runtime hit metrics |
| 9 | Stage backfill fetches full history and fundamentals JSON for the caller's selected scanner rows; Python `stage_cache.py` | Load only the source fields/range required for calculation, after preserving existing calculations | Fewer large values parsed/transferred for narrower consumers | Synthetic selected-key tests; compare returned columns/rows and isolated Turso counters |
| 10 | Cold Stage 0 workers may hydrate the complete universe JSON from Turso; Python `stage0_bootstrap.py` / `stage_cache.py` | Keep canonical instrument catalog rows cached/versioned in Java and avoid rereading the full source snapshot for ordinary lookups | Fewer cold-start bytes/reads; exact request frequency unknown | Cold/warm worker fixture plus isolated counter and payload-byte measurement |

No percentage, row-cost saving, or latency improvement is claimed. The
current free-tier quota and its read/write/storage billing formula were not
verified here; compare these row/byte shapes against the actual plan before
selecting retention or refresh schedules.

## H. Cache ownership and invalidation

| Data/cache | Existing inspected behavior | New schema/cache contract | Verified hits? |
|---|---|---|---|
| Python universe | Turso `equity_universe`; Stage 0 TTL 12h; process memory also used | `investiq_instruments` + source snapshot version | No runtime hit counters |
| Python macro anchors | Five-day freshness | `investiq_market_context` source/version | No runtime hit counters |
| Python fundamentals | Turso status queue; seven-day freshness | One provider-owned source row; hash/version invalidates only that row and dependent calculations | No runtime hit counters |
| Python quote pulse | In-process cache: 180s open / 3,600s closed; batches up to 500 | Source-keyed quote row; Java cache TTL/config is separate from DB | No runtime hit counters |
| Python history | Turso row per instrument plus process cache; checkpoint-based incremental sync | One JSON-array row per instrument/source and content hash; cache the complete history and invalidate dependent calculations | No runtime hit counters |
| Python Stage 3 | Turso enrichment + process cache; seven-day default; weekly job overrides with six-day TTL and force-refresh | Independent source/cache key and per-source version/hash | No runtime hit counters |
| Python thesis | Turso thesis row and 15-minute process cache | Separate shared thesis key and TTL; personal analysis stays owner-isolated | No runtime hit counters |
| Java Turso read cache | `HttpTursoResearchRepository` local-profile-only map; max 256 entries/16 MiB; exact endpoint/query/args key; concurrent identical reads share an in-flight future | Do not rely on this cache for cross-process correctness; add explicit source-version keying/invalidation in the future Java data cache | No counters observed |
| Java read-cache freshness | No TTL or invalidation was found in this map; when full it stops admitting new entries; entries otherwise live until process exit | New cache must be bounded, TTL/source-version aware, and retain last valid data on refresh failure | Working at runtime UNVERIFIED |
| Java market-data service | 180s default freshness metadata; service itself delegates to provider snapshot and does not establish Turso persistence | Independent cache per stable instrument/source; no credential-bearing keys | Runtime provider cache UNVERIFIED |
| Browser IndexedDB | User holdings and personal data are kept separate from shared Turso market data | Keep user/account cache isolated; never copy OAuth tokens/secrets to browser state | No Turso equivalence intended |

The 16.5 MB `/rows` observation is not a cache measurement. Browser refresh,
navigation, tab changes, repeated page requests, request deduplication
outside the Java repository, and actual cache hit/miss counts were not
exercised in this step.

## I. Scheduler dependency and write-cost model

| Future Java job | Reads | Writes | Dependencies / isolation |
|---|---|---|---|
| Instrument catalog | Current provider version + source checkpoint | Changed instruments and one current source snapshot | Does not overwrite prices/history |
| Quote refresh | Active instruments/provider IDs | Changed quote rows and compact summary projection | Quote-source hash; no history rewrite |
| History sync | Per-instrument checkpoint + complete history row | At most one changed history row per changed instrument per run | Independent history checkpoint/lease |
| Fundamentals sync | Provider symbol + seven-day freshness/status | Changed fundamentals only | Does not rewrite history or enrichment |
| Technical calculation | Price/history/fundamental/macro versions | Update current indicators/input hashes in the summary only when inputs/config changed | Input hashes identify dependent invalidation |
| Scanner publication | Current technical/quote values | Publication, decision payloads, changed summary rows | Build/validate before flipping active pointer |
| Enrichment | Provider-owned source rows and provider IDs | Changed source row only | Separate source scope/version and TTL |

These are interfaces/schema provisions, not activated Java schedules. The
current Java coordinator reports that scheduling is disabled by default and
no trigger is registered. No schedules were enabled or run.

Cost estimate at source level: the current Python scanner publisher deletes
any rows for the incoming batch ID as an idempotency guard, inserts the full
batch in 250-row chunks without per-row content-hash skipping, counts the
inserted rows, updates one metadata row, then finds/deletes older batches
when retention exceeds two. At 2,830 rows this is up to 12 insert batches,
2,830 inserted rows, a full count query, and potentially deletion of an older
2,830-row batch per publication; the same-ID delete is normally zero for a
new batch. Actual Turso billed rows and execution frequency are UNVERIFIED.
The proposed writer should use content-hash skipping, bounded retention of
the active/prior publication, and a single pointer update only after
validation.

Current history upsert may rewrite the whole `candles_json` value for a
changed instrument. The selected one-row schema minimizes row count and point
reads rather than introducing unverified year partitions. Byte-level and
Turso row-cost effects require a future isolated measurement.

## J. Step 2 migration implementation and production prerequisites

1. The Java importer is explicit, disabled by default, and supports dry-run,
   resume, and validation-only modes. It reads source pages ordered by source
   PK and never writes to legacy tables.
2. V001 remains separate from Flyway/H2 and was applied only to isolated
   SQLite fixtures. Remote Turso SQL/function compatibility is unverified.
3. Durable source-schema fingerprints and per-table base/catch-up checkpoints
   permit resume. Catch-up rereads source rows because legacy has no CDC
   tombstones; unchanged target rows are hash-skipped.
4. Instrument keys use a MIC plus namespaced legacy provider key until an
   authoritative cross-provider ISIN mapping is verified. Ambiguous markets
   fail closed.
5. History remains one complete JSON-array row per instrument/provider. The
   importer validates candle JSON/count and verifies the source-row hash.
6. Mappings cover the nine known shared legacy tables, preserve JSON and
   timestamps, and block unknown tables/columns or unmappable required data.
7. Source/destination key and content hashes, active publication counts, and
   deletion tombstones are checked before parity can be declared. A final
   stable validation window is still needed while legacy writers continue.
8. No dual-write, read cutover, production data copy, or production schema
   application is implemented or authorized. See
   `INVESTIQ_TURSO_MIGRATION_STEP2.md` for instructions and detailed limits.

## K. Data-loss prevention and rollback

- V001 has additive DDL and no
  `DROP`, `TRUNCATE`, `ALTER`, rename, or legacy-table reference; its only
  insert is an idempotent row in its own migration ledger.
- The test creates a synthetic legacy table, applies V001 twice, and confirms
  its JSON and timestamp remain unchanged.
- `investiq_schema_migrations` records the version. Its checksum is nullable
  because no remote migration runner exists; a future runner must calculate
  a file checksum, reject version/checksum drift, and record the verified
  checksum before applying further versions.
- Keep schema application and data backfill separate. Rollback after a
  future cutover means switching application reads back to legacy; do not
  delete new tables or legacy data as part of rollback.
- Preserve durable batch checkpoints and fail closed with a safe error code;
  there is no separate failed-row quarantine. Do not substitute migration
  timestamps for source timestamps or coerce decimal values.
- No production migration, data copy, schema mutation, or cutover occurred.

## L. Migration file created

- `backend/investiq-backend/src/main/resources/db/turso-migration/V001__investiq_market_data.sql`

This is intentionally separate from `src/main/resources/db/migration`, whose
existing V1 migration is a local H2 baseline. The explicit Step 2 runner is
disabled by default and must not run at application startup without the
operator switch.

## M. Tests and build

Added `InvestiqTursoSchemaMigrationTests` using the existing SQLite JDBC
dependency and temporary local files. It verifies:

- V001 creates all 17 tables and is repeatable.
- V001 leaves an existing synthetic legacy table's JSON/timestamp untouched.
- JSON shape checks, primary-key duplication rejection, and foreign keys.
- Exact long decimal text, exact JSON candle text and timestamp preservation.
- Independent source rows and an example `content_hash` no-op UPSERT.
- The expected summary listing index appears in SQLite `EXPLAIN QUERY PLAN`.

Step 1's schema-only test result was 2 tests passed. Step 2 verification and
latest backend build results are recorded in
`INVESTIQ_TURSO_MIGRATION_STEP2.md`.

## N. Remaining blockers and decisions

1. A migration runner reuses the existing Turso HTTP/Hrana transport, but its
   metadata reads, JSON functions, UPSERT statements and write behavior have
   not been verified against Turso Cloud. Existing Flyway/H2 and local SQLite
   tests do not prove remote compatibility.
2. Live table columns/indexes, row counts, exact payload sizes, query plans,
   counters, concurrent users/schedulers and source-version history remain
   UNVERIFIED.
3. Instrument canonicalization needs an authoritative MIC crosswalk and
   verified per-listing ISIN/provider IDs. Ambiguous instruments block the
   current source batch; the legacy rows remain untouched and resumable.
4. One-row history retains complete candles with minimum row count, but
   changed histories rewrite the full JSON. Compare bytes and write/read
   billing with an isolated Turso test before production approval.
5. Select exact retention for job executions, old publications, AI theses,
   and expired enrichment; current data retention is source-defined and
   partly unbounded.
6. Provider-derived UI fields must be mapped to the compact summary before a
   future Java read-path cutover. No UI or REST contract was changed here.

## O. Verification status

| Finding | Status |
|---|---|
| Legacy DDL, provider code, source TTLs and cron declarations | Confirmed through read-only source inspection |
| Java local read-cache bounds/key/concurrent deduplication | Confirmed through source inspection; runtime hits UNVERIFIED |
| New schema DDL, JSON/uniqueness/FK checks and local SQLite query plan | Confirmed by isolated tests |
| Current GGHP production schema, counts, indexes and Turso row counters | UNVERIFIED; no production connection/query |
| Actual `/rows` composition and 16.5 MB field-by-field contribution | UNVERIFIED in this step; 16.5 MB is user-provided |
| Actual database rows read/written by any request/job | UNVERIFIED |
| Deployed Python scheduler state and overlaps | UNVERIFIED; only source schedules inspected |
| Remote Turso migration compatibility and cost | UNVERIFIED |
| Python project modification/execution, AI/provider calls, scheduler runs | Not performed |
