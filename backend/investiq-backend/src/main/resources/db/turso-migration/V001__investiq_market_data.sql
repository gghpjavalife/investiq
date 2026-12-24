-- InvestIQ-owned Turso schema, version 1.
-- This file is intentionally outside db/migration: local Flyway targets H2.
-- Apply only through a separately reviewed Turso migration process.

CREATE TABLE IF NOT EXISTS investiq_schema_migrations (
    version TEXT PRIMARY KEY,
    description TEXT NOT NULL,
    checksum TEXT,
    applied_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS investiq_instruments (
    instrument_key TEXT PRIMARY KEY,
    mic TEXT NOT NULL,
    exchange TEXT NOT NULL,
    identity_scheme TEXT NOT NULL,
    ticker TEXT NOT NULL,
    trading_symbol TEXT,
    isin TEXT,
    display_name TEXT,
    segment TEXT,
    instrument_type TEXT,
    is_active INTEGER NOT NULL DEFAULT 1 CHECK (is_active IN (0, 1)),
    identity_source TEXT NOT NULL,
    provider_ids_json TEXT NOT NULL
        CHECK (json_valid(provider_ids_json) AND
               json_type(provider_ids_json) = 'object'),
    source_version TEXT,
    source_payload_json TEXT
        CHECK (source_payload_json IS NULL OR
               (json_valid(source_payload_json) AND
                json_type(source_payload_json) = 'object')),
    content_hash TEXT,
    source_updated_at TEXT,
    synced_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_investiq_instruments_isin
    ON investiq_instruments(isin) WHERE isin IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_investiq_instruments_market_active
    ON investiq_instruments(mic, is_active, ticker);

CREATE TABLE IF NOT EXISTS investiq_universe_snapshots (
    universe_key TEXT NOT NULL,
    source TEXT NOT NULL,
    source_version TEXT,
    payload_json TEXT NOT NULL
        CHECK (json_valid(payload_json) AND
               json_type(payload_json) IN ('array', 'object')),
    content_hash TEXT,
    source_updated_at TEXT,
    synced_at TEXT NOT NULL,
    PRIMARY KEY (universe_key, source)
);

CREATE TABLE IF NOT EXISTS investiq_equity_prices (
    instrument_key TEXT NOT NULL,
    source TEXT NOT NULL,
    quote_timestamp TEXT NOT NULL,
    last_price_decimal TEXT,
    change_pct_decimal TEXT,
    volume_decimal TEXT,
    quote_payload_json TEXT NOT NULL
        CHECK (json_valid(quote_payload_json) AND
               json_type(quote_payload_json) = 'object'),
    content_hash TEXT,
    source_version TEXT,
    synced_at TEXT NOT NULL,
    PRIMARY KEY (instrument_key, source),
    FOREIGN KEY (instrument_key)
        REFERENCES investiq_instruments(instrument_key) ON DELETE RESTRICT
);

CREATE TABLE IF NOT EXISTS investiq_equity_history (
    instrument_key TEXT NOT NULL,
    source TEXT NOT NULL,
    candles_json TEXT NOT NULL
        CHECK (json_valid(candles_json) AND json_type(candles_json) = 'array'),
    last_synced_date TEXT,
    latest_candle_at TEXT,
    bar_count INTEGER NOT NULL CHECK (bar_count >= 0),
    content_hash TEXT,
    source_version TEXT,
    source_updated_at TEXT,
    synced_at TEXT NOT NULL,
    PRIMARY KEY (instrument_key, source),
    FOREIGN KEY (instrument_key)
        REFERENCES investiq_instruments(instrument_key) ON DELETE RESTRICT
);

CREATE TABLE IF NOT EXISTS investiq_equity_fundamentals (
    source TEXT NOT NULL,
    provider_symbol TEXT NOT NULL,
    instrument_key TEXT,
    status TEXT,
    attempts INTEGER DEFAULT 0 CHECK (attempts IS NULL OR attempts >= 0),
    retry_after TEXT,
    last_success_at TEXT,
    lease_until TEXT,
    lease_owner TEXT,
    error TEXT,
    payload_json TEXT
        CHECK (payload_json IS NULL OR
               json_valid(payload_json)),
    content_hash TEXT,
    source_version TEXT,
    source_updated_at TEXT,
    record_updated_at TEXT,
    synced_at TEXT NOT NULL,
    PRIMARY KEY (source, provider_symbol),
    FOREIGN KEY (instrument_key)
        REFERENCES investiq_instruments(instrument_key) ON DELETE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_investiq_fundamentals_instrument
    ON investiq_equity_fundamentals(instrument_key, source)
    WHERE instrument_key IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_investiq_fundamentals_retry
    ON investiq_equity_fundamentals(source, status, retry_after);

CREATE TABLE IF NOT EXISTS investiq_equity_enrichment (
    source TEXT NOT NULL,
    cache_key TEXT NOT NULL,
    instrument_key TEXT,
    source_context_hash TEXT NOT NULL DEFAULT '',
    payload_json TEXT NOT NULL
        CHECK (json_valid(payload_json)),
    fetched_at TEXT,
    expires_at TEXT,
    content_hash TEXT,
    source_version TEXT,
    synced_at TEXT NOT NULL,
    PRIMARY KEY (source, cache_key),
    FOREIGN KEY (instrument_key)
        REFERENCES investiq_instruments(instrument_key) ON DELETE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_investiq_enrichment_instrument
    ON investiq_equity_enrichment(instrument_key, source)
    WHERE instrument_key IS NOT NULL;

CREATE TABLE IF NOT EXISTS investiq_market_context (
    source TEXT NOT NULL,
    context_key TEXT NOT NULL,
    observed_at TEXT,
    payload_json TEXT NOT NULL
        CHECK (json_valid(payload_json) AND json_type(payload_json) = 'object'),
    content_hash TEXT,
    source_version TEXT,
    source_updated_at TEXT,
    synced_at TEXT NOT NULL,
    PRIMARY KEY (source, context_key)
);

CREATE TABLE IF NOT EXISTS investiq_equity_publications (
    universe_key TEXT NOT NULL,
    publication_id TEXT NOT NULL,
    source TEXT NOT NULL,
    published_at TEXT NOT NULL,
    total_symbols INTEGER NOT NULL CHECK (total_symbols >= 0),
    stats_json TEXT NOT NULL
        CHECK (json_valid(stats_json) AND json_type(stats_json) = 'object'),
    is_active INTEGER NOT NULL DEFAULT 0 CHECK (is_active IN (0, 1)),
    status TEXT NOT NULL DEFAULT 'STAGING'
        CHECK (status IN ('STAGING', 'READY', 'FAILED')),
    content_hash TEXT,
    source_version TEXT,
    synced_at TEXT NOT NULL,
    PRIMARY KEY (universe_key, publication_id)
);

CREATE INDEX IF NOT EXISTS idx_investiq_publication_time
    ON investiq_equity_publications(universe_key, published_at DESC);

CREATE TABLE IF NOT EXISTS investiq_equity_publication_pointer (
    universe_key TEXT PRIMARY KEY,
    publication_id TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    FOREIGN KEY (universe_key, publication_id)
        REFERENCES investiq_equity_publications(universe_key, publication_id)
        ON DELETE RESTRICT
);

CREATE TABLE IF NOT EXISTS investiq_equity_decisions (
    universe_key TEXT NOT NULL,
    publication_id TEXT NOT NULL,
    instrument_key TEXT NOT NULL,
    calculation_version TEXT NOT NULL,
    configuration_hash TEXT NOT NULL,
    input_hash TEXT,
    ticker TEXT NOT NULL,
    exchange TEXT,
    score REAL,
    verdict TEXT,
    horizon TEXT,
    stage2_passed INTEGER CHECK (stage2_passed IN (0, 1)),
    last_price_decimal TEXT,
    row_payload_json TEXT NOT NULL
        CHECK (json_valid(row_payload_json) AND
               json_type(row_payload_json) = 'object'),
    legacy_source_row_json TEXT NOT NULL
        CHECK (json_valid(legacy_source_row_json) AND
               json_type(legacy_source_row_json) = 'object'),
    content_hash TEXT NOT NULL,
    source_updated_at TEXT,
    synced_at TEXT NOT NULL,
    PRIMARY KEY (
        universe_key,
        publication_id,
        instrument_key,
        calculation_version,
        configuration_hash
    ),
    FOREIGN KEY (universe_key, publication_id)
        REFERENCES investiq_equity_publications(universe_key, publication_id)
        ON DELETE RESTRICT,
    FOREIGN KEY (instrument_key)
        REFERENCES investiq_instruments(instrument_key) ON DELETE RESTRICT
);

CREATE TABLE IF NOT EXISTS investiq_equity_summary (
    universe_key TEXT NOT NULL,
    publication_id TEXT NOT NULL,
    instrument_key TEXT NOT NULL,
    calculation_version TEXT NOT NULL,
    configuration_hash TEXT NOT NULL,
    mic TEXT NOT NULL,
    ticker TEXT NOT NULL,
    exchange TEXT,
    sector TEXT,
    indicators_json TEXT NOT NULL
        CHECK (json_valid(indicators_json) AND
               json_type(indicators_json) = 'object'),
    input_hashes_json TEXT NOT NULL
        CHECK (json_valid(input_hashes_json) AND
               json_type(input_hashes_json) = 'object'),
    calculated_at TEXT NOT NULL,
    score REAL,
    verdict TEXT,
    horizon TEXT,
    stage2_passed INTEGER CHECK (stage2_passed IN (0, 1)),
    last_price_decimal TEXT,
    change_pct_decimal TEXT,
    volume_decimal TEXT,
    spread_pct_decimal TEXT,
    turnover_20d_decimal TEXT,
    adx_14 REAL,
    choppiness_14 REAL,
    piotroski_f REAL,
    altman_z REAL,
    promoter_pledge_pct_decimal TEXT,
    positive_checks INTEGER,
    return_1d_pct_decimal TEXT,
    return_1m_pct_decimal TEXT,
    return_3m_pct_decimal TEXT,
    is_fno INTEGER NOT NULL DEFAULT 0 CHECK (is_fno IN (0, 1)),
    is_locked INTEGER NOT NULL DEFAULT 0 CHECK (is_locked IN (0, 1)),
    content_hash TEXT NOT NULL,
    source_updated_at TEXT,
    synced_at TEXT NOT NULL,
    PRIMARY KEY (universe_key, publication_id, instrument_key),
    FOREIGN KEY (instrument_key)
        REFERENCES investiq_instruments(instrument_key) ON DELETE RESTRICT,
    FOREIGN KEY (
        universe_key,
        publication_id,
        instrument_key,
        calculation_version,
        configuration_hash
    )
        REFERENCES investiq_equity_decisions(
            universe_key,
            publication_id,
            instrument_key,
            calculation_version,
            configuration_hash
        ) ON DELETE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_investiq_summary_listing
    ON investiq_equity_summary(
        universe_key, mic, stage2_passed, horizon, score DESC, instrument_key
    );
CREATE INDEX IF NOT EXISTS idx_investiq_summary_publication_listing
    ON investiq_equity_summary(
        universe_key, publication_id, mic, stage2_passed, horizon, score DESC,
        instrument_key
    );

CREATE TABLE IF NOT EXISTS investiq_ai_theses (
    source TEXT NOT NULL,
    thesis_key TEXT NOT NULL,
    legacy_source_key TEXT,
    instrument_key TEXT NOT NULL,
    thesis_json TEXT NOT NULL
        CHECK (json_valid(thesis_json)),
    content_hash TEXT,
    source_version TEXT,
    created_at TEXT NOT NULL,
    synced_at TEXT NOT NULL,
    PRIMARY KEY (source, thesis_key),
    FOREIGN KEY (instrument_key)
        REFERENCES investiq_instruments(instrument_key) ON DELETE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_investiq_theses_instrument
    ON investiq_ai_theses(instrument_key, source, created_at DESC);

CREATE TABLE IF NOT EXISTS investiq_source_sync_state (
    source TEXT NOT NULL,
    dataset TEXT NOT NULL,
    status TEXT NOT NULL,
    checkpoint_json TEXT
        CHECK (checkpoint_json IS NULL OR
               (json_valid(checkpoint_json) AND
                json_type(checkpoint_json) IN ('object', 'array'))),
    source_version TEXT,
    last_attempted_at TEXT,
    last_succeeded_at TEXT,
    last_error_code TEXT,
    last_error_message TEXT,
    retry_count INTEGER NOT NULL DEFAULT 0 CHECK (retry_count >= 0),
    content_hash TEXT,
    updated_at TEXT NOT NULL,
    PRIMARY KEY (source, dataset)
);

CREATE TABLE IF NOT EXISTS investiq_job_executions (
    execution_id TEXT PRIMARY KEY,
    job_key TEXT NOT NULL,
    source TEXT NOT NULL,
    idempotency_key TEXT NOT NULL,
    status TEXT NOT NULL
        CHECK (status IN (
            'PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED'
        )),
    started_at TEXT NOT NULL,
    finished_at TEXT,
    rows_read INTEGER CHECK (rows_read IS NULL OR rows_read >= 0),
    rows_written INTEGER CHECK (rows_written IS NULL OR rows_written >= 0),
    checkpoint_before TEXT,
    checkpoint_after TEXT,
    error_code TEXT,
    error_message TEXT,
    metadata_json TEXT
        CHECK (metadata_json IS NULL OR
               (json_valid(metadata_json) AND
                json_type(metadata_json) = 'object')),
    content_hash TEXT,
    UNIQUE (job_key, idempotency_key)
);

CREATE INDEX IF NOT EXISTS idx_investiq_job_executions_job_time
    ON investiq_job_executions(job_key, started_at DESC);

CREATE TABLE IF NOT EXISTS investiq_job_leases (
    lease_key TEXT PRIMARY KEY,
    owner TEXT NOT NULL,
    lease_token_hash TEXT,
    expires_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    content_hash TEXT
);

CREATE TABLE IF NOT EXISTS investiq_migration_tombstones (
    migration_id TEXT NOT NULL,
    source_table TEXT NOT NULL,
    source_key_json TEXT NOT NULL
        CHECK (json_valid(source_key_json) AND
               json_type(source_key_json) IN ('object', 'array')),
    destination_table TEXT NOT NULL,
    destination_key_json TEXT NOT NULL
        CHECK (json_valid(destination_key_json) AND
               json_type(destination_key_json) IN ('object', 'array')),
    detected_at TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'DETECTED'
        CHECK (status IN ('DETECTED', 'REVIEWED', 'APPLIED')),
    PRIMARY KEY (
        migration_id,
        source_table,
        source_key_json,
        destination_table,
        destination_key_json
    )
);

INSERT OR IGNORE INTO investiq_schema_migrations (
    version, description, checksum, applied_at
) VALUES (
    'V001',
    'Initial InvestIQ-owned market-data and scheduling schema',
    'c7aaaaa0e63dc4fc19db89c6f51e05622b0dc1b100620a0a7427ae11791bf3e6',
    CURRENT_TIMESTAMP
);
