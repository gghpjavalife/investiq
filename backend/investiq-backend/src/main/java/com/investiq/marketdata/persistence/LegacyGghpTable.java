package com.investiq.marketdata.persistence;

import java.util.List;
import java.util.Set;

enum LegacyGghpTable {
    UNIVERSE(
        "equity_universe",
        List.of("selection_key"),
        Set.of("selection_key", "universe_snapshot_json", "updated_at"),
        Set.of()
    ),
    ENRICHMENT(
        "equity_stock_enrichment",
        List.of("enrichment_key"),
        Set.of("enrichment_key", "enrichment_json", "fetched_at"),
        Set.of()
    ),
    FUNDAMENTALS(
        "equity_fundamentals",
        List.of("symbol"),
        Set.of(
            "symbol", "instrument_key", "status", "attempts", "retry_after",
            "last_updated", "data_json", "error", "lease_until", "lease_owner",
            "updated_at"
        ),
        Set.of()
    ),
    HISTORY(
        "daily_equity_history",
        List.of("instrument_key"),
        Set.of(
            "instrument_key", "candles_json", "last_synced_date", "bar_count",
            "updated_at"
        ),
        Set.of()
    ),
    LEASES(
        "equity_pipeline_leases",
        List.of("lease_key"),
        Set.of("lease_key", "owner", "expires_at"),
        Set.of()
    ),
    THESES(
        "equity_ai_theses",
        List.of("thesis_key"),
        Set.of("thesis_key", "instrument_key", "thesis_json", "created_at"),
        Set.of()
    ),
    SCANNER_META(
        "equity_scanner_meta",
        List.of("universe_key"),
        Set.of(
            "universe_key", "active_batch_id", "published_at_ist",
            "total_symbols", "stats_json"
        ),
        Set.of()
    ),
    SCANNER_FEATURES(
        "equity_scanner_features",
        List.of("batch_id", "instrument_key"),
        Set.of(
            "batch_id", "universe_key", "instrument_key", "ticker", "exchange",
            "sector", "is_fno", "ltp", "change_pct", "spread_pct", "volume",
            "turnover_20d", "adx_14", "choppiness_14", "piotroski_f", "altman_z",
            "promoter_pledge_pct", "positive_checks", "horizon_tag",
            "return_1d_pct", "return_1m_pct", "return_3m_pct", "is_locked",
            "row_payload_json", "updated_at"
        ),
        Set.of("return_1d_pct", "return_1m_pct", "return_3m_pct")
    ),
    PIPELINE_JOBS(
        "pipeline_jobs",
        List.of("job_key"),
        Set.of(
            "job_key", "owner", "status", "started_at", "updated_at",
            "finished_at", "error"
        ),
        Set.of()
    );

    private final String tableName;
    private final List<String> primaryKey;
    private final Set<String> allowedColumns;
    private final Set<String> optionalColumns;

    LegacyGghpTable(
        String tableName,
        List<String> primaryKey,
        Set<String> allowedColumns,
        Set<String> optionalColumns
    ) {
        this.tableName = tableName;
        this.primaryKey = primaryKey;
        this.allowedColumns = allowedColumns;
        this.optionalColumns = optionalColumns;
    }

    String tableName() {
        return tableName;
    }

    List<String> primaryKey() {
        return primaryKey;
    }

    Set<String> allowedColumns() {
        return allowedColumns;
    }

    Set<String> optionalColumns() {
        return optionalColumns;
    }
}
