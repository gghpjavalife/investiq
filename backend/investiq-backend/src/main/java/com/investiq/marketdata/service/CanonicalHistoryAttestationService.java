package com.investiq.marketdata.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.scheduling.service.DurableJobLease;
import com.investiq.scheduling.service.JobExecutionRepository;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class CanonicalHistoryAttestationService {
    public static final String MODE = "CANONICAL_ATTESTATION";

    private static final String HISTORY_SOURCE = "UPSTOX";
    private static final String CATALOG_SOURCE = "UPSTOX+BSE";
    private static final String COMPLETE_CATALOG_VERSION = "UPSTOX_NSE_FO_MASTER_V1";
    private static final String INCOMPLETE_BSE_CATALOG_VERSION =
        "UPSTOX_FNO_MASTER_WITH_INCOMPLETE_BSE_CATALOG";
    private static final int PAGE_SIZE = 25;
    private static final int INSUFFICIENT_HISTORY_MARKER_REQUIRED_BARS = 260;
    private static final Duration CATALOG_MAX_AGE = Duration.ofHours(12);
    private static final Duration ATTESTATION_MAX_AGE = Duration.ofHours(24);
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    public record Attestation(
        String validatedAt,
        String fingerprint,
        int expectedInstrumentCount,
        int validatedInstrumentCount,
        int exemptInstrumentCount,
        String latestValidatedTradingDate,
        String catalogCompletedAt,
        String catalogSourceVersion,
        String freshnessStatus,
        int missingRequiredTradingDateCount
    ) { }

    private record CatalogVersion(String completedAt, String sourceVersion) { }

    private record InstrumentValidation(
        String exemption,
        String contentFingerprint,
        LocalDate actualLatestTradingDate
    ) { }

    private final MarketDataPipelineStore store;
    private final MarketHoursService marketHours;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final JobExecutionRepository executionRepository;
    private final boolean enforceFreshness;

    public CanonicalHistoryAttestationService(
        MarketDataPipelineStore store,
        MarketHoursService marketHours,
        ObjectMapper objectMapper,
        Clock clock,
        JobExecutionRepository executionRepository
    ) {
        this(store, marketHours, objectMapper, clock, executionRepository, true);
    }

    @Autowired
    public CanonicalHistoryAttestationService(
        MarketDataPipelineStore store,
        MarketHoursService marketHours,
        ObjectMapper objectMapper,
        Clock clock,
        JobExecutionRepository executionRepository,
        @Value("${investiq.market-data.publication.enforce-freshness:true}")
        boolean enforceFreshness
    ) {
        if (store == null || marketHours == null || objectMapper == null || clock == null
            || executionRepository == null) {
            throw new IllegalArgumentException("History attestation dependencies are required.");
        }
        this.store = store;
        this.marketHours = marketHours;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.executionRepository = executionRepository;
        this.enforceFreshness = enforceFreshness;
    }

    public Attestation attest() {
        String owner = UUID.randomUUID().toString();
        DurableJobLease catalogLease = DurableJobLease.tryAcquire(
            executionRepository,
            clock,
            "instrument-catalog-sync",
            owner,
            Duration.ofHours(1),
            Duration.ofMinutes(5),
            Thread.currentThread()
        ).orElseThrow(() -> new IllegalStateException(
            "Canonical history cannot be attested while the instrument catalog is changing."
        ));
        try (catalogLease) {
            DurableJobLease historyLease = DurableJobLease.tryAcquire(
                executionRepository,
                clock,
                "equity-history-sync",
                owner,
                Duration.ofHours(1),
                Duration.ofMinutes(5),
                Thread.currentThread()
            ).orElseThrow(() -> new IllegalStateException(
                "Canonical history cannot be attested while a history sync is active."
            ));
            try (historyLease) {
                catalogLease.assertOwned();
                historyLease.assertOwned();
                ObjectNode running = objectMapper.createObjectNode()
                    .put("validation_status", "RUNNING")
                    .put("running", true)
                    .put("started_at", clock.instant().toString());
                store.saveCheckpoint(
                    MarketDataPipelineStore.HISTORY_ATTESTATION_SOURCE,
                    MarketDataPipelineDataset.EQUITY_HISTORY,
                    "RUNNING",
                    running,
                    null,
                    null
                );
                try {
                    Attestation attestation = validate(catalogLease, historyLease);
                    catalogLease.assertOwned();
                    historyLease.assertOwned();
                    store.saveCheckpoint(
                        MarketDataPipelineStore.HISTORY_ATTESTATION_SOURCE,
                        MarketDataPipelineDataset.EQUITY_HISTORY,
                        "SUCCEEDED",
                        successCheckpoint(attestation),
                        attestation.fingerprint(),
                        attestation.fingerprint()
                    );
                    return attestation;
                } catch (RuntimeException failure) {
                    try {
                        ObjectNode failed = objectMapper.createObjectNode()
                            .put("validation_status", "FAILED")
                            .put("running", false)
                            .put("failed_at", clock.instant().toString())
                            .put("failure_type", failure.getClass().getName());
                        store.saveCheckpoint(
                            MarketDataPipelineStore.HISTORY_ATTESTATION_SOURCE,
                            MarketDataPipelineDataset.EQUITY_HISTORY,
                            "FAILED",
                            failed,
                            null,
                            null
                        );
                    } catch (RuntimeException checkpointFailure) {
                        failure.addSuppressed(checkpointFailure);
                    }
                    throw failure;
                }
            }
        }
    }

    public Attestation requireFresh(
        String expectedCatalogCompletedAt,
        String expectedCatalogSourceVersion
    ) {
        String source = MarketDataPipelineStore.HISTORY_ATTESTATION_SOURCE;
        MarketDataPipelineDataset dataset = MarketDataPipelineDataset.EQUITY_HISTORY;
        JsonNode checkpoint = store.loadCheckpoint(source, dataset);
        String status = store.loadCheckpointStatus(source, dataset);
        String persistedFingerprint = store.loadCheckpointSourceVersion(source, dataset);
        if (!"SUCCEEDED".equals(status)
            || checkpoint == null
            || checkpoint.path("running").asBoolean(true)
            || !"SUCCEEDED".equals(checkpoint.path("validation_status").asText())) {
            throw new IllegalStateException(
                "Canonical history attestation is missing or not successful."
            );
        }
        String validatedAt = checkpoint.path("validated_at").asText("");
        String fingerprint = checkpoint.path("history_fingerprint").asText("");
        String latestDate = checkpoint.path("latest_validated_trading_date").asText("");
        String catalogCompletedAt = checkpoint.path("catalog_completed_at").asText("");
        String catalogSourceVersion = checkpoint.path("catalog_source_version").asText("");
        String freshnessStatus = checkpoint.path("freshness_status").asText("FRESH");
        int missingCount = checkpoint.path("missing_required_trading_date_count").asInt(-1);
        int expected = checkpoint.path("expected_canonical_instrument_count").asInt(-1);
        int validated = checkpoint.path("validated_canonical_instrument_count").asInt(-1);
        int exempt = checkpoint.path("exempt_instrument_count").asInt(-1);
        if (!SHA256.matcher(fingerprint).matches()
            || !fingerprint.equals(persistedFingerprint)
            || expected < 1
            || validated < 0
            || exempt < 0
            || validated + exempt != expected
            || !catalogCompletedAt.equals(expectedCatalogCompletedAt)
            || !catalogSourceVersion.equals(expectedCatalogSourceVersion)
            || !Set.of("FRESH", "DEGRADED").contains(freshnessStatus)
            || missingCount < 0) {
            throw new IllegalStateException(
                "Canonical history attestation does not match the current source version."
            );
        }
        if ("FRESH".equals(freshnessStatus) && missingCount != 0) {
            throw new IllegalStateException(
                "Canonical history attestation freshness metadata is inconsistent."
            );
        }
        if ("DEGRADED".equals(freshnessStatus) && missingCount == 0) {
            throw new IllegalStateException(
                "Canonical history attestation freshness metadata is inconsistent."
            );
        }
        Instant completed = parseInstant(validatedAt);
        Instant now = clock.instant();
        if (completed == null || completed.isAfter(now)
            || (enforceFreshness
                && Duration.between(completed, now).compareTo(ATTESTATION_MAX_AGE) > 0)) {
            throw new IllegalStateException("Canonical history attestation is stale.");
        }
        LocalDate requiredDate = requiredTradingDate(now);
        LocalDate latestValidated = parseLocalDate(latestDate);
        if (latestValidated == null || latestValidated.isAfter(requiredDate)) {
            throw new IllegalStateException(
                "Canonical history attestation does not cover the latest completed trading date."
            );
        }
        if ("FRESH".equals(freshnessStatus)
            && !requiredDate.toString().equals(latestDate)) {
            throw new IllegalStateException(
                "Fresh canonical history attestation lacks the latest completed trading date."
            );
        }
        return new Attestation(
            validatedAt,
            fingerprint,
            expected,
            validated,
            exempt,
            latestDate,
            catalogCompletedAt,
            catalogSourceVersion,
            freshnessStatus,
            missingCount
        );
    }

    private Attestation validate(
        DurableJobLease catalogLease,
        DurableJobLease historyLease
    ) {
        CatalogVersion catalog = requireFreshCatalog();
        Instant now = clock.instant();
        LocalDate requiredDate = requiredTradingDate(now);
        MessageDigest fingerprint = sha256Digest();
        update(fingerprint, catalog.completedAt());
        update(fingerprint, catalog.sourceVersion());
        update(fingerprint, requiredDate.toString());

        int expectedCount = 0;
        int validatedCount = 0;
        int exemptCount = 0;
        int missingRequiredTradingDateCount = 0;
        LocalDate latestValidatedTradingDate = null;
        String cursor = "";
        while (true) {
            catalogLease.assertOwned();
            historyLease.assertOwned();
            List<MarketDataInstrument> instruments =
                store.loadCanonicalInstrumentsAfter(cursor, PAGE_SIZE);
            if (instruments == null || instruments.size() > PAGE_SIZE) {
                throw new IllegalStateException(
                    "Canonical instrument coverage could not be established."
                );
            }
            if (instruments.isEmpty()) {
                break;
            }
            List<String> keys = new ArrayList<>(instruments.size());
            String previousKey = cursor;
            for (MarketDataInstrument instrument : instruments) {
                if (instrument == null || instrument.instrumentKey() == null
                    || !instrument.instrumentKey().matches("(NSE_EQ|BSE_EQ)\\|.+")
                    || instrument.instrumentKey().compareTo(previousKey) <= 0) {
                    throw new IllegalStateException(
                        "Canonical instrument coverage contains an invalid or duplicate key."
                    );
                }
                previousKey = instrument.instrumentKey();
                keys.add(instrument.instrumentKey());
            }
            Map<String, MarketDataPipelineStore.HistoryRecord> historyByKey =
                historyRecords(keys);
            for (MarketDataInstrument instrument : instruments) {
                InstrumentValidation validation = validateInstrument(
                    instrument,
                    historyByKey.get(instrument.instrumentKey()),
                    requiredDate
                );
                expectedCount++;
                if (validation.exemption() == null) {
                    validatedCount++;
                } else {
                    exemptCount++;
                }
                if (validation.actualLatestTradingDate() != null
                    && (latestValidatedTradingDate == null
                        || validation.actualLatestTradingDate().isAfter(
                            latestValidatedTradingDate
                        ))) {
                    latestValidatedTradingDate = validation.actualLatestTradingDate();
                }
                if (validation.exemption() == null
                    && (validation.actualLatestTradingDate() == null
                        || !requiredDate.equals(validation.actualLatestTradingDate()))) {
                    missingRequiredTradingDateCount++;
                }
                update(fingerprint, instrument.instrumentKey());
                update(fingerprint, validation.exemption() == null
                    ? "REQUIRED"
                    : validation.exemption());
                update(fingerprint, validation.contentFingerprint());
            }
            cursor = instruments.get(instruments.size() - 1).instrumentKey();
        }
        if (expectedCount < 1 || validatedCount + exemptCount != expectedCount) {
            throw new IllegalStateException(
                "Canonical history coverage is incomplete or empty."
            );
        }
        catalogLease.assertOwned();
        historyLease.assertOwned();
        CatalogVersion currentCatalog = requireFreshCatalog();
        if (!catalog.equals(currentCatalog)) {
            throw new IllegalStateException(
                "Instrument catalog changed during canonical history validation."
            );
        }
        String completedAt = clock.instant().toString();
        String freshnessStatus = missingRequiredTradingDateCount == 0
            ? "FRESH"
            : "DEGRADED";
        String latestValidatedTradingDateText =
            latestValidatedTradingDate == null
                ? requiredDate.toString()
                : latestValidatedTradingDate.toString();
        return new Attestation(
            completedAt,
            HexFormat.of().formatHex(fingerprint.digest()),
            expectedCount,
            validatedCount,
            exemptCount,
            latestValidatedTradingDateText,
            catalog.completedAt(),
            catalog.sourceVersion(),
            freshnessStatus,
            missingRequiredTradingDateCount
        );
    }

    private Map<String, MarketDataPipelineStore.HistoryRecord> historyRecords(
        List<String> keys
    ) {
        List<MarketDataPipelineStore.HistoryRecord> rows =
            store.loadHistoryRecords(HISTORY_SOURCE, keys);
        if (rows == null) {
            throw new IllegalStateException("Canonical history rows could not be loaded.");
        }
        Map<String, MarketDataPipelineStore.HistoryRecord> result = new HashMap<>();
        Set<String> expected = Set.copyOf(keys);
        for (MarketDataPipelineStore.HistoryRecord row : rows) {
            if (row == null || !expected.contains(row.instrumentKey())
                || result.putIfAbsent(row.instrumentKey(), row) != null) {
                throw new IllegalStateException(
                    "Canonical history coverage contains an unexpected or duplicate row."
                );
            }
        }
        return result;
    }

    private InstrumentValidation validateInstrument(
        MarketDataInstrument instrument,
        MarketDataPipelineStore.HistoryRecord history,
        LocalDate requiredDate
    ) {
        JsonNode sourcePayload;
        try {
            sourcePayload = objectMapper.readTree(
                instrument.sourcePayloadJson() == null ? "{}" : instrument.sourcePayloadJson()
            );
        } catch (Exception exception) {
            throw new IllegalStateException(
                "Canonical instrument history exemption metadata is invalid.",
                exception
            );
        }
        String exemption = historyExemption(sourcePayload);
        boolean insufficientHistory = "INSUFFICIENT_HISTORY".equals(exemption);
        if (history == null) {
            if (exemption == null || insufficientHistory) {
                throw new IllegalStateException(
                    "Canonical history is missing for a required active instrument."
                );
            }
            return new InstrumentValidation(exemption, "NO_HISTORY_ROW", null);
        }
        JsonNode candles = history.candles();
        if (candles == null || !candles.isArray()
            || history.barCount() != candles.size()) {
            throw new IllegalStateException(
                "Canonical history integrity metadata does not match its stored candles."
            );
        }
        String calculatedHash = MarketDataContentHash.sha256(candles, objectMapper);
        Set<LocalDate> dates = new HashSet<>();
        LocalDate latestDate = null;
        for (JsonNode candle : candles) {
            LocalDate tradeDate = validateCandle(candle);
            if (!dates.add(tradeDate)) {
                throw new IllegalStateException(
                    "Canonical history contains duplicate candle trade dates."
                );
            }
            if (latestDate == null || tradeDate.isAfter(latestDate)) {
                latestDate = tradeDate;
            }
        }
        if (latestDate == null) {
            if (history.lastSyncedDate() != null) {
                throw new IllegalStateException(
                    "Empty canonical history has a non-empty last synced date."
                );
            }
            if (exemption == null && !insufficientHistory) {
                throw new IllegalStateException(
                    "Canonical history has no candles or insufficient-history status."
                );
            }
        } else {
            if (history.lastSyncedDate() == null
                || !latestDate.toString().equals(history.lastSyncedDate())
                || latestDate.isAfter(requiredDate)) {
                throw new IllegalStateException(
                    "Canonical history last-date metadata is inconsistent."
                );
            }
        }
        if ("INSUFFICIENT_HISTORY".equals(exemption)
            && insufficientHistoryCount(sourcePayload) != history.barCount()) {
            throw new IllegalStateException(
                "Insufficient-history marker does not match persisted candle coverage."
            );
        }
        return new InstrumentValidation(
            insufficientHistory ? null : exemption,
            calculatedHash + ":" + history.barCount() + ":"
                + (history.sourceVersion() == null ? "" : history.sourceVersion()),
            latestDate
        );
    }

    private LocalDate validateCandle(JsonNode candle) {
        if (candle == null || !candle.isObject()) {
            throw new IllegalStateException("Canonical history contains an invalid candle.");
        }
        LocalDate tradeDate;
        try {
            tradeDate = LocalDate.parse(candle.path("trade_date").asText());
        } catch (RuntimeException exception) {
            throw new IllegalStateException(
                "Canonical history contains a candle with an invalid trade date.",
                exception
            );
        }
        BigDecimal open = decimal(candle, "open");
        BigDecimal high = decimal(candle, "high");
        BigDecimal low = decimal(candle, "low");
        BigDecimal close = decimal(candle, "close");
        BigDecimal volume = decimal(candle, "volume");
        if (open.signum() <= 0 || high.signum() <= 0 || low.signum() <= 0
            || close.signum() <= 0 || volume.signum() < 0
            || high.compareTo(open) < 0 || high.compareTo(close) < 0
            || low.compareTo(open) > 0 || low.compareTo(close) > 0
            || high.compareTo(low) < 0) {
            throw new IllegalStateException(
                "Canonical history contains invalid OHLCV values."
            );
        }
        return tradeDate;
    }

    private BigDecimal decimal(JsonNode candle, String field) {
        JsonNode value = candle.path(field);
        if (value.isMissingNode() || value.isNull()
            || !(value.isNumber() || value.isTextual())) {
            throw new IllegalStateException(
                "Canonical history contains an incomplete OHLCV candle."
            );
        }
        try {
            return new BigDecimal(value.asText());
        } catch (NumberFormatException exception) {
            throw new IllegalStateException(
                "Canonical history contains a non-numeric OHLCV value.",
                exception
            );
        }
    }

    private String historyExemption(JsonNode sourcePayload) {
        String status = sourcePayload.path("history_status").path("status").asText();
        if ("INSUFFICIENT_HISTORY".equals(status)) {
            JsonNode historyStatus = sourcePayload.path("history_status");
            int valid = historyStatus.path("valid_bar_count").asInt(-1);
            int required = historyStatus.path("required_bar_count").asInt(-1);
            if (valid < 0 || valid >= INSUFFICIENT_HISTORY_MARKER_REQUIRED_BARS
                || required != INSUFFICIENT_HISTORY_MARKER_REQUIRED_BARS) {
                throw new IllegalStateException(
                    "Insufficient-history exemption metadata is inconsistent."
                );
            }
            return status;
        }
        if ("NO_HISTORY_AVAILABLE".equals(status)
            || "PROVIDER_MAPPING_UNAVAILABLE".equals(status)) {
            return status;
        }
        return null;
    }

    private int insufficientHistoryCount(JsonNode sourcePayload) {
        return sourcePayload.path("history_status").path("valid_bar_count").asInt(-1);
    }

    private CatalogVersion requireFreshCatalog() {
        MarketDataPipelineDataset dataset = MarketDataPipelineDataset.INSTRUMENT_CATALOG;
        JsonNode checkpoint = store.loadCheckpoint(CATALOG_SOURCE, dataset);
        String status = store.loadCheckpointStatus(CATALOG_SOURCE, dataset);
        String sourceVersion = store.loadCheckpointSourceVersion(CATALOG_SOURCE, dataset);
        if (!"SUCCEEDED".equals(status)
            || checkpoint == null
            || checkpoint.path("running").asBoolean(true)
            || !(COMPLETE_CATALOG_VERSION.equals(sourceVersion)
                || INCOMPLETE_BSE_CATALOG_VERSION.equals(sourceVersion))) {
            throw new IllegalStateException(
                "A fresh supported catalog checkpoint is required for history attestation."
            );
        }
        String completedAt = checkpoint.path("completed_at").asText("");
        Instant completed = parseInstant(completedAt);
        Instant now = clock.instant();
        if (completed == null || completed.isAfter(now)
            || Duration.between(completed, now).compareTo(CATALOG_MAX_AGE) > 0) {
            throw new IllegalStateException(
                "A fresh supported catalog checkpoint is required for history attestation."
            );
        }
        return new CatalogVersion(completedAt, sourceVersion);
    }

    private LocalDate requiredTradingDate(Instant now) {
        if (!marketHours.status().holidayCalendarConfigured()) {
            throw new IllegalStateException(
                "The exchange calendar is unavailable for history freshness validation."
            );
        }
        LocalDate latest = marketHours.latestCompletedTradingDate(now);
        Instant sessionCloseProbe = latest.atTime(
            MarketHoursService.MARKET_CLOSE.minusSeconds(1)
        ).atZone(MarketHoursService.MARKET_ZONE).toInstant();
        if (marketHours.status(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            sessionCloseProbe
        ).state() == MarketTradingCalendarStatus.State.UNKNOWN) {
            throw new IllegalStateException(
                "The exchange calendar does not cover the latest completed trading date."
            );
        }
        return latest;
    }

    private ObjectNode successCheckpoint(Attestation attestation) {
        return objectMapper.createObjectNode()
            .put("validation_status", "SUCCEEDED")
            .put("running", false)
            .put("validated_at", attestation.validatedAt())
            .put("completed_at", attestation.validatedAt())
            .put("history_fingerprint", attestation.fingerprint())
            .put("expected_canonical_instrument_count",
                attestation.expectedInstrumentCount())
            .put("validated_canonical_instrument_count",
                attestation.validatedInstrumentCount())
            .put("exempt_instrument_count", attestation.exemptInstrumentCount())
            .put("latest_validated_trading_date",
                attestation.latestValidatedTradingDate())
            .put("freshness_status", attestation.freshnessStatus())
            .put("missing_required_trading_date_count",
                attestation.missingRequiredTradingDateCount())
            .put("catalog_completed_at", attestation.catalogCompletedAt())
            .put("catalog_source_version", attestation.catalogSourceVersion());
    }

    private MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required for history attestation.", exception);
        }
    }

    private void update(MessageDigest digest, String value) {
        digest.update((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
    }

    private Instant parseInstant(String value) {
        try {
            return Instant.parse(value);
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private LocalDate parseLocalDate(String value) {
        try {
            return LocalDate.parse(value);
        } catch (RuntimeException exception) {
            return null;
        }
    }
}
