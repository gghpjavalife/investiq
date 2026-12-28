package com.investiq.equities.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.equities.dto.EquityScannerDetailsResponse;
import com.investiq.equities.dto.EquitySummaryPageResponse;
import com.investiq.equities.exception.EquityReadPathException;
import com.investiq.marketdata.persistence.EquityPublicationStore;
import com.investiq.marketdata.service.CanonicalHistoryAttestationService;
import com.investiq.marketdata.service.MarketDataCache;
import com.investiq.marketdata.service.MarketDataCache.Kind;
import com.investiq.marketdata.service.MarketExchange;
import com.investiq.marketdata.service.MarketHoursService;
import com.investiq.marketdata.service.MarketSegment;
import com.investiq.marketdata.service.MarketTradingCalendarStatus;
import com.investiq.portfolio.model.PublishedEquityScannerCatalog;
import com.investiq.portfolio.model.PublishedEquityScannerListing;
import com.investiq.portfolio.model.PublishedEquityScannerRow;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class InvestiqEquityReadService {
    private static final String CALCULATION_VERSION = "jev-stage2-v1";
    private static final String SOURCE = "INVESTIQ_JAVA";
    private static final String LEGACY_SOURCE = "LEGACY_GGHP_SCANNER";
    private static final String LEGACY_CALCULATION_VERSION = "LEGACY_IMPORT_V1";
    private static final String LEGACY_CONFIGURATION_HASH = "LEGACY_GGHP_V1";
    private static final Duration VALIDATION_TTL = Duration.ofSeconds(10);
    private static final Duration PUBLICATION_HASH_TTL = Duration.ofMinutes(10);
    private static final Duration SUMMARY_TTL = Duration.ofSeconds(30);
    private static final Duration DETAIL_TTL = Duration.ofMinutes(2);
    private static final Duration CATALOG_TTL = Duration.ofMinutes(2);
    private static final TypeReference<Map<String, Object>> OBJECT_MAP =
        new TypeReference<>() { };

    private final EquityPublicationStore publicationStore;
    private final MarketDataCache cache;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final MarketHoursService marketHours;
    private final EquityReadSourceProperties readSource;
    private final String universeKey;
    private final boolean enforceFreshness;

    public InvestiqEquityReadService(
        EquityPublicationStore publicationStore,
        MarketDataCache cache,
        ObjectMapper objectMapper,
        Clock clock,
        MarketHoursService marketHours,
        EquityReadSourceProperties readSource,
        @org.springframework.beans.factory.annotation.Value(
            "${investiq.market-data.publication.universe-key:NSE_BSE_EQUITIES}"
        ) String universeKey
    ) {
        this(
            publicationStore,
            cache,
            objectMapper,
            clock,
            marketHours,
            readSource,
            universeKey,
            true
        );
    }

    @Autowired
    public InvestiqEquityReadService(
        EquityPublicationStore publicationStore,
        MarketDataCache cache,
        ObjectMapper objectMapper,
        Clock clock,
        MarketHoursService marketHours,
        EquityReadSourceProperties readSource,
        @org.springframework.beans.factory.annotation.Value(
            "${investiq.market-data.publication.universe-key:NSE_BSE_EQUITIES}"
        ) String universeKey,
        @org.springframework.beans.factory.annotation.Value(
            "${investiq.market-data.publication.enforce-freshness:true}"
        ) boolean enforceFreshness
    ) {
        this.publicationStore = publicationStore;
        this.cache = cache;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.marketHours = marketHours;
        this.readSource = readSource;
        if (universeKey == null || universeKey.isBlank()) {
            throw new IllegalArgumentException("A published equity universe is required.");
        }
        this.universeKey = universeKey;
        this.enforceFreshness = enforceFreshness;
    }

    private JsonNode parseOptionalJson(String raw) {
        return blank(raw) ? objectMapper.nullNode() : parseJson(raw);
    }

    public PublishedEquityScannerCatalog catalog() {
        requireInvestiqReadSource();
        ValidatedPublication publication = activePublication();
        MarketDataCache.Key key = cacheKey(
            Kind.INSTRUMENTS,
            "$catalog",
            publication.publicationId()
        );
        MarketDataCache.LoadResult loaded = cache.getOrLoadWithStatus(
            key,
            CATALOG_TTL,
            () -> publicationStore.loadPublishedCatalog(
                universeKey, publication.publicationId()
            ),
            true
        );
        List<PublishedEquityScannerListing> listings = new ArrayList<>();
        loaded.value().forEach(row -> listings.add(new PublishedEquityScannerListing(
            text(row, "ticker"),
            text(row, "instrument_key"),
            text(row, "exchange"),
            text(row, "sector"),
            row.path("is_fno").isNull() ? null : row.path("is_fno").asInt() == 1
        )));
        if (listings.size() != publication.totalSymbols()) {
            throw integrityFailure("The active equity catalog is incomplete.");
        }
        return new PublishedEquityScannerCatalog(
            "AVAILABLE",
            publication.publicationId(),
            publication.publishedAt(),
            publication.totalSymbols(),
            objectMap(publication.stats()),
            List.copyOf(listings),
            null
        );
    }

    public EquitySummaryPageResponse summaries(
        String marketUniverse,
        int page,
        int size,
        String sort,
        String direction,
        String filtersJson
    ) {
        requireInvestiqReadSource();
        if (page < 1 || size < 1 || size > 100) {
            throw new EquityReadPathException(
                HttpStatus.BAD_REQUEST,
                "EQUITY_SUMMARY_PAGINATION_INVALID",
                "Page must be positive and size must be between 1 and 100."
            );
        }
        int offset;
        try {
            offset = Math.multiplyExact(page - 1, size);
        } catch (ArithmeticException exception) {
            throw new EquityReadPathException(
                HttpStatus.BAD_REQUEST,
                "EQUITY_SUMMARY_PAGINATION_INVALID",
                "The requested equity summary page is out of range."
            );
        }
        String normalizedSort = sort == null || sort.isBlank() ? "signal" : sort.trim();
        String normalizedDirection = direction == null || direction.isBlank()
            ? "desc"
            : direction.trim();
        JsonNode filters = parseFilters(filtersJson);
        ValidatedPublication publication = activePublication();
        if (LEGACY_SOURCE.equals(publication.source())) {
            return legacySummaries(
                marketUniverse,
                page,
                size,
                offset,
                normalizedSort,
                normalizedDirection,
                filters,
                publication
            );
        }
        String queryHash = hashText(objectMapper.valueToTree(List.of(
            normalizeUniverse(marketUniverse),
            page,
            size,
            normalizedSort,
            normalizedDirection.toLowerCase(),
            filters
        )).toString());
        MarketDataCache.Key key = cacheKey(
            Kind.EQUITY_SUMMARIES,
            queryHash,
            publication.publicationId()
        );
        MarketDataCache.LoadResult loaded;
        try {
            loaded = cache.getOrLoadWithStatus(
                key,
                SUMMARY_TTL,
                () -> publicationStore.loadSummaryPage(
                    universeKey,
                    publication.publicationId(),
                    normalizeUniverse(marketUniverse),
                    size,
                    offset,
                    normalizedSort,
                    normalizedDirection,
                    filters
                ),
                true
            );
        } catch (IllegalArgumentException exception) {
            throw new EquityReadPathException(
                HttpStatus.BAD_REQUEST,
                "EQUITY_SUMMARY_QUERY_INVALID",
                exception.getMessage(),
                exception
            );
        }
        JsonNode pageData = loaded.value();
        JsonNode rowsNode = pageData.path("rows");
        if (!rowsNode.isArray()) {
            throw integrityFailure("The active equity summary page is invalid.");
        }
        List<JevEligibilityPolicy.Input> rowInputs = new ArrayList<>();
        List<JevEligibilityPolicy.Input> legacyInputs = new ArrayList<>();
        for (JsonNode row : rowsNode) {
            JevEligibilityPolicy.Input input = legacyJevInput(row);
            rowInputs.add(input);
            if (input != null) {
                legacyInputs.add(input);
            }
        }
        boolean spreadGateSkipped = JevEligibilityPolicy.shouldSkipSpreadGate(legacyInputs);
        List<PublishedEquityScannerRow> rows = new ArrayList<>();
        for (int index = 0; index < rowsNode.size(); index++) {
            JsonNode row = rowsNode.get(index);
            JevEligibilityPolicy.Input input = rowInputs.get(index);
            JevEligibilityPolicy.Evaluation evaluation = input == null
                ? null
                : JevEligibilityPolicy.evaluate(input, spreadGateSkipped);
            rows.add(summaryRow(row, evaluation));
        }
        long total = pageData.path("total").asLong(-1);
        if (total < 0 || total > publication.totalSymbols()) {
            throw integrityFailure("The active equity summary count is invalid.");
        }
        if (total == 0) {
            verifyStillActive(publication.publicationId());
        }
        return new EquitySummaryPageResponse(
            "AVAILABLE",
            normalizeUniverse(marketUniverse),
            publication.publicationId(),
            publication.publishedAt(),
            publication.freshnessAt().toString(),
            total,
            page,
            size,
            publicationStatsStale(publication) ? "STALE" : loaded.status(),
            List.copyOf(rows)
        );
    }

    private boolean publicationStatsStale(ValidatedPublication publication) {
        JsonNode stats = publication.stats();
        JsonNode staleSources = stats == null ? null : stats.path("stale_sources");
        return staleSources != null && staleSources.isArray()
            && staleSources.size() > 0;
    }

    private EquitySummaryPageResponse legacySummaries(
        String marketUniverse,
        int page,
        int size,
        int offset,
        String sort,
        String direction,
        JsonNode filters,
        ValidatedPublication publication
    ) {
        if (!Set.of("asc", "desc").contains(direction.toLowerCase(Locale.ROOT))) {
            throw invalidSummaryQuery(
                new IllegalArgumentException("Summary sort direction is invalid.")
            );
        }
        JsonNode candidateFilters = withoutJevFilters(filters);
        boolean jevSort = isJevSort(sort);
        String candidateSort = jevSort ? "symbol" : sort;
        String candidateDirection = jevSort ? "asc" : direction;
        String queryHash = hashText(objectMapper.valueToTree(List.of(
            normalizeUniverse(marketUniverse),
            candidateSort,
            candidateDirection.toLowerCase(Locale.ROOT),
            candidateFilters
        )).toString());
        MarketDataCache.Key candidateKey = cacheKey(
            Kind.EQUITY_SUMMARIES,
            "$legacy-summary-candidates:" + queryHash,
            publication.publicationId()
        );
        MarketDataCache.LoadResult candidates;
        try {
            candidates = cache.getOrLoadWithStatus(
                candidateKey,
                SUMMARY_TTL,
                () -> publicationStore.loadSummaryCandidates(
                    universeKey,
                    publication.publicationId(),
                    normalizeUniverse(marketUniverse),
                    candidateSort,
                    candidateDirection,
                    candidateFilters
                ),
                true
            );
        } catch (IllegalArgumentException exception) {
            throw invalidSummaryQuery(exception);
        }

        boolean spreadGateSkipped = legacySpreadGateSkipped(publication);
        JsonNode candidateRows = candidates.value();
        if (!candidateRows.isArray()
            || candidateRows.size() > publication.totalSymbols()) {
            throw integrityFailure("The migrated equity summary candidate set is invalid.");
        }
        List<EvaluatedSummary> filteredRows = new ArrayList<>();
        for (JsonNode candidate : candidateRows) {
            JevEligibilityPolicy.Input input = legacyJevInput(candidate);
            JevEligibilityPolicy.Evaluation evaluation = input == null
                ? null
                : JevEligibilityPolicy.evaluate(input, spreadGateSkipped);
            PublishedEquityScannerRow row = summaryRow(candidate, evaluation);
            if (matchesJevFilters(filters, row)) {
                filteredRows.add(new EvaluatedSummary(row));
            }
        }
        if (jevSort) {
            filteredRows.sort(legacySortComparator(sort, direction));
        }
        long total = filteredRows.size();
        int start = (int) Math.min(offset, total);
        int end = Math.min(start + size, filteredRows.size());
        List<PublishedEquityScannerRow> rows = filteredRows.subList(start, end).stream()
            .map(EvaluatedSummary::row)
            .toList();
        if (total == 0) {
            verifyStillActive(publication.publicationId());
        }
        return new EquitySummaryPageResponse(
            "AVAILABLE",
            normalizeUniverse(marketUniverse),
            publication.publicationId(),
            publication.publishedAt(),
            publication.freshnessAt().toString(),
            total,
            page,
            size,
            candidates.status(),
            rows
        );
    }

    private JsonNode withoutJevFilters(JsonNode filters) {
        if (filters == null || !filters.isObject()) {
            return filters;
        }
        ObjectNode candidates = (ObjectNode) filters.deepCopy();
        String quickFilter = filters.path("quickFilter").asText("all");
        if (!Set.of("", "all", "passed", "ready-ai", "volume", "compounders")
            .contains(quickFilter)) {
            throw invalidSummaryQuery(
                new IllegalArgumentException("Summary quick filter is invalid.")
            );
        }
        candidates.put("quickFilter", "all");
        JsonNode columns = candidates.path("columns");
        if (columns.isObject()) {
            ObjectNode candidateColumns = (ObjectNode) columns;
            for (String key : List.of(
                "signal",
                "strength",
                "gate_why",
                "raw:decision:passed",
                "raw:decision:signal_tier",
                "raw:decision:score",
                "raw:decision:gate_why_reason"
            )) {
                JsonNode state = candidateColumns.get(key);
                if (state != null && !state.isObject()) {
                    throw invalidSummaryQuery(
                        new IllegalArgumentException("A summary column filter is invalid.")
                    );
                }
                if (state != null) {
                    if ("strength".equals(key)
                        && !state.path("selected").asText("").isBlank()) {
                        summaryNumber(
                            state.path("selected").asText().trim(),
                            "technical strength"
                        );
                    }
                    if (key.startsWith("raw:decision:")) {
                        for (String bound : List.of("min", "max")) {
                            String value = state.path(bound).asText("").trim();
                            if (!value.isEmpty()) {
                                summaryNumber(value, "source-field " + bound);
                            }
                        }
                    }
                }
                candidateColumns.remove(key);
            }
        }
        return candidates;
    }

    private boolean legacySpreadGateSkipped(ValidatedPublication publication) {
        MarketDataCache.Key key = cacheKey(
            Kind.EQUITY_SUMMARIES,
            "$legacy-spread-gate",
            publication.publicationId()
        );
        JsonNode spreads = cache.getOrLoad(
            key,
            SUMMARY_TTL,
            () -> publicationStore.loadLegacySpreadGateInputs(
                universeKey,
                publication.publicationId()
            )
        );
        if (!spreads.isArray() || spreads.size() != publication.totalSymbols()) {
            throw integrityFailure("The migrated equity spread-gate cohort is incomplete.");
        }
        List<JevEligibilityPolicy.Input> inputs = new ArrayList<>(spreads.size());
        for (JsonNode spread : spreads) {
            inputs.add(new JevEligibilityPolicy.Input(
                null,
                numericValue(spread.path("spread_pct")),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                Map.of(),
                List.of(),
                List.of()
            ));
        }
        return JevEligibilityPolicy.shouldSkipSpreadGate(inputs);
    }

    private boolean matchesJevFilters(JsonNode filters, PublishedEquityScannerRow row) {
        if (filters == null || !filters.isObject()) {
            return true;
        }
        String quickFilter = filters.path("quickFilter").asText("all");
        boolean passed = row.stage2Passed()
            && !"REJECTED".equalsIgnoreCase(row.recommendation());
        boolean quickMatch = switch (quickFilter) {
            case "", "all" -> true;
            case "passed" -> passed;
            case "ready-ai" -> row.stage2Passed()
                && Set.of("STRONG BUY", "BUY").contains(normalizeSignal(row.recommendation()));
            case "volume" -> passed
                && row.relativeVolume() != null
                && row.relativeVolume() >= 1.5;
            case "compounders" -> passed
                && row.horizon() != null
                && row.horizon().contains("3Y+")
                && row.piotroskiF() != null
                && row.piotroskiF() >= 7;
            default -> throw invalidSummaryQuery(
                new IllegalArgumentException("Summary quick filter is invalid.")
            );
        };
        if (!quickMatch) {
            return false;
        }
        JsonNode columns = filters.path("columns");
        if (columns.isMissingNode() || columns.isNull()) {
            return true;
        }
        if (!columns.isObject()) {
            throw invalidSummaryQuery(
                new IllegalArgumentException("Summary column filters must be a JSON object.")
            );
        }
        return matchesJevColumnFilter(columns, "signal", state -> {
            String selected = state.path("selected").asText("").trim();
            return selected.isEmpty()
                || normalizeSignal(row.recommendation()).equals(
                    normalizeSignal(selected)
                );
        }) && matchesJevColumnFilter(columns, "strength", state -> {
            String selected = state.path("selected").asText("").trim();
            if (selected.isEmpty()) {
                return true;
            }
            double threshold = summaryNumber(selected, "technical strength");
            return row.positiveChecks() != null
                && row.positiveChecks() * 100.0 >= threshold * 22.0;
        }) && matchesJevColumnFilter(columns, "gate_why", state -> {
            String text = state.path("text").asText("").trim();
            return text.isEmpty()
                || (row.gateReason() != null
                    && row.gateReason().toLowerCase(Locale.ROOT)
                        .contains(text.toLowerCase(Locale.ROOT)));
        }) && matchesEffectiveDecisionFilter(
            columns, "raw:decision:passed", "passed", row
        ) && matchesEffectiveDecisionFilter(
            columns, "raw:decision:signal_tier", "signal_tier", row
        ) && matchesEffectiveDecisionFilter(
            columns, "raw:decision:score", "score", row
        ) && matchesEffectiveDecisionFilter(
            columns, "raw:decision:gate_why_reason", "gate_why_reason", row
        );
    }

    private boolean isJevSort(String sort) {
        return Set.of(
            "signal",
            "strength",
            "gate_why",
            "raw:decision:passed",
            "raw:decision:signal_tier",
            "raw:decision:score",
            "raw:decision:gate_why_reason"
        ).contains(sort);
    }

    private boolean matchesJevColumnFilter(
        JsonNode columns,
        String key,
        java.util.function.Predicate<JsonNode> matcher
    ) {
        JsonNode state = columns.get(key);
        if (state == null) {
            return true;
        }
        if (!state.isObject()) {
            throw invalidSummaryQuery(
                new IllegalArgumentException("A summary column filter is invalid.")
            );
        }
        return matcher.test(state);
    }

    private Comparator<EvaluatedSummary> legacySortComparator(
        String sort,
        String direction
    ) {
        String normalizedDirection = direction.toLowerCase(Locale.ROOT);
        if (!Set.of("asc", "desc").contains(normalizedDirection)) {
            throw invalidSummaryQuery(
                new IllegalArgumentException("Summary sort direction is invalid.")
            );
        }
        return (left, right) -> {
            Comparable<?> leftValue = switch (sort) {
                case "signal" -> signalSortValue(left.row());
                case "strength" -> left.row().positiveChecks();
                case "gate_why" -> left.row().gateReason();
                case "raw:decision:passed" -> left.row().stage2Passed() ? 1 : 0;
                case "raw:decision:signal_tier" ->
                    effectiveDecisionValue("signal_tier", left.row());
                case "raw:decision:score" -> left.row().signalScore();
                case "raw:decision:gate_why_reason" -> left.row().gateReason();
                default -> throw invalidSummaryQuery(
                    new IllegalArgumentException("Summary sort field is invalid.")
                );
            };
            Comparable<?> rightValue = switch (sort) {
                case "signal" -> signalSortValue(right.row());
                case "strength" -> right.row().positiveChecks();
                case "gate_why" -> right.row().gateReason();
                case "raw:decision:passed" -> right.row().stage2Passed() ? 1 : 0;
                case "raw:decision:signal_tier" ->
                    effectiveDecisionValue("signal_tier", right.row());
                case "raw:decision:score" -> right.row().signalScore();
                case "raw:decision:gate_why_reason" -> right.row().gateReason();
                default -> throw invalidSummaryQuery(
                    new IllegalArgumentException("Summary sort field is invalid.")
                );
            };
            int comparison = compareNullable(leftValue, rightValue, normalizedDirection);
            if (comparison != 0) {
                return comparison;
            }
            comparison = tickerSortValue(left.row()).compareTo(tickerSortValue(right.row()));
            if (comparison != 0) {
                return comparison;
            }
            return Objects.toString(left.row().instrumentKey(), "")
                .compareTo(Objects.toString(right.row().instrumentKey(), ""));
        };
    }

    private boolean matchesEffectiveDecisionFilter(
        JsonNode columns,
        String key,
        String field,
        PublishedEquityScannerRow row
    ) {
        return matchesJevColumnFilter(columns, key, state -> {
            String value = effectiveDecisionValue(field, row);
            String text = state.path("text").asText("").trim();
            if (!text.isEmpty()
                && !value.toLowerCase(Locale.ROOT).contains(text.toLowerCase(Locale.ROOT))) {
                return false;
            }
            String selected = state.path("selected").asText("").trim();
            if (!selected.isEmpty() && !value.equals(selected)) {
                return false;
            }
            String minimum = state.path("min").asText("").trim();
            String maximum = state.path("max").asText("").trim();
            if (!minimum.isEmpty() || !maximum.isEmpty()) {
                Double numericValue = effectiveDecisionNumericValue(field, row);
                double lower = minimum.isEmpty() ? Double.NEGATIVE_INFINITY
                    : summaryNumber(minimum, "source-field minimum");
                double upper = maximum.isEmpty() ? Double.POSITIVE_INFINITY
                    : summaryNumber(maximum, "source-field maximum");
                return numericValue != null
                    && numericValue >= lower
                    && numericValue <= upper;
            }
            return true;
        });
    }

    private String effectiveDecisionValue(String field, PublishedEquityScannerRow row) {
        return switch (field) {
            case "passed" -> Boolean.toString(row.stage2Passed());
            case "signal_tier" -> Objects.toString(row.recommendation(), "")
                .replace(' ', '_');
            case "score" -> Objects.toString(row.signalScore(), "");
            case "gate_why_reason" -> Objects.toString(row.gateReason(), "");
            default -> "";
        };
    }

    private Double effectiveDecisionNumericValue(
        String field,
        PublishedEquityScannerRow row
    ) {
        return switch (field) {
            case "passed" -> row.stage2Passed() ? 1.0 : 0.0;
            case "score" -> row.signalScore() == null
                ? null
                : row.signalScore().doubleValue();
            default -> null;
        };
    }

    private Integer signalSortValue(PublishedEquityScannerRow row) {
        String signal = normalizeSignal(row.recommendation());
        int rank = switch (signal) {
            case "ADD / STRONG BUY" -> 5;
            case "STRONG BUY" -> 4;
            case "BUY" -> 3;
            case "WATCH", "HOLD" -> 2;
            case "SELL" -> 1;
            case "STRONG SELL" -> 0;
            case "NOT RATED" -> -1;
            default -> -2;
        };
        return rank * 1000 + Objects.requireNonNullElse(row.signalScore(), 0);
    }

    private String tickerSortValue(PublishedEquityScannerRow row) {
        return Objects.toString(row.ticker(), "").toLowerCase(Locale.ROOT);
    }

    private int compareNullable(
        Comparable<?> left,
        Comparable<?> right,
        String direction
    ) {
        if (left == null || right == null) {
            return left == right ? 0 : (left == null ? 1 : -1);
        }
        int comparison;
        if (left instanceof Integer leftInteger && right instanceof Integer rightInteger) {
            comparison = leftInteger.compareTo(rightInteger);
        } else if (left instanceof String leftString && right instanceof String rightString) {
            comparison = leftString.compareTo(rightString);
        } else {
            throw new IllegalStateException("The migrated equity sort values are incompatible.");
        }
        return "desc".equals(direction) ? -comparison : comparison;
    }

    private String normalizeSignal(String value) {
        return value == null ? "" : value.trim().replace('_', ' ').toUpperCase(Locale.ROOT);
    }

    private double summaryNumber(String value, String label) {
        try {
            double parsed = Double.parseDouble(value);
            if (!Double.isFinite(parsed)) {
                throw new NumberFormatException("non-finite");
            }
            return parsed;
        } catch (NumberFormatException exception) {
            throw invalidSummaryQuery(
                new IllegalArgumentException("The summary " + label + " is invalid.", exception)
            );
        }
    }

    private EquityReadPathException invalidSummaryQuery(IllegalArgumentException cause) {
        return new EquityReadPathException(
            HttpStatus.BAD_REQUEST,
            "EQUITY_SUMMARY_QUERY_INVALID",
            cause.getMessage(),
            cause
        );
    }

    public EquityScannerDetailsResponse details(String instrumentKey) {
        requireInvestiqReadSource();
        if (instrumentKey == null || instrumentKey.isBlank()) {
            throw new EquityReadPathException(
                HttpStatus.BAD_REQUEST,
                "EQUITY_INSTRUMENT_KEY_INVALID",
                "An instrument key is required."
            );
        }
        ValidatedPublication publication = activePublication();
        MarketDataCache.Key key = cacheKey(
            Kind.EQUITY_DETAILS,
            instrumentKey,
            publication.publicationId()
        );
        MarketDataCache.LoadResult loaded = cache.getOrLoadWithStatus(
            key,
            DETAIL_TTL,
            () -> {
                JsonNode source = publicationStore.loadSummaryDetails(
                    universeKey,
                    publication.publicationId(),
                    instrumentKey
                );
                if (source == null || source.isNull()) {
                    throw new EquityReadPathException(
                        HttpStatus.NOT_FOUND,
                        "EQUITY_DETAILS_NOT_FOUND",
                        "No details exist for this instrument in the active publication."
                    );
                }
                return objectMapper.valueToTree(detailsPayload(source));
            },
            true
        );
        try {
            EquityScannerDetailsResponse response = objectMapper.treeToValue(
                loaded.value(),
                EquityScannerDetailsResponse.class
            );
            return new EquityScannerDetailsResponse(
                publication.publicationId(),
                publication.freshnessAt().toString(),
                loaded.status(),
                response.row(),
                response.sourceRecords()
            );
        } catch (JsonProcessingException exception) {
            throw integrityFailure("The cached equity detail record is invalid.", exception);
        }
    }

    private ValidatedPublication activePublication() {
        JsonNode active = publicationStore.loadActivePublication(universeKey);
        if (active == null || text(active, "publication_id") == null) {
            throw new EquityReadPathException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "EQUITY_PUBLICATION_UNAVAILABLE",
                "No active InvestIQ equity publication is available."
            );
        }
        String publicationId = text(active, "publication_id");
        MarketDataCache.Key key = cacheKey(
            Kind.EQUITY_SUMMARIES,
            "$validated-publication",
            publicationId
        );
        MarketDataCache.LoadResult loaded = cache.getOrLoadWithStatus(
            key,
            VALIDATION_TTL,
            () -> {
                JsonNode verified = publicationStore.validateActivePublication(
                    universeKey,
                    publicationId
                );
                validatePublication(verified, publicationId);
                MarketDataCache.Key hashKey = cacheKey(
                    Kind.EQUITY_SUMMARIES,
                    "$publication-hash",
                    publicationId
                );
                cache.getOrLoad(
                    hashKey,
                    PUBLICATION_HASH_TTL,
                    () -> verifyPublicationHashes(verified, publicationId)
                );
                return verified.deepCopy();
            }
        );
        JsonNode verified = loaded.value();
        if (!publicationId.equals(text(verified, "publication_id"))) {
            throw integrityFailure("The active equity publication changed during validation.");
        }
        return new ValidatedPublication(
            publicationId,
            text(verified, "source"),
            text(verified, "published_at"),
            verified.path("total_symbols").asInt(),
            parseJson(text(verified, "stats_json")),
            Instant.parse(text(verified, "freshness_at"))
        );
    }

    private void validatePublication(JsonNode row, String publicationId) {
        if (row == null || row.isNull()) {
            throw integrityFailure("The active equity publication is not valid.");
        }
        if (LEGACY_SOURCE.equals(text(row, "source"))) {
            validateLegacyPublication(row, publicationId);
            return;
        }
        if (!publicationId.equals(text(row, "publication_id"))
            || !"READY".equals(text(row, "status"))
            || !SOURCE.equals(text(row, "source"))
            || !CALCULATION_VERSION.equals(text(row, "source_version"))
            || blank(text(row, "content_hash"))) {
            throw integrityFailure("The active InvestIQ equity publication is not valid.");
        }
        int expected = row.path("total_symbols").asInt(-1);
        if (expected < 1
            || row.path("summaries_count").asInt(-1) != expected
            || row.path("decisions_count").asInt(-1) != expected
            || row.path("calculation_versions").asInt(-1) != 1
            || !CALCULATION_VERSION.equals(text(row, "calculation_version"))
            || row.path("configuration_hashes").asInt(-1) != 1) {
            throw integrityFailure("The active InvestIQ equity publication is incomplete.");
        }
        JsonNode stats = parseJson(text(row, "stats_json"));
        String configurationHash = text(row, "configuration_hash");
        if (configurationHash == null
            || !configurationHash.equals(text(stats, "configuration_hash"))
            || stats.path("total_symbols").asInt(-1) != expected
            || !CALCULATION_VERSION.equals(text(stats, "calculation_version"))) {
            throw integrityFailure("The active InvestIQ calculation configuration is invalid.");
        }
        String publishedAt = text(row, "published_at");
        try {
            Instant publicationTime = Instant.parse(publishedAt);
            if (publicationTime.isAfter(clock.instant())) {
                throw integrityFailure("The active equity publication timestamp is invalid.");
            }
        } catch (RuntimeException exception) {
            if (exception instanceof EquityReadPathException failure) {
                throw failure;
            }
            throw integrityFailure("The active equity publication timestamp is invalid.", exception);
        }

        JsonNode sourceVersions = stats.path("source_versions");
        if (!sourceVersions.isObject()) {
            throw integrityFailure("The active publication has no verified source versions.");
        }
        Instant freshestRequiredSource = null;
        ArrayNode sourceVersionMismatches = objectMapper.createArrayNode();
        ObjectNode sourceVersionMismatchDetails = objectMapper.createObjectNode();
        freshestRequiredSource = verifySource(
            row, sourceVersions, "catalog", Duration.ofHours(12), freshestRequiredSource,
            sourceVersionMismatches, sourceVersionMismatchDetails
        );
        freshestRequiredSource = verifySource(
            row, sourceVersions, "history", Duration.ofHours(24), freshestRequiredSource,
            sourceVersionMismatches, sourceVersionMismatchDetails
        );
        freshestRequiredSource = verifySource(
            row, sourceVersions, "quotes", Duration.ofHours(1), freshestRequiredSource,
            sourceVersionMismatches, sourceVersionMismatchDetails
        );
        freshestRequiredSource = verifySource(
            row, sourceVersions, "fundamentals", Duration.ofDays(7), freshestRequiredSource,
            sourceVersionMismatches, sourceVersionMismatchDetails
        );
        freshestRequiredSource = verifySource(
            row, sourceVersions, "macro", Duration.ofDays(5), freshestRequiredSource,
            sourceVersionMismatches, sourceVersionMismatchDetails
        );
        ArrayNode staleSources = objectMapper.createArrayNode();
        if (row.path("catalog_stale").asBoolean(false)) {
            staleSources.add("catalog");
        }
        if (row.path("quotes_stale").asBoolean(false)) {
            staleSources.add("quotes");
        }
        if (row.path("history_stale").asBoolean(false)) {
            staleSources.add("history");
        }
        ObjectNode mutableStats = stats.isObject()
            ? (ObjectNode) stats.deepCopy()
            : objectMapper.createObjectNode();
        if (staleSources.isEmpty()) {
            mutableStats.remove("stale_sources");
        } else {
            mutableStats.set("stale_sources", staleSources);
        }
        if (sourceVersionMismatches.isEmpty()) {
            mutableStats.remove("source_version_mismatches");
            mutableStats.remove("source_version_mismatch_details");
        } else {
            mutableStats.set("source_version_mismatches", sourceVersionMismatches);
            mutableStats.set("source_version_mismatch_details", sourceVersionMismatchDetails);
        }
        ((ObjectNode) row).put("stats_json", mutableStats.toString());
        ((ObjectNode) row).put("freshness_at", freshestRequiredSource.toString());
    }

    private void validateLegacyPublication(JsonNode row, String publicationId) {
        if (row == null || row.isNull()
            || !publicationId.equals(text(row, "publication_id"))
            || !"READY".equals(text(row, "status"))
            || !LEGACY_SOURCE.equals(text(row, "source"))
            || blank(text(row, "content_hash"))) {
            throw integrityFailure("The active migrated equity publication is not valid.");
        }
        int expected = row.path("total_symbols").asInt(-1);
        if (expected < 1
            || row.path("summaries_count").asInt(-1) != expected
            || row.path("decisions_count").asInt(-1) != expected
            || row.path("calculation_versions").asInt(-1) != 1
            || !LEGACY_CALCULATION_VERSION.equals(text(row, "calculation_version"))
            || row.path("configuration_hashes").asInt(-1) != 1
            || !LEGACY_CONFIGURATION_HASH.equals(text(row, "configuration_hash"))) {
            throw integrityFailure("The active migrated equity publication is incomplete.");
        }
        JsonNode stats = parseJson(text(row, "stats_json"));
        int statsTotal = stats.path("total_symbols").asInt(-1);
        if (statsTotal >= 0 && statsTotal != expected) {
            throw integrityFailure("The active migrated equity publication count is invalid.");
        }
        String publishedAt = text(row, "published_at");
        Instant publicationTime = parseLegacyPublicationTime(publishedAt);
        if (publicationTime.isAfter(clock.instant())) {
            throw integrityFailure("The active migrated publication timestamp is invalid.");
        }
        ((ObjectNode) row).put("freshness_at", publicationTime.toString());
    }

    private Instant parseLegacyPublicationTime(String publishedAt) {
        if (blank(publishedAt)) {
            throw integrityFailure("The active migrated publication timestamp is invalid.");
        }
        try {
            return Instant.parse(publishedAt);
        } catch (java.time.format.DateTimeParseException ignored) {
            try {
                return OffsetDateTime.parse(publishedAt.replaceFirst(" ", "T")).toInstant();
            } catch (java.time.format.DateTimeParseException exception) {
                throw integrityFailure(
                    "The active migrated publication timestamp is invalid.",
                    exception
                );
            }
        }
    }

    private ObjectNode verifyPublicationHashes(JsonNode publication, String publicationId) {
        JsonNode rows = publicationStore.loadPublicationHashes(universeKey, publicationId);
        int expectedRows = publication.path("total_symbols").asInt(-1);
        if (LEGACY_SOURCE.equals(text(publication, "source"))) {
            verifyLegacyPublicationHashes(rows, expectedRows);
        } else {
            JsonNode stats = parseJson(text(publication, "stats_json"));
            verifyPublicationHash(
                rows,
                text(publication, "content_hash"),
                expectedRows,
                stats
            );
        }
        return objectMapper.createObjectNode().put("verified", true);
    }

    private void verifyLegacyPublicationHashes(JsonNode rows, int expectedRows) {
        if (rows == null || !rows.isArray() || rows.size() != expectedRows) {
            throw integrityFailure("The migrated equity publication hash rows are incomplete.");
        }
        Set<String> instruments = new HashSet<>();
        for (JsonNode row : rows) {
            String instrumentKey = text(row, "instrument_key");
            String decisionHash = text(row, "decision_hash");
            String summaryHash = text(row, "summary_hash");
            if (blank(instrumentKey)
                || !instruments.add(instrumentKey)
                || blank(decisionHash)
                || !Objects.equals(decisionHash, summaryHash)) {
                throw integrityFailure("The migrated equity publication row hashes are invalid.");
            }
        }
    }

    private Instant verifySource(
        JsonNode publication,
        JsonNode sourceVersions,
        String source,
        Duration maxAge,
        Instant oldest,
        ArrayNode sourceVersionMismatches,
        ObjectNode sourceVersionMismatchDetails
    ) {
        String historyMode = "history".equals(source)
            ? text(sourceVersions, "history_mode")
            : null;
        if (CanonicalHistoryAttestationService.MODE.equals(historyMode)) {
            return verifyAttestedHistory(publication, sourceVersions, maxAge, oldest);
        }
        if (historyMode != null && !historyMode.isBlank()
            && !"UPSTOX_SYNC".equals(historyMode)) {
            throw integrityFailure("The active publication has an unsupported history source.");
        }
        String expectedVersion = text(sourceVersions, source);
        String storedVersion = text(publication, source + "_source_version");
        String lastSucceededAt = text(publication, source + "_last_succeeded_at");
        if ("catalog".equals(source)) {
            if (blank(expectedVersion)
                || blank(storedVersion)
                || blank(lastSucceededAt)
                || !expectedVersion.equals(lastSucceededAt)) {
                throw integrityFailure(
                    "The active equity publication has missing or changed catalog data."
                );
            }
            try {
                Instant completed = Instant.parse(lastSucceededAt);
                Duration age = Duration.between(completed, clock.instant());
                if (age.isNegative()) {
                    throw integrityFailure(
                        "The active equity publication has an invalid catalog timestamp."
                    );
                }
                if (age.compareTo(maxAge) > 0) {
                    ((ObjectNode) publication).put("catalog_stale", true);
                }
                return oldest == null || completed.isBefore(oldest) ? completed : oldest;
            } catch (RuntimeException exception) {
                if (exception instanceof EquityReadPathException failure) {
                    throw failure;
                }
                throw integrityFailure(
                    "The active equity publication has an invalid catalog timestamp.",
                    exception
                );
            }
        }
        if ("macro".equals(source) && "legacy-migrated".equals(expectedVersion)) {
            String publishedAt = text(publication, "published_at");
            try {
                Instant completed = Instant.parse(publishedAt);
                Duration age = Duration.between(completed, clock.instant());
                if (age.isNegative() || (enforceFreshness && age.compareTo(maxAge) > 0)) {
                    throw integrityFailure(
                        "The active equity publication has stale macro data."
                    );
                }
                return oldest == null || completed.isBefore(oldest) ? completed : oldest;
            } catch (RuntimeException exception) {
                if (exception instanceof EquityReadPathException failure) {
                    throw failure;
                }
                throw integrityFailure(
                    "The active equity publication has an invalid macro timestamp.",
                    exception
                );
            }
        }
        if ("quotes".equals(source)) {
            if (blank(expectedVersion) || blank(storedVersion) || blank(lastSucceededAt)) {
                throw integrityFailure(
                    "The active equity publication has missing " + source + " source metadata."
                );
            }
            try {
                Instant capturedVersion = Instant.parse(expectedVersion);
                Instant currentVersion = Instant.parse(storedVersion);
                Instant lastSuccess = Instant.parse(lastSucceededAt);
                Instant now = clock.instant();
                Instant publicationTime = Instant.parse(text(publication, "published_at"));
                if (capturedVersion.isAfter(publicationTime)
                    || currentVersion.isAfter(now)
                    || lastSuccess.isAfter(now)) {
                    throw integrityFailure(
                        "The active equity publication has an invalid " + source + " timestamp."
                    );
                }
                if (currentVersion.isBefore(capturedVersion)) {
                    throw integrityFailure(
                        "The active equity publication has a newer " + source
                            + " version than the current checkpoint."
                    );
                }
                if (!currentVersion.equals(capturedVersion)) {
                    sourceVersionMismatches.add(source);
                    ObjectNode mismatch = objectMapper.createObjectNode()
                        .put("published_version", expectedVersion)
                        .put("current_version", storedVersion)
                        .put("last_succeeded_at", lastSucceededAt);
                    String checkpointStatus = text(publication, "quotes_status");
                    if (!blank(checkpointStatus)) {
                        mismatch.put("checkpoint_status", checkpointStatus);
                    }
                    sourceVersionMismatchDetails.set(source, mismatch);
                    ((ObjectNode) publication).put("quotes_stale", true);
                }
                Duration age = Duration.between(capturedVersion, now);
                if (age.isNegative()) {
                    throw integrityFailure(
                        "The active equity publication has an invalid " + source + " timestamp."
                    );
                }
                if (age.compareTo(maxAge) > 0) {
                    ((ObjectNode) publication).put("quotes_stale", true);
                }
                return oldest == null || capturedVersion.isBefore(oldest)
                    ? capturedVersion
                    : oldest;
            } catch (RuntimeException exception) {
                if (exception instanceof EquityReadPathException failure) {
                    throw failure;
                }
                throw integrityFailure(
                    "The active equity publication has an invalid " + source + " timestamp.",
                    exception
                );
            }
        }
        if (blank(expectedVersion)
            || !expectedVersion.equals(storedVersion)
            || blank(lastSucceededAt)) {
            throw integrityFailure(
                "The active equity publication has missing or changed " + source + " data."
            );
        }
        try {
            Instant completed = Instant.parse(lastSucceededAt);
            Duration age = Duration.between(completed, clock.instant());
            if (age.isNegative() || (enforceFreshness && age.compareTo(maxAge) > 0)) {
                throw integrityFailure(
                    "The active equity publication has stale " + source + " data."
                );
            }
            return oldest == null || completed.isBefore(oldest) ? completed : oldest;
        } catch (RuntimeException exception) {
            if (exception instanceof EquityReadPathException failure) {
                throw failure;
            }
            throw integrityFailure(
                "The active equity publication has an invalid " + source + " timestamp.",
                exception
            );
        }
    }

    private Instant verifyAttestedHistory(
        JsonNode publication,
        JsonNode sourceVersions,
        Duration maxAge,
        Instant oldest
    ) {
        String expectedFingerprint = text(sourceVersions, "history");
        String storedFingerprint = text(publication, "history_attestation_source_version");
        String checkpointJson = text(publication, "history_attestation_checkpoint_json");
        if (blank(expectedFingerprint)
            || !expectedFingerprint.equals(storedFingerprint)
            || !"SUCCEEDED".equals(text(publication, "history_attestation_status"))
            || blank(checkpointJson)) {
            throw integrityFailure(
                "The active equity publication has missing or changed history attestation."
            );
        }
        JsonNode checkpoint = parseJson(checkpointJson);
        String validatedAt = text(checkpoint, "validated_at");
        String latestDate = text(checkpoint, "latest_validated_trading_date");
        int expectedCount = checkpoint.path("expected_canonical_instrument_count").asInt(-1);
        int validatedCount = checkpoint.path("validated_canonical_instrument_count").asInt(-1);
        int exemptCount = checkpoint.path("exempt_instrument_count").asInt(-1);
        String freshnessStatus = text(checkpoint, "freshness_status");
        int missingRequiredCount =
            checkpoint.path("missing_required_trading_date_count").asInt(-1);
        if (blank(freshnessStatus)) {
            freshnessStatus = "FRESH";
            missingRequiredCount = 0;
        }
        if (!expectedFingerprint.matches("[0-9a-f]{64}")
            || !"SUCCEEDED".equals(text(checkpoint, "validation_status"))
            || checkpoint.path("running").asBoolean(true)
            || !expectedFingerprint.equals(text(checkpoint, "history_fingerprint"))
            || !Objects.equals(validatedAt, text(checkpoint, "completed_at"))
            || expectedCount < 1
            || validatedCount < 0
            || exemptCount < 0
            || validatedCount + exemptCount != expectedCount
            || !Set.of("FRESH", "DEGRADED").contains(freshnessStatus)
            || missingRequiredCount < 0
            || ("FRESH".equals(freshnessStatus) && missingRequiredCount != 0)
            || ("DEGRADED".equals(freshnessStatus) && missingRequiredCount == 0)
            || !Objects.equals(
                text(sourceVersions, "catalog"),
                text(checkpoint, "catalog_completed_at"))
            || !Objects.equals(
                text(publication, "catalog_source_version"),
                text(checkpoint, "catalog_source_version"))) {
            throw integrityFailure(
                "The active equity publication has an invalid history attestation."
            );
        }
        Instant validated;
        Instant lastSucceeded;
        try {
            validated = Instant.parse(validatedAt);
            lastSucceeded = Instant.parse(
                text(publication, "history_attestation_last_succeeded_at")
            );
        } catch (RuntimeException exception) {
            throw integrityFailure(
                "The active equity publication has an invalid history attestation timestamp.",
                exception
            );
        }
        Instant now = clock.instant();
        if (validated.isAfter(now)
            || lastSucceeded.isAfter(now)
            || (enforceFreshness
                && (Duration.between(validated, now).compareTo(maxAge) > 0
                    || Duration.between(lastSucceeded, now).compareTo(maxAge) > 0))) {
            throw integrityFailure(
                "The active equity publication has stale history attestation."
            );
        }
        String requiredDate;
        try {
            if (!marketHours.status().holidayCalendarConfigured()) {
                throw new IllegalStateException("Exchange calendar is unavailable.");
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
                throw new IllegalStateException("Exchange calendar coverage is unavailable.");
            }
            requiredDate = latest.toString();
        } catch (RuntimeException exception) {
            throw integrityFailure(
                "The current completed trading date could not be established.",
                exception
            );
        }
        if ("FRESH".equals(freshnessStatus) && !requiredDate.equals(latestDate)) {
            throw integrityFailure(
                "The active equity publication has history attestation for a stale trading date."
            );
        }
        if ("DEGRADED".equals(freshnessStatus)) {
            ((ObjectNode) publication).put("history_stale", true);
            ((ObjectNode) publication).put(
                "history_missing_required_trading_date_count",
                missingRequiredCount
            );
        }
        return oldest == null || validated.isBefore(oldest) ? validated : oldest;
    }

    private void verifyPublicationHash(
        JsonNode rows,
        String expectedHash,
        int expectedRows,
        JsonNode stats
    ) {
        if (rows == null || !rows.isArray() || rows.size() != expectedRows) {
            throw integrityFailure("The active equity publication hash rows are incomplete.");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String marketRegimeHash = null;
            for (JsonNode row : rows) {
                String instrumentKey = text(row, "instrument_key");
                String decisionHash = text(row, "decision_hash");
                String summaryHash = text(row, "summary_hash");
                String rowMarketRegimeHash = text(row, "market_regime_hash");
                if (blank(instrumentKey) || blank(decisionHash) || blank(summaryHash)
                    || blank(rowMarketRegimeHash)) {
                    throw integrityFailure("The active equity publication has invalid row hashes.");
                }
                if (marketRegimeHash == null) {
                    marketRegimeHash = rowMarketRegimeHash;
                } else if (!marketRegimeHash.equals(rowMarketRegimeHash)) {
                    throw integrityFailure(
                        "The active equity publication has inconsistent market-regime hashes."
                    );
                }
                digest.update(instrumentKey.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                digest.update(decisionHash.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                digest.update(summaryHash.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) '\n');
            }
            JsonNode sourceVersions = stats.path("source_versions");
            String catalogVersion = text(sourceVersions, "catalog");
            String catalogSourceVersion = text(stats, "catalog_source_version");
            String historyVersion = text(sourceVersions, "history");
            String quoteVersion = text(sourceVersions, "quotes");
            String fundamentalsVersion = text(sourceVersions, "fundamentals");
            if (!sourceVersions.isObject()
                || blank(catalogVersion)
                || blank(catalogSourceVersion)
                || blank(historyVersion)
                || blank(quoteVersion)
                || blank(fundamentalsVersion)
                || blank(text(sourceVersions, "macro"))
                || blank(marketRegimeHash)) {
                throw integrityFailure(
                    "The active equity publication has incomplete content-hash version metadata."
                );
            }
            ArrayNode snapshotVersionInputs = objectMapper.createArrayNode()
                .add(catalogVersion)
                .add(catalogSourceVersion)
                .add(historyVersion)
                .add(quoteVersion)
                .add(fundamentalsVersion)
                .add(marketRegimeHash);
            String snapshotVersion = hashText(snapshotVersionInputs.toString());
            digest.update(snapshotVersion.getBytes(StandardCharsets.UTF_8));
            String actual = HexFormat.of().formatHex(digest.digest());
            if (!Objects.equals(expectedHash, actual)) {
                throw integrityFailure("The active equity publication content hash does not match.");
            }
        } catch (NoSuchAlgorithmException exception) {
            throw integrityFailure("The active equity publication hash could not be verified.", exception);
        }
    }

    private JevEligibilityPolicy.Input legacyJevInput(JsonNode row) {
        if (!LEGACY_CALCULATION_VERSION.equals(text(row, "calculation_version"))) {
            return null;
        }
        String rawFeatures = text(row, "source_features_json");
        if (blank(rawFeatures)) {
            return null;
        }
        JsonNode features = parseJson(rawFeatures);
        Map<String, Object> featureValues = objectMap(features);
        JsonNode scannerFields = parseOptionalJson(text(row, "source_scanner_fields_json"));
        JsonNode quote = parseOptionalJson(text(row, "source_quote_json"));
        JevEligibilityPolicy.Settings settings = JevEligibilityPolicy.Settings.defaults();
        String horizonTag = scannerText(scannerFields, "horizon_tag", row, "horizon");
        if (blank(horizonTag)) {
            horizonTag = scannerText(scannerFields, "investment_tag", row, "investment_tag");
        }
        if (blank(horizonTag)) {
            horizonTag = text(row, "source_classification_investment_tag");
        }
        if (blank(horizonTag)) {
            horizonTag = text(row, "source_decision_investment_tag");
        }
        if (blank(horizonTag)) {
            horizonTag = "REJECT";
        }

        JsonNode historyBars = scannerFields.isObject() && scannerFields.has("history_bars")
            ? scannerFields.get("history_bars")
            : null;
        Integer effectiveHistoryBars = historyBars == null
            ? (featureValues.isEmpty() ? 0 : settings.minHistoryBars())
            : integer(historyBars);
        JsonNode locked = scannerFields.isObject() && scannerFields.has("is_locked")
            ? scannerFields.get("is_locked")
            : row.path("is_locked");
        return new JevEligibilityPolicy.Input(
            scannerNumber(scannerFields, "ltp", row, "last_price_decimal", quote, "last_price"),
            scannerNumber(
                scannerFields, "spread_pct", row, "spread_pct_decimal",
                quote, "bid_ask_spread_pct"
            ),
            scannerNumber(scannerFields, "volume", row, "volume_decimal", quote, "volume"),
            scannerNumber(scannerFields, "adx_14", row, "adx_14", features, "adx_14"),
            scannerNumber(
                scannerFields, "choppiness_14", row, "choppiness_14",
                features, "choppiness_14"
            ),
            scannerNumber(scannerFields, "piotroski_f", row, "piotroski_f", features, "piotroski_f"),
            scannerNumber(scannerFields, "altman_z", row, "altman_z", features, "altman_z"),
            scannerNumber(
                scannerFields, "promoter_pledge_pct", row, "promoter_pledge_pct_decimal",
                features, "promoter_pledge_pct"
            ),
            effectiveHistoryBars,
            horizonTag,
            booleanFlag(locked),
            numericValue(features.path("rvol_20")),
            featureValues,
            stringList(parseOptionalJson(text(row, "source_failed_short_json"))),
            stringList(parseOptionalJson(text(row, "source_failed_long_json")))
        );
    }

    private Double scannerNumber(
        JsonNode scannerFields,
        String field,
        JsonNode row,
        String rowField,
        JsonNode fallback,
        String fallbackField
    ) {
        if (scannerFields.isObject() && scannerFields.has(field)) {
            return numericValue(scannerFields.get(field));
        }
        JsonNode value = row.path(rowField);
        return value.isMissingNode()
            ? numericValue(fallback.path(fallbackField))
            : numericValue(value);
    }

    private String scannerText(
        JsonNode scannerFields,
        String field,
        JsonNode row,
        String rowField
    ) {
        return scannerFields.isObject() && scannerFields.has(field)
            ? text(scannerFields, field)
            : text(row, rowField);
    }

    private Double numericValue(JsonNode value) {
        if (value == null || value.isMissingNode() || value.isNull()) {
            return null;
        }
        return parseDouble(value.asText());
    }

    private List<String> stringList(JsonNode values) {
        if (values == null || !values.isArray()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (JsonNode value : values) {
            if (value.isTextual() && !value.asText().isBlank()) {
                result.add(value.asText());
            }
        }
        return List.copyOf(result);
    }

    private PublishedEquityScannerRow summaryRow(JsonNode row) {
        String quoteStatus = text(row, "quote_status");
        boolean quoteNotActionable = "STALE".equals(quoteStatus)
            || "DATA_UNAVAILABLE".equals(quoteStatus);
        JevEligibilityPolicy.Input input = quoteNotActionable ? null : legacyJevInput(row);
        JevEligibilityPolicy.Evaluation evaluation = input == null
            ? null
            : JevEligibilityPolicy.evaluate(
                input,
                JevEligibilityPolicy.shouldSkipSpreadGate(List.of(input))
            );
        return summaryRow(row, evaluation);
    }

    private PublishedEquityScannerRow summaryRow(
        JsonNode row,
        JevEligibilityPolicy.Evaluation evaluation
    ) {
        String quoteStatus = text(row, "quote_status");
        boolean quoteNotActionable = "STALE".equals(quoteStatus)
            || "DATA_UNAVAILABLE".equals(quoteStatus);
        JsonNode features = parseJson(text(row, "indicators_json"));
        String ticker = text(row, "ticker");
        String instrumentKey = text(row, "instrument_key");
        String exchange = text(row, "exchange");
        String recommendation = firstText(
            text(row, "verdict"),
            firstText(text(row, "source_signal_tier"), "NOT RATED")
        ).replace('_', ' ');
        String gateReason = firstText(text(row, "gate_reason"), "Research unavailable");
        JsonNode score = row.path("score");
        if (score.isMissingNode() || score.isNull()) {
            score = row.path("source_signal_score");
        }
        JsonNode passed = row.path("stage2_passed");
        if (passed.isMissingNode() || passed.isNull()) {
            passed = row.path("source_stage2_passed");
        }
        BigDecimal changePct = quoteNotActionable
            ? null
            : parseDecimal(text(row, "change_pct_decimal"));
        BigDecimal dailyReturn = quoteNotActionable
            ? null
            : parseDecimal(text(row, "return_1d_pct_decimal"));
        BigDecimal dailyChange = changePct != null && changePct.signum() != 0
            ? changePct
            : firstNonNull(dailyReturn, changePct);
        String horizon = text(row, "horizon");
        if (LEGACY_CALCULATION_VERSION.equals(text(row, "calculation_version"))) {
            horizon = normalizeLegacyHorizon(horizon);
        }

        Map<String, Object> instrument = new LinkedHashMap<>();
        instrument.put("name", text(row, "display_name"));
        instrument.put("ticker", ticker);
        instrument.put("exchange", exchange);
        instrument.put("sector", text(row, "sector"));

        Map<String, Object> quote = new LinkedHashMap<>();
        if ("STALE".equals(quoteStatus)) {
            quote.put("status", quoteStatus);
            putDecimal(quote, "last_trade_price", text(row, "source_last_trade_price"));
            putIfPresent(quote, "last_trade_at", text(row, "source_last_trade_at"));
        } else if ("DATA_UNAVAILABLE".equals(quoteStatus)) {
            quote.put("status", quoteStatus);
            if (text(row, "source_reference_price") != null) {
                quote.put("price_type", "REFERENCE_PRICE");
                putDecimal(quote, "reference_price", text(row, "source_reference_price"));
                putIfPresent(quote, "reference_date", text(row, "source_reference_date"));
            }
        } else {
            putDecimal(quote, "last_price", text(row, "last_price_decimal"));
            putDecimal(quote, "change_pct", text(row, "change_pct_decimal"));
            putDecimal(quote, "volume", text(row, "volume_decimal"));
            putIfPresent(quote, "status", quoteStatus);
        }

        Map<String, Object> fundamentals = new LinkedHashMap<>();
        putNumber(fundamentals, "piotroski_f", row.path("piotroski_f"));
        putNumber(fundamentals, "altman_z", row.path("altman_z"));
        putDecimal(
            fundamentals,
            "promoter_pledge_pct",
            text(row, "promoter_pledge_pct_decimal")
        );

        putJsonNumber(features, "return_1d_pct", firstNonNull(dailyReturn, changePct));
        putJsonNumber(features, "return_1m_pct", parseDecimal(text(row, "return_1m_pct_decimal")));
        putJsonNumber(features, "return_3m_pct", parseDecimal(text(row, "return_3m_pct_decimal")));
        putJsonNumber(features, "rsi_14", parseDecimal(text(row, "source_rsi_14")));
        putJsonNumber(features, "rvol_20", parseDecimal(text(row, "source_rvol_20")));

        Integer signalScore = integer(score);
        Integer positiveChecks = integer(row.path("positive_checks"));
        boolean stage2Passed = booleanFlag(passed);
        String fundGrade = firstText(text(row, "fund_grade_label"), "Unavailable");
        if (evaluation != null) {
            recommendation = evaluation.signal();
            gateReason = evaluation.gateReason();
            signalScore = evaluation.technicalScore();
            positiveChecks = evaluation.positiveChecks();
            stage2Passed = evaluation.passed();
            fundGrade = JevEligibilityPolicy.fundamentalGradeLabel(
                number(row.path("piotroski_f")),
                number(row.path("altman_z"))
            );
        }
        if (quoteNotActionable) {
            recommendation = "NOT RATED";
            gateReason = "Quote is " + quoteStatus.toLowerCase(Locale.ROOT)
                + "; trading verdict is not rated.";
            signalScore = 0;
            stage2Passed = false;
            horizon = "NOT_RATED";
        }

        Map<String, Object> decision = new LinkedHashMap<>();
        decision.put("passed", stage2Passed);
        decision.put("signal_tier", recommendation.replace(' ', '_'));
        if (signalScore != null) {
            decision.put("score", signalScore);
        }
        decision.put("gate_why_reason", gateReason);
        decision.put("features", objectMap(features));
        if (evaluation != null) {
            decision.put("reject_reasons", evaluation.rejectReasons());
        }

        return new PublishedEquityScannerRow(
            ticker,
            instrumentKey,
            exchange,
            text(row, "sector"),
            booleanFlag(row.path("is_fno")),
            quoteNotActionable ? null : parseDouble(text(row, "last_price_decimal")),
            dailyChange == null ? null : dailyChange.doubleValue(),
            parseDouble(text(row, "return_1m_pct_decimal")),
            parseDouble(text(row, "return_3m_pct_decimal")),
            number(features.path("rvol_20")),
            number(features.path("rsi_14")),
            positiveChecks,
            signalScore,
            recommendation,
            firstText(horizon, "REJECT"),
            fundGrade,
            parseDouble(text(row, "piotroski_f")),
            gateReason,
            stage2Passed,
            booleanFlag(row.path("is_locked")),
            integer(row.path("history_bars")),
            text(row, "calculated_at"),
            instrument,
            quote,
            objectMap(features),
            fundamentals,
            decision,
            Map.of(),
            Map.of(),
            null
        );
    }

    private EquityScannerDetailsResponse detailsPayload(JsonNode source) {
        JsonNode rowPayload = parseJson(text(source, "row_payload_json"));
        JsonNode summary = source.deepCopy();
        ((ObjectNode) summary).put(
            "indicators_json",
            text(source, "indicators_json")
        );
        ((ObjectNode) summary).put(
            "display_name",
            text(source, "display_name")
        );
        ((ObjectNode) summary).put(
            "gate_reason",
            text(rowPayload, "gate_why_reason")
        );
        ((ObjectNode) summary).put(
            "history_bars",
            rowPayload.path("history_bars").asInt(0)
        );
        ((ObjectNode) summary).put(
            "fund_grade_label",
            text(rowPayload, "fund_grade_label")
        );
        PublishedEquityScannerRow row = summaryRow(summary);

        Map<String, Object> instrument = new LinkedHashMap<>(row.instrument());
        putIfPresent(instrument, "isin", text(source, "isin"));
        putIfPresent(instrument, "segment", text(source, "segment"));
        putIfPresent(instrument, "instrument_type", text(source, "instrument_type"));
        instrument.put("provider_ids", objectMap(parseJson(text(source, "provider_ids_json"))));
        instrument.put(
            "source",
            objectMap(parseJson(text(source, "source_payload_json")))
        );
        JsonNode snapshotInstrument = rowPayload.path("instrument");
        snapshotInstrument.fields().forEachRemaining(entry ->
            instrument.put(entry.getKey(), objectValue(entry.getValue()))
        );

        Map<String, Object> quote = objectMap(rowPayload.path("quote"));
        JsonNode sourceFeatures = rowPayload.path("features");
        Map<String, Object> features = objectMap(
            sourceFeatures.isObject() && !sourceFeatures.isEmpty()
                ? sourceFeatures
                : parseJson(text(source, "indicators_json"))
        );
        Map<String, Object> fundamentals = objectMap(rowPayload.path("fundamentals"));
        Map<String, Object> decision = objectMap(rowPayload.path("decision"));
        Map<String, Object> enrichment = objectMap(rowPayload.path("enrichment"));
        Map<String, Object> macro = objectMap(rowPayload.path("market_regime"));
        PublishedEquityScannerRow detailed = new PublishedEquityScannerRow(
            row.ticker(),
            row.instrumentKey(),
            row.exchange(),
            row.sector(),
            row.isFno(),
            row.price(),
            row.dailyChangePct(),
            row.oneMonthChangePct(),
            row.threeMonthChangePct(),
            row.relativeVolume(),
            row.rsi14(),
            row.positiveChecks(),
            row.signalScore(),
            row.recommendation(),
            row.horizon(),
            row.fundGrade(),
            row.piotroskiF(),
            row.gateReason(),
            row.stage2Passed(),
            row.isLocked(),
            row.historyBars(),
            row.updatedAt(),
            Collections.unmodifiableMap(instrument),
            quote,
            features,
            fundamentals,
            decision,
            enrichment,
            macro,
            null
        );
        ObjectNode sourceRecords = objectMapper.createObjectNode();
        sourceRecords.set("candles", parseOptionalJson(text(source, "candles_json")));
        sourceRecords.set(
            "fundamentals",
            parseOptionalJson(text(source, "fundamentals_source_json"))
        );
        sourceRecords.set(
            "enrichment",
            parseOptionalJson(text(source, "enrichment_source_json"))
        );
        sourceRecords.set(
            "quote",
            parseOptionalJson(text(source, "quote_source_json"))
        );
        return new EquityScannerDetailsResponse(
            text(source, "publication_id"),
            null,
            "MISS",
            detailed,
            sourceRecords
        );
    }

    private JsonNode parseFilters(String value) {
        if (value == null || value.isBlank()) {
            return objectMapper.createObjectNode();
        }
        try {
            JsonNode filters = objectMapper.readTree(value);
            if (filters == null || !filters.isObject()) {
                throw new EquityReadPathException(
                    HttpStatus.BAD_REQUEST,
                    "EQUITY_SUMMARY_FILTERS_INVALID",
                    "Summary filters must be a JSON object."
                );
            }
            return filters;
        } catch (JsonProcessingException exception) {
            throw new EquityReadPathException(
                HttpStatus.BAD_REQUEST,
                "EQUITY_SUMMARY_FILTERS_INVALID",
                "Summary filters are not valid JSON.",
                exception
            );
        }
    }

    private String normalizeUniverse(String value) {
        String normalized = value == null ? "all" : value.trim().toLowerCase();
        if (!List.of("all", "nse", "bse").contains(normalized)) {
            throw new EquityReadPathException(
                HttpStatus.BAD_REQUEST,
                "EQUITY_SUMMARY_UNIVERSE_INVALID",
                "Universe must be all, nse, or bse."
            );
        }
        return normalized;
    }

    private void verifyStillActive(String publicationId) {
        JsonNode active = publicationStore.loadActivePublication(universeKey);
        if (active == null || !publicationId.equals(text(active, "publication_id"))) {
            throw integrityFailure("The active equity publication changed during the read.");
        }
    }

    private void requireInvestiqReadSource() {
        if (!readSource.isInvestiq()) {
            throw new EquityReadPathException(
                HttpStatus.CONFLICT,
                "EQUITY_READ_SOURCE_LEGACY",
                "The InvestIQ equity read path is disabled while the configured source is legacy."
            );
        }
    }

    private MarketDataCache.Key cacheKey(Kind kind, String instrumentKey, String version) {
        return new MarketDataCache.Key(
            kind,
            universeKey,
            SOURCE,
            instrumentKey,
            version,
            "PUBLIC"
        );
    }

    private String hashText(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw integrityFailure("An equity query key could not be generated.", exception);
        }
    }

    private JsonNode parseJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return objectMapper.createObjectNode();
        }
        try {
            JsonNode value = objectMapper.readTree(raw);
            return value == null ? objectMapper.createObjectNode() : value;
        } catch (JsonProcessingException exception) {
            throw integrityFailure("An InvestIQ-owned equity JSON record is invalid.", exception);
        }
    }

    private Map<String, Object> objectMap(JsonNode node) {
        if (node == null || !node.isObject()) {
            return Map.of();
        }
        return objectMapper.convertValue(node, OBJECT_MAP);
    }

    private Object objectValue(JsonNode node) {
        return objectMapper.convertValue(node, Object.class);
    }

    private void putDecimal(Map<String, Object> target, String key, String raw) {
        BigDecimal value = parseDecimal(raw);
        if (value != null) {
            target.put(key, value);
        }
    }

    private void putNumber(Map<String, Object> target, String key, JsonNode node) {
        Double value = number(node);
        if (value != null) {
            target.put(key, value);
        }
    }

    private void putJsonNumber(Map<String, Object> target, String key, BigDecimal value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    private void putJsonNumber(JsonNode target, String key, BigDecimal value) {
        if (value != null && target instanceof ObjectNode object) {
            object.put(key, value);
        }
    }

    private void putIfPresent(Map<String, Object> target, String key, String value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    private BigDecimal parseDecimal(String value) {
        if (blank(value)) {
            return null;
        }
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException exception) {
            throw integrityFailure("An equity summary decimal is invalid.", exception);
        }
    }

    private Double parseDouble(String value) {
        BigDecimal parsed = parseDecimal(value);
        if (parsed == null) {
            return null;
        }
        double result = parsed.doubleValue();
        if (!Double.isFinite(result)) {
            throw integrityFailure("An equity summary number is invalid.");
        }
        return result;
    }

    private Double number(JsonNode node) {
        if (node == null || node.isNull() || !node.isNumber()) {
            return null;
        }
        double value = node.asDouble();
        return Double.isFinite(value) ? value : null;
    }

    private Integer integer(JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull() ? null : node.asInt();
    }

    private boolean booleanFlag(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return false;
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        if (node.isNumber()) {
            return node.asInt() == 1;
        }
        String value = node.asText();
        return "true".equalsIgnoreCase(value) || "1".equals(value);
    }

    private BigDecimal firstNonNull(BigDecimal primary, BigDecimal fallback) {
        return primary == null ? fallback : primary;
    }

    private String normalizeLegacyHorizon(String raw) {
        if (raw == null || raw.isBlank()) {
            return "—";
        }
        return switch (raw.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "SHORT + LONG" -> "3–12M • 3Y+";
            case "SHORT-TERM", "SHORT_TERM" -> "3–12M";
            case "LONG-TERM", "LONG_TERM" -> "3Y+";
            case "REJECT" -> "REJECT";
            default -> "REJECT";
        };
    }

    private String firstText(String value, String fallback) {
        return blank(value) ? fallback : value;
    }

    private String text(JsonNode node, String field) {
        if (node == null || node.isNull() || node.path(field).isMissingNode()
            || node.path(field).isNull()) {
            return null;
        }
        return node.path(field).asText(null);
    }

    private boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private EquityReadPathException integrityFailure(String message) {
        return new EquityReadPathException(
            HttpStatus.SERVICE_UNAVAILABLE,
            "EQUITY_PUBLICATION_INTEGRITY_FAILURE",
            message
        );
    }

    private EquityReadPathException integrityFailure(String message, Throwable cause) {
        return new EquityReadPathException(
            HttpStatus.SERVICE_UNAVAILABLE,
            "EQUITY_PUBLICATION_INTEGRITY_FAILURE",
            message,
            cause
        );
    }

    private record ValidatedPublication(
        String publicationId,
        String source,
        String publishedAt,
        int totalSymbols,
        JsonNode stats,
        Instant freshnessAt
    ) { }

    private record EvaluatedSummary(
        PublishedEquityScannerRow row
    ) { }
}
