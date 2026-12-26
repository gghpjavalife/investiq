package com.investiq.marketdata.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.investiq.marketdata.persistence.EquityPublicationStore;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class PriorityStage3EnrichmentService {
    public record Result(
        boolean inScheduleWindow,
        int selected,
        int due,
        int refreshed,
        int failures,
        boolean published
    ) { }

    private final EquityPublicationStore publicationStore;
    private final MarketDataPipelineService pipeline;
    private final EquitySummaryPublicationService publication;
    private final MarketTradingCalendarService tradingCalendar;
    private final Clock clock;
    private final String universeKey;
    private final int maxUniverseSize;

    public PriorityStage3EnrichmentService(
        EquityPublicationStore publicationStore,
        MarketDataPipelineService pipeline,
        EquitySummaryPublicationService publication,
        MarketTradingCalendarService tradingCalendar,
        Clock clock,
        @Value("${investiq.market-data.publication.universe-key:NSE_BSE_EQUITIES}")
        String universeKey,
        @Value("${investiq.market-data.publication.max-universe-size:10000}")
        int maxUniverseSize
    ) {
        if (universeKey == null || universeKey.isBlank()
            || maxUniverseSize < 1 || maxUniverseSize > 10_000) {
            throw new IllegalArgumentException("Priority enrichment limits are invalid.");
        }
        this.publicationStore = publicationStore;
        this.pipeline = pipeline;
        this.publication = publication;
        this.tradingCalendar = tradingCalendar;
        this.clock = clock;
        this.universeKey = universeKey;
        this.maxUniverseSize = maxUniverseSize;
    }

    public Result run(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException(
                "Priority enrichment requires an idempotency key."
            );
        }
        if (!isWithinScheduleWindow(clock.instant())) {
            return new Result(false, 0, 0, 0, 0, false);
        }
        JsonNode active = publicationStore.loadActivePublication(universeKey);
        if (active == null || !"READY".equals(active.path("status").asText())) {
            return new Result(true, 0, 0, 0, 0, false);
        }
        String publicationId = active.path("publication_id").asText();
        if (publicationId.isBlank()) {
            throw new IllegalStateException(
                "The active READY publication has no publication identifier."
            );
        }
        JsonNode rows = publicationStore.loadPriorityEnrichmentCandidates(
            universeKey, publicationId, maxUniverseSize
        );
        int expectedRows = active.path("total_symbols").asInt(-1);
        if (expectedRows < 0 || rows.size() != expectedRows) {
            JsonNode latest = publicationStore.loadActivePublication(universeKey);
            if (latest != null
                && !publicationId.equals(latest.path("publication_id").asText())) {
                return new Result(true, 0, 0, 0, 0, false);
            }
            throw new IllegalStateException(
                "Priority enrichment did not load the complete active publication."
            );
        }
        List<String> selectedKeys = selectedInstrumentKeys(rows);
        if (selectedKeys.isEmpty()) {
            return new Result(true, 0, 0, 0, 0, false);
        }
        MarketDataPipelineService.PriorityStage3RefreshResult refreshed =
            pipeline.refreshPriorityEnrichment(
                selectedKeys, publicationId, idempotencyKey
            );
        boolean published = false;
        if (refreshed.failures() == 0 && refreshed.publicationPending()) {
            JsonNode latest = publicationStore.loadActivePublication(universeKey);
            if (latest != null
                && publicationId.equals(latest.path("publication_id").asText())
                && "READY".equals(latest.path("status").asText())) {
                publication.publish();
                pipeline.completePriorityPublication(idempotencyKey);
                published = true;
            }
        }
        if (refreshed.failures() > 0) {
            throw new IllegalStateException(
                "Priority Stage 3 had " + refreshed.failures()
                    + " failed symbol/source refreshes after preserving successful results."
            );
        }
        return new Result(
            true,
            refreshed.selected(),
            refreshed.due(),
            refreshed.refreshed(),
            refreshed.failures(),
            published
        );
    }

    private boolean isWithinScheduleWindow(Instant instant) {
        return java.util.Arrays.stream(MarketExchange.values())
            .map(exchange -> tradingCalendar.status(
                exchange,
                MarketSegment.EQUITY_CASH,
                instant
            ).state())
            .anyMatch(state -> state != MarketTradingCalendarStatus.State.CLOSED);
    }

    private List<String> selectedInstrumentKeys(JsonNode rows) {
        List<String> selected = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode row : rows) {
            String key = row.path("instrument_key").asText();
            if (key.isBlank() || !seen.add(key)) {
                throw new IllegalStateException(
                    "The active publication contains a missing or duplicate instrument key."
                );
            }
            if ((isFnoEligible(row) || meetsRelaxedBaseline(row))
                && !isConfirmedMarketClosed(row)) {
                selected.add(key);
            }
        }
        return List.copyOf(selected);
    }

    private boolean isConfirmedMarketClosed(JsonNode row) {
        String exchangeValue = row.path("exchange").asText();
        if (exchangeValue.isBlank()) {
            String key = row.path("instrument_key").asText();
            int separator = key.indexOf('|');
            exchangeValue = separator < 0 ? "" : key.substring(0, separator);
        }
        return MarketExchange.fromInstrumentExchange(exchangeValue)
            .map(exchange -> tradingCalendar.isConfirmedClosed(
                exchange,
                MarketSegment.EQUITY_CASH,
                clock.instant()
            ))
            .orElse(false);
    }

    private boolean isFnoEligible(JsonNode row) {
        JsonNode value = row.path("is_fno");
        if (value.isBoolean()) {
            return value.asBoolean();
        }
        Double numeric = number(value);
        return numeric != null && numeric == 1d;
    }

    private boolean meetsRelaxedBaseline(JsonNode row) {
        Double price = number(row.path("last_price_decimal"));
        Double volume = number(row.path("volume_decimal"));
        Double adx = number(row.path("adx_14"));
        return price != null && price >= 10d
            && volume != null && volume >= 25_000d
            && adx != null && adx >= 14d;
    }

    private Double number(JsonNode value) {
        if (value == null || value.isNull() || value.isMissingNode()) {
            return null;
        }
        try {
            double parsed = value.isNumber()
                ? value.asDouble()
                : Double.parseDouble(value.asText());
            return Double.isFinite(parsed) ? parsed : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
