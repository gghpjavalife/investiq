# InvestIQ Turso Migration: Step 2

## Status and safety boundary

This adds local migration infrastructure only. It was validated against
isolated SQLite files and synthetic rows. No production database was read or
written, no production schema was applied, and no application restart,
cutover, provider request, or scheduled job occurred. The migration runner is
disabled in `application.yml`; it additionally requires the
`--investiq-migration` application argument.

Remote Turso execution, the actual legacy schema/data, provider-side cost,
and production migration readiness remain **UNVERIFIED**. Do not use the
commands below against production before a separate reviewed approval and
isolated Turso compatibility test.

## Step 1 schema correction

Inspection confirmed that legacy `daily_equity_history` stores one row per
instrument with the full `candles_json`. V001 now uses one destination row per
`(instrument_key, source)` and keeps the complete ordered candle array. No
evidence justified yearly sharding; sharding would add rows and reads.

V001 now defines 17 InvestIQ tables, including
`investiq_migration_tombstones`. Scanner decisions also retain
`legacy_source_row_json`, the normalized complete row projection, alongside
the original `row_payload_json`. Fundamentals `status` and `attempts` are
nullable so source nulls remain null. The schema file remains outside Flyway;
no automatic startup execution is wired.

Canonical identities are MIC plus a base64url-encoded, namespaced legacy
provider key. Available ISINs and original provider IDs are retained. The
legacy data does not provide a verified, complete ISIN crosswalk, so this
migration does not merge multiple provider IDs into one ISIN identity.
Unknown/ambiguous markets block rather than fall back to a bare ticker.

## Legacy mapping and validation

The source PK order below is checked from source schema metadata before
copying. Every unmapped source table or column blocks the run. Numeric source
columns are selected as text to preserve their stored decimal representation.
Nulls stay null where the destination supports them; required values that
cannot be represented safely block migration. The full legacy source tables
are never modified.

| Source / primary key | Destination and mapping | Preservation and validation |
|---|---|---|
| `equity_universe` / `selection_key` | Exact snapshot -> `investiq_universe_snapshots(universe_key, source)`; each embedded listing -> `investiq_instruments` | Snapshot JSON is copied verbatim; listing JSON and available ticker, exchange, ISIN, segment, instrument type, provider IDs and source timestamp are mapped. Macro and other snapshot fields stay in the exact snapshot. Unknown exchange identity blocks. Source hash and destination hash are checked. Removed embedded listings receive instrument tombstones; no destination row is physically deleted. |
| `equity_stock_enrichment` / `enrichment_key` | `investiq_equity_enrichment(source, cache_key)` | Exact `enrichment_json`, key and `fetched_at`; source is `LEGACY_GGHP_COMPOSITE`. No instrument is inferred from an opaque cache key. Credential-like values block the table. JSON and row hash are validated. |
| `equity_fundamentals` / `symbol` | `investiq_equity_fundamentals(source, provider_symbol)`; optional provider `instrument_key` maps to the instrument table | Status, attempts, retry time, last update, provider JSON, error, lease fields and record update time map individually. Null `status`, `attempts`, JSON, error, and lease values remain null. `data_json` is copied without JSON reserialization. JSON validity, exact content hash and timestamp text are checked. |
| `daily_equity_history` / `instrument_key` | One `investiq_equity_history(instrument_key, source)` row | Original provider key is retained; exact `candles_json`, `last_synced_date`, `bar_count`, and source update time are mapped. The exact JSON text preserves candle ordering and OHLCV precision; invalid JSON or `bar_count` mismatch blocks. The destination hash covers the complete source row. |
| `equity_pipeline_leases` / `lease_key` | `investiq_job_leases(lease_key)` with `LEGACY_GGHP|` namespace | Owner and exact expiry are retained. The destination update time is migration time because the source has no update timestamp. The row hash and post-write key/hash are checked. |
| `equity_ai_theses` / `thesis_key` | `investiq_ai_theses(source, thesis_key)` | Exact thesis JSON, original key, instrument provider ID and `created_at`; source is `LEGACY_GGHP`. Invalid JSON, missing identity or timestamp blocks. |
| `equity_scanner_meta` / `universe_key` | `investiq_equity_publications(universe_key, publication_id)` | Active batch, publication timestamp, count and exact stats JSON map. Current pointer changes only after deactivating the prior pointer. Active feature count must equal `total_symbols`. |
| `equity_scanner_features` / `(batch_id, instrument_key)` | Every publication row -> `investiq_equity_decisions`; active publication fields -> `investiq_equity_summary` | Original payload JSON is retained; normalized complete selected source row is retained in `legacy_source_row_json`. Scalar quote/indicator/decision values are projected without replacing the original row. Active row count is checked against metadata; historical publications remain separate. Hash and destination key are verified. |
| `pipeline_jobs` / `job_key` | One marked current-state record per job -> `investiq_job_executions` | Known statuses map to the destination status enum; the complete source row, including owner, update time, and error, is preserved in `metadata_json`. Unknown status blocks. The stable execution key and source-row hash make repeat runs idempotent. |

Fields not independently mapped into a normalized column remain in the exact
source JSON payload/snapshot or, for scanner features and pipeline jobs, the
legacy-row JSON object. SQL projection represents numeric columns as decimal
text in this row archive; this avoids binary floating-point conversion and
preserves nulls. Optional legacy scanner columns missing from an older schema
are projected as null and the source schema fingerprint is checkpointed.

### Integrity report shape

The runner emits one JSON `LegacyMigrationReport` with the following shape:

```json
{
  "migrationId": "legacy-gghp-v1",
  "mode": "RESUME",
  "status": "SUCCEEDED",
  "tables": [
    {
      "sourceTable": "daily_equity_history",
      "status": "MIGRATED_AND_BATCH_VERIFIED",
      "sourceRowsRead": 2,
      "destinationRowsVerified": 4,
      "tombstonesDetected": 0,
      "sourceFingerprint": "<sha256>",
      "validationCode": null
    }
  ]
}
```

`destinationRowsVerified` counts destination records, not source records; one
source row may produce an instrument plus a data row. The report includes
per-table statuses, source read counts, verified destination counts,
tombstones, and a rolling SHA-256 source fingerprint. Errors expose safe
validation codes, not source values. Validation includes source PK/schema
checks, strictly increasing keyset ordering, source-row hashes, and
destination-key/hash plus mapped-column equality checks after each bounded
write group (excluding migration-only timestamps). It also checks JSON
parsing, history count, and active scanner publication count. Foreign keys
and unique constraints are supplied by V001. Equal row counts alone are not
treated as proof of integrity.

## Execution and recovery controls

Defaults: `investiq.migration.enabled=false`, mode `DRY_RUN`, batch size 100,
maximum destination JSON statement size 4 MiB. Batch size is constrained to
1-500 and byte limit to 1-32 MiB. The migration shares the existing Turso
HTTP/Hrana repository transport; it adds no database framework.

The command-line switch is mandatory even when enabled. For a future
**non-production/isolated** test database, set the endpoint and token through
the existing environment-backed configuration, then use Spring properties
for `investiq.migration.enabled`, `.mode`, `.batch-size`, `.max-batch-bytes`,
and `.migration-id`. Invoke the application with:

```text
--investiq-migration
```

Supported modes:

- `DRY_RUN`: reads and validates/mapping-checks all discovered legacy rows;
  it does not inspect or write the destination schema/checkpoints. It can
  still consume source reads and is not a quota-free probe.
- `RESUME`: requires applied V001. Reads stable PK-ordered pages, writes
  bounded JSON batches, verifies them, then commits per-table/per-phase
  checkpoints. It runs a base pass and a catch-up pass.
- `VALIDATE_ONLY`: requires V001, writes neither data nor checkpoints, and
  checks source rows against destination keys/hashes plus deletion candidates.

If a batch or process fails, the current cursor is not advanced until all
destination groups have been written and hash-verified. Earlier statements
in a partially completed batch may already be durable; replay uses stable
keys and conditional UPSERTs. Resume with the same migration ID and schema.
Do not change the migration ID to bypass a source-schema fingerprint or
checkpoint mismatch. Thread interruption is checked between pages; abrupt
termination resumes from the last stored checkpoint.

The second pass intentionally rereads all source rows: legacy sources expose
no CDC/deletion log, so timestamps alone cannot safely detect edits behind a
cursor or deletes. It uses hashes to skip unchanged destination updates.
Tombstones cover removed source rows and removed embedded universe listings;
they record `DETECTED` and never delete destination rows. A later cutover
must review/apply tombstones explicitly. Changes made while catch-up itself
is running may require another catch-up/validation pass or a separately
approved writer pause before parity sign-off.

## Cost estimate and limitations

No production query or provider counter was used to estimate actual Turso
billing. The migration performs, on an initial run:

- Source metadata discovery and PK/schema checks for up to nine legacy
  tables, plus active publication metadata.
- A PK-keyset base scan and a full catch-up scan: approximately two source
  row reads per source row, plus one read per row returned by dry-run or
  validation and tombstone reconciliation. A resumed completed base phase is
  skipped; catch-up remains a full scan.
- One destination JSON-array write statement per table/group/byte-bounded
  batch; one mapped-value verification query per written batch; checkpoint
  upserts after batches; one execution record per invocation.
- Tombstone anti-joins over imported destination keys and source key sets.
  The current reconciliation is paged and can be read-amplifying on large
  tombstone sets; verify its plan and billing in an isolated Turso database.

The raw `daily_equity_history` rows are copied once to one destination row
each, and unchanged destination rows are not updated. Scanner source rows
add a compact normalized source-row archive to the existing full payload;
this increases bytes written but adds no extra destination row. JSON batch
limits bound write statement sizes, not a single source document's size.
Storage during migration necessarily duplicates retained legacy content
until a later, separately authorized retention/cutover decision. Current
provider counters, source row counts, exact payload bytes, affected-row
counts and free-tier billing formula are unavailable here; no savings or
specific row-billing estimate is claimed.

## Local validation performed

The focused command was:

```text
mvn -Dtest=InvestiqTursoSchemaMigrationTests,LegacyGghpMigrationServiceTests test
```

Latest focused result: **12 tests passed, 0 failures, 0 errors** (2 schema
tests and 10 migration tests). Synthetic SQLite coverage includes complete
mapping across all nine tables, empty sources, dry-run/no-write and disabled
mode, source key/schema rejection, null values, large JSON, decimal
precision, malformed JSON, multiple publications, exact history JSON,
active publication count, removed records/listings, changed/new records,
unchanged no-op UPSERTs, destination-field tampering detection, failure
mid-batch and resume, and legacy-table immutability.

The backend package build also passed:

```text
mvn -DskipTests package
```

No production endpoint was contacted by these tests.

## Remaining blockers / readiness

**Production readiness: not approved.** Before any production execution:

1. Confirm the exact source and destination database identity and verify the
   live schema using a separately approved metadata-only procedure.
2. Validate V001 SQL and all used functions (`json_each`, `json_extract`,
   `PRAGMA table_info`, UPSERT/`WHERE`, partial indexes and JSON checks)
   against an isolated Turso database and the actual remote Hrana endpoint.
3. Confirm source schemas/columns, actual primary keys, source row counts,
   cross-market MIC mappings and whether current source JSON contains
   credential-like values. Unknown fields/tables currently block.
4. Measure source/destination row-read/write counters and byte/storage
   changes on an isolated representative database. SQLite tests are not
   provider-billing evidence.
5. Establish a bounded quiet/catch-up window or repeat validation until
   parity is stable while legacy writers continue.
6. Review tombstones and establish a separate cutover, rollback, retention,
   and job-execution cleanup plan.
7. Review configuration hygiene: application configuration contains
   credential-like default literals. Do not rely on them; rotate any real
   exposed credentials and require explicit environment configuration.

No cutover path, dual-write, scheduled migration, automatic production schema
application, hard delete, or Python change is included.
