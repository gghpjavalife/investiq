package com.investiq.marketdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.marketdata.persistence.EquityPublicationStore;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class PriorityStage3EnrichmentServiceTests {
    private static final String PUBLICATION_ID = "active-ready";
    private final ObjectMapper mapper = new ObjectMapper();
    private final Clock marketClock = Clock.fixed(
        Instant.parse("2026-01-06T04:00:00Z"),
        ZoneOffset.UTC
    );

    @Test
    void selectsFnoAndRelaxedBaselineOnlyAndPublishesSuccessfulRefresh() {
        EquityPublicationStore publicationStore = mock(EquityPublicationStore.class);
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        EquitySummaryPublicationService publication =
            mock(EquitySummaryPublicationService.class);
        ArrayNode rows = mapper.createArrayNode()
            .add(candidate("NSE_EQ|FNO", true, 5, 1_000, 8))
            .add(candidate("NSE_EQ|BASELINE", false, 10, 25_000, 14))
            .add(candidate("NSE_EQ|BELOW", false, 9.99, 100_000, 30))
            .add(candidate("BSE_EQ|UNKNOWN", null, 20, 50_000, 20));
        when(publicationStore.loadActivePublication("NSE_BSE_EQUITIES"))
            .thenReturn(active(PUBLICATION_ID, 4));
        when(publicationStore.loadPriorityEnrichmentCandidates(
            "NSE_BSE_EQUITIES", PUBLICATION_ID, 10
        )).thenReturn(rows);
        when(pipeline.refreshPriorityEnrichment(
            List.of("NSE_EQ|FNO", "NSE_EQ|BASELINE", "BSE_EQ|UNKNOWN"),
            PUBLICATION_ID,
            "priority-1"
        )).thenReturn(new MarketDataPipelineService.PriorityStage3RefreshResult(
            3, 6, 6, 0, true
        ));

        PriorityStage3EnrichmentService service = service(
            publicationStore, pipeline, publication, marketClock
        );
        var result = service.run("priority-1");

        assertThat(result.selected()).isEqualTo(3);
        assertThat(result.published()).isTrue();
        verify(publication).publish();
        verify(pipeline).completePriorityPublication("priority-1");
    }

    @Test
    void marketWindowAndActivePublicationAreRequiredBeforeCandidateReads() {
        EquityPublicationStore publicationStore = mock(EquityPublicationStore.class);
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        EquitySummaryPublicationService publication =
            mock(EquitySummaryPublicationService.class);
        when(publicationStore.loadActivePublication("NSE_BSE_EQUITIES"))
            .thenReturn(active(PUBLICATION_ID, 0));
        PriorityStage3EnrichmentService service = service(
            publicationStore,
            pipeline,
            publication,
            Clock.fixed(Instant.parse("2026-01-06T02:00:00Z"), ZoneOffset.UTC)
        );

        var result = service.run("priority-1");

        assertThat(result.inScheduleWindow()).isFalse();
        verify(publicationStore, never()).loadActivePublication("NSE_BSE_EQUITIES");
        verify(pipeline, never()).refreshPriorityEnrichment(
            anyList(), org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString()
        );
    }

    @Test
    void changedActivePublicationDefersPendingPublicationWithoutLosingCheckpoint() {
        EquityPublicationStore publicationStore = mock(EquityPublicationStore.class);
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        EquitySummaryPublicationService publication =
            mock(EquitySummaryPublicationService.class);
        when(publicationStore.loadActivePublication("NSE_BSE_EQUITIES"))
            .thenReturn(active(PUBLICATION_ID, 1), active("newer-ready", 1));
        when(publicationStore.loadPriorityEnrichmentCandidates(
            "NSE_BSE_EQUITIES", PUBLICATION_ID, 10
        )).thenReturn(mapper.createArrayNode().add(
            candidate("NSE_EQ|FNO", true, 5, 1_000, 8)
        ));
        when(pipeline.refreshPriorityEnrichment(
            List.of("NSE_EQ|FNO"), PUBLICATION_ID, "priority-1"
        )).thenReturn(new MarketDataPipelineService.PriorityStage3RefreshResult(
            1, 1, 1, 0, true
        ));

        var result = service(
            publicationStore, pipeline, publication, marketClock
        ).run("priority-1");

        assertThat(result.published()).isFalse();
        verify(publication, never()).publish();
        verify(pipeline, never()).completePriorityPublication("priority-1");
    }

    @Test
    void publicationFailureLeavesPriorityCheckpointPendingForRetry() {
        EquityPublicationStore publicationStore = mock(EquityPublicationStore.class);
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        EquitySummaryPublicationService publication =
            mock(EquitySummaryPublicationService.class);
        when(publicationStore.loadActivePublication("NSE_BSE_EQUITIES"))
            .thenReturn(active(PUBLICATION_ID, 1), active(PUBLICATION_ID, 1));
        when(publicationStore.loadPriorityEnrichmentCandidates(
            "NSE_BSE_EQUITIES", PUBLICATION_ID, 10
        )).thenReturn(mapper.createArrayNode().add(
            candidate("NSE_EQ|FNO", true, 5, 1_000, 8)
        ));
        when(pipeline.refreshPriorityEnrichment(
            List.of("NSE_EQ|FNO"), PUBLICATION_ID, "priority-1"
        )).thenReturn(new MarketDataPipelineService.PriorityStage3RefreshResult(
            1, 1, 1, 0, true
        ));
        when(publication.publish()).thenThrow(new IllegalStateException("synthetic failure"));

        assertThatThrownBy(() -> service(
            publicationStore, pipeline, publication, marketClock
        ).run("priority-1"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("synthetic failure");

        verify(pipeline, never()).completePriorityPublication("priority-1");
    }

    @Test
    void partialEnrichmentFailureDoesNotPublishOrCompletePendingCheckpoint() {
        EquityPublicationStore publicationStore = mock(EquityPublicationStore.class);
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        EquitySummaryPublicationService publication =
            mock(EquitySummaryPublicationService.class);
        when(publicationStore.loadActivePublication("NSE_BSE_EQUITIES"))
            .thenReturn(active(PUBLICATION_ID, 1));
        when(publicationStore.loadPriorityEnrichmentCandidates(
            "NSE_BSE_EQUITIES", PUBLICATION_ID, 10
        )).thenReturn(mapper.createArrayNode().add(
            candidate("NSE_EQ|FNO", true, 5, 1_000, 8)
        ));
        when(pipeline.refreshPriorityEnrichment(
            List.of("NSE_EQ|FNO"), PUBLICATION_ID, "priority-1"
        )).thenReturn(new MarketDataPipelineService.PriorityStage3RefreshResult(
            1, 2, 1, 1, true
        ));

        assertThatThrownBy(() -> service(
            publicationStore, pipeline, publication, marketClock
        ).run("priority-1"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("1 failed symbol/source refreshes");

        verify(publication, never()).publish();
        verify(pipeline, never()).completePriorityPublication("priority-1");
    }

    private PriorityStage3EnrichmentService service(
        EquityPublicationStore publicationStore,
        MarketDataPipelineService pipeline,
        EquitySummaryPublicationService publication,
        Clock clock
    ) {
        return new PriorityStage3EnrichmentService(
            publicationStore,
            pipeline,
            publication,
            clock,
            "NSE_BSE_EQUITIES",
            10
        );
    }

    private ObjectNode active(String publicationId, int totalSymbols) {
        return mapper.createObjectNode()
            .put("status", "READY")
            .put("publication_id", publicationId)
            .put("total_symbols", totalSymbols);
    }

    private ObjectNode candidate(
        String key,
        Boolean isFno,
        double price,
        double volume,
        double adx
    ) {
        ObjectNode candidate = mapper.createObjectNode()
            .put("instrument_key", key)
            .put("ticker", key.substring(key.indexOf('|') + 1))
            .put("exchange", key.startsWith("BSE_") ? "BSE" : "NSE")
            .put("last_price_decimal", price)
            .put("volume_decimal", volume)
            .put("adx_14", adx);
        if (isFno == null) {
            candidate.putNull("is_fno");
        } else {
            candidate.put("is_fno", isFno);
        }
        return candidate;
    }
}
