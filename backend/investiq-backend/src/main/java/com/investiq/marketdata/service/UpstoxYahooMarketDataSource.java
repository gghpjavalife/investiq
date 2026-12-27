package com.investiq.marketdata.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.TreeMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.zip.GZIPInputStream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class UpstoxYahooMarketDataSource implements MarketDataPipelineSource {
    private static final int QUOTE_BATCH_SIZE = 50;
    private static final String UPSTOX_MASTER_URL =
        "https://assets.upstox.com/market-quote/instruments/exchange/complete.json.gz";
    private static final String BSE_MASTER_URL =
        "https://api.bseindia.com/BseIndiaAPI/api/ListofScripData/w";
    private static final String YAHOO_CHART_URL =
        "https://query1.finance.yahoo.com/v8/finance/chart";
    private static final Duration FNO_ELIGIBILITY_TTL = Duration.ofHours(12);
    private static final String FNO_MASTER_VERSION = "UPSTOX_NSE_FO_MASTER_V1";
    private static final String FNO_MASTER_UNAVAILABLE_VERSION =
        "BSE_CATALOG_WITHOUT_UPSTOX_FNO_MASTER";
    private static final String FNO_MASTER_INCOMPLETE_VERSION =
        "UPSTOX_FNO_MASTER_WITH_INCOMPLETE_BSE_CATALOG";
    private static final Set<String> FNO_INSTRUMENT_TYPES =
        Set.of("OPTSTK", "FUTSTK", "CE", "PE", "FUT");
    private static final List<String> MACRO_SYMBOLS =
        List.of("^INDIAVIX", "^NSEI", "INR=X", "BZ=F", "GC=F");
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final long OPTION_REQUEST_INTERVAL_NANOS = Duration.ofMillis(500).toNanos();
    private static final Object OPTION_REQUEST_PACING_LOCK = new Object();
    private static long lastOptionRequestStartedNanos = Long.MIN_VALUE;
    private static final Duration V3_DAILY_REQUEST_INTERVAL = Duration.ofMillis(1_200);
    private static final Object V3_DAILY_REQUEST_PACING_LOCK = new Object();
    private static long nextV3DailyRequestNanos;
    private static boolean v3DailyRequestPacingInitialized;

    private enum FnoEligibility {
        ELIGIBLE,
        INELIGIBLE,
        UNKNOWN
    }

    private enum HistoryApiVersion {
        V2,
        V3
    }

    private record FnoEligibilityIndex(
        Set<String> instrumentKeys,
        Set<String> isins,
        Set<String> symbols
    ) {
        private static FnoEligibilityIndex from(JsonNode master, LocalDate today) {
            Set<String> instrumentKeys = new HashSet<>();
            Set<String> isins = new HashSet<>();
            Set<String> symbols = new HashSet<>();
            for (JsonNode row : master) {
                if (!"NSE_FO".equals(upperText(row, "segment"))) {
                    continue;
                }
                String underlyingType = upperText(row, "underlying_type");
                if (underlyingType != null && !"EQUITY".equals(underlyingType)) {
                    continue;
                }
                String instrumentType = upperText(row, "instrument_type");
                if (instrumentType == null
                    || !FNO_INSTRUMENT_TYPES.contains(instrumentType)) {
                    continue;
                }
                LocalDate expiry = fnoExpiryDate(row.path("expiry"));
                if (expiry != null && expiry.isBefore(today)) {
                    continue;
                }
                String isin = firstNonBlank(
                    upperText(row, "underlying_isin"),
                    upperText(row, "isin")
                );
                if (isin != null) {
                    isins.add(isin);
                }
                String underlyingKey = firstNonBlank(
                    upperText(row, "underlying_key"),
                    upperText(row, "underlying_instrument_key")
                );
                String canonicalKey = canonicalInstrumentKey(underlyingKey);
                if (canonicalKey != null) {
                    instrumentKeys.add(canonicalKey);
                }
                String underlying = firstNonBlank(
                    upperText(row, "underlying_symbol"),
                    upperText(row, "underlying_trading_symbol"),
                    upperText(row, "underlying")
                );
                String symbol = normalizeUnderlyingSymbol(underlying);
                if (symbol != null) {
                    symbols.add(symbol);
                }
            }
            return new FnoEligibilityIndex(
                Set.copyOf(instrumentKeys),
                Set.copyOf(isins),
                Set.copyOf(symbols)
            );
        }

        private FnoEligibility classify(JsonNode instrument) {
            JsonNode supplied = instrument.path("is_fno");
            if (supplied.isBoolean() && supplied.asBoolean()) {
                return FnoEligibility.ELIGIBLE;
            }
            String isin = upperText(instrument, "isin");
            String symbol = normalizeUnderlyingSymbol(firstNonBlank(
                upperText(instrument, "trading_symbol"),
                upperText(instrument, "symbol")
            ));
            String instrumentKey = canonicalInstrumentKey(
                upperText(instrument, "instrument_key")
            );
            return instrumentKey != null && instrumentKeys.contains(instrumentKey)
                || isin != null && isins.contains(isin)
                || symbol != null && symbols.contains(symbol)
                ? FnoEligibility.ELIGIBLE
                : FnoEligibility.INELIGIBLE;
        }
    }

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String upstoxBaseUrl;
    private final String yahooBaseUrl;
    private final String accessToken;
    private final YahooFinanceGateway yahoo;
    private final String instrumentMasterUrl;
    private final String bseMasterUrl;

    @Autowired
    public UpstoxYahooMarketDataSource(
        ObjectMapper objectMapper,
        @Value("${investiq.market-data.upstox-base-url:https://api.upstox.com}")
        String upstoxBaseUrl,
        @Value("${investiq.market-data.yahoo-chart-base-url:" + YAHOO_CHART_URL + "}")
        String yahooBaseUrl,
        @Value("${investiq.research.turso.analytics-token:}") String accessToken,
        YahooFinanceGateway yahoo
    ) {
        this(
            objectMapper,
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
            upstoxBaseUrl,
            yahooBaseUrl,
            accessToken,
            yahoo,
            UPSTOX_MASTER_URL,
            BSE_MASTER_URL
        );
    }

    UpstoxYahooMarketDataSource(
        ObjectMapper objectMapper,
        HttpClient httpClient,
        String upstoxBaseUrl,
        String yahooBaseUrl,
        String accessToken
    ) {
        this(
            objectMapper,
            httpClient,
            upstoxBaseUrl,
            yahooBaseUrl,
            accessToken,
            new YahooFinanceGateway() {
                @Override
                public JsonNode quoteSummary(String symbol, List<String> modules) {
                    throw new IllegalStateException("Yahoo fixture gateway is not configured.");
                }

                @Override
                public JsonNode news(String symbol, int count) {
                    throw new IllegalStateException("Yahoo fixture gateway is not configured.");
                }
            },
            UPSTOX_MASTER_URL,
            BSE_MASTER_URL
        );
    }

    UpstoxYahooMarketDataSource(
        ObjectMapper objectMapper,
        HttpClient httpClient,
        String upstoxBaseUrl,
        String yahooBaseUrl,
        String accessToken,
        YahooFinanceGateway yahoo
    ) {
        this(
            objectMapper,
            httpClient,
            upstoxBaseUrl,
            yahooBaseUrl,
            accessToken,
            yahoo,
            UPSTOX_MASTER_URL,
            BSE_MASTER_URL
        );
    }

    UpstoxYahooMarketDataSource(
        ObjectMapper objectMapper,
        HttpClient httpClient,
        String upstoxBaseUrl,
        String yahooBaseUrl,
        String accessToken,
        YahooFinanceGateway yahoo,
        String instrumentMasterUrl,
        String bseMasterUrl
    ) {
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.upstoxBaseUrl = trimSlash(upstoxBaseUrl);
        this.yahooBaseUrl = trimSlash(yahooBaseUrl);
        this.accessToken = accessToken == null ? "" : accessToken.trim();
        this.yahoo = yahoo;
        this.instrumentMasterUrl = instrumentMasterUrl;
        this.bseMasterUrl = bseMasterUrl;
    }

    @Override
    public String sourceName(MarketDataPipelineDataset dataset) {
        return switch (dataset) {
            case INSTRUMENT_CATALOG -> "UPSTOX+BSE";
            case EQUITY_QUOTES, EQUITY_HISTORY -> "UPSTOX";
            case MACRO_CONTEXT -> "YAHOO_FINANCE";
            case EQUITY_FUNDAMENTALS -> "YAHOO_QUERY";
            case RESEARCH_ENRICHMENT -> "UPSTOX_YAHOO_QUERY";
        };
    }

    @Override
    public Set<String> recordSources(MarketDataPipelineDataset dataset) {
        return dataset == MarketDataPipelineDataset.RESEARCH_ENRICHMENT
            ? Set.of("UPSTOX_OPTIONS", "YAHOO_QUERY")
            : MarketDataPipelineSource.super.recordSources(dataset);
    }

    @Override
    public boolean supports(MarketDataPipelineDataset dataset) {
        return switch (dataset) {
            case INSTRUMENT_CATALOG, MACRO_CONTEXT, EQUITY_FUNDAMENTALS -> true;
            case EQUITY_QUOTES, EQUITY_HISTORY -> !accessToken.isBlank();
            case RESEARCH_ENRICHMENT -> !accessToken.isBlank();
        };
    }

    @Override
    public boolean supports(
        MarketDataPipelineDataset dataset,
        String recordSource
    ) {
        if (dataset == MarketDataPipelineDataset.RESEARCH_ENRICHMENT) {
            return switch (recordSource) {
                case "YAHOO_QUERY" -> true;
                case "UPSTOX_OPTIONS" -> !accessToken.isBlank();
                default -> false;
            };
        }
        return supports(dataset);
    }

    @Override
    public List<MarketDataPipelineRecord> fetch(
        MarketDataPipelineDataset dataset,
        List<MarketDataInstrument> instruments,
        LocalDate fromDate,
        LocalDate toDate
    ) {
        return switch (dataset) {
            case INSTRUMENT_CATALOG -> fetchInstrumentCatalog();
            case EQUITY_QUOTES -> fetchQuotes(requireToken(), instruments);
            case EQUITY_HISTORY -> fetchHistory(requireToken(), instruments, fromDate, toDate);
            case MACRO_CONTEXT -> fetchMacroContext();
            case EQUITY_FUNDAMENTALS -> fetchFundamentals(instruments);
            case RESEARCH_ENRICHMENT -> fetchResearchEnrichment(instruments);
        };
    }

    @Override
    public void validateDailyHistoryV3Range(LocalDate fromDate, LocalDate toDate) {
        if (fromDate == null || toDate == null || fromDate.isAfter(toDate)) {
            throw new IllegalArgumentException("A valid history date range is required.");
        }
        if (fromDate.isBefore(LocalDate.of(2000, 1, 1))) {
            throw new IllegalArgumentException(
                "Upstox V3 daily history is available only from 2000-01-01."
            );
        }
        if (fromDate.isBefore(toDate.minusYears(10))) {
            throw new IllegalArgumentException(
                "Upstox V3 daily history requests are limited to ten years."
            );
        }
    }

    @Override
    public String resolveDailyHistoryV3InstrumentKey(MarketDataInstrument instrument) {
        return upstoxHistoryInstrumentKey(instrument);
    }

    @Override
    public List<MarketDataPipelineRecord> fetchDailyHistoryV3(
        List<MarketDataInstrument> instruments,
        LocalDate fromDate,
        LocalDate toDate
    ) {
        return fetchHistory(
            requireToken(),
            instruments,
            fromDate,
            toDate,
            HistoryApiVersion.V3
        );
    }

    @Override
    public List<MarketDataPipelineRecord> fetchDailyHistoryV3Once(
        List<MarketDataInstrument> instruments,
        LocalDate fromDate,
        LocalDate toDate
    ) {
        return fetchHistory(
            requireToken(),
            instruments,
            fromDate,
            toDate,
            HistoryApiVersion.V3,
            false
        );
    }

    @Override
    public List<MarketDataPipelineRecord> fetchSource(
        MarketDataPipelineDataset dataset,
        String recordSource,
        List<MarketDataInstrument> instruments,
        LocalDate fromDate,
        LocalDate toDate
    ) {
        if (dataset != MarketDataPipelineDataset.RESEARCH_ENRICHMENT) {
            return MarketDataPipelineSource.super.fetchSource(
                dataset, recordSource, instruments, fromDate, toDate
            );
        }
        return switch (recordSource) {
            case "UPSTOX_OPTIONS" -> fetchOptionRecords(requireToken(), instruments);
            case "YAHOO_QUERY" -> fetchYahooResearchRecords(instruments);
            default -> throw new IllegalArgumentException("Unknown enrichment source.");
        };
    }

    private List<MarketDataPipelineRecord> fetchFundamentals(
        List<MarketDataInstrument> instruments
    ) {
        if (instruments == null || instruments.isEmpty()) {
            return List.of();
        }
        List<MarketDataPipelineRecord> records = new ArrayList<>(instruments.size());
        List<String> unavailableKeys = new ArrayList<>();
        int requests = 0;
        for (MarketDataInstrument instrument : instruments) {
            try {
                String yahooSymbol = yahooSymbol(instrument);
                JsonNode response = yahoo.quoteSummary(yahooSymbol, List.of(
                    "financialData",
                    "defaultKeyStatistics",
                    "summaryProfile",
                    "calendarEvents"
                ));
                JsonNode error = response.path("quoteSummary").path("error");
                JsonNode result = response.path("quoteSummary").path("result").path(0);
                if (error.isObject() || !result.isObject()) {
                    throw new IllegalStateException(
                        "Yahoo Finance returned no fundamentals for " + yahooSymbol + "."
                    );
                }
                ObjectNode payload = objectMapper.createObjectNode();
                payload.put("provider", "YAHOO_QUERY");
                payload.put("yahoo_symbol", yahooSymbol);
                payload.put("status", "OK");
                payload.setAll((ObjectNode) result.deepCopy());
                records.add(new MarketDataPipelineRecord(
                    yahooSymbol,
                    instrument.instrumentKey(),
                    instrument.ticker(),
                    instrument.exchange(),
                    instrument.mic(),
                    payload,
                    Instant.now(),
                    Instant.now().plus(Duration.ofDays(7)),
                    "quoteSummary-v10:financialData,defaultKeyStatistics,summaryProfile,calendarEvents",
                    "YAHOO_QUERY"
                ));
            } catch (RuntimeException failure) {
                if (failure instanceof IllegalArgumentException
                    && failure.getMessage() != null
                    && failure.getMessage().contains("Yahoo fundamentals require")
                    || failure.getMessage() != null
                        && failure.getMessage().contains("HTTP 404")) {
                    unavailableKeys.add(instrument.instrumentKey());
                    continue;
                }
                throw new MarketDataPartialFetchException(
                    instrument.instrumentKey(),
                    records,
                    failure
                );
            }
            requests++;
            if (requests % 15 == 0 && requests < instruments.size()) {
                pause(Duration.ofMillis(ThreadLocalRandom.current().nextLong(2_500, 4_501)));
            }
        }
        if (!unavailableKeys.isEmpty()) {
            throw new YahooMappingUnavailableException(
                unavailableKeys,
                "MISSING_AUTHORITATIVE_TICKER",
                records
            );
        }
        return List.copyOf(records);
    }

    private String yahooSymbol(MarketDataInstrument instrument) {
        if (instrument == null
            || instrument.ticker() == null
            || instrument.ticker().isBlank()) {
            throw new IllegalArgumentException("Yahoo fundamentals require a nonblank instrument ticker.");
        }
        String ticker = authoritativeTicker(instrument);
        if (ticker.matches("[A-Z]{2}[A-Z0-9]{9}[0-9]")) {
            throw new IllegalArgumentException(
                "Yahoo fundamentals require an authoritative ticker, not an ISIN."
            );
        }
        if (ticker.endsWith(".NS") || ticker.endsWith(".BO")) {
            return ticker;
        }
        return ticker + ("XBOM".equalsIgnoreCase(instrument.mic()) ? ".BO" : ".NS");
    }

    private String authoritativeTicker(MarketDataInstrument instrument) {
        String ticker = instrument.ticker();
        if (ticker != null && !ticker.isBlank()) {
            String candidate = ticker.trim().toUpperCase(java.util.Locale.ROOT);
            if (!isIsin(candidate)) {
                return candidate;
            }
        }
        try {
            JsonNode payload = objectMapper.readTree(
                instrument.sourcePayloadJson() == null ? "{}" : instrument.sourcePayloadJson()
            );
            for (String field : List.of("trading_symbol", "tradingSymbol", "symbol", "ticker")) {
                JsonNode value = payload.path(field);
                if (value.isTextual() && !value.asText().isBlank()) {
                    String candidate = value.asText().trim().toUpperCase(java.util.Locale.ROOT);
                    if (!isIsin(candidate)) {
                        return candidate;
                    }
                }
            }
        } catch (Exception ignored) {
            // Metadata with invalid JSON cannot provide an authoritative ticker.
        }
        return ticker == null ? "" : ticker.trim().toUpperCase(java.util.Locale.ROOT);
    }

    private boolean isIsin(String value) {
        return value != null && value.matches("[A-Z]{2}[A-Z0-9]{9}[0-9]");
    }

    private List<MarketDataPipelineRecord> fetchResearchEnrichment(
        List<MarketDataInstrument> instruments
    ) {
        List<MarketDataPipelineRecord> records = new ArrayList<>();
        records.addAll(fetchOptionRecords(requireToken(), instruments));
        records.addAll(fetchYahooResearchRecords(instruments));
        return List.copyOf(records);
    }

    private List<MarketDataPipelineRecord> fetchOptionRecords(
        String token,
        List<MarketDataInstrument> instruments
    ) {
        if (instruments == null || instruments.isEmpty()) {
            return List.of();
        }
        List<MarketDataPipelineRecord> records = new ArrayList<>(instruments.size());
        for (MarketDataInstrument instrument : instruments) {
            Instant fetchedAt = Instant.now();
            FnoEligibility eligibility = fnoEligibility(instrument, fetchedAt);
            if (eligibility == FnoEligibility.INELIGIBLE) {
                ObjectNode options = objectMapper.createObjectNode();
                options.put("is_fno_eligible", false);
                options.put("status", "NOT_FNO");
                records.add(new MarketDataPipelineRecord(
                    instrument.instrumentKey(),
                    instrument.instrumentKey(),
                    instrument.ticker(),
                    instrument.exchange(),
                    instrument.mic(),
                    options,
                    fetchedAt,
                    fetchedAt.plus(FNO_ELIGIBILITY_TTL),
                    FNO_MASTER_VERSION,
                    "UPSTOX_OPTIONS"
                ));
                continue;
            }
            try {
                ObjectNode options = fetchOptionContext(token, instrument, eligibility);
                requireAvailableEnrichment(options, "Upstox options", instrument);
                records.add(new MarketDataPipelineRecord(
                    instrument.instrumentKey(),
                    instrument.instrumentKey(),
                    instrument.ticker(),
                    instrument.exchange(),
                    instrument.mic(),
                    options,
                    fetchedAt,
                    enrichmentExpiry(options, fetchedAt),
                    "upstox-option-chain-v2",
                    "UPSTOX_OPTIONS"
                ));
            } catch (RuntimeException failure) {
                throw new MarketDataPartialFetchException(
                    instrument.instrumentKey(),
                    records,
                    failure
                );
            }
        }
        return List.copyOf(records);
    }

    private List<MarketDataPipelineRecord> fetchYahooResearchRecords(
        List<MarketDataInstrument> instruments
    ) {
        if (instruments == null || instruments.isEmpty()) {
            return List.of();
        }
        List<MarketDataPipelineRecord> records = new ArrayList<>(instruments.size());
        for (MarketDataInstrument instrument : instruments) {
            try {
                Instant fetchedAt = Instant.now();
                ObjectNode research = fetchYahooResearch(instrument);
                requireAvailableEnrichment(research, "Yahoo research", instrument);
                records.add(new MarketDataPipelineRecord(
                    instrument.instrumentKey(),
                    instrument.instrumentKey(),
                    instrument.ticker(),
                    instrument.exchange(),
                    instrument.mic(),
                    research,
                    fetchedAt,
                    fetchedAt.plus(Duration.ofDays(7)),
                    "yahooquery:financialData,summaryProfile,recommendationTrend,news",
                    "YAHOO_QUERY"
                ));
            } catch (RuntimeException failure) {
                throw new MarketDataPartialFetchException(
                    instrument.instrumentKey(),
                    records,
                    failure
                );
            }
        }
        return List.copyOf(records);
    }

    private ObjectNode fetchYahooResearch(MarketDataInstrument instrument) {
        String symbol = yahooSymbol(instrument);
        JsonNode response = yahoo.quoteSummary(symbol, List.of(
            "financialData",
            "summaryProfile",
            "recommendationTrend"
        ));
        JsonNode modules = response.path("quoteSummary").path("result").path(0);
        if (response.path("quoteSummary").path("error").isObject()
            || !modules.isObject()) {
            throw new IllegalStateException(
                "Yahoo Finance returned no research data for " + symbol + "."
            );
        }
        JsonNode financial = modules.path("financialData");
        JsonNode profile = modules.path("summaryProfile");
        ObjectNode result = objectMapper.createObjectNode();
        result.put("status", "OK");
        result.put("yahoo_ticker", symbol);
        copyText(profile, result, "sector", "sector");
        copyText(profile, result, "industry", "industry");
        String businessSummary = text(profile, "longBusinessSummary");
        if (businessSummary != null) {
            result.put("business_summary",
                businessSummary.substring(0, Math.min(600, businessSummary.length())));
        } else {
            result.putNull("business_summary");
        }
        copyNumber(financial, result, "targetMeanPrice", "target_mean_price");
        copyNumber(financial, result, "targetHighPrice", "target_high_price");
        copyNumber(financial, result, "targetLowPrice", "target_low_price");
        copyText(financial, result, "recommendationKey", "recommendation_key");
        result.put("analyst_count", integer(financial.path("numberOfAnalystOpinions")));
        if (modules.has("recommendationTrend")) {
            result.set("recommendation_trend", modules.path("recommendationTrend").deepCopy());
        } else {
            result.putNull("recommendation_trend");
        }

        JsonNode newsResponse = yahoo.news(symbol, 5);
        JsonNode newsItems = newsResponse.path("Content").path("result");
        if (!newsItems.isArray()) {
            newsItems = newsResponse.path("finance").path("result");
        }
        ArrayNode headlines = objectMapper.createArrayNode();
        if (newsItems.isArray()) {
            for (JsonNode item : newsItems) {
                String title = text(item, "title");
                if (title == null || title.isBlank() || headlines.size() >= 5) {
                    continue;
                }
                ObjectNode headline = objectMapper.createObjectNode();
                headline.put("title", title.substring(0, Math.min(500, title.length())));
                copyText(item, headline, "publisher", "publisher");
                JsonNode published = item.path("providerPublishTime");
                if (!published.isMissingNode() && !published.isNull()) {
                    headline.set("published_at", published.deepCopy());
                } else {
                    headline.putNull("published_at");
                }
                headlines.add(headline);
            }
        }
        result.set("recent_headlines", headlines);
        return result;
    }

    private ObjectNode fetchOptionContext(
        String token,
        MarketDataInstrument instrument,
        FnoEligibility eligibility
    ) {
        ObjectNode unavailable = objectMapper.createObjectNode();
        putEligibilityFlag(unavailable, eligibility);
        try {
            JsonNode contractsResponse = getUpstoxJson(
                upstoxBaseUrl + "/v2/option/contract?instrument_key="
                    + encode(instrument.instrumentKey()),
                token
            );
            JsonNode contracts = contractsResponse.path("data");
            if (!contracts.isArray()) {
                throw new IllegalStateException("Upstox returned malformed option contracts.");
            }
            LocalDate today = LocalDate.now(IST);
            List<LocalDate> expiries = new ArrayList<>();
            for (JsonNode contract : contracts) {
                LocalDate expiry = parseExpiry(text(contract, "expiry"));
                if (expiry != null && !expiry.isBefore(today) && !expiries.contains(expiry)) {
                    expiries.add(expiry);
                }
            }
            expiries.sort(LocalDate::compareTo);
            if (expiries.isEmpty()) {
                unavailable.put("status", "UNAVAILABLE");
                unavailable.put("error",
                    "Upstox returned no active option contracts for the instrument.");
                return unavailable;
            }
            LocalDate nearestExpiry = expiries.get(0);
            JsonNode chainResponse = getUpstoxJson(
                upstoxBaseUrl + "/v2/option/chain?instrument_key="
                    + encode(instrument.instrumentKey())
                    + "&expiry_date=" + nearestExpiry,
                token
            );
            JsonNode chain = chainResponse.path("data");
            if (!chain.isArray()) {
                throw new IllegalStateException("Upstox returned a malformed option chain.");
            }
            unavailable.put("expiry", nearestExpiry.toString());
            ArrayNode availableExpiries = objectMapper.createArrayNode();
            expiries.stream().limit(3).forEach(value -> availableExpiries.add(value.toString()));
            unavailable.set("available_expiries", availableExpiries);
            appendOptionMetrics(unavailable, chain);
            return unavailable;
        } catch (IllegalStateException failure) {
            String message = failure.getMessage() == null ? "" : failure.getMessage();
            unavailable.put("status", "UNAVAILABLE");
            unavailable.put("error", message);
            if (message.contains("HTTP 429")) {
                unavailable.put("retry_after_seconds", 30);
            }
            return unavailable;
        }
    }

    private void putEligibilityFlag(ObjectNode payload, FnoEligibility eligibility) {
        switch (eligibility) {
            case ELIGIBLE -> payload.put("is_fno_eligible", true);
            case INELIGIBLE -> payload.put("is_fno_eligible", false);
            case UNKNOWN -> payload.putNull("is_fno_eligible");
        }
    }

    private FnoEligibility fnoEligibility(
        MarketDataInstrument instrument,
        Instant now
    ) {
        if (!"SUCCEEDED".equals(instrument.instrumentCatalogStatus())
            || !FNO_MASTER_VERSION.equals(instrument.instrumentCatalogSourceVersion())
            || instrument.instrumentCatalogLastSucceededAt() == null) {
            return FnoEligibility.UNKNOWN;
        }
        Instant updatedAt = instrument.instrumentCatalogLastSucceededAt();
        if (updatedAt.isAfter(now)
            || Duration.between(updatedAt, now).compareTo(FNO_ELIGIBILITY_TTL) >= 0) {
            return FnoEligibility.UNKNOWN;
        }
        String sourcePayloadJson = instrument.sourcePayloadJson();
        if (sourcePayloadJson == null || sourcePayloadJson.isBlank()) {
            return FnoEligibility.UNKNOWN;
        }
        try {
            JsonNode sourcePayload = objectMapper.readTree(sourcePayloadJson);
            if (!FNO_MASTER_VERSION.equals(text(sourcePayload, "is_fno_source"))) {
                return FnoEligibility.UNKNOWN;
            }
            JsonNode value = sourcePayload.path("is_fno");
            if (!value.isBoolean()) {
                return FnoEligibility.UNKNOWN;
            }
            return value.asBoolean() ? FnoEligibility.ELIGIBLE : FnoEligibility.INELIGIBLE;
        } catch (IOException invalidPayload) {
            return FnoEligibility.UNKNOWN;
        }
    }

    private void requireAvailableEnrichment(
        JsonNode payload,
        String provider,
        MarketDataInstrument instrument
    ) {
        String status = text(payload, "status");
        if ("UNAVAILABLE".equals(status) || "RATE_LIMITED".equals(status)) {
            String details = text(payload, "error");
            throw new IllegalStateException(
                provider + " enrichment was " + status + " for "
                    + instrument.instrumentKey() + "."
                    + (details == null || details.isBlank() ? "" : " " + details)
            );
        }
    }

    private JsonNode getUpstoxJson(String url, String token) {
        for (int attempt = 0; attempt <= 2; attempt++) {
            paceOptionRequest();
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(12))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/json")
                .GET()
                .build();
            try {
                HttpResponse<String> response = httpClient.send(
                    request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
                );
                int status = response.statusCode();
                if (status == 429 || status >= 500) {
                    Duration delay = optionRetryDelay(response, attempt);
                    if (attempt == 2 || delay.compareTo(Duration.ofSeconds(10)) > 0) {
                        throw new RetryableMarketDataException(
                            "Upstox options request remains retryable after HTTP "
                                + status + ".",
                            null,
                            delay
                        );
                    }
                    pause(delay);
                    continue;
                }
                if (status < 200 || status >= 300) {
                    throw new IllegalStateException(
                        "Upstox options request failed (HTTP " + status + ")."
                    );
                }
                try {
                    return objectMapper.readTree(response.body());
                } catch (IOException exception) {
                    throw new IllegalStateException("Upstox returned malformed option JSON.", exception);
                }
            } catch (IOException exception) {
                if (attempt == 2) {
                    throw new RetryableMarketDataException(
                        "Upstox options request failed after bounded retries.",
                        exception,
                        Duration.ofSeconds(1L << attempt)
                    );
                }
                pause(Duration.ofMillis(1_000L << attempt));
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Upstox options request was interrupted.", exception);
            }
        }
        throw new IllegalStateException("Upstox options retry loop ended unexpectedly.");
    }

    private Duration optionRetryDelay(HttpResponse<?> response, int attempt) {
        if (response.statusCode() == 429) {
            Duration retryAfter = HttpRetryAfter.parse(
                response.headers().firstValue("Retry-After").orElse(null),
                Instant.now()
            );
            if (retryAfter != null) {
                return retryAfter;
            }
        }
        return Duration.ofSeconds(1L << attempt);
    }

    private void paceOptionRequest() {
        synchronized (OPTION_REQUEST_PACING_LOCK) {
            long now = System.nanoTime();
            if (lastOptionRequestStartedNanos != Long.MIN_VALUE) {
                long remaining = OPTION_REQUEST_INTERVAL_NANOS
                    - (now - lastOptionRequestStartedNanos);
                if (remaining > 0) {
                    try {
                        Thread.sleep(remaining / 1_000_000, (int) (remaining % 1_000_000));
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(
                            "Upstox option-request pacing was interrupted.",
                            exception
                        );
                    }
                }
            }
            lastOptionRequestStartedNanos = System.nanoTime();
        }
    }

    private void appendOptionMetrics(ObjectNode output, JsonNode rows) {
        TreeMap<java.math.BigDecimal, long[]> strikes = new TreeMap<>();
        long callOi = 0;
        long putOi = 0;
        long callVolume = 0;
        long putVolume = 0;
        List<JsonNode> validRows = new ArrayList<>();
        for (JsonNode row : rows) {
            java.math.BigDecimal strike = number(row.path("strike_price"));
            if (strike == null || strike.signum() <= 0) {
                continue;
            }
            JsonNode callMarket = row.path("call_options").path("market_data");
            JsonNode putMarket = row.path("put_options").path("market_data");
            long rowCallOi = integer(callMarket.path("oi"));
            long rowPutOi = integer(putMarket.path("oi"));
            long rowCallVolume = integer(callMarket.path("volume"));
            long rowPutVolume = integer(putMarket.path("volume"));
            callOi += rowCallOi;
            putOi += rowPutOi;
            callVolume += rowCallVolume;
            putVolume += rowPutVolume;
            long[] totals = strikes.computeIfAbsent(strike, ignored -> new long[2]);
            totals[0] += rowCallOi;
            totals[1] += rowPutOi;
            validRows.add(row);
        }
        output.put("status", strikes.isEmpty() ? "EMPTY_CHAIN" : "OK");
        output.put("total_call_oi", callOi);
        output.put("total_put_oi", putOi);
        output.put("total_call_volume", callVolume);
        output.put("total_put_volume", putVolume);
        putRatio(output, "pcr_oi", putOi, callOi);
        putRatio(output, "pcr_volume", putVolume, callVolume);
        if (strikes.isEmpty()) {
            return;
        }
        java.math.BigDecimal maxPain = null;
        java.math.BigDecimal minPayout = null;
        for (Map.Entry<java.math.BigDecimal, long[]> candidate : strikes.entrySet()) {
            java.math.BigDecimal payout = java.math.BigDecimal.ZERO;
            for (Map.Entry<java.math.BigDecimal, long[]> strike : strikes.entrySet()) {
                payout = payout.add(candidate.getKey().subtract(strike.getKey()).max(java.math.BigDecimal.ZERO)
                    .multiply(java.math.BigDecimal.valueOf(strike.getValue()[0])));
                payout = payout.add(strike.getKey().subtract(candidate.getKey()).max(java.math.BigDecimal.ZERO)
                    .multiply(java.math.BigDecimal.valueOf(strike.getValue()[1])));
            }
            if (minPayout == null || payout.compareTo(minPayout) < 0) {
                minPayout = payout;
                maxPain = candidate.getKey();
            }
        }
        output.set("max_pain_strike", objectMapper.valueToTree(maxPain));
        java.math.BigDecimal spot = null;
        for (JsonNode row : validRows) {
            spot = number(row.path("underlying_spot_price"));
            if (spot != null && spot.signum() > 0) {
                break;
            }
        }
        if (spot != null) {
            final java.math.BigDecimal finalSpot = spot;
            JsonNode atm = validRows.stream()
                .min(java.util.Comparator.comparing(row ->
                    number(row.path("strike_price")).subtract(finalSpot).abs()))
                .orElse(null);
            if (atm != null) {
                JsonNode call = atm.path("call_options").path("option_greeks");
                JsonNode put = atm.path("put_options").path("option_greeks");
                ObjectNode greeks = objectMapper.createObjectNode();
                putNumber(greeks, "atm_strike", number(atm.path("strike_price")));
                putNumber(greeks, "call_iv", number(call.path("iv")));
                putNumber(greeks, "put_iv", number(put.path("iv")));
                java.math.BigDecimal callIv = number(call.path("iv"));
                java.math.BigDecimal putIv = number(put.path("iv"));
                putNumber(greeks, "atm_iv", callIv != null && putIv != null
                    ? callIv.add(putIv).divide(java.math.BigDecimal.valueOf(2), 4,
                        java.math.RoundingMode.HALF_UP)
                    : callIv == null ? putIv : callIv);
                putNumber(greeks, "call_delta", number(call.path("delta")));
                putNumber(greeks, "put_delta", number(put.path("delta")));
                putNumber(greeks, "gamma", firstNumber(call.path("gamma"), put.path("gamma")));
                putNumber(greeks, "theta", firstNumber(call.path("theta"), put.path("theta")));
                putNumber(greeks, "vega", firstNumber(call.path("vega"), put.path("vega")));
                output.set("atm_greeks", greeks);
            }
        }
    }

    private void putRatio(ObjectNode output, String name, long numerator, long denominator) {
        if (denominator == 0) {
            output.putNull(name);
        } else {
            output.put(name, java.math.BigDecimal.valueOf(numerator)
                .divide(java.math.BigDecimal.valueOf(denominator), 3,
                    java.math.RoundingMode.HALF_UP));
        }
    }

    private void putNumber(ObjectNode output, String name, java.math.BigDecimal value) {
        if (value == null) {
            output.putNull(name);
        } else {
            output.set(name, objectMapper.valueToTree(value));
        }
    }

    private java.math.BigDecimal firstNumber(JsonNode first, JsonNode second) {
        java.math.BigDecimal value = number(first);
        return value == null ? number(second) : value;
    }

    private java.math.BigDecimal number(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull() || node.isBoolean()) {
            return null;
        }
        JsonNode raw = node.isObject() ? node.get("raw") : node;
        if (raw == null || raw.isNull()) {
            raw = node.isObject() ? node.get("value") : null;
        }
        if (raw == null || raw.isNull()) {
            return null;
        }
        try {
            return new java.math.BigDecimal(raw.asText());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private long integer(JsonNode value) {
        java.math.BigDecimal number = number(value);
        return number == null ? 0 : Math.max(0, number.longValue());
    }

    private void copyText(JsonNode source, ObjectNode target, String sourceName, String targetName) {
        String value = text(source, sourceName);
        if (value == null) {
            target.putNull(targetName);
        } else {
            target.put(targetName, value);
        }
    }

    private void copyNumber(JsonNode source, ObjectNode target, String sourceName, String targetName) {
        putNumber(target, targetName, number(source.path(sourceName)));
    }

    private LocalDate parseExpiry(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.substring(0, Math.min(10, value.length())));
        } catch (java.time.DateTimeException exception) {
            return null;
        }
    }

    private Instant enrichmentExpiry(JsonNode payload, Instant fetchedAt) {
        JsonNode derivatives = payload.path("status");
        if (derivatives.asText().equals("RATE_LIMITED")) {
            long retryAfter = Math.max(30, payload.path("retry_after_seconds").asLong(0));
            return fetchedAt.plusSeconds(retryAfter);
        }
        return fetchedAt.plus(Duration.ofDays(7));
    }

    private List<MarketDataPipelineRecord> fetchInstrumentCatalog() {
        JsonNode response;
        try {
            response = getJson(instrumentMasterUrl, Map.of(
                "Accept", "application/gzip, application/json"
            ), true);
        } catch (IllegalStateException failure) {
            return bseOnlyCatalog();
        }
        if (!response.isArray()) {
            throw new IllegalStateException("Upstox instrument master is not a JSON array.");
        }
        FnoEligibilityIndex fnoIndex = FnoEligibilityIndex.from(
            response,
            LocalDate.now(IST)
        );
        Instant observedAt = Instant.now();
        Map<String, MarketDataPipelineRecord> recordsByKey = new LinkedHashMap<>();
        Set<String> bseIsins = new HashSet<>();
        for (JsonNode item : response) {
            String segment = upper(text(item, "segment"));
            if (!(segment.equals("NSE_EQ") || segment.equals("BSE_EQ"))
                || !"EQ".equals(upper(text(item, "instrument_type")))) {
                continue;
            }
            String key = canonicalInstrumentKey(text(item, "instrument_key"));
            String symbol = text(item, "trading_symbol");
            if (key == null || symbol == null || symbol.isBlank()) {
                continue;
            }
            String isin = upper(text(item, "isin"));
            if (segment.equals("BSE_EQ") && isin != null) {
                bseIsins.add(isin);
            }
            recordsByKey.put(
                key,
                instrumentRecord(
                    item,
                    key,
                    symbol,
                    segment,
                    "UPSTOX",
                    fnoIndex.classify(item),
                    observedAt,
                    FNO_MASTER_VERSION
                )
            );
        }
        List<MarketDataPipelineRecord> records = new ArrayList<>(recordsByKey.values());
        String catalogVersion = FNO_MASTER_VERSION;
        try {
            addBseOnlyListings(records, bseIsins, fnoIndex, observedAt);
        } catch (IllegalStateException failure) {
            if (records.isEmpty()) {
                throw failure;
            }
            catalogVersion = FNO_MASTER_INCOMPLETE_VERSION;
        }
        if (records.isEmpty()) {
            throw new IllegalStateException(
                "Upstox instrument master contains no NSE/BSE equity instruments."
            );
        }
        String publishedCatalogVersion = catalogVersion;
        return records.stream()
            .map(record -> withSourceVersion(record, publishedCatalogVersion))
            .toList();
    }

    private List<MarketDataPipelineRecord> bseOnlyCatalog() {
        List<MarketDataPipelineRecord> records = new ArrayList<>();
        addBseOnlyListings(records, Set.of(), null, Instant.now());
        if (records.isEmpty()) {
            throw new IllegalStateException("BSE listing feed contains no active equities.");
        }
        return records.stream()
            .map(record -> withSourceVersion(record, FNO_MASTER_UNAVAILABLE_VERSION))
            .toList();
    }

    private void addBseOnlyListings(
        List<MarketDataPipelineRecord> records,
        Set<String> knownBseIsins,
        FnoEligibilityIndex fnoIndex,
        Instant observedAt
    ) {
        JsonNode response = getJson(
            bseMasterUrl + "?segment=Equity&status=Active",
            Map.of(
                "Accept", "application/json,*/*",
                "User-Agent", "Mozilla/5.0 InvestIQ/1.0",
                "Referer", "https://www.bseindia.com/"
            ),
            false
        );
        if (!response.isArray()) {
            throw new IllegalStateException("BSE listing feed is not a JSON array.");
        }
        Set<String> seenKeys = new HashSet<>();
        records.forEach(record -> seenKeys.add(record.key()));
        for (JsonNode item : response) {
            if (!"ACTIVE".equals(upper(text(item, "Status")))
                || !"EQUITY".equals(upper(text(item, "Segment")))) {
                continue;
            }
            String isin = upper(text(item, "ISIN_NUMBER"));
            String code = text(item, "SCRIP_CD");
            String symbol = upper(text(item, "scrip_id"));
            if (isin == null || code == null || !code.matches("\\d+")
                || symbol == null || symbol.isBlank() || knownBseIsins.contains(isin)) {
                continue;
            }
            String key = "BSE_EQ|" + isin;
            if (!seenKeys.add(key)) {
                continue;
            }
            ObjectNode normalized = objectMapper.createObjectNode();
            normalized.put("instrument_key", key);
            normalized.put("symbol", symbol + ".BO");
            normalized.put("trading_symbol", symbol);
            normalized.put("name", first(text(item, "Scrip_Name"), symbol));
            normalized.put("isin", isin);
            normalized.put("segment", "BSE_EQ");
            normalized.put("instrument_type", "EQ");
            normalized.put("exchange_token", code);
            normalized.set("bse_source", item.deepCopy());
            FnoEligibility eligibility = fnoIndex == null
                ? FnoEligibility.UNKNOWN
                : fnoIndex.classify(normalized);
            records.add(instrumentRecord(
                normalized,
                key,
                symbol,
                "BSE_EQ",
                "BSE_LISTING",
                eligibility,
                observedAt,
                fnoIndex == null
                    ? FNO_MASTER_UNAVAILABLE_VERSION
                    : FNO_MASTER_VERSION
            ));
        }
    }

    private MarketDataPipelineRecord instrumentRecord(
        JsonNode payload,
        String key,
        String ticker,
        String segment,
        String identitySource,
        FnoEligibility fnoEligibility,
        Instant observedAt,
        String sourceVersion
    ) {
        ObjectNode storedPayload = payload.isObject()
            ? (ObjectNode) payload.deepCopy()
            : objectMapper.createObjectNode();
        storedPayload.put("investiq_identity_source", identitySource);
        if (fnoEligibility == FnoEligibility.UNKNOWN) {
            storedPayload.remove("is_fno");
            storedPayload.put("is_fno_source", "UNKNOWN");
        } else {
            storedPayload.put(
                "is_fno",
                fnoEligibility == FnoEligibility.ELIGIBLE
            );
            storedPayload.put("is_fno_source", FNO_MASTER_VERSION);
        }
        return new MarketDataPipelineRecord(
            key,
            key,
            ticker.toUpperCase(java.util.Locale.ROOT),
            segment.equals("BSE_EQ") ? "BSE" : "NSE",
            segment.equals("BSE_EQ") ? "XBOM" : "XNSE",
            storedPayload,
            observedAt,
            null,
            sourceVersion
        );
    }

    private MarketDataPipelineRecord withSourceVersion(
        MarketDataPipelineRecord record,
        String sourceVersion
    ) {
        return new MarketDataPipelineRecord(
            record.key(),
            record.instrumentKey(),
            record.ticker(),
            record.exchange(),
            record.mic(),
            record.payload(),
            record.observedAt(),
            record.expiresAt(),
            sourceVersion,
            record.sourceOverride()
        );
    }

    private List<MarketDataPipelineRecord> fetchQuotes(
        String token,
        List<MarketDataInstrument> instruments
    ) {
        if (instruments == null || instruments.isEmpty()) {
            return List.of();
        }
        List<MarketDataPipelineRecord> records = new ArrayList<>();
        List<String> unavailableMappings = new ArrayList<>();
        for (int start = 0; start < instruments.size(); start += QUOTE_BATCH_SIZE) {
            List<MarketDataInstrument> batch = instruments.subList(
                start,
                Math.min(start + QUOTE_BATCH_SIZE, instruments.size())
            );
            Map<String, MarketDataInstrument> providerToInvestiq = new LinkedHashMap<>();
            for (MarketDataInstrument instrument : batch) {
                try {
                    providerToInvestiq.put(
                        upstoxHistoryInstrumentKey(instrument),
                        instrument
                    );
                } catch (ProviderMappingUnavailableException ignored) {
                    unavailableMappings.add(instrument.instrumentKey());
                }
            }
            if (providerToInvestiq.isEmpty()) {
                continue;
            }
            String keys = String.join(",", providerToInvestiq.keySet());
            JsonNode response;
            try {
                response = getJson(
                    upstoxBaseUrl + "/v2/market-quote/quotes?instrument_key="
                        + encode(keys),
                    Map.of("Authorization", "Bearer " + token, "Accept", "application/json"),
                    false
                );
            } catch (IllegalStateException failure) {
                throw new IllegalStateException(
                    failure.getMessage()
                        + "; quote_batch_size=" + providerToInvestiq.size()
                        + "; provider_keys="
                        + providerToInvestiq.keySet().stream()
                            .map(this::sanitizeDiagnosticValue)
                            .collect(java.util.stream.Collectors.joining(","))
                );
            }
            JsonNode data = response.path("data");
            if (!data.isObject()) {
                throw new IllegalStateException("Upstox returned a malformed quote response.");
            }
            java.util.Iterator<String> quoteNames = data.fieldNames();
            while (quoteNames.hasNext()) {
                String quoteName = quoteNames.next();
                JsonNode quote = data.path(quoteName);
                String providerKey = canonicalInstrumentKey(first(
                    text(quote, "instrument_token"),
                    text(quote, "instrument_key")
                ));
                if (providerKey == null) {
                    providerKey = canonicalInstrumentKey(quoteName);
                }
                if (providerKey == null) {
                    continue;
                }
                MarketDataInstrument instrument = providerToInvestiq.get(providerKey);
                if (instrument == null) {
                    continue;
                }
                records.add(new MarketDataPipelineRecord(
                    instrument.instrumentKey(),
                    instrument.instrumentKey(),
                    instrument.ticker(),
                    instrument.exchange(),
                    instrument.mic(),
                    quote.deepCopy(),
                    parseTimestamp(first(text(quote, "timestamp"), text(quote, "last_trade_time"))),
                    null,
                    null
                ));
            }
        }
        if (!unavailableMappings.isEmpty()) {
            throw new ProviderMappingUnavailableException(
                unavailableMappings,
                records
            );
        }
        return List.copyOf(records);
    }

    private MarketDataInstrument findInstrument(
        List<MarketDataInstrument> instruments,
        String key
    ) {
        return instruments.stream()
            .filter(instrument -> instrument.instrumentKey().equals(key))
            .findFirst()
            .orElse(null);
    }

    private List<MarketDataPipelineRecord> fetchHistory(
        String token,
        List<MarketDataInstrument> instruments,
        LocalDate fromDate,
        LocalDate toDate
    ) {
        return fetchHistory(
            token,
            instruments,
            fromDate,
            toDate,
            HistoryApiVersion.V2
        );
    }

    private List<MarketDataPipelineRecord> fetchHistory(
        String token,
        List<MarketDataInstrument> instruments,
        LocalDate fromDate,
        LocalDate toDate,
        HistoryApiVersion apiVersion
    ) {
        return fetchHistory(token, instruments, fromDate, toDate, apiVersion, true);
    }

    private List<MarketDataPipelineRecord> fetchHistory(
        String token,
        List<MarketDataInstrument> instruments,
        LocalDate fromDate,
        LocalDate toDate,
        HistoryApiVersion apiVersion,
        boolean retryTransientFailures
    ) {
        if (instruments == null || instruments.isEmpty()) {
            return List.of();
        }
        if (apiVersion == HistoryApiVersion.V3) {
            validateDailyHistoryV3Range(fromDate, toDate);
        } else if (fromDate == null || toDate == null || fromDate.isAfter(toDate)) {
            throw new IllegalArgumentException("A valid history date range is required.");
        }
        List<MarketDataPipelineRecord> records = new ArrayList<>();
        for (MarketDataInstrument instrument : instruments) {
            String providerInstrumentKey = upstoxHistoryInstrumentKey(instrument);
            String url = upstoxBaseUrl
                + (apiVersion == HistoryApiVersion.V3
                    ? "/v3/historical-candle/" + encode(providerInstrumentKey) + "/days/1/"
                    : "/v2/historical-candle/" + encode(providerInstrumentKey) + "/day/")
                + toDate + "/" + fromDate;
            JsonNode response;
            try {
                response = getJson(
                    url,
                    Map.of("Authorization", "Bearer " + token, "Accept", "application/json"),
                    false,
                    apiVersion == HistoryApiVersion.V3,
                    retryTransientFailures
                );
            } catch (IllegalStateException failure) {
                throw new IllegalStateException(
                    failure.getMessage()
                        + "; instrument_key=" + sanitizeDiagnosticValue(providerInstrumentKey)
                        + "; from=" + fromDate + "; to=" + toDate
                );
            }
            JsonNode data = response.path("data");
            JsonNode candleNode = data.path("candles");
            if (data.isObject()
                && candleNode.isArray()
                && candleNode.isEmpty()
                && ("success".equalsIgnoreCase(response.path("status").asText()))) {
                throw new NoHistoryAvailableException(
                    instrument.instrumentKey(),
                    records
                );
            }
            JsonNode candles = normalizeCandles(response.path("data").path("candles"));
            if (candles.isEmpty()) {
                throw new IllegalStateException(
                    "Upstox returned no valid candles for " + instrument.instrumentKey() + "."
                );
            }
            records.add(new MarketDataPipelineRecord(
                instrument.instrumentKey(),
                instrument.instrumentKey(),
                instrument.ticker(),
                instrument.exchange(),
                instrument.mic(),
                candles,
                Instant.now(),
                null,
                null
            ));
        }
        return List.copyOf(records);
    }

    private String upstoxHistoryInstrumentKey(MarketDataInstrument instrument) {
        if (instrument == null) {
            throw new IllegalArgumentException("A history instrument is required.");
        }
        try {
            JsonNode providerIds = objectMapper.readTree(
                instrument.providerIdsJson() == null ? "{}" : instrument.providerIdsJson()
            );
            JsonNode providerKey = providerIds.path("upstox_instrument_key");
            if (providerKey.isTextual() && canonicalInstrumentKey(providerKey.asText()) != null) {
                return canonicalInstrumentKey(providerKey.asText());
            }
        } catch (Exception ignored) {
        }
        String canonical = canonicalInstrumentKey(instrument.instrumentKey());
        if (canonical != null
            && instrument.instrumentKey() != null
            && !instrument.instrumentKey().contains("LEGACY_GGHP")) {
            return canonical;
        }
        throw new ProviderMappingUnavailableException(instrument.instrumentKey());
    }

    private String sanitizeDiagnosticValue(String value) {
        if (value == null) {
            return "unknown";
        }
        String sanitized = value.replaceAll("[^A-Za-z0-9_|.-]", "");
        return sanitized.length() > 64 ? sanitized.substring(0, 64) : sanitized;
    }

    private ArrayNode normalizeCandles(JsonNode candles) {
        if (!candles.isArray()) {
            throw new IllegalStateException("Upstox history response has no candle array.");
        }
        TreeMap<LocalDate, JsonNode> byDate = new TreeMap<>();
        for (JsonNode row : candles) {
            if (!row.isArray() || row.size() < 6) {
                continue;
            }
            LocalDate date = tradingDate(row.get(0).asText());
            if (date == null || !validOhlcv(row)) {
                continue;
            }
            ObjectNode candle = objectMapper.createObjectNode();
            candle.put("trade_date", date.toString());
            candle.set("open", row.get(1).deepCopy());
            candle.set("high", row.get(2).deepCopy());
            candle.set("low", row.get(3).deepCopy());
            candle.set("close", row.get(4).deepCopy());
            candle.set("volume", row.get(5).deepCopy());
            candle.set("source_row", row.deepCopy());
            byDate.put(date, candle);
        }
        ArrayNode result = objectMapper.createArrayNode();
        byDate.values().forEach(result::add);
        return result;
    }

    private boolean validOhlcv(JsonNode row) {
        try {
            java.math.BigDecimal open = decimal(row.get(1));
            java.math.BigDecimal high = decimal(row.get(2));
            java.math.BigDecimal low = decimal(row.get(3));
            java.math.BigDecimal close = decimal(row.get(4));
            java.math.BigDecimal volume = decimal(row.get(5));
            return open.signum() > 0
                && high.signum() > 0
                && low.signum() > 0
                && close.signum() > 0
                && low.compareTo(open.min(close)) <= 0
                && high.compareTo(open.max(close)) >= 0
                && volume.signum() >= 0
                && volume.stripTrailingZeros().scale() <= 0;
        } catch (NumberFormatException | ArithmeticException exception) {
            return false;
        }
    }

    private java.math.BigDecimal decimal(JsonNode value) {
        if (value == null || value.isNull() || value.isBoolean()) {
            throw new NumberFormatException("OHLCV value is not numeric.");
        }
        return new java.math.BigDecimal(value.asText());
    }

    private List<MarketDataPipelineRecord> fetchMacroContext() {
        List<MarketDataPipelineRecord> records = new ArrayList<>();
        for (String symbol : MACRO_SYMBOLS) {
            JsonNode response = getJson(
                yahooBaseUrl + "/" + encode(symbol) + "?range=1y&interval=1d",
                Map.of("User-Agent", "Mozilla/5.0 InvestIQ/1.0", "Accept", "application/json"),
                false
            );
            JsonNode result = response.path("chart").path("result").path(0);
            JsonNode timestamps = result.path("timestamp");
            JsonNode closes = result.path("indicators").path("quote").path(0).path("close");
            if (!timestamps.isArray() || !closes.isArray() || timestamps.size() != closes.size()) {
                throw new IllegalStateException(
                    "Yahoo Finance returned malformed macro history for " + symbol + "."
                );
            }
            List<JsonNode> validCloses = new ArrayList<>();
            List<String> validTimestamps = new ArrayList<>();
            for (int index = 0; index < closes.size(); index++) {
                JsonNode close = closes.get(index);
                if (close == null || close.isNull()) {
                    continue;
                }
                validCloses.add(close);
                validTimestamps.add(timestamps.get(index).asText());
            }
            if (validCloses.isEmpty()) {
                throw new IllegalStateException(
                    "Yahoo Finance returned no macro closes for " + symbol + "."
                );
            }
            ObjectNode payload = objectMapper.createObjectNode();
            payload.set("close", validCloses.get(validCloses.size() - 1).deepCopy());
            payload.put(
                "observed_at",
                Instant.ofEpochSecond(
                    Long.parseLong(validTimestamps.get(validTimestamps.size() - 1))
                ).toString()
            );
            if (symbol.equals("^NSEI")) {
                if (validCloses.size() >= 200) {
                    java.math.BigDecimal total = java.math.BigDecimal.ZERO;
                    for (JsonNode close : validCloses.subList(validCloses.size() - 200, validCloses.size())) {
                        total = total.add(new java.math.BigDecimal(close.asText()));
                    }
                    payload.put(
                        "dma_200",
                        total.divide(java.math.BigDecimal.valueOf(200), 8,
                            java.math.RoundingMode.HALF_EVEN)
                    );
                } else {
                    payload.putNull("dma_200");
                }
            }
            records.add(new MarketDataPipelineRecord(
                symbol, null, symbol, "GLOBAL", "XNAS", payload,
                parseTimestamp(payload.path("observed_at").asText()), null, null
            ));
        }
        return List.copyOf(records);
    }

    private JsonNode getJson(String url, Map<String, String> headers, boolean gzipAllowed) {
        return getJson(url, headers, gzipAllowed, false);
    }

    private JsonNode getJson(
        String url,
        Map<String, String> headers,
        boolean gzipAllowed,
        boolean paceV3DailyRequest
    ) {
        return getJson(url, headers, gzipAllowed, paceV3DailyRequest, true);
    }

    private JsonNode getJson(
        String url,
        Map<String, String> headers,
        boolean gzipAllowed,
        boolean paceV3DailyRequest,
        boolean retryTransientFailures
    ) {
        int maxAttempts = retryTransientFailures ? 3 : 1;
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            if (paceV3DailyRequest) {
                paceV3DailyRequest();
            }
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .GET();
            headers.forEach(builder::header);
            try {
                HttpResponse<byte[]> response = httpClient.send(
                    builder.build(),
                    HttpResponse.BodyHandlers.ofByteArray()
                );
                int status = response.statusCode();
                byte[] body = response.body();
                if (status == 429 || status >= 500) {
                    if (!retryTransientFailures) {
                        throw new IllegalStateException(
                            "Market-data provider remained unavailable (HTTP "
                                + status + ")."
                        );
                    }
                    Duration delay = retryDelay(response, attempt, paceV3DailyRequest);
                    if (attempt == maxAttempts - 1) {
                        throw new RetryableMarketDataException(
                            "Market-data provider remained unavailable (HTTP "
                                + status + ").",
                            null,
                            delay
                        );
                    }
                    pause(delay);
                    continue;
                }
                if (status < 200 || status >= 300) {
                    String providerDiagnostic = providerErrorDiagnostic(body);
                    throw new IllegalStateException(
                        "Market-data provider rejected the request (HTTP " + status
                            + providerDiagnostic + ")."
                    );
                }
                if (gzipAllowed && body.length >= 2
                    && body[0] == (byte) 0x1f && body[1] == (byte) 0x8b) {
                    try (GZIPInputStream input = new GZIPInputStream(new ByteArrayInputStream(body))) {
                        body = input.readAllBytes();
                    }
                }
                return objectMapper.reader()
                    .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .readTree(body);
            } catch (IOException exception) {
                if (!retryTransientFailures) {
                    throw new IllegalStateException(
                        "Market-data provider response could not be read.",
                        exception
                    );
                }
                if (attempt == maxAttempts - 1) {
                    throw new RetryableMarketDataException(
                        "Market-data provider response could not be read.",
                        exception,
                        Duration.ofMillis(500L << attempt)
                    );
                }
                pause(Duration.ofMillis(500L << attempt));
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Market-data request was interrupted.", exception);
            }
        }
        throw new IllegalStateException("Market-data provider retry loop ended unexpectedly.");
    }

    private Duration retryDelay(HttpResponse<?> response, int attempt) {
        return retryDelay(response, attempt, false);
    }

    private Duration retryDelay(
        HttpResponse<?> response,
        int attempt,
        boolean honorFullRetryAfter
    ) {
        if (response.statusCode() == 429) {
            Duration retryAfter = HttpRetryAfter.parse(
                response.headers().firstValue("Retry-After").orElse(null),
                Instant.now()
            );
            if (retryAfter != null) {
                if (honorFullRetryAfter) {
                    return retryAfter;
                }
                return retryAfter.compareTo(Duration.ofSeconds(10)) > 0
                    ? Duration.ofSeconds(10)
                    : retryAfter;
            }
        }
        return Duration.ofMillis(500L << attempt);
    }

    private void paceV3DailyRequest() {
        synchronized (V3_DAILY_REQUEST_PACING_LOCK) {
            if (v3DailyRequestPacingInitialized) {
                long waitNanos = nextV3DailyRequestNanos - System.nanoTime();
                if (waitNanos > 0) {
                    try {
                        TimeUnit.NANOSECONDS.sleep(waitNanos);
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(
                            "Upstox V3 daily history request was interrupted.",
                            exception
                        );
                    }
                }
            }
            nextV3DailyRequestNanos =
                System.nanoTime() + V3_DAILY_REQUEST_INTERVAL.toNanos();
            v3DailyRequestPacingInitialized = true;
        }
    }

    private String providerErrorDiagnostic(byte[] body) {
        if (body == null || body.length == 0) {
            return "";
        }
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode codeNode = firstTextNode(
                root.path("error").path("code"),
                root.path("error_code"),
                root.path("errorCode"),
                root.path("errors").path(0).path("code")
            );
            JsonNode messageNode = firstTextNode(
                root.path("error").path("message"),
                root.path("message"),
                root.path("errors").path(0).path("message")
            );
            String code = sanitizeProviderCode(codeNode == null ? "" : codeNode.asText());
            String message = sanitizeProviderDiagnostic(messageNode == null ? "" : messageNode.asText(), 160);
            if (code.isEmpty() && message.isEmpty()) {
                return "";
            }
            if (!code.isEmpty() && !message.isEmpty()) {
                return "; provider code: " + code + "; message: " + message;
            }
            return code.isEmpty()
                ? "; message: " + message
                : "; provider code: " + code;
        } catch (Exception ignored) {
            return "";
        }
    }

    private JsonNode firstTextNode(JsonNode... nodes) {
        for (JsonNode node : nodes) {
            if (node != null && node.isTextual() && !node.asText().isBlank()) {
                return node;
            }
        }
        return null;
    }

    private String sanitizeProviderDiagnostic(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        String sanitized = value
            .replaceAll("(?i)bearer\\s+[A-Za-z0-9._~-]+", "[redacted]")
            .replaceAll("(?i)(access[_-]?token|authorization|cookie|set-cookie)\\s*[=:]\\s*[^;\\s,]+", "[redacted]")
            .replaceAll("[\\r\\n\\t]", " ")
            .replaceAll("\\s+", " ")
            .trim();
        if (sanitized.isEmpty()) {
            return "";
        }
        if (sanitized.length() > maxLength) {
            sanitized = sanitized.substring(0, maxLength).trim();
        }
        return sanitized;
    }

    private String sanitizeProviderCode(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        return trimmed.matches("[A-Za-z0-9._-]{1,64}") ? trimmed : "";
    }

    private void pause(Duration delay) {
        try {
            Thread.sleep(delay.toMillis());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Market-data retry was interrupted.", exception);
        }
    }

    private String requireToken() {
        if (accessToken.isBlank()) {
            throw new IllegalStateException(
                "UPSTOX_ANALYTICS_TOKEN is required for scheduled Upstox synchronization."
            );
        }
        return accessToken;
    }

    private static String canonicalInstrumentKey(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toUpperCase(java.util.Locale.ROOT).replace(':', '|');
        return normalized.matches("(NSE_EQ|BSE_EQ)\\|.+") ? normalized : null;
    }

    private static String upperText(JsonNode payload, String field) {
        JsonNode value = payload.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        String normalized = value.asText().trim().toUpperCase(java.util.Locale.ROOT);
        return normalized.isEmpty() ? null : normalized;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static String normalizeUnderlyingSymbol(String value) {
        String normalized = firstNonBlank(value);
        if (normalized == null) {
            return null;
        }
        int separator = normalized.lastIndexOf('|');
        if (separator >= 0) {
            normalized = normalized.substring(separator + 1);
        }
        if (normalized.endsWith(".NS") || normalized.endsWith(".BO")) {
            normalized = normalized.substring(0, normalized.length() - 3);
        }
        return normalized.isBlank() ? null : normalized;
    }

    private static LocalDate fnoExpiryDate(JsonNode value) {
        if (value == null || value.isMissingNode() || value.isNull()
            || value.asText().isBlank() || "0".equals(value.asText())) {
            return null;
        }
        if (value.isNumber()) {
            try {
                java.math.BigDecimal epoch = value.decimalValue();
                long timestamp = epoch.longValue();
                Instant instant = epoch.abs().compareTo(
                    java.math.BigDecimal.valueOf(100_000_000_000L)
                ) >= 0
                    ? Instant.ofEpochMilli(timestamp)
                    : Instant.ofEpochSecond(timestamp);
                return instant.atZone(IST).toLocalDate();
            } catch (ArithmeticException | java.time.DateTimeException invalidEpoch) {
                return null;
            }
        }
        String text = value.asText().trim();
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException ignored) {
            try {
                return OffsetDateTime.parse(text).atZoneSameInstant(IST).toLocalDate();
            } catch (DateTimeParseException ignoredOffset) {
                try {
                    return Instant.parse(text).atZone(IST).toLocalDate();
                } catch (DateTimeParseException ignoredInstant) {
                    try {
                        return LocalDateTime.parse(text)
                            .atZone(ZoneOffset.UTC)
                            .withZoneSameInstant(IST)
                            .toLocalDate();
                    } catch (DateTimeParseException ignoredLocalDateTime) {
                        return null;
                    }
                }
            }
        }
    }

    private LocalDate tradingDate(String value) {
        try {
            return OffsetDateTime.parse(value).atZoneSameInstant(IST).toLocalDate();
        } catch (DateTimeParseException firstFailure) {
            try {
                return LocalDate.parse(value);
            } catch (DateTimeParseException secondFailure) {
                return null;
            }
        }
    }

    private Instant parseTimestamp(String value) {
        if (value == null || value.isBlank()) {
            return Instant.now();
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException ignored) {
            try {
                return OffsetDateTime.parse(value).toInstant();
            } catch (DateTimeParseException ignoredOffset) {
                return Instant.now();
            }
        }
    }

    private String text(JsonNode payload, String field) {
        JsonNode value = payload.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }

    private String upper(String value) {
        return value == null ? "" : value.trim().toUpperCase(java.util.Locale.ROOT);
    }

    private String first(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private String trimSlash(String value) {
        return value == null ? "" : value.replaceAll("/+$", "");
    }
}
