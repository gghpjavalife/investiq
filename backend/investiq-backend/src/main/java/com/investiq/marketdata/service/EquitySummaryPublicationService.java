package com.investiq.marketdata.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.equities.service.JevEligibilityPolicy;
import com.investiq.marketdata.persistence.EquityPublicationStore;
import com.investiq.marketdata.service.MarketDataCache.Kind;
import com.investiq.scheduling.service.DurableJobLease;
import com.investiq.scheduling.service.InMemoryJobExecutionRepository;
import com.investiq.scheduling.service.JobExecutionRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Service;

@Service
public class EquitySummaryPublicationService {
    private static final String CATALOG_SOURCE = "UPSTOX+BSE";
    private static final String HISTORY_SOURCE = "UPSTOX";
    private static final String QUOTE_SOURCE = "UPSTOX";
    private static final String TARGETED_QUOTE_SOURCE =
        MarketDataPipelineStore.TARGETED_EQUITY_QUOTES_SOURCE;
    private static final String FUNDAMENTALS_SOURCE = "YAHOO_QUERY";
    private static final String UNIVERSE_VERSION = "jev-stage2-v1";
    private static final String COMPLETE_CATALOG_VERSION = "UPSTOX_NSE_FO_MASTER_V1";
    private static final String INCOMPLETE_BSE_CATALOG_VERSION =
        "UPSTOX_FNO_MASTER_WITH_INCOMPLETE_BSE_CATALOG";
    private static final int PAGE_SIZE = 25;
    private static final Duration PUBLICATION_LEASE_DURATION = Duration.ofHours(1);
    private static final Duration PUBLICATION_LEASE_HEARTBEAT = Duration.ofMinutes(5);

    private record Candidate(
        JsonNode input,
        JsonNode instrument,
        JsonNode quote,
        QuoteAssessment quoteAssessment,
        JsonNode history,
        JsonNode fundamentals,
        JsonNode yahooEnrichment,
        JsonNode optionsEnrichment,
        JsonNode marketRegime,
        Map<String, Object> quoteValues,
        Map<String, Object> fundamentalValues,
        Map<String, Object> features,
        JevEligibilityPolicy.InvestmentClassification classification,
        int historyBars,
        Double changePct,
        Double return1d,
        Double return1m,
        Double return3m,
        Double spreadPct,
        Double turnover20d,
        boolean locked
    ) { }

    private record HistorySourceVersion(
        String version,
        String mode,
        String freshnessStatus,
        int missingRequiredTradingDateCount
    ) { }

    private record QuoteSourceVersion(
        String version,
        Instant completedAt,
        boolean nseNonTradingDay,
        boolean bseNonTradingDay,
        LocalDate latestNseTradingDate,
        LocalDate latestBseTradingDate,
        Set<String> targetedInstrumentKeys,
        Instant targetedCompletedAt
    ) {
        private boolean nonTradingDay(MarketExchange exchange) {
            return exchange == MarketExchange.NSE ? nseNonTradingDay : bseNonTradingDay;
        }
    }

    private record TargetedQuoteEvidence(
        Set<String> instrumentKeys,
        Instant completedAt
    ) { }

    private enum QuoteStatus {
        LATEST_SESSION,
        STALE,
        DATA_UNAVAILABLE
    }

    private record QuoteAssessment(
        QuoteStatus status,
        Instant lastTradeAt,
        Double referencePrice,
        LocalDate referenceDate
    ) {
        private static QuoteAssessment notAssessed() {
            return new QuoteAssessment(null, null, null, null);
        }

        private boolean actionEligible() {
            return status == null || status == QuoteStatus.LATEST_SESSION;
        }
    }

    private final EquityPublicationStore publicationStore;
    private final MarketDataPipelineStore pipelineStore;
    private final TechnicalIndicatorCalculator indicators;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final MarketDataCache cache;
    private final String universeKey;
    private final int maxUniverseSize;
    private final JobExecutionRepository leaseRepository;
    private final boolean localProfile;
    private final boolean enforceFreshness;
    private final String executionStore;
    private final CanonicalHistoryAttestationService historyAttestationService;
    private final MarketHoursService marketHours;

    @Autowired
    public EquitySummaryPublicationService(
        EquityPublicationStore publicationStore,
        MarketDataPipelineStore pipelineStore,
        TechnicalIndicatorCalculator indicators,
        ObjectMapper objectMapper,
        Clock clock,
        @Value("${investiq.market-data.publication.universe-key:NSE_BSE_EQUITIES}")
        String universeKey,
        @Value("${investiq.market-data.publication.max-universe-size:10000}") int maxUniverseSize,
        JobExecutionRepository leaseRepository,
        @Value("${investiq.scheduling.execution-store:memory}") String executionStore,
        @Value("${investiq.market-data.publication.enforce-freshness:true}")
        boolean enforceFreshness,
        MarketDataCache cache,
        Environment environment,
        CanonicalHistoryAttestationService historyAttestationService,
        MarketHoursService marketHours
    ) {
        this(
            publicationStore,
            pipelineStore,
            indicators,
            objectMapper,
            clock,
            universeKey,
            maxUniverseSize,
            leaseRepository,
            executionStore,
            cache,
            environment.acceptsProfiles(Profiles.of("local")),
            enforceFreshness,
            historyAttestationService,
            marketHours
        );
    }

    public EquitySummaryPublicationService(
        EquityPublicationStore publicationStore,
        MarketDataPipelineStore pipelineStore,
        TechnicalIndicatorCalculator indicators,
        ObjectMapper objectMapper,
        Clock clock,
        String universeKey,
        int maxUniverseSize
    ) {
        this(
            publicationStore,
            pipelineStore,
            indicators,
            objectMapper,
            clock,
            universeKey,
            maxUniverseSize,
            new InMemoryJobExecutionRepository(),
            "memory",
            new MarketDataCache(clock, 4096, 32L * 1024 * 1024),
            true,
            true,
            new CanonicalHistoryAttestationService(
                pipelineStore,
                new MarketHoursService(new MarketTradingCalendarService(clock), clock),
                objectMapper,
                clock,
                new InMemoryJobExecutionRepository()
            ),
            new MarketHoursService(new MarketTradingCalendarService(clock), clock)
        );
    }

    EquitySummaryPublicationService(
        EquityPublicationStore publicationStore,
        MarketDataPipelineStore pipelineStore,
        TechnicalIndicatorCalculator indicators,
        ObjectMapper objectMapper,
        Clock clock,
        String universeKey,
        int maxUniverseSize,
        boolean enforceFreshness
    ) {
        this(
            publicationStore,
            pipelineStore,
            indicators,
            objectMapper,
            clock,
            universeKey,
            maxUniverseSize,
            new InMemoryJobExecutionRepository(),
            "memory",
            new MarketDataCache(clock, 4096, 32L * 1024 * 1024),
            true,
            enforceFreshness,
            new CanonicalHistoryAttestationService(
                pipelineStore,
                new MarketHoursService(new MarketTradingCalendarService(clock), clock),
                objectMapper,
                clock,
                new InMemoryJobExecutionRepository()
            ),
            new MarketHoursService(new MarketTradingCalendarService(clock), clock)
        );
    }

    EquitySummaryPublicationService(
        EquityPublicationStore publicationStore,
        MarketDataPipelineStore pipelineStore,
        TechnicalIndicatorCalculator indicators,
        ObjectMapper objectMapper,
        Clock clock,
        String universeKey,
        int maxUniverseSize,
        CanonicalHistoryAttestationService historyAttestationService
    ) {
        this(
            publicationStore,
            pipelineStore,
            indicators,
            objectMapper,
            clock,
            universeKey,
            maxUniverseSize,
            new InMemoryJobExecutionRepository(),
            "memory",
            new MarketDataCache(clock, 4096, 32L * 1024 * 1024),
            true,
            true,
            historyAttestationService,
            new MarketHoursService(new MarketTradingCalendarService(clock), clock)
        );
    }

    EquitySummaryPublicationService(
        EquityPublicationStore publicationStore,
        MarketDataPipelineStore pipelineStore,
        TechnicalIndicatorCalculator indicators,
        ObjectMapper objectMapper,
        Clock clock,
        String universeKey,
        int maxUniverseSize,
        CanonicalHistoryAttestationService historyAttestationService,
        MarketHoursService marketHours
    ) {
        this(
            publicationStore,
            pipelineStore,
            indicators,
            objectMapper,
            clock,
            universeKey,
            maxUniverseSize,
            new InMemoryJobExecutionRepository(),
            "memory",
            new MarketDataCache(clock, 4096, 32L * 1024 * 1024),
            true,
            true,
            historyAttestationService,
            marketHours
        );
    }

    private EquitySummaryPublicationService(
        EquityPublicationStore publicationStore,
        MarketDataPipelineStore pipelineStore,
        TechnicalIndicatorCalculator indicators,
        ObjectMapper objectMapper,
        Clock clock,
        String universeKey,
        int maxUniverseSize,
        JobExecutionRepository leaseRepository,
        String executionStore,
        MarketDataCache cache,
        boolean localProfile,
        boolean enforceFreshness,
        CanonicalHistoryAttestationService historyAttestationService,
        MarketHoursService marketHours
    ) {
        if (universeKey == null || universeKey.isBlank()
            || maxUniverseSize < 1 || maxUniverseSize > 10_000
            || leaseRepository == null
            || cache == null
            || historyAttestationService == null
            || marketHours == null
            || executionStore == null || executionStore.isBlank()) {
            throw new IllegalArgumentException("Equity publication limits are invalid.");
        }
        this.publicationStore = publicationStore;
        this.pipelineStore = pipelineStore;
        this.indicators = indicators;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.cache = cache;
        this.universeKey = universeKey;
        this.maxUniverseSize = maxUniverseSize;
        this.leaseRepository = leaseRepository;
        this.localProfile = localProfile;
        this.enforceFreshness = enforceFreshness;
        this.executionStore = executionStore;
        this.historyAttestationService = historyAttestationService;
        this.marketHours = marketHours;
    }

    public int publish() {
        if (!localProfile && (!"turso".equalsIgnoreCase(executionStore)
            || !leaseRepository.supportsCrossProcessLeases())) {
            throw new IllegalStateException(
                "Equity publication outside the local profile requires durable Turso leases."
            );
        }
        String leaseKey = publicationLeaseKey(universeKey);
        String leaseOwner = UUID.randomUUID().toString();
        DurableJobLease lease = DurableJobLease.tryAcquire(
            leaseRepository,
            clock,
            leaseKey,
            leaseOwner,
            PUBLICATION_LEASE_DURATION,
            PUBLICATION_LEASE_HEARTBEAT,
            Thread.currentThread()
        ).orElseThrow(() -> new IllegalStateException(
            "Another process currently owns the equity publication lease."
        ));
        try (lease) {
            lease.assertOwned();
            return publishUnderLease(lease, leaseKey, leaseOwner);
        }
    }

    static String publicationLeaseKey(String universeKey) {
        return "equity-publication:" + universeKey;
    }

    private int publishUnderLease(
        DurableJobLease lease,
        String leaseKey,
        String leaseOwner
    ) {
        String catalogVersion = requireFresh(
            "catalog", CATALOG_SOURCE, MarketDataPipelineDataset.INSTRUMENT_CATALOG,
            Duration.ofHours(12)
        );
        String catalogSourceVersion = requireCatalogSourceVersion();
        boolean bseCatalogDegraded =
            INCOMPLETE_BSE_CATALOG_VERSION.equals(catalogSourceVersion);
        HistorySourceVersion historySourceVersion = requireFreshHistory(
            catalogVersion,
            catalogSourceVersion
        );
        String historyVersion = historySourceVersion.version();
        QuoteSourceVersion quoteSourceVersion = requireFreshQuotes();
        String quoteVersion = quoteSourceVersion.version();
        String fundamentalsVersion = requireFresh(
            "fundamentals", FUNDAMENTALS_SOURCE,
            MarketDataPipelineDataset.EQUITY_FUNDAMENTALS, Duration.ofDays(7)
        );
        EquityPublicationStore.InputCoverage inputCoverage =
            publicationStore.loadInputCoverage();
        int expectedInputCount = inputCoverage.expectedUniqueCount();

        JsonNode macroCheckpoint = pipelineStore.loadCheckpoint(
            "YAHOO_FINANCE",
            MarketDataPipelineDataset.MACRO_CONTEXT
        );
        String macroVersion = macroCheckpoint == null
            ? "legacy-migrated"
            : macroCheckpoint.path("completed_at").asText("legacy-migrated");
        JsonNode marketRegime = publicationStore.loadMarketRegime(macroVersion);
        String snapshotVersion = hash(objectMapper.valueToTree(List.of(
            catalogVersion,
            catalogSourceVersion,
            historyVersion,
            quoteVersion,
            fundamentalsVersion,
            hash(marketRegime)
        )));
        String technicalVersion = hash(objectMapper.valueToTree(
            List.of(historyVersion, quoteVersion)
        ));
        List<Candidate> candidates = new ArrayList<>();
        Set<String> instrumentKeys = new HashSet<>();
        Set<String> logicalInstrumentKeys = new HashSet<>();
        String cursor = "";
        while (true) {
            List<JsonNode> page = publicationStore.loadInputsAfter(
                cursor,
                PAGE_SIZE,
                snapshotVersion
            );
            if (page.isEmpty()) {
                break;
            }
            for (JsonNode input : page) {
                String instrumentKey = text(input, "instrument_key");
                if (instrumentKey == null || instrumentKey.isBlank()) {
                    throw new IllegalStateException(
                        "Equity publication input is missing an instrument key."
                    );
                }
                if (!instrumentKeys.add(instrumentKey)) {
                    throw new IllegalStateException(
                        "Equity publication input contains a duplicate instrument key."
                    );
                }
                String mic = text(input, "mic");
                String ticker = text(input, "ticker");
                if (mic == null || mic.isBlank() || ticker == null || ticker.isBlank()) {
                    throw new IllegalStateException(
                        "Equity publication input is missing its MIC or ticker."
                    );
                }
                String logicalKey = mic.trim().toUpperCase(Locale.ROOT)
                    + "|" + ticker.trim().toUpperCase(Locale.ROOT);
                if (!logicalInstrumentKeys.add(logicalKey)) {
                    throw new IllegalStateException(
                        "Equity publication input contains a duplicate MIC+ticker identity."
                    );
                }
                if (candidates.size() >= maxUniverseSize) {
                    throw new IllegalStateException(
                        "Equity publication exceeded its configured bounded universe size."
                    );
                }
                MarketExchange instrumentExchange = exchange(input, instrumentKey);
                QuoteAssessment quoteAssessment =
                    quoteSourceVersion.nonTradingDay(instrumentExchange)
                    ? assessQuoteForNonTradingDay(input, quoteSourceVersion)
                    : QuoteAssessment.notAssessed();
                candidates.add(candidate(
                    input,
                    marketRegime,
                    technicalVersion,
                    quoteAssessment
                ));
            }
            cursor = page.get(page.size() - 1).path("instrument_key").asText("");
        }
        if (candidates.isEmpty()) {
            throw new IllegalStateException("No active instruments are available to publish.");
        }
        if (candidates.size() != expectedInputCount) {
            throw new IllegalStateException(
                "Equity publication input coverage changed during snapshot calculation."
            );
        }

        List<JevEligibilityPolicy.Input> gateInputs = candidates.stream()
            .map(this::gateInput)
            .toList();
        boolean skipSpreadGate = JevEligibilityPolicy.shouldSkipSpreadGate(gateInputs);
        List<JsonNode> publicationRows = new ArrayList<>(candidates.size());
        MessageDigest snapshotDigest = sha256Digest();
        for (int index = 0; index < candidates.size(); index++) {
            Candidate candidate = candidates.get(index);
            JevEligibilityPolicy.Evaluation evaluation = JevEligibilityPolicy.evaluate(
                gateInputs.get(index),
                skipSpreadGate
            );
            JsonNode output = publicationRow(candidate, evaluation);
            publicationRows.add(output);
            snapshotDigest.update(candidate.input().path("instrument_key").asText()
                .getBytes(StandardCharsets.UTF_8));
            snapshotDigest.update((byte) 0);
            snapshotDigest.update(output.path("decision").path("content_hash").asText()
                .getBytes(StandardCharsets.UTF_8));
            snapshotDigest.update((byte) 0);
            snapshotDigest.update(output.path("summary").path("content_hash").asText()
                .getBytes(StandardCharsets.UTF_8));
            snapshotDigest.update((byte) '\n');
        }
        snapshotDigest.update(snapshotVersion.getBytes(StandardCharsets.UTF_8));
        String snapshotHash = HexFormat.of().formatHex(snapshotDigest.digest());
        if (snapshotHash.equals(publicationStore.activeContentHash(universeKey))) {
            return 0;
        }

        lease.assertOwned();
        String publicationId = UNIVERSE_VERSION + "-" + snapshotHash;
        ObjectNode stats = objectMapper.createObjectNode();
        stats.put("total_symbols", publicationRows.size());
        stats.put("calculation_version", UNIVERSE_VERSION);
        stats.put(
            "configuration_hash",
            publicationRows.get(0).path("decision").path("configuration_hash").asText()
        );
        stats.put("spread_gate_skipped", skipSpreadGate);
        stats.put("rejected_symbols", publicationRows.stream()
            .filter(row -> !row.path("summary").path("stage2_passed").asBoolean())
            .count());
        ObjectNode quoteCoverage = stats.putObject("quote_coverage");
        quoteCoverage.put("stale_quote_count", candidates.stream()
            .filter(candidate -> candidate.quoteAssessment().status() == QuoteStatus.STALE)
            .count());
        quoteCoverage.put("unavailable_quote_count", candidates.stream()
            .filter(candidate ->
                candidate.quoteAssessment().status() == QuoteStatus.DATA_UNAVAILABLE)
            .count());
        quoteCoverage.put("reference_price_count", candidates.stream()
            .filter(candidate -> candidate.quoteAssessment().referencePrice() != null)
            .count());
        stats.put("catalog_completeness", bseCatalogDegraded ? "DEGRADED_BSE" : "COMPLETE");
        stats.put("catalog_source_version", catalogSourceVersion);
        if (bseCatalogDegraded) {
            ArrayNode warnings = stats.putArray("warnings");
            warnings.add(
                "BSE catalog is incomplete; persisted active identities are included, "
                    + "but newly listed BSE instruments may be absent."
            );
        }
        if ("DEGRADED".equals(historySourceVersion.freshnessStatus())) {
            if (!stats.has("warnings")) {
                stats.putArray("warnings");
            }
            ArrayNode warnings = (ArrayNode) stats.path("warnings");
            warnings.add(
                "History freshness is degraded; "
                    + historySourceVersion.missingRequiredTradingDateCount()
                    + " active instruments lack the latest completed trading date."
            );
        }
        ObjectNode sourceVersions = stats.putObject("source_versions");
        sourceVersions.put("catalog", catalogVersion);
        sourceVersions.put("history", historyVersion);
        sourceVersions.put("history_mode", historySourceVersion.mode());
        sourceVersions.put("history_freshness_status",
            historySourceVersion.freshnessStatus());
        sourceVersions.put("history_missing_required_trading_date_count",
            historySourceVersion.missingRequiredTradingDateCount());
        sourceVersions.put("quotes", quoteVersion);
        sourceVersions.put("fundamentals", fundamentalsVersion);
        sourceVersions.put("macro", macroVersion);
        publicationStore.createStagingPublication(
            universeKey,
            publicationId,
            publicationRows.size(),
            snapshotHash,
            stats
        );
        publicationStore.writeRows(universeKey, publicationId, publicationRows);
        if (!publicationStore.validate(universeKey, publicationId, publicationRows.size())) {
            throw new IllegalStateException(
                "Staged equity publication failed its row-count validation."
            );
        }
        requireUnchanged(
            "catalog", CATALOG_SOURCE, MarketDataPipelineDataset.INSTRUMENT_CATALOG,
            Duration.ofHours(12), catalogVersion
        );
        if (!catalogSourceVersion.equals(requireCatalogSourceVersion())) {
            throw new IllegalStateException(
                "Equity publication is blocked: catalog changed during snapshot calculation."
            );
        }
        HistorySourceVersion currentHistory = requireFreshHistory(
            catalogVersion,
            catalogSourceVersion
        );
        if (!historySourceVersion.equals(currentHistory)) {
            throw new IllegalStateException(
                "Equity publication is blocked: history changed during snapshot calculation."
            );
        }
        requireUnchangedQuotes(quoteSourceVersion);
        requireUnchanged(
            "fundamentals", FUNDAMENTALS_SOURCE,
            MarketDataPipelineDataset.EQUITY_FUNDAMENTALS, Duration.ofDays(7),
            fundamentalsVersion
        );
        lease.assertOwned();
        publicationStore.activate(universeKey, publicationId, leaseKey, leaseOwner);
        cache.invalidate(Kind.EQUITY_SUMMARIES, "INVESTIQ_JAVA");
        cache.invalidate(Kind.EQUITY_DETAILS, "INVESTIQ_JAVA");
        cache.invalidate(Kind.INSTRUMENTS, "INVESTIQ_JAVA");
        for (JsonNode row : publicationRows) {
            cache.put(
                new MarketDataCache.Key(
                    Kind.EQUITY_SUMMARIES,
                    text(row, "mic"),
                    "INVESTIQ_JAVA",
                    text(row, "instrument_key"),
                    publicationId,
                    "PUBLIC"
                ),
                row.path("summary"),
                Duration.ofDays(1)
            );
        }
        return publicationRows.size();
    }

    private String requireCatalogSourceVersion() {
        String sourceVersion = pipelineStore.loadCheckpointSourceVersion(
            CATALOG_SOURCE,
            MarketDataPipelineDataset.INSTRUMENT_CATALOG
        );
        if (!COMPLETE_CATALOG_VERSION.equals(sourceVersion)
            && !INCOMPLETE_BSE_CATALOG_VERSION.equals(sourceVersion)) {
            throw new IllegalStateException(
                "Equity publication is blocked: catalog source version is unsupported."
            );
        }
        return sourceVersion;
    }

    private Candidate candidate(
        JsonNode input,
        JsonNode marketRegime,
        String technicalVersion,
        QuoteAssessment quoteAssessment
    ) {
        JsonNode instrument = parseJson(input, "instrument_json", true);
        JsonNode quote = parseJson(input, "quote_json", true);
        JsonNode history = parseJson(input, "history_json", false);
        JsonNode fundamentals = parseJson(input, "fundamentals_json", true);
        JsonNode yahooEnrichment = parseFreshJson(
            input, "yahoo_enrichment_json", "yahoo_enrichment_expires_at"
        );
        JsonNode optionsEnrichment = parseFreshJson(
            input, "options_enrichment_json", "options_enrichment_expires_at"
        );
        JsonNode calculationQuote = quoteAssessment.actionEligible()
            ? quote
            : objectMapper.createObjectNode();
        Map<String, Object> quoteValues = quoteAssessment.actionEligible()
            ? normalizedQuote(quote)
            : Map.of();
        int barCount = indicators.historyBarCount(history, calculationQuote);
        String instrumentKey = text(input, "instrument_key");
        String market = text(input, "mic");
        JsonNode cachedFeatures = cache.getOrLoad(
            new MarketDataCache.Key(
                Kind.TECHNICAL_INDICATORS,
                market == null ? "UNKNOWN" : market,
                HISTORY_SOURCE + "+" + QUOTE_SOURCE,
                instrumentKey,
                technicalVersion,
                "PUBLIC"
            ),
            Duration.ofDays(1),
            () -> objectMapper.valueToTree(indicators.calculate(history, calculationQuote))
        );
        Map<String, Object> features = new LinkedHashMap<>(toMap(cachedFeatures));
        Double changePct = changePercent(quote, quoteValues);
        List<Double> closes = validCloses(history);
        Double return1d = changePct != null && changePct != 0
            ? changePct
            : historicalReturn(closes, quoteValues, 1, false);
        Double return1m = historicalReturn(closes, quoteValues, 21, true);
        Double return3m = historicalReturn(closes, quoteValues, 63, true);
        putNullable(features, "return_1d_pct", return1d);
        putNullable(features, "return_1m_pct", return1m);
        putNullable(features, "return_3m_pct", return3m);
        Map<String, Object> fundamentalValues = toMap(fundamentals);
        JevEligibilityPolicy.InvestmentClassification classification =
            JevEligibilityPolicy.classifyInvestment(
                quoteValues,
                features,
                fundamentalValues,
                toMap(marketRegime)
            );
        return new Candidate(
            input.deepCopy(),
            instrument,
            quote,
            quoteAssessment,
            history,
            fundamentals,
            yahooEnrichment,
            optionsEnrichment,
            marketRegime == null || marketRegime.isNull()
                ? objectMapper.createObjectNode()
                : marketRegime.deepCopy(),
            quoteValues,
            fundamentalValues,
            java.util.Collections.unmodifiableMap(features),
            classification,
            barCount,
            changePct,
            return1d,
            return1m,
            return3m,
            number(quoteValues.get("bid_ask_spread_pct")),
            averageTurnover20(closes, history),
            Boolean.TRUE.equals(quoteValues.get("is_circuit_locked"))
        );
    }

    private JevEligibilityPolicy.Input gateInput(Candidate candidate) {
        Double price = number(candidate.quoteValues().get("last_price"));
        return new JevEligibilityPolicy.Input(
            price,
            candidate.spreadPct(),
            number(candidate.quoteValues().get("volume")),
            number(candidate.features().get("adx_14")),
            number(candidate.features().get("choppiness_14")),
            candidate.classification().piotroskiF(),
            candidate.classification().altmanZ(),
            candidate.classification().promoterPledgePct(),
            candidate.historyBars(),
            candidate.classification().investmentTag(),
            candidate.locked(),
            number(candidate.features().get("rvol_20")),
            candidate.features(),
            candidate.classification().failedShort(),
            candidate.classification().failedLong(),
            candidate.classification().lender()
        );
    }

    private JsonNode publicationRow(
        Candidate candidate,
        JevEligibilityPolicy.Evaluation evaluation
    ) {
        String instrumentKey = text(candidate.input(), "instrument_key");
        String ticker = text(candidate.input(), "ticker");
        String exchange = text(candidate.input(), "exchange");
        String mic = text(candidate.input(), "mic");
        boolean actionEligible = candidate.quoteAssessment().actionEligible();
        JevEligibilityPolicy.Evaluation publishedEvaluation = actionEligible
            ? evaluation
            : notRatedEvaluation(candidate.quoteAssessment());
        Map<String, Object> publishedFeatures = new LinkedHashMap<>(candidate.features());
        if (!actionEligible) {
            publishedFeatures.remove("last_price");
            publishedFeatures.remove("return_1d_pct");
        }
        ObjectNode rowPayload = objectMapper.createObjectNode();
        ObjectNode instrument = objectMapper.createObjectNode();
        instrument.put("instrument_key", instrumentKey);
        instrument.put("ticker", ticker);
        instrument.put("exchange", exchange);
        instrument.put("mic", mic);
        instrument.put("segment", text(candidate.input(), "segment"));
        instrument.put("instrument_type", text(candidate.input(), "instrument_type"));
        instrument.set("source", candidate.instrument().deepCopy());
        rowPayload.set("instrument", instrument);
        rowPayload.set("quote", publishedQuote(candidate));
        if (candidate.quoteAssessment().status() != null) {
            rowPayload.put("quote_status", candidate.quoteAssessment().status().name());
        }
        rowPayload.set("features", objectMapper.valueToTree(publishedFeatures));
        rowPayload.set("market_regime", candidate.marketRegime().deepCopy());

        ObjectNode decision = objectMapper.createObjectNode();
        decision.put("passed", publishedEvaluation.passed());
        decision.put("signal_tier", publishedEvaluation.signal().replace(' ', '_'));
        decision.put("score", publishedEvaluation.technicalScore());
        decision.set(
            "reject_reasons",
            objectMapper.valueToTree(publishedEvaluation.rejectReasons())
        );
        ObjectNode investmentClassification = classificationJson(candidate.classification());
        if (!actionEligible) {
            investmentClassification.put("pass_short", false);
            investmentClassification.put("pass_long", false);
            investmentClassification.put("investment_tag", "NOT_RATED");
        }
        decision.set("investment_classification", investmentClassification);
        decision.put("pass_short", actionEligible && candidate.classification().passShort());
        decision.put("pass_long", actionEligible && candidate.classification().passLong());
        decision.set("failed_short",
            objectMapper.valueToTree(candidate.classification().failedShort()));
        decision.set("failed_long",
            objectMapper.valueToTree(candidate.classification().failedLong()));
        decision.set("missing_metrics",
            objectMapper.valueToTree(candidate.classification().missingMetrics()));
        decision.put(
            "horizon_tag",
            actionEligible ? candidate.classification().investmentTag() : "NOT_RATED"
        );
        rowPayload.set("decision", decision);
        rowPayload.set("fundamentals", candidate.fundamentals().deepCopy());
        rowPayload.put("history_bars", candidate.historyBars());
        putNullable(rowPayload, "return_1d_pct", candidate.return1d());
        putNullable(rowPayload, "return_1m_pct", candidate.return1m());
        putNullable(rowPayload, "return_3m_pct", candidate.return3m());
        rowPayload.put("fund_grade_label", JevEligibilityPolicy.fundamentalGradeLabel(
            candidate.classification().piotroskiF(),
            candidate.classification().altmanZ()
        ));
        rowPayload.put("gate_why_reason", publishedEvaluation.gateReason());
        ObjectNode enrichment = objectMapper.createObjectNode();
        if (candidate.yahooEnrichment().isObject()) {
            enrichment.set("news_and_consensus", candidate.yahooEnrichment().deepCopy());
        }
        if (candidate.optionsEnrichment().isObject()) {
            enrichment.set("options", candidate.optionsEnrichment().deepCopy());
        }
        rowPayload.set("enrichment", enrichment);

        ObjectNode inputHashes = objectMapper.createObjectNode();
        inputHashes.put("instrument", hash(candidate.instrument()));
        inputHashes.put("quote", hash(candidate.quote()));
        inputHashes.put("history", hash(candidate.history()));
        inputHashes.put("fundamentals", hash(candidate.fundamentals()));
        inputHashes.put("yahoo_enrichment", hash(candidate.yahooEnrichment()));
        inputHashes.put("options_enrichment", hash(candidate.optionsEnrichment()));
        inputHashes.put("market_regime", hash(candidate.marketRegime()));
        String inputHash = hash(inputHashes);
        String configurationHash = hashText(
            "jev-stage2-v1|defaults|minimum-history-bars=50|positive-checks=8"
        );
        ObjectNode decisionRow = objectMapper.createObjectNode();
        decisionRow.put("calculation_version", UNIVERSE_VERSION);
        decisionRow.put("configuration_hash", configurationHash);
        decisionRow.put("input_hash", inputHash);
        decisionRow.put("score", publishedEvaluation.technicalScore());
        decisionRow.put("verdict", publishedEvaluation.signal());
        decisionRow.put(
            "horizon",
            actionEligible ? candidate.classification().investmentTag() : "NOT_RATED"
        );
        decisionRow.put("stage2_passed", publishedEvaluation.passed());
        putDecimal(decisionRow, "last_price_decimal",
            actionEligible ? candidate.quoteValues().get("last_price") : null);
        decisionRow.set("row_payload", rowPayload);
        decisionRow.set("legacy_source_row",
            candidate.instrument().isObject()
                ? candidate.instrument().deepCopy()
                : objectMapper.createObjectNode());
        decisionRow.put("source_updated_at", text(candidate.input(), "quote_timestamp"));
        decisionRow.put("content_hash", hash(decisionRow));

        ObjectNode summary = objectMapper.createObjectNode();
        summary.put("calculation_version", UNIVERSE_VERSION);
        summary.put("configuration_hash", configurationHash);
        summary.put("sector", firstText(
            candidate.fundamentals().path("summaryProfile").path("sector").asText(null),
            candidate.instrument().path("sector").asText(null)
        ));
        summary.set("indicators", objectMapper.valueToTree(publishedFeatures));
        summary.set("input_hashes", inputHashes);
        summary.put("score", publishedEvaluation.technicalScore());
        summary.put("verdict", publishedEvaluation.signal());
        summary.put(
            "horizon",
            actionEligible ? candidate.classification().investmentTag() : "NOT_RATED"
        );
        summary.put("stage2_passed", publishedEvaluation.passed());
        putDecimal(summary, "last_price_decimal",
            actionEligible ? candidate.quoteValues().get("last_price") : null);
        putDecimal(summary, "change_pct_decimal",
            actionEligible ? candidate.changePct() : null);
        putDecimal(summary, "volume_decimal",
            actionEligible ? candidate.quoteValues().get("volume") : null);
        putDecimal(summary, "spread_pct_decimal",
            actionEligible ? candidate.spreadPct() : null);
        putDecimal(summary, "turnover_20d_decimal", candidate.turnover20d());
        putDecimal(summary, "adx_14", candidate.features().get("adx_14"));
        putDecimal(summary, "choppiness_14", candidate.features().get("choppiness_14"));
        putDecimal(summary, "piotroski_f", candidate.classification().piotroskiF());
        putDecimal(summary, "altman_z", candidate.classification().altmanZ());
        putDecimal(summary, "promoter_pledge_pct_decimal",
            candidate.classification().promoterPledgePct());
        summary.put("positive_checks", publishedEvaluation.positiveChecks());
        putDecimal(summary, "return_1d_pct_decimal",
            actionEligible ? candidate.return1d() : null);
        putDecimal(summary, "return_1m_pct_decimal", candidate.return1m());
        putDecimal(summary, "return_3m_pct_decimal", candidate.return3m());
        summary.put("is_fno", isFno(candidate.instrument()));
        summary.put("is_locked", candidate.locked());
        summary.put("source_updated_at", text(candidate.input(), "quote_timestamp"));
        summary.put("content_hash", hash(summary));
        summary.put("calculated_at", clock.instant().toString());

        ObjectNode result = objectMapper.createObjectNode();
        result.put("instrument_key", instrumentKey);
        result.put("ticker", ticker);
        result.put("exchange", exchange);
        result.put("mic", mic);
        result.set("decision", decisionRow);
        result.set("summary", summary);
        return result;
    }

    private JevEligibilityPolicy.Evaluation notRatedEvaluation(
        QuoteAssessment quoteAssessment
    ) {
        String reason = quoteAssessment.status() == QuoteStatus.STALE
            ? "Quote is stale; trading verdict is not rated."
            : "Quote data is unavailable; trading verdict is not rated.";
        return new JevEligibilityPolicy.Evaluation(
            false,
            0,
            0,
            "NOT RATED",
            reason,
            List.of(reason)
        );
    }

    private ObjectNode publishedQuote(Candidate candidate) {
        QuoteAssessment assessment = candidate.quoteAssessment();
        if (assessment.status() == null) {
            return candidate.quote().deepCopy();
        }
        ObjectNode quote = objectMapper.createObjectNode();
        quote.put("status", assessment.status().name());
        if (assessment.status() == QuoteStatus.LATEST_SESSION) {
            quote.setAll((ObjectNode) candidate.quote().deepCopy());
            quote.put("status", assessment.status().name());
            quote.put("last_trade_at", assessment.lastTradeAt().toString());
        } else if (assessment.status() == QuoteStatus.STALE) {
            quote.set("last_trade_price", candidate.quote().path("last_price").deepCopy());
            quote.put("last_trade_at", assessment.lastTradeAt().toString());
            quote.set("retrieved_at", candidate.quote().path("timestamp").deepCopy());
        } else if (assessment.referencePrice() != null) {
            quote.put("price_type", "REFERENCE_PRICE");
            quote.put("reference_price", assessment.referencePrice());
            quote.put("reference_date", assessment.referenceDate().toString());
        }
        return quote;
    }

    private ObjectNode classificationJson(
        JevEligibilityPolicy.InvestmentClassification value
    ) {
        ObjectNode result = objectMapper.createObjectNode();
        result.put("pass_short", value.passShort());
        result.put("pass_long", value.passLong());
        result.put("investment_tag", value.investmentTag());
        result.set("failed_short", objectMapper.valueToTree(value.failedShort()));
        result.set("failed_long", objectMapper.valueToTree(value.failedLong()));
        result.set("missing_metrics", objectMapper.valueToTree(value.missingMetrics()));
        result.put("partial_data_warning", value.partialDataWarning());
        result.put("market_regime_warning", value.marketRegimeWarning());
        putDecimal(result, "nifty_price", value.niftyPrice());
        putDecimal(result, "nifty_dma_200", value.niftyDma200());
        result.put("is_lender", value.lender());
        result.put("short_checks_passed", value.shortChecksPassed());
        result.put("short_checks_available", value.shortChecksAvailable());
        result.put("long_checks_passed", value.longChecksPassed());
        result.put("long_checks_available", value.longChecksAvailable());
        putDecimal(result, "piotroski_f", value.piotroskiF());
        putDecimal(result, "altman_z", value.altmanZ());
        putDecimal(result, "promoter_pledge_pct", value.promoterPledgePct());
        return result;
    }

    private String requireFresh(
        String sourceName,
        String source,
        MarketDataPipelineDataset dataset,
        Duration maximumAge
    ) {
        JsonNode checkpoint = pipelineStore.loadCheckpoint(source, dataset);
        String status = pipelineStore.loadCheckpointStatus(source, dataset);
        if (checkpoint == null
            || checkpoint.path("running").asBoolean()
            || (status != null && !"SUCCEEDED".equals(status))) {
            throw new IllegalStateException(
                "Equity publication is blocked: " + sourceName + " has no completed sync."
            );
        }

        try {
            Instant completed = Instant.parse(checkpoint.path("completed_at").asText());
            Duration age = Duration.between(completed, clock.instant());
            if (age.isNegative()
                || (enforceFreshness && age.compareTo(maximumAge) > 0)) {
                throw new IllegalStateException(
                    "Equity publication is blocked: " + sourceName + " data is stale."
                );
            }
            return checkpoint.path("completed_at").asText();
        } catch (RuntimeException failure) {
            if (failure instanceof IllegalStateException stateFailure) {
                throw stateFailure;
            }
            throw new IllegalStateException(
                "Equity publication is blocked: " + sourceName + " checkpoint is invalid.",
                failure
            );
        }
    }

    private QuoteSourceVersion requireFreshQuotes() {
        MarketDataPipelineDataset dataset = MarketDataPipelineDataset.EQUITY_QUOTES;
        JsonNode checkpoint = pipelineStore.loadCheckpoint(QUOTE_SOURCE, dataset);
        String status = pipelineStore.loadCheckpointStatus(QUOTE_SOURCE, dataset);
        if (!"SUCCEEDED".equals(status)
            || checkpoint == null
            || checkpoint.path("running").asBoolean()) {
            throw new IllegalStateException(
                "Equity publication is blocked: quotes has no completed sync."
            );
        }

        try {
            Instant completedAt = Instant.parse(checkpoint.path("completed_at").asText());
            String sourceVersion = pipelineStore.loadCheckpointSourceVersion(
                QUOTE_SOURCE,
                dataset
            );
            Instant sourceVersionAt = Instant.parse(sourceVersion);
            Duration sourceVersionDifference = Duration.between(completedAt, sourceVersionAt);
            if (sourceVersionDifference.isNegative()) {
                sourceVersionDifference = sourceVersionDifference.negated();
            }
            if (sourceVersionDifference.compareTo(Duration.ofSeconds(1)) > 0) {
                throw new IllegalStateException(
                    "Equity publication is blocked: quote checkpoint source version is "
                        + "inconsistent."
                );
            }

            Instant now = clock.instant();
            Duration age = Duration.between(completedAt, now);
            if (age.isNegative()) {
                throw new IllegalStateException(
                    "Equity publication is blocked: quotes checkpoint is from the future."
                );
            }
            boolean nseNonTradingDay =
                isConfirmedNonTradingDay(MarketExchange.NSE, now);
            boolean bseNonTradingDay =
                isConfirmedNonTradingDay(MarketExchange.BSE, now);
            if (enforceFreshness
                && !(nseNonTradingDay && bseNonTradingDay)
                && age.compareTo(Duration.ofHours(1)) > 0) {
                throw new IllegalStateException(
                    "Equity publication is blocked: quotes data is stale."
                );
            }
            LocalDate latestNseTradingDate = nseNonTradingDay
                ? latestCompletedTradingDate(MarketExchange.NSE, now)
                : null;
            LocalDate latestBseTradingDate = bseNonTradingDay
                ? latestCompletedTradingDate(MarketExchange.BSE, now)
                : null;
            TargetedQuoteEvidence targetedEvidence = loadTargetedQuoteEvidence(
                checkpoint.path("completed_at").asText(),
                completedAt,
                sourceVersion
            );
            return new QuoteSourceVersion(
                sourceVersion,
                completedAt,
                nseNonTradingDay,
                bseNonTradingDay,
                latestNseTradingDate,
                latestBseTradingDate,
                targetedEvidence.instrumentKeys(),
                targetedEvidence.completedAt()
            );
        } catch (RuntimeException failure) {
            if (failure instanceof IllegalStateException stateFailure) {
                throw stateFailure;
            }
            throw new IllegalStateException(
                "Equity publication is blocked: quotes checkpoint is invalid.",
                failure
            );
        }
    }

    private TargetedQuoteEvidence loadTargetedQuoteEvidence(
        String fullQuoteCompletedAt,
        Instant fullQuoteCompleted,
        String fullQuoteSourceVersion
    ) {
        MarketDataPipelineDataset dataset = MarketDataPipelineDataset.EQUITY_QUOTES;
        JsonNode checkpoint = pipelineStore.loadCheckpoint(TARGETED_QUOTE_SOURCE, dataset);
        if (checkpoint == null) {
            return new TargetedQuoteEvidence(Set.of(), null);
        }
        String status = pipelineStore.loadCheckpointStatus(TARGETED_QUOTE_SOURCE, dataset);
        if ("RUNNING".equals(status) || checkpoint.path("running").asBoolean()) {
            throw new IllegalStateException(
                "Equity publication is blocked: targeted quote refresh is still running."
            );
        }
        if (!"SUCCEEDED".equals(status)) {
            return new TargetedQuoteEvidence(Set.of(), null);
        }

        try {
            Instant targetedCompletedAt =
                Instant.parse(checkpoint.path("completed_at").asText());
            if (!targetedCompletedAt.isAfter(fullQuoteCompleted.plusSeconds(1))) {
                return new TargetedQuoteEvidence(Set.of(), null);
            }
            if (targetedCompletedAt.isAfter(clock.instant().plusSeconds(1))) {
                throw new IllegalStateException(
                    "Equity publication is blocked: targeted quote checkpoint is from the future."
                );
            }
            String sourceVersion =
                pipelineStore.loadCheckpointSourceVersion(TARGETED_QUOTE_SOURCE, dataset);
            if (!fullQuoteSourceVersion.equals(sourceVersion)
                || !fullQuoteSourceVersion.equals(
                    checkpoint.path("base_source_version").asText()
                )
                || !fullQuoteCompletedAt.equals(
                    checkpoint.path("base_quote_completed_at").asText()
                )) {
                throw new IllegalStateException(
                    "Equity publication is blocked: targeted quote checkpoint is "
                        + "inconsistent with the full quote checkpoint."
                );
            }
            JsonNode keys = checkpoint.path("instrument_keys");
            if (!keys.isArray() || keys.isEmpty()) {
                throw new IllegalStateException(
                    "Equity publication is blocked: targeted quote checkpoint has no keys."
                );
            }
            Set<String> instrumentKeys = new HashSet<>();
            for (JsonNode key : keys) {
                String instrumentKey = key.asText(null);
                if (instrumentKey == null || instrumentKey.isBlank()
                    || !instrumentKeys.add(instrumentKey)) {
                    throw new IllegalStateException(
                        "Equity publication is blocked: targeted quote checkpoint keys "
                            + "are invalid."
                    );
                }
            }
            return new TargetedQuoteEvidence(Set.copyOf(instrumentKeys), targetedCompletedAt);
        } catch (RuntimeException failure) {
            if (failure instanceof IllegalStateException stateFailure) {
                throw stateFailure;
            }
            throw new IllegalStateException(
                "Equity publication is blocked: targeted quote checkpoint is invalid.",
                failure
            );
        }
    }

    private boolean isConfirmedNonTradingDay(MarketExchange exchange, Instant instant) {
        MarketTradingCalendarStatus status = marketHours.status(
            exchange,
            MarketSegment.EQUITY_CASH,
            instant
        );
        return status.state() == MarketTradingCalendarStatus.State.CLOSED
            && ("OFFICIAL_EXCHANGE_HOLIDAY".equals(status.reason())
                || "NO_REGULAR_TRADING_SESSION".equals(status.reason()));
    }

    private QuoteAssessment assessQuoteForNonTradingDay(
        JsonNode input,
        QuoteSourceVersion quoteSourceVersion
    ) {
        String instrumentKey = text(input, "instrument_key");
        String quoteJson = text(input, "quote_json");
        MarketExchange exchange = exchange(input, instrumentKey);
        LocalDate latestSession = exchange == MarketExchange.NSE
            ? quoteSourceVersion.latestNseTradingDate()
            : quoteSourceVersion.latestBseTradingDate();
        if (quoteJson == null || quoteJson.isBlank()) {
            return unavailableQuote(input, latestSession);
        }
        JsonNode quote = parseJson(input, "quote_json", true);
        if (!quote.isObject() || quote.isEmpty()) {
            return unavailableQuote(input, latestSession);
        }

        Instant responseAt = quoteInstant(quote.path("timestamp"), "provider timestamp");
        Instant storedQuoteAt = quoteInstant(
            text(input, "quote_timestamp"),
            "stored quote timestamp"
        );
        Instant syncedAt = quoteInstant(text(input, "quote_synced_at"), "quote sync time");
        Instant lastTradeAt = quoteInstant(
            quote.path("last_trade_time"),
            "last trade time"
        );
        Instant checkpointUpperBound = quoteSourceVersion.completedAt().plusSeconds(1);
        boolean beyondFullCheckpoint = syncedAt.isAfter(checkpointUpperBound)
            || responseAt.isAfter(checkpointUpperBound);
        boolean supportedByTargetedRefresh = quoteSourceVersion.targetedCompletedAt() != null
            && quoteSourceVersion.targetedInstrumentKeys().contains(instrumentKey)
            && !syncedAt.isAfter(
                quoteSourceVersion.targetedCompletedAt().plusSeconds(1)
            )
            && !responseAt.isAfter(
                quoteSourceVersion.targetedCompletedAt().plusSeconds(1)
            );
        if (!responseAt.equals(storedQuoteAt)) {
            throw invalidSessionQuote(
                instrumentKey,
                "stored quote timestamp does not match its source payload"
            );
        }
        if (syncedAt.isBefore(responseAt.minusSeconds(1))
            || (beyondFullCheckpoint && !supportedByTargetedRefresh)
            || lastTradeAt.isAfter(responseAt.plusSeconds(1))) {
            throw invalidSessionQuote(
                instrumentKey,
                "quote retrieval, response, and checkpoint timestamps are inconsistent"
            );
        }
        if (!validQuotePrices(quote)) {
            throw invalidSessionQuote(instrumentKey, "quote prices are missing or invalid");
        }

        LocalDate quoteSession = lastTradeAt.atZone(MarketTradingCalendarService.MARKET_ZONE)
            .toLocalDate();
        if (quoteSession.isAfter(latestSession)) {
            throw invalidSessionQuote(
                instrumentKey,
                "last-trade timestamp is not from a verified trading session"
            );
        }
        MarketTradingCalendarStatus.State tradeSessionState = marketHours.status(
            exchange,
            MarketSegment.EQUITY_CASH,
            lastTradeAt
        ).state();
        if (tradeSessionState == MarketTradingCalendarStatus.State.CLOSED) {
            return unavailableQuote(input, latestSession);
        }
        if (tradeSessionState != MarketTradingCalendarStatus.State.OPEN) {
            throw invalidSessionQuote(
                instrumentKey,
                "last-trade timestamp is not from a verified trading session"
            );
        }
        return new QuoteAssessment(
            quoteSession.equals(latestSession)
                ? QuoteStatus.LATEST_SESSION
                : QuoteStatus.STALE,
            lastTradeAt,
            null,
            null
        );
    }

    private MarketExchange exchange(JsonNode input, String instrumentKey) {
        String value = text(input, "exchange");
        if (value == null) {
            throw invalidSessionQuote(instrumentKey, "exchange is missing");
        }
        return switch (value.toUpperCase(Locale.ROOT)) {
            case "NSE", "XNSE" -> MarketExchange.NSE;
            case "BSE", "XBOM" -> MarketExchange.BSE;
            default -> throw invalidSessionQuote(instrumentKey, "exchange is unsupported");
        };
    }

    private QuoteAssessment unavailableQuote(JsonNode input, LocalDate latestSession) {
        JsonNode history = parseJson(input, "history_json", false);
        LocalDate latestDate = null;
        Double latestClose = null;
        if (history.isArray()) {
            for (JsonNode candle : history) {
                String dateValue = firstText(
                    candle.path("trade_date").asText(null),
                    candle.path("date").asText(null)
                );
                LocalDate candleDate;
                try {
                    candleDate = LocalDate.parse(dateValue);
                } catch (RuntimeException invalidDate) {
                    continue;
                }
                Double open = number(candle.path("open"));
                Double high = number(candle.path("high"));
                Double low = number(candle.path("low"));
                Double close = number(candle.path("close"));
                if (candleDate.isAfter(latestSession)
                    || !positive(open) || !positive(high) || !positive(low) || !positive(close)
                    || high < Math.max(open, Math.max(low, close))
                    || low > Math.min(open, Math.min(high, close))) {
                    continue;
                }
                if (latestDate == null || candleDate.isAfter(latestDate)) {
                    latestDate = candleDate;
                    latestClose = close;
                }
            }
        }
        return new QuoteAssessment(
            QuoteStatus.DATA_UNAVAILABLE,
            null,
            latestClose,
            latestDate
        );
    }

    private boolean validQuotePrices(JsonNode quote) {
        JsonNode ohlc = quote.path("ohlc");
        Double lastPrice = number(quote.path("last_price"));
        Double open = number(ohlc.path("open"));
        Double high = number(ohlc.path("high"));
        Double low = number(ohlc.path("low"));
        Double close = number(ohlc.path("close"));
        Double volume = number(quote.path("volume"));
        return positive(lastPrice)
            && positive(open)
            && positive(high)
            && positive(low)
            && positive(close)
            && high >= Math.max(open, Math.max(close, lastPrice))
            && low <= Math.min(open, Math.min(close, lastPrice))
            && (volume == null || volume >= 0);
    }

    private boolean positive(Double value) {
        return value != null && value > 0;
    }

    private LocalDate latestCompletedTradingDate(MarketExchange exchange, Instant instant) {
        if (exchange == MarketExchange.NSE) {
            LocalDate latest = marketHours.latestCompletedTradingDate(instant);
            Instant closeProbe = latest.atTime(MarketHoursService.MARKET_CLOSE.minusSeconds(1))
                .atZone(MarketHoursService.MARKET_ZONE)
                .toInstant();
            if (marketHours.status(
                exchange,
                MarketSegment.EQUITY_CASH,
                closeProbe
            ).state() == MarketTradingCalendarStatus.State.OPEN) {
                return latest;
            }
            throw new IllegalStateException(
                "Equity publication is blocked: verified NSE session date is unavailable."
            );
        }

        LocalDate candidate = instant.atZone(MarketHoursService.MARKET_ZONE).toLocalDate();
        if (instant.atZone(MarketHoursService.MARKET_ZONE).toLocalTime()
            .isBefore(MarketHoursService.MARKET_CLOSE)) {
            candidate = candidate.minusDays(1);
        }
        for (int daysBack = 0; daysBack < 366; daysBack++) {
            Instant closeProbe = candidate.atTime(MarketHoursService.MARKET_CLOSE.minusSeconds(1))
                .atZone(MarketHoursService.MARKET_ZONE)
                .toInstant();
            MarketTradingCalendarStatus status = marketHours.status(
                exchange,
                MarketSegment.EQUITY_CASH,
                closeProbe
            );
            if (status.state() == MarketTradingCalendarStatus.State.OPEN) {
                return candidate;
            }
            if (status.state() == MarketTradingCalendarStatus.State.UNKNOWN) {
                break;
            }
            candidate = candidate.minusDays(1);
        }
        throw new IllegalStateException(
            "Equity publication is blocked: verified BSE session date is unavailable."
        );
    }

    private IllegalStateException invalidSessionQuote(String instrumentKey, String reason) {
        return new IllegalStateException(
            "Equity publication is blocked: quote for " + instrumentKey + " " + reason + "."
        );
    }

    private Instant quoteInstant(JsonNode value, String description) {
        if (value == null || value.isMissingNode() || value.isNull()) {
            throw new IllegalStateException(
                "Equity publication is blocked: quote " + description + " is missing."
            );
        }
        if (value.isNumber()) {
            try {
                BigDecimal epoch = value.decimalValue();
                long timestamp = epoch.longValueExact();
                return epoch.abs().compareTo(BigDecimal.valueOf(100_000_000_000L)) >= 0
                    ? Instant.ofEpochMilli(timestamp)
                    : Instant.ofEpochSecond(timestamp);
            } catch (ArithmeticException | java.time.DateTimeException failure) {
                throw new IllegalStateException(
                    "Equity publication is blocked: quote " + description + " is invalid.",
                    failure
                );
            }
        }
        return quoteInstant(value.asText(), description);
    }

    private Instant quoteInstant(String value, String description) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                "Equity publication is blocked: quote " + description + " is missing."
            );
        }
        try {
            BigDecimal epoch = new BigDecimal(value);
            long timestamp = epoch.longValueExact();
            return epoch.abs().compareTo(BigDecimal.valueOf(100_000_000_000L)) >= 0
                ? Instant.ofEpochMilli(timestamp)
                : Instant.ofEpochSecond(timestamp);
        } catch (
            NumberFormatException | ArithmeticException | DateTimeException ignored
        ) {
            // Text timestamps may be ISO-8601 or provider-supplied epoch values.
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException invalidInstant) {
            try {
                return OffsetDateTime.parse(value).toInstant();
            } catch (DateTimeParseException invalidOffset) {
                throw new IllegalStateException(
                    "Equity publication is blocked: quote " + description + " is invalid.",
                    invalidOffset
                );
            }
        }
    }

    private void requireUnchangedQuotes(QuoteSourceVersion expectedVersion) {
        if (!expectedVersion.equals(requireFreshQuotes())) {
            throw new IllegalStateException(
                "Equity publication is blocked: quotes changed during snapshot calculation."
            );
        }
    }

    private HistorySourceVersion requireFreshHistory(
        String expectedCatalogCompletedAt,
        String expectedCatalogSourceVersion
    ) {
        MarketDataPipelineDataset dataset = MarketDataPipelineDataset.EQUITY_HISTORY;
        JsonNode checkpoint = pipelineStore.loadCheckpoint(HISTORY_SOURCE, dataset);
        String status = pipelineStore.loadCheckpointStatus(HISTORY_SOURCE, dataset);
        if ("RUNNING".equals(status)) {
            throw new IllegalStateException(
                "Equity publication is blocked: history synchronization is running."
            );
        }
        if ("SUCCEEDED".equals(status)
            && checkpoint != null
            && !checkpoint.path("running").asBoolean()) {
            try {
                Instant completed = Instant.parse(checkpoint.path("completed_at").asText());
                Duration age = Duration.between(completed, clock.instant());
                if (!age.isNegative()
                    && (!enforceFreshness || age.compareTo(Duration.ofHours(24)) <= 0)) {
                    return new HistorySourceVersion(
                        checkpoint.path("completed_at").asText(),
                        "UPSTOX_SYNC",
                        "FRESH",
                        0
                    );
                }
            } catch (RuntimeException ignored) {
                // A malformed sync checkpoint is not eligible; try the separate attestation.
            }
        }
        try {
            CanonicalHistoryAttestationService.Attestation attestation =
                historyAttestationService.requireFresh(
                    expectedCatalogCompletedAt,
                    expectedCatalogSourceVersion
                );
            return new HistorySourceVersion(
                attestation.fingerprint(),
                CanonicalHistoryAttestationService.MODE,
                attestation.freshnessStatus(),
                attestation.missingRequiredTradingDateCount()
            );
        } catch (RuntimeException failure) {
            throw new IllegalStateException(
                "Equity publication is blocked: history data is stale or unattested.",
                failure
            );
        }
    }

    private void requireUnchanged(
        String sourceName,
        String source,
        MarketDataPipelineDataset dataset,
        Duration maximumAge,
        String expectedVersion
    ) {
        String currentVersion = requireFresh(sourceName, source, dataset, maximumAge);
        if (!expectedVersion.equals(currentVersion)) {
            throw new IllegalStateException(
                "Equity publication is blocked: " + sourceName
                    + " changed during snapshot calculation."
            );
        }
    }

    private JsonNode parseJson(JsonNode row, String field, boolean object) {
        String raw = text(row, field);
        if (raw == null || raw.isBlank()) {
            return object ? objectMapper.createObjectNode() : objectMapper.createArrayNode();
        }
        try {
            JsonNode parsed = objectMapper.readTree(raw);
            return parsed == null ? objectMapper.createObjectNode() : parsed;
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Source data contains invalid JSON: " + field, exception);
        }
    }

    private JsonNode parseFreshJson(JsonNode row, String field, String expiresAtField) {
        String expiresAt = text(row, expiresAtField);
        if (expiresAt != null) {
            try {
                if (!Instant.parse(expiresAt).isAfter(clock.instant())) {
                    return objectMapper.createObjectNode();
                }
            } catch (RuntimeException failure) {
                throw new IllegalStateException(
                    "Stored enrichment expiry is invalid: " + expiresAtField,
                    failure
                );
            }
        }
        return parseJson(row, field, true);
    }

    private Map<String, Object> normalizedQuote(JsonNode quote) {
        Map<String, Object> result = new LinkedHashMap<>();
        Double price = number(quote.path("last_price"));
        Double volume = number(quote.path("volume"));
        JsonNode ohlc = quote.path("ohlc");
        putNullable(result, "last_price", price);
        putNullable(result, "volume", volume);
        putNullable(result, "open", number(ohlc.path("open")));
        putNullable(result, "high", number(ohlc.path("high")));
        putNullable(result, "low", number(ohlc.path("low")));
        putNullable(result, "close", number(ohlc.path("close")));
        putNullable(result, "vwap", first(
            number(quote.path("vwap")),
            number(quote.path("average_price"))
        ));
        putNullable(result, "timestamp", quote.path("timestamp").asText(null));
        Double spread = spreadPct(quote);
        putNullable(result, "bid_ask_spread_pct", spread);
        putNullable(result, "change_pct", changePercent(quote, result));
        result.put("is_circuit_locked", isLocked(quote, price));
        return result;
    }

    private Double spreadPct(JsonNode quote) {
        JsonNode depth = quote.path("depth");
        Double bid = firstPrice(depth.path("buy"));
        Double ask = firstPrice(depth.path("sell"));
        if (bid == null || ask == null || bid <= 0 || ask < bid) {
            return null;
        }
        return BigDecimal.valueOf(ask - bid)
            .multiply(BigDecimal.valueOf(100))
            .divide(BigDecimal.valueOf(bid), 8, RoundingMode.HALF_EVEN)
            .doubleValue();
    }

    private Double firstPrice(JsonNode levels) {
        return levels.isArray() && !levels.isEmpty()
            ? number(levels.get(0).path("price"))
            : null;
    }

    private Double changePercent(JsonNode quote, Map<String, Object> normalized) {
        for (String field : List.of("change_pct", "change_percent", "net_change_pct")) {
            Double value = number(quote.path(field));
            if (value != null) {
                return value;
            }
        }
        Double last = number(normalized.get("last_price"));
        Double close = number(normalized.get("close"));
        return last != null && close != null && close > 0
            ? (last - close) / close * 100
            : null;
    }

    private boolean isLocked(JsonNode quote, Double price) {
        if (quote.path("is_circuit_locked").isBoolean()) {
            return quote.path("is_circuit_locked").asBoolean();
        }
        Double lower = number(quote.path("lower_circuit_limit"));
        Double upper = number(quote.path("upper_circuit_limit"));
        return price != null && (lower != null && lower > 0 && price <= lower
            || upper != null && upper > 0 && price >= upper);
    }

    private List<Double> validCloses(JsonNode history) {
        List<Double> closes = new ArrayList<>();
        if (history == null || !history.isArray()) {
            return closes;
        }
        for (JsonNode candle : history) {
            Double open = number(candle.path("open"));
            Double high = number(candle.path("high"));
            Double low = number(candle.path("low"));
            Double close = number(candle.path("close"));
            Double volume = number(candle.path("volume"));
            if (open != null && high != null && low != null && close != null
                && open > 0 && high > 0 && low > 0 && close > 0
                && high >= Math.max(open, Math.max(low, close))
                && low <= Math.min(open, Math.min(high, close))
                && (volume == null || volume >= 0)) {
                closes.add(close);
            }
        }
        return closes;
    }

    private Double historicalReturn(
        List<Double> closes,
        Map<String, Object> quote,
        int barsBack,
        boolean useLivePrice
    ) {
        int closeIndex = closes.size() - 1 - barsBack;
        if (closeIndex < 0) {
            return null;
        }
        Double base = closes.get(closeIndex);
        Double current = useLivePrice ? number(quote.get("last_price")) : null;
        if (current == null) {
            current = closes.get(closes.size() - 1);
        }
        return base > 0 ? (current - base) / base * 100 : null;
    }

    private Double averageTurnover20(List<Double> closes, JsonNode history) {
        if (history == null || !history.isArray() || closes.size() < 20) {
            return null;
        }
        List<Double> turnovers = new ArrayList<>();
        for (JsonNode candle : history) {
            Double close = number(candle.path("close"));
            Double volume = number(candle.path("volume"));
            if (close != null && close > 0 && volume != null && volume >= 0) {
                turnovers.add(close * volume);
            }
        }
        if (turnovers.size() < 20) {
            return null;
        }
        return turnovers.subList(turnovers.size() - 20, turnovers.size()).stream()
            .mapToDouble(Double::doubleValue)
            .average()
            .orElse(Double.NaN);
    }

    private boolean isFno(JsonNode instrument) {
        JsonNode value = instrument.path("is_fno");
        return value.isBoolean() ? value.asBoolean() : value.asInt(0) == 1;
    }

    private Map<String, Object> toMap(JsonNode node) {
        if (node == null || !node.isObject()) {
            return Map.of();
        }
        return objectMapper.convertValue(node, new TypeReference<>() { });
    }

    private void putNullable(Map<String, Object> target, String key, Object value) {
        target.put(key, value);
    }

    private void putNullable(ObjectNode target, String key, Double value) {
        if (value == null || !Double.isFinite(value)) {
            target.putNull(key);
        } else {
            target.put(key, value);
        }
    }

    private void putDecimal(ObjectNode target, String key, Object value) {
        Double numeric = number(value);
        if (numeric == null) {
            target.putNull(key);
        } else {
            target.put(key, BigDecimal.valueOf(numeric).stripTrailingZeros().toPlainString());
        }
    }

    private Double number(Object value) {
        if (value == null) {
            return null;
        }
        try {
            double parsed = value instanceof Number number
                ? number.doubleValue()
                : Double.parseDouble(String.valueOf(value));
            return Double.isFinite(parsed) ? parsed : null;
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private Double number(JsonNode value) {
        return value == null || value.isMissingNode() || value.isNull()
            ? null
            : number(value.isNumber() ? value.doubleValue() : value.asText());
    }

    private Double first(Double left, Double right) {
        return left == null ? right : left;
    }

    private void putNullable(Map<String, Object> target, String key, Double value) {
        target.put(key, value);
    }

    private String firstText(String first, String second) {
        return first == null || first.isBlank() ? second : first;
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }

    private String hash(JsonNode node) {
        return hashText(canonical(node));
    }

    private String canonical(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return "null";
        }
        if (node.isObject()) {
            TreeMap<String, JsonNode> sorted = new TreeMap<>();
            node.fields().forEachRemaining(field -> sorted.put(field.getKey(), field.getValue()));
            StringBuilder result = new StringBuilder("{");
            sorted.forEach((key, value) -> {
                if (result.length() > 1) {
                    result.append(',');
                }
                try {
                    result.append(objectMapper.writeValueAsString(key))
                        .append(':').append(canonical(value));
                } catch (JsonProcessingException exception) {
                    throw new IllegalStateException("Could not canonicalize publication JSON.", exception);
                }
            });
            return result.append('}').toString();
        }
        if (node.isArray()) {
            StringBuilder result = new StringBuilder("[");
            for (JsonNode item : node) {
                if (result.length() > 1) {
                    result.append(',');
                }
                result.append(canonical(item));
            }
            return result.append(']').toString();
        }
        return node.toString();
    }

    private String hashText(String value) {
        return HexFormat.of().formatHex(sha256Digest().digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available.", exception);
        }
    }
}
