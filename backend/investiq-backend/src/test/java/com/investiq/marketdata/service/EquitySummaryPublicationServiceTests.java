package com.investiq.marketdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.marketdata.persistence.EquityPublicationStore;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class EquitySummaryPublicationServiceTests {
    private final ObjectMapper mapper = new ObjectMapper();
    private final Clock clock = Clock.fixed(
        Instant.parse("2026-01-06T12:00:00Z"),
        ZoneOffset.UTC
    );

    @Test
    void publishesConsistentSnapshotAndSkipsAnUnchangedPublication() throws Exception {
        FakePublicationStore publicationStore = new FakePublicationStore(input());
        EquitySummaryPublicationService service = service(publicationStore, freshPipelineStore());

        assertThat(service.publish()).isEqualTo(1);
        assertThat(publicationStore.stagedStats.path("source_versions")
            .path("history_mode").asText()).isEqualTo("UPSTOX_SYNC");
        String publishedHash = publicationStore.activeHash;
        assertThat(publishedHash).isNotBlank();
        assertThat(publicationStore.writtenRows).hasSize(1);
        assertThat(publicationStore.activatedPublication).isEqualTo(
            publicationStore.stagedPublication
        );
        assertThat(publicationStore.writtenRows.get(0).path("decision")
            .path("row_payload").path("features").path("rsi_14").asDouble()).isEqualTo(50);

        assertThat(service.publish()).isZero();
        assertThat(publicationStore.activeHash).isEqualTo(publishedHash);
        assertThat(publicationStore.writeCalls).isEqualTo(1);
    }

    @Test
    void keepsTheOneHourQuoteFreshnessLimitDuringAnOpenSession() throws Exception {
        Clock tradingClock = Clock.fixed(
            Instant.parse("2026-01-06T05:00:00Z"),
            ZoneOffset.UTC
        );
        FakePipelineStore pipelineStore = new FakePipelineStore(tradingClock.instant());
        pipelineStore.staleDataset = MarketDataPipelineDataset.EQUITY_QUOTES;
        FakePublicationStore publicationStore = new FakePublicationStore(input());

        assertThatThrownBy(() -> service(
            publicationStore,
            pipelineStore,
            tradingClock,
            marketHours(tradingClock, Set.of(), Set.of())
        ).publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("quotes data is stale");
        assertThat(publicationStore.stagedPublication).isNull();
    }

    @Test
    void acceptsValidLatestSessionQuotesOnAWeekend() throws Exception {
        Clock sunday = Clock.fixed(
            Instant.parse("2026-01-11T06:00:00Z"),
            ZoneOffset.UTC
        );
        Instant quoteCheckpoint = Instant.parse("2026-01-09T10:40:00Z");
        FakePipelineStore pipelineStore = new FakePipelineStore(sunday.instant());
        pipelineStore.quoteCompletedAt = quoteCheckpoint;
        FakePublicationStore publicationStore = new FakePublicationStore(quoteEvidence(
            input(),
            Instant.parse("2026-01-09T10:39:00Z"),
            Instant.parse("2026-01-09T09:55:00Z"),
            Instant.parse("2026-01-09T10:39:30Z")
        ));

        assertThat(service(
            publicationStore,
            pipelineStore,
            sunday,
            marketHours(sunday, Set.of(), Set.of())
        ).publish()).isEqualTo(1);
        assertThat(publicationStore.activatedPublication)
            .isEqualTo(publicationStore.stagedPublication);
    }

    @Test
    void acceptsTargetedWeekendQuoteEvidenceWithoutAdvancingFullCheckpoint() throws Exception {
        Clock sunday = Clock.fixed(
            Instant.parse("2026-01-11T06:02:00Z"),
            ZoneOffset.UTC
        );
        Instant fullQuoteCheckpoint = Instant.parse("2026-01-09T10:40:00Z");
        Instant targetedRefresh = Instant.parse("2026-01-11T06:01:00Z");
        FakePipelineStore pipelineStore = new FakePipelineStore(sunday.instant());
        pipelineStore.quoteCompletedAt = fullQuoteCheckpoint;
        pipelineStore.targetedQuoteCompletedAt = targetedRefresh;
        pipelineStore.targetedQuoteInstrumentKeys = List.of(
            input().path("instrument_key").asText()
        );
        FakePublicationStore publicationStore = new FakePublicationStore(quoteEvidence(
            input(),
            Instant.parse("2026-01-11T06:00:30Z"),
            Instant.parse("2026-01-09T04:25:00Z"),
            Instant.parse("2026-01-11T06:00:45Z")
        ));

        assertThat(service(
            publicationStore,
            pipelineStore,
            sunday,
            marketHours(sunday, Set.of(), Set.of())
        ).publish()).isEqualTo(1);
        assertThat(publicationStore.activatedPublication)
            .isEqualTo(publicationStore.stagedPublication);
    }

    @Test
    void rejectsTargetedWeekendQuoteEvidenceWithMismatchedSourceVersion() throws Exception {
        Clock sunday = Clock.fixed(
            Instant.parse("2026-01-11T06:02:00Z"),
            ZoneOffset.UTC
        );
        FakePipelineStore pipelineStore = new FakePipelineStore(sunday.instant());
        pipelineStore.quoteCompletedAt = Instant.parse("2026-01-09T10:40:00Z");
        pipelineStore.targetedQuoteCompletedAt = Instant.parse("2026-01-11T06:01:00Z");
        pipelineStore.targetedQuoteSourceVersion = "2026-01-09T10:41:00Z";
        pipelineStore.targetedQuoteInstrumentKeys = List.of(
            input().path("instrument_key").asText()
        );
        FakePublicationStore publicationStore = new FakePublicationStore(quoteEvidence(
            input(),
            Instant.parse("2026-01-11T06:00:30Z"),
            Instant.parse("2026-01-09T04:25:00Z"),
            Instant.parse("2026-01-11T06:00:45Z")
        ));

        assertThatThrownBy(() -> service(
            publicationStore,
            pipelineStore,
            sunday,
            marketHours(sunday, Set.of(), Set.of())
        ).publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("targeted quote checkpoint is inconsistent");
        assertThat(publicationStore.stagedPublication).isNull();
    }

    @Test
    void acceptsValidLatestSessionQuotesOnAnNseHoliday() throws Exception {
        Clock holiday = Clock.fixed(
            Instant.parse("2026-01-06T12:00:00Z"),
            ZoneOffset.UTC
        );
        FakePipelineStore pipelineStore = new FakePipelineStore(holiday.instant());
        pipelineStore.quoteCompletedAt = Instant.parse("2026-01-06T10:40:00Z");
        FakePublicationStore publicationStore = new FakePublicationStore(quoteEvidence(
            input(),
            Instant.parse("2026-01-06T10:39:00Z"),
            Instant.parse("2026-01-05T09:55:00Z"),
            Instant.parse("2026-01-06T10:39:30Z")
        ));

        assertThat(service(
            publicationStore,
            pipelineStore,
            holiday,
            marketHours(
                holiday,
                Set.of(LocalDate.parse("2026-01-06")),
                Set.of(LocalDate.parse("2026-01-06"))
            )
        ).publish()).isEqualTo(1);
    }

    @Test
    void rejectsMissingAndInvalidQuotesOnAWeekend() throws Exception {
        Clock sunday = Clock.fixed(
            Instant.parse("2026-01-11T06:00:00Z"),
            ZoneOffset.UTC
        );
        for (boolean missing : List.of(true, false)) {
            FakePipelineStore pipelineStore = new FakePipelineStore(sunday.instant());
            pipelineStore.quoteCompletedAt = Instant.parse("2026-01-09T10:40:00Z");
            ObjectNode quoteInput = quoteEvidence(
                input(),
                Instant.parse("2026-01-09T10:39:00Z"),
                Instant.parse("2026-01-09T09:55:00Z"),
                Instant.parse("2026-01-09T10:39:30Z")
            );
            if (missing) {
                quoteInput.putNull("quote_json");
            } else {
                ObjectNode quote = (ObjectNode) mapper.readTree(
                    quoteInput.path("quote_json").asText()
                );
                quote.put("last_price", "0");
                quoteInput.put("quote_json", mapper.writeValueAsString(quote));
            }
            FakePublicationStore publicationStore = new FakePublicationStore(quoteInput);

            assertThatThrownBy(() -> service(
                publicationStore,
                pipelineStore,
                sunday,
                marketHours(sunday, Set.of(), Set.of())
            ).publish()).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(missing ? "quote payload is missing" : "prices are missing");
            assertThat(publicationStore.stagedPublication).isNull();
        }
    }

    @Test
    void rejectsQuotesFromAnOlderSessionOnAWeekend() throws Exception {
        Clock sunday = Clock.fixed(
            Instant.parse("2026-01-11T06:00:00Z"),
            ZoneOffset.UTC
        );
        FakePipelineStore pipelineStore = new FakePipelineStore(sunday.instant());
        pipelineStore.quoteCompletedAt = Instant.parse("2026-01-09T10:40:00Z");
        FakePublicationStore publicationStore = new FakePublicationStore(quoteEvidence(
            input(),
            Instant.parse("2026-01-09T10:39:00Z"),
            Instant.parse("2026-01-08T09:55:00Z"),
            Instant.parse("2026-01-09T10:39:30Z")
        ));

        assertThatThrownBy(() -> service(
            publicationStore,
            pipelineStore,
            sunday,
            marketHours(sunday, Set.of(), Set.of())
        ).publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("not from the latest completed trading session");
        assertThat(publicationStore.stagedPublication).isNull();
    }

    @Test
    void rejectsQuoteCheckpointSourceVersionMismatch() throws Exception {
        Clock sunday = Clock.fixed(
            Instant.parse("2026-01-11T06:00:00Z"),
            ZoneOffset.UTC
        );
        FakePipelineStore pipelineStore = new FakePipelineStore(sunday.instant());
        pipelineStore.quoteCompletedAt = Instant.parse("2026-01-09T10:40:00Z");
        pipelineStore.quoteSourceVersion = Instant.parse("2026-01-09T10:40:03Z").toString();
        FakePublicationStore publicationStore = new FakePublicationStore(input());

        assertThatThrownBy(() -> service(
            publicationStore,
            pipelineStore,
            sunday,
            marketHours(sunday, Set.of(), Set.of())
        ).publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("quote checkpoint source version is inconsistent");
        assertThat(publicationStore.stagedPublication).isNull();
    }

    @Test
    void publishesShortHistoryAsNotRatedWithOnlyAvailableIndicators() throws Exception {
        ObjectNode shortHistory = (ObjectNode) input().deepCopy();
        shortHistory.put("history_json", historyJson(30));
        FakePublicationStore publicationStore = new FakePublicationStore(shortHistory);

        assertThat(service(publicationStore, freshPipelineStore()).publish()).isEqualTo(1);

        JsonNode payload = publicationStore.writtenRows.get(0)
            .path("decision").path("row_payload");
        JsonNode features = payload.path("features");
        JsonNode readiness = features.path("history_readiness");
        assertThat(payload.path("history_bars").asInt()).isEqualTo(31);
        assertThat(features.path("sma_20").asDouble()).isEqualTo(100.0);
        assertThat(features.path("sma_50").isNull()).isTrue();
        assertThat(features.path("sma_200").isNull()).isTrue();
        assertThat(features.path("dist_52w_high_pct").isNull()).isTrue();
        assertThat(readiness.path("status").asText()).isEqualTo("INSUFFICIENT_HISTORY");
        assertThat(readiness.path("bars_available").asInt()).isEqualTo(31);
        assertThat(readiness.path("technical_screen_minimum_bars").asInt()).isEqualTo(50);
        assertThat(readiness.path("indicator_minimum_bars").path("sma_200").asInt())
            .isEqualTo(200);
        assertThat(readiness.path("indicator_minimum_bars")
            .path("dist_52w_high_pct").asInt()).isEqualTo(252);

        JsonNode decision = publicationStore.writtenRows.get(0).path("decision");
        assertThat(decision.path("verdict").asText()).isEqualTo("NOT RATED");
        assertThat(decision.path("score").asInt()).isZero();
        assertThat(decision.path("stage2_passed").asBoolean()).isFalse();
        assertThat(payload.path("gate_why_reason").asText()).isEqualTo("History < 50 bars");
    }

    @Test
    void failedPublicationValidationRetainsThePreviousActiveSnapshot() throws Exception {
        FakePublicationStore publicationStore = new FakePublicationStore(input());
        publicationStore.activeHash = "prior-valid-snapshot";
        publicationStore.valid = false;

        assertThatThrownBy(() -> service(publicationStore, freshPipelineStore()).publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("row-count validation");

        assertThat(publicationStore.activeHash).isEqualTo("prior-valid-snapshot");
        assertThat(publicationStore.activatedPublication).isNull();
    }

    @Test
    void publishesSyntheticUniversesAcrossTheFormerLimitAndFullUniverseSize()
        throws Exception {
        for (int expectedRows : List.of(2499, 2500, 2501, 2827, 2854)) {
            FakePublicationStore publicationStore =
                new FakePublicationStore(syntheticInputs(expectedRows));

            int publishedRows = service(
                publicationStore,
                freshPipelineStore(),
                10_000
            ).publish();

            assertThat(publishedRows).as("published count for %s inputs", expectedRows)
                .isEqualTo(expectedRows);
            assertThat(publicationStore.stagedTotalSymbols).isEqualTo(expectedRows);
            assertThat(publicationStore.expectedRows).isEqualTo(expectedRows);
            assertThat(publicationStore.writtenRows).hasSize(expectedRows);
            assertThat(publicationStore.activatedPublication)
                .isEqualTo(publicationStore.stagedPublication);
        }
    }

    @Test
    void publishesFreshIncompleteBseCatalogWithAnExplicitWarning() throws Exception {
        FakePublicationStore completeCatalogStore = new FakePublicationStore(input());
        assertThat(service(completeCatalogStore, freshPipelineStore()).publish()).isEqualTo(1);

        FakePublicationStore publicationStore = new FakePublicationStore(input());
        FakePipelineStore pipelineStore = freshPipelineStore();
        pipelineStore.catalogSourceVersion =
            "UPSTOX_FNO_MASTER_WITH_INCOMPLETE_BSE_CATALOG";

        assertThat(service(publicationStore, pipelineStore).publish()).isEqualTo(1);
        assertThat(publicationStore.writtenRows.get(0).path("decision"))
            .isEqualTo(completeCatalogStore.writtenRows.get(0).path("decision"));
        assertThat(publicationStore.writtenRows.get(0).path("summary"))
            .isEqualTo(completeCatalogStore.writtenRows.get(0).path("summary"));
        assertThat(publicationStore.stagedPublication)
            .isNotEqualTo(completeCatalogStore.stagedPublication);
        assertThat(publicationStore.stagedStats.path("catalog_completeness").asText())
            .isEqualTo("DEGRADED_BSE");
        assertThat(publicationStore.stagedStats.path("catalog_source_version").asText())
            .isEqualTo("UPSTOX_FNO_MASTER_WITH_INCOMPLETE_BSE_CATALOG");
        assertThat(publicationStore.stagedStats.path("warnings").get(0).asText())
            .contains("BSE catalog is incomplete")
            .contains("newly listed BSE instruments may be absent");
        assertThat(publicationStore.stagedStats.path("source_versions").path("history").asText())
            .isEqualTo("2026-01-06T11:30:00Z");
    }

    @Test
    void publishesWithFreshCanonicalHistoryAttestationWhenSyncCheckpointFailed()
        throws Exception {
        FakePublicationStore publicationStore = new FakePublicationStore(input());
        FakePipelineStore pipelineStore = freshPipelineStore();
        pipelineStore.staleDataset = MarketDataPipelineDataset.EQUITY_HISTORY;
        String fingerprint = "a".repeat(64);
        pipelineStore.historyAttestationSourceVersion = fingerprint;
        pipelineStore.historyAttestationCheckpoint = mapper.createObjectNode()
            .put("validation_status", "SUCCEEDED")
            .put("running", false)
            .put("validated_at", clock.instant().toString())
            .put("history_fingerprint", fingerprint)
            .put("expected_canonical_instrument_count", 1)
            .put("validated_canonical_instrument_count", 1)
            .put("exempt_instrument_count", 0)
            .put("latest_validated_trading_date", "2026-01-06")
            .put("freshness_status", "DEGRADED")
            .put("missing_required_trading_date_count", 1)
            .put("catalog_completed_at", "2026-01-06T11:30:00Z")
            .put("catalog_source_version", pipelineStore.catalogSourceVersion);

        assertThat(service(
            publicationStore,
            pipelineStore,
            10_000,
            historyAttestationService(pipelineStore)
        ).publish()).isEqualTo(1);
        assertThat(publicationStore.stagedStats.path("source_versions")
            .path("history_mode").asText()).isEqualTo(
                CanonicalHistoryAttestationService.MODE
            );
        assertThat(publicationStore.stagedStats.path("source_versions")
            .path("history").asText()).isEqualTo(fingerprint);
        assertThat(publicationStore.stagedStats.path("source_versions")
            .path("history_freshness_status").asText()).isEqualTo("DEGRADED");
        assertThat(publicationStore.stagedStats.path("warnings").toString())
            .contains("History freshness is degraded");
    }

    @Test
    void rejectsUnsupportedCatalogVersionsAndInputCoverageMismatch() throws Exception {
        FakePublicationStore unsupportedStore = new FakePublicationStore(input());
        FakePipelineStore unsupportedCatalog = freshPipelineStore();
        unsupportedCatalog.catalogSourceVersion = "BSE_CATALOG_WITHOUT_UPSTOX_FNO_MASTER";

        assertThatThrownBy(() -> service(unsupportedStore, unsupportedCatalog).publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("catalog source version is unsupported");
        assertThat(unsupportedStore.loadCalls).isZero();
        assertThat(unsupportedStore.stagedPublication).isNull();

        FakePublicationStore incompleteCoverage = new FakePublicationStore(input());
        incompleteCoverage.inputCoverage = new EquityPublicationStore.InputCoverage(2, 0);
        assertThatThrownBy(() -> service(incompleteCoverage, freshPipelineStore()).publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("input coverage changed");
        assertThat(incompleteCoverage.stagedPublication).isNull();
        assertThat(incompleteCoverage.activeHash).isNull();
    }

    @Test
    void degradedCatalogDoesNotBypassStaleHistoryOrQuoteRequirements() throws Exception {
        for (MarketDataPipelineDataset dataset : List.of(
            MarketDataPipelineDataset.EQUITY_HISTORY,
            MarketDataPipelineDataset.EQUITY_QUOTES
        )) {
            FakePublicationStore publicationStore = new FakePublicationStore(input());
            publicationStore.activeHash = "prior-ready-snapshot";
            FakePipelineStore pipelineStore = freshPipelineStore();
            pipelineStore.catalogSourceVersion =
                "UPSTOX_FNO_MASTER_WITH_INCOMPLETE_BSE_CATALOG";
            pipelineStore.staleDataset = dataset;

            assertThatThrownBy(() -> service(publicationStore, pipelineStore).publish())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(
                    dataset == MarketDataPipelineDataset.EQUITY_HISTORY
                        ? "history data is stale"
                        : "quotes data is stale"
                );
            assertThat(publicationStore.loadCalls).isZero();
            assertThat(publicationStore.stagedPublication).isNull();
            assertThat(publicationStore.activeHash).isEqualTo("prior-ready-snapshot");
            assertThat(publicationStore.activatedPublication).isNull();
        }
    }

    @Test
    void rejectsDuplicateInstrumentKeysBeforeStaging() throws Exception {
        JsonNode input = input();
        FakePublicationStore publicationStore = new FakePublicationStore(
            List.of(input, input.deepCopy())
        );
        publicationStore.activeHash = "prior-ready-snapshot";

        assertThatThrownBy(() -> service(publicationStore, freshPipelineStore(), 10_000)
            .publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("duplicate instrument key");

        assertThat(publicationStore.stagedPublication).isNull();
        assertThat(publicationStore.activeHash).isEqualTo("prior-ready-snapshot");
    }

    @Test
    void rejectsUnresolvedDuplicateLogicalInstrumentsBeforeStaging() throws Exception {
        ObjectNode duplicate = (ObjectNode) input().deepCopy();
        duplicate.put("instrument_key", "NSE_EQ|INE0000000002");
        duplicate.put("mic", " xnse ");
        duplicate.put("ticker", " alpha ");
        FakePublicationStore publicationStore =
            new FakePublicationStore(List.of(input(), duplicate));
        publicationStore.activeHash = "prior-ready-snapshot";

        assertThatThrownBy(() -> service(publicationStore, freshPipelineStore(), 10_000)
            .publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("duplicate MIC+ticker identity");

        assertThat(publicationStore.stagedPublication).isNull();
        assertThat(publicationStore.activeHash).isEqualTo("prior-ready-snapshot");
    }

    @Test
    void missingPersistedRecordCannotReplaceThePreviousReadyPublication()
        throws Exception {
        FakePublicationStore publicationStore =
            new FakePublicationStore(syntheticInputs(2));
        publicationStore.activeHash = "prior-ready-snapshot";
        publicationStore.omitLastRecordOnWrite = true;

        assertThatThrownBy(() -> service(publicationStore, freshPipelineStore(), 10_000)
            .publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("row-count validation");

        assertThat(publicationStore.expectedRows).isEqualTo(2);
        assertThat(publicationStore.writtenRows).hasSize(1);
        assertThat(publicationStore.activeHash).isEqualTo("prior-ready-snapshot");
        assertThat(publicationStore.activatedPublication).isNull();
    }

    @Test
    void midBatchPersistenceFailureRetainsThePreviousReadyPublication()
        throws Exception {
        FakePublicationStore publicationStore =
            new FakePublicationStore(syntheticInputs(40));
        publicationStore.activeHash = "prior-ready-snapshot";
        publicationStore.failDuringWrite = true;

        assertThatThrownBy(() -> service(publicationStore, freshPipelineStore(), 10_000)
            .publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("synthetic mid-batch persistence failure");

        assertThat(publicationStore.writtenRows).isNotEmpty().hasSizeLessThan(40);
        assertThat(publicationStore.activeHash).isEqualTo("prior-ready-snapshot");
        assertThat(publicationStore.activatedPublication).isNull();
    }

    @Test
    void rejectsMissingInstrumentKeyWithoutPublishing() throws Exception {
        ObjectNode missingKey = (ObjectNode) input().deepCopy();
        missingKey.remove("instrument_key");
        FakePublicationStore publicationStore = new FakePublicationStore(missingKey);
        publicationStore.activeHash = "prior-ready-snapshot";

        assertThatThrownBy(() -> service(publicationStore, freshPipelineStore(), 10_000)
            .publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("missing an instrument key");

        assertThat(publicationStore.stagedPublication).isNull();
        assertThat(publicationStore.activeHash).isEqualTo("prior-ready-snapshot");
    }

    @Test
    void staleUpstreamCheckpointBlocksPublicationBeforeReadingTheUniverse() throws Exception {
        FakePublicationStore publicationStore = new FakePublicationStore(input());
        FakePipelineStore stale = new FakePipelineStore(
            Instant.parse("2025-12-01T00:00:00Z")
        );

        assertThatThrownBy(() -> service(publicationStore, stale).publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("catalog data is stale");

        assertThat(publicationStore.loadCalls).isZero();
    }

    @Test
    void staleQuoteCheckpointBlocksIntradayPublication() throws Exception {
        FakePublicationStore publicationStore = new FakePublicationStore(input());
        FakePipelineStore staleQuotes = freshPipelineStore();
        staleQuotes.staleDataset = MarketDataPipelineDataset.EQUITY_QUOTES;

        assertThatThrownBy(() -> service(publicationStore, staleQuotes).publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("quotes data is stale");

        assertThat(publicationStore.loadCalls).isZero();
        assertThat(publicationStore.activatedPublication).isNull();
    }

    @Test
    void runningQuoteCheckpointBlocksBeforeReadingInputsAndPreservesReadyPublication()
        throws Exception {
        FakePublicationStore publicationStore = new FakePublicationStore(input());
        publicationStore.activeHash = "prior-ready-snapshot";
        FakePipelineStore runningQuotes = freshPipelineStore();
        runningQuotes.runningDataset = MarketDataPipelineDataset.EQUITY_QUOTES;

        assertThatThrownBy(() -> service(publicationStore, runningQuotes).publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("quotes has no completed sync");

        assertThat(publicationStore.loadCalls).isZero();
        assertThat(publicationStore.stagedPublication).isNull();
        assertThat(publicationStore.activeHash).isEqualTo("prior-ready-snapshot");
        assertThat(publicationStore.activatedPublication).isNull();
    }

    @Test
    void staleHistoryOrFundamentalsBlockPublicationAndRetainTheActiveSnapshot()
        throws Exception {
        for (MarketDataPipelineDataset dataset : List.of(
            MarketDataPipelineDataset.EQUITY_HISTORY,
            MarketDataPipelineDataset.EQUITY_FUNDAMENTALS
        )) {
            FakePublicationStore publicationStore = new FakePublicationStore(input());
            publicationStore.activeHash = "prior-ready-snapshot";
            FakePipelineStore stalePipeline = freshPipelineStore();
            stalePipeline.staleDataset = dataset;

            assertThatThrownBy(() -> service(publicationStore, stalePipeline).publish())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(
                    dataset == MarketDataPipelineDataset.EQUITY_HISTORY
                        ? "history data is stale"
                        : "fundamentals data is stale"
                );

            assertThat(publicationStore.loadCalls).isZero();
            assertThat(publicationStore.activeHash).isEqualTo("prior-ready-snapshot");
            assertThat(publicationStore.activatedPublication).isNull();
        }
    }

    @Test
    void refusesToActivateWhenAnUpstreamDatasetChangesDuringCalculation() throws Exception {
        FakePublicationStore publicationStore = new FakePublicationStore(input());
        FakePipelineStore pipelineStore = freshPipelineStore();
        pipelineStore.changeAfterInitialChecks = true;

        assertThatThrownBy(() -> service(publicationStore, pipelineStore).publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("changed during snapshot calculation");

        assertThat(publicationStore.activatedPublication).isNull();
    }

    private EquitySummaryPublicationService service(
        FakePublicationStore publicationStore,
        MarketDataPipelineStore pipelineStore
    ) {
        return service(publicationStore, pipelineStore, 100);
    }

    private EquitySummaryPublicationService service(
        FakePublicationStore publicationStore,
        MarketDataPipelineStore pipelineStore,
        int maxUniverseSize
    ) {
        return new EquitySummaryPublicationService(
            publicationStore,
            pipelineStore,
            new TechnicalIndicatorCalculator(),
            mapper,
            clock,
            "NSE_BSE_EQUITIES",
            maxUniverseSize
        );
    }

    private EquitySummaryPublicationService service(
        FakePublicationStore publicationStore,
        MarketDataPipelineStore pipelineStore,
        int maxUniverseSize,
        CanonicalHistoryAttestationService historyAttestationService
    ) {
        return new EquitySummaryPublicationService(
            publicationStore,
            pipelineStore,
            new TechnicalIndicatorCalculator(),
            mapper,
            clock,
            "NSE_BSE_EQUITIES",
            maxUniverseSize,
            historyAttestationService
        );
    }

    private EquitySummaryPublicationService service(
        FakePublicationStore publicationStore,
        MarketDataPipelineStore pipelineStore,
        Clock testClock,
        MarketHoursService marketHours
    ) {
        return new EquitySummaryPublicationService(
            publicationStore,
            pipelineStore,
            new TechnicalIndicatorCalculator(),
            mapper,
            testClock,
            "NSE_BSE_EQUITIES",
            10_000,
            historyAttestationService(pipelineStore, testClock, marketHours),
            marketHours
        );
    }

    private CanonicalHistoryAttestationService historyAttestationService(
        MarketDataPipelineStore pipelineStore,
        Clock testClock,
        MarketHoursService marketHours
    ) {
        return new CanonicalHistoryAttestationService(
            pipelineStore,
            marketHours,
            mapper,
            testClock,
            new com.investiq.scheduling.service.InMemoryJobExecutionRepository()
        );
    }

    private MarketHoursService marketHours(
        Clock testClock,
        Set<LocalDate> nseHolidays,
        Set<LocalDate> bseHolidays
    ) {
        MarketTradingCalendarService calendar = new MarketTradingCalendarService(testClock);
        calendar.refresh(List.of(
            calendarSnapshot(
                MarketExchange.NSE,
                "https://www.nseindia.com/market-data/holidays",
                nseHolidays
            ),
            calendarSnapshot(
                MarketExchange.BSE,
                "https://www.bseindia.com/markets/MarketInfo/DispNewNoticesCirculars.aspx",
                bseHolidays
            )
        ));
        return new MarketHoursService(calendar, testClock);
    }

    private MarketTradingCalendarSnapshot calendarSnapshot(
        MarketExchange exchange,
        String sourceUrl,
        Set<LocalDate> holidayDates
    ) {
        List<MarketTradingCalendarSnapshot.HolidayDeclaration> holidays =
            holidayDates.stream()
                .map(date -> new MarketTradingCalendarSnapshot.HolidayDeclaration(
                    date,
                    exchange,
                    MarketSegment.EQUITY_CASH,
                    sourceUrl,
                    LocalDate.parse("2026-01-05")
                ))
                .toList();
        return new MarketTradingCalendarSnapshot(
            exchange,
            MarketSegment.EQUITY_CASH,
            LocalDate.parse("2026-01-01"),
            LocalDate.parse("2026-12-31"),
            Set.of(
                DayOfWeek.MONDAY,
                DayOfWeek.TUESDAY,
                DayOfWeek.WEDNESDAY,
                DayOfWeek.THURSDAY,
                DayOfWeek.FRIDAY
            ),
            List.of(new MarketTradingCalendarSnapshot.SessionWindow(
                LocalTime.of(9, 15),
                LocalTime.of(15, 30)
            )),
            holidays,
            List.of(),
            sourceUrl,
            LocalDate.parse("2026-01-05")
        );
    }

    private ObjectNode quoteEvidence(
        JsonNode input,
        Instant responseAt,
        Instant lastTradeAt,
        Instant syncedAt
    ) throws Exception {
        ObjectNode record = (ObjectNode) input.deepCopy();
        ObjectNode quote = (ObjectNode) mapper.readTree(record.path("quote_json").asText());
        quote.put(
            "timestamp",
            responseAt.atZone(MarketHoursService.MARKET_ZONE).toOffsetDateTime().toString()
        );
        quote.put("last_trade_time", lastTradeAt.toEpochMilli());
        record.put("quote_json", mapper.writeValueAsString(quote));
        record.put("quote_timestamp", responseAt.toString());
        record.put("quote_synced_at", syncedAt.toString());
        return record;
    }

    private CanonicalHistoryAttestationService historyAttestationService(
        MarketDataPipelineStore pipelineStore
    ) {
        MarketTradingCalendarService calendar = new MarketTradingCalendarService(clock);
        calendar.refresh(List.of(new MarketTradingCalendarSnapshot(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            LocalDate.parse("2025-01-01"),
            LocalDate.parse("2026-12-31"),
            Set.of(
                DayOfWeek.MONDAY,
                DayOfWeek.TUESDAY,
                DayOfWeek.WEDNESDAY,
                DayOfWeek.THURSDAY,
                DayOfWeek.FRIDAY
            ),
            List.of(new MarketTradingCalendarSnapshot.SessionWindow(
                LocalTime.of(9, 15),
                LocalTime.of(15, 30)
            )),
            List.of(),
            List.of(),
            "https://www.nseindia.com/market-data/holidays",
            LocalDate.parse("2026-01-06")
        )));
        return new CanonicalHistoryAttestationService(
            pipelineStore,
            new MarketHoursService(calendar, clock),
            mapper,
            clock,
            new com.investiq.scheduling.service.InMemoryJobExecutionRepository()
        );
    }

    private FakePipelineStore freshPipelineStore() {
        return new FakePipelineStore(Instant.parse("2026-01-06T11:30:00Z"));
    }

    private JsonNode input() throws Exception {
        ObjectNode record = mapper.createObjectNode();
        record.put("instrument_key", "XNSE|ISIN:INE0000000001");
        record.put("ticker", "ALPHA");
        record.put("exchange", "NSE");
        record.put("mic", "XNSE");
        record.put("segment", "NSE_EQ");
        record.put("instrument_type", "EQ");
        record.put("quote_timestamp", "2026-01-05T12:00:00+05:30");
        record.put("instrument_json", "{\"sector\":\"Technology\"}");
        record.put("quote_json", """
            {"last_price":"100","volume":"100000","average_price":"100",
             "timestamp":"2026-01-05T12:00:00+05:30",
             "ohlc":{"open":"100","high":"100","low":"100","close":"100"},
             "depth":{"buy":[{"price":"99.9"}],"sell":[{"price":"100.1"}]}}
            """);
        record.put("history_json", historyJson());
        record.put("fundamentals_json", "{}");
        record.put("yahoo_enrichment_json", (String) null);
        record.put("options_enrichment_json", (String) null);
        return record;
    }

    private List<JsonNode> syntheticInputs(int count) throws Exception {
        JsonNode template = input();
        List<JsonNode> inputs = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            ObjectNode record = (ObjectNode) template.deepCopy();
            record.put("instrument_key", String.format(
                java.util.Locale.ROOT,
                "XNSE|ISIN:INE%010d",
                index + 1
            ));
            record.put("ticker", String.format(java.util.Locale.ROOT, "SYN%05d", index + 1));
            record.put("history_json", "[]");
            inputs.add(record);
        }
        return inputs;
    }

    private String historyJson() throws Exception {
        return historyJson(50);
    }

    private String historyJson(int barCount) throws Exception {
        var candles = mapper.createArrayNode();
        LocalDate first = LocalDate.parse("2025-10-01");
        for (int index = 0; index < barCount; index++) {
            candles.add(mapper.createObjectNode()
                .put("trade_date", first.plusDays(index).toString())
                .put("open", "100")
                .put("high", "100")
                .put("low", "100")
                .put("close", "100")
                .put("volume", "100000"));
        }
        return mapper.writeValueAsString(candles);
    }

    private final class FakePublicationStore implements EquityPublicationStore {
        private final List<JsonNode> inputs;
        private final List<JsonNode> writtenRows = new ArrayList<>();
        private String activeHash;
        private String stagedHash;
        private String stagedPublication;
        private String activatedPublication;
        private JsonNode stagedStats;
        private EquityPublicationStore.InputCoverage inputCoverage;
        private int stagedTotalSymbols = -1;
        private int expectedRows = -1;
        private int writeCalls;
        private int loadCalls;
        private boolean valid = true;
        private boolean omitLastRecordOnWrite;
        private boolean failDuringWrite;

        private FakePublicationStore(JsonNode input) {
            this(List.of(input));
        }

        private FakePublicationStore(List<JsonNode> inputs) {
            List<JsonNode> copiedInputs = new ArrayList<>(inputs.size());
            for (JsonNode input : inputs) {
                copiedInputs.add(input.deepCopy());
            }
            copiedInputs.sort(Comparator.comparing(this::instrumentKey));
            this.inputs = List.copyOf(copiedInputs);
            this.inputCoverage = new EquityPublicationStore.InputCoverage(inputs.size(), 0);
        }

        @Override
        public EquityPublicationStore.InputCoverage loadInputCoverage() {
            return inputCoverage;
        }

        @Override
        public List<JsonNode> loadInputsAfter(String cursor, int limit) {
            loadCalls++;
            List<JsonNode> page = new ArrayList<>();
            for (JsonNode input : inputs) {
                if (!cursor.isEmpty() && instrumentKey(input).compareTo(cursor) <= 0) {
                    continue;
                }
                page.add(input.deepCopy());
                if (page.size() == limit) {
                    break;
                }
            }
            return List.copyOf(page);
        }

        @Override
        public JsonNode loadMarketRegime() {
            return mapper.createObjectNode()
                .put("close", 100.0)
                .put("dma_200", 90.0);
        }

        @Override
        public String activeContentHash(String universeKey) {
            return activeHash;
        }

        @Override
        public void createStagingPublication(
            String universeKey,
            String publicationId,
            int totalSymbols,
            String contentHash,
            JsonNode stats
        ) {
            stagedPublication = publicationId;
            stagedHash = contentHash;
            stagedTotalSymbols = totalSymbols;
            stagedStats = stats.deepCopy();
        }

        @Override
        public void writeRows(String universeKey, String publicationId, List<JsonNode> rows) {
            writeCalls++;
            writtenRows.clear();
            int rowsToPersist = failDuringWrite
                ? rows.size() / 2
                : omitLastRecordOnWrite ? Math.max(0, rows.size() - 1) : rows.size();
            for (int index = 0; index < rowsToPersist; index++) {
                writtenRows.add(rows.get(index).deepCopy());
            }
            if (failDuringWrite) {
                throw new IllegalStateException("synthetic mid-batch persistence failure");
            }
        }

        @Override
        public boolean validate(String universeKey, String publicationId, int expectedRows) {
            this.expectedRows = expectedRows;
            return valid && writtenRows.size() == expectedRows;
        }

        @Override
        public void activate(
            String universeKey,
            String publicationId,
            String leaseKey,
            String leaseOwner
        ) {
            activatedPublication = publicationId;
            activeHash = stagedHash;
        }

        @Override
        public void rollback(
            String universeKey,
            String publicationId,
            String leaseKey,
            String leaseOwner
        ) {
            activatedPublication = publicationId;
        }

        private String instrumentKey(JsonNode row) {
            return row.path("instrument_key").asText("");
        }
    }

    private static final class FakePipelineStore implements MarketDataPipelineStore {
        private final Instant completedAt;
        private int checkpointReads;
        private String catalogSourceVersion = "UPSTOX_NSE_FO_MASTER_V1";
        private Instant quoteCompletedAt;
        private String quoteSourceVersion;
        private Instant targetedQuoteCompletedAt;
        private String targetedQuoteSourceVersion;
        private String targetedQuoteBaseSourceVersion;
        private String targetedQuoteBaseCompletedAt;
        private String targetedQuoteCheckpointStatus = "SUCCEEDED";
        private List<String> targetedQuoteInstrumentKeys = List.of();
        private boolean changeAfterInitialChecks;
        private MarketDataPipelineDataset staleDataset;
        private MarketDataPipelineDataset runningDataset;
        private String historyAttestationSourceVersion;
        private JsonNode historyAttestationCheckpoint;

        private FakePipelineStore(Instant completedAt) {
            this.completedAt = completedAt;
        }

        @Override
        public List<MarketDataInstrument> loadInstrumentsAfter(String cursor, int limit) {
            return List.of();
        }

        @Override
        public JsonNode loadCheckpoint(String source, MarketDataPipelineDataset dataset) {
            if (source.equals(HISTORY_ATTESTATION_SOURCE)) {
                return historyAttestationCheckpoint;
            }
            if (source.equals(MarketDataPipelineStore.TARGETED_EQUITY_QUOTES_SOURCE)) {
                if (targetedQuoteCompletedAt == null) {
                    return null;
                }
                ObjectNode checkpoint = new ObjectMapper().createObjectNode()
                    .put("running", false)
                    .put("completed_at", targetedQuoteCompletedAt.toString())
                    .put(
                        "base_quote_completed_at",
                        targetedQuoteBaseCompletedAt == null
                            ? quoteCompletedAt.toString()
                            : targetedQuoteBaseCompletedAt
                    )
                    .put(
                        "base_source_version",
                        targetedQuoteBaseSourceVersion == null
                            ? quoteVersion()
                            : targetedQuoteBaseSourceVersion
                    );
                ArrayNode keys = checkpoint.putArray("instrument_keys");
                targetedQuoteInstrumentKeys.forEach(keys::add);
                return checkpoint;
            }
            ObjectNode checkpoint = new ObjectMapper().createObjectNode();
            boolean running = dataset == runningDataset;
            checkpoint.put("running", running);
            checkpointReads++;
            Duration staleBy = switch (dataset) {
                case EQUITY_HISTORY -> Duration.ofDays(2);
                case EQUITY_FUNDAMENTALS -> Duration.ofDays(8);
                default -> Duration.ofHours(2);
            };
            Instant value = dataset == MarketDataPipelineDataset.EQUITY_QUOTES
                && quoteCompletedAt != null
                ? quoteCompletedAt
                : completedAt;
            if (staleDataset == dataset) {
                value = completedAt.minus(staleBy);
            }
            value = changeAfterInitialChecks && checkpointReads > 4
                ? completedAt.plusSeconds(60)
                : value;
            if (!running) {
                checkpoint.put("completed_at", value.toString());
            }
            return checkpoint;
        }

        @Override
        public String loadCheckpointSourceVersion(
            String source,
            MarketDataPipelineDataset dataset
        ) {
            if (source.equals(HISTORY_ATTESTATION_SOURCE)) {
                return historyAttestationSourceVersion;
            }
            if (source.equals(MarketDataPipelineStore.TARGETED_EQUITY_QUOTES_SOURCE)) {
                return targetedQuoteSourceVersion == null
                    ? quoteVersion()
                    : targetedQuoteSourceVersion;
            }
            if (dataset == MarketDataPipelineDataset.EQUITY_QUOTES) {
                if (quoteSourceVersion != null) {
                    return quoteSourceVersion;
                }
                return quoteVersion();
            }
            return catalogSourceVersion;
        }

        private String quoteVersion() {
            Instant value = staleDataset == MarketDataPipelineDataset.EQUITY_QUOTES
                ? completedAt.minus(Duration.ofHours(2))
                : quoteCompletedAt == null ? completedAt : quoteCompletedAt;
            return changeAfterInitialChecks && checkpointReads > 4
                ? completedAt.plusSeconds(60).toString()
                : value.toString();
        }

        @Override
        public String loadCheckpointStatus(
            String source,
            MarketDataPipelineDataset dataset
        ) {
            if (source.equals(HISTORY_ATTESTATION_SOURCE)) {
                return historyAttestationCheckpoint == null ? null : "SUCCEEDED";
            }
            if (source.equals(MarketDataPipelineStore.TARGETED_EQUITY_QUOTES_SOURCE)) {
                return targetedQuoteCompletedAt == null
                    ? null
                    : targetedQuoteCheckpointStatus;
            }
            if (dataset == runningDataset) {
                return "RUNNING";
            }
            if (dataset == staleDataset && dataset == MarketDataPipelineDataset.EQUITY_HISTORY) {
                return "FAILED";
            }
            return "SUCCEEDED";
        }

        @Override
        public Map<String, JsonNode> loadHistories(String source, List<String> keys) {
            return Map.of();
        }

        @Override
        public HistorySourceSummary summarizeHistorySource(String source) {
            return new HistorySourceSummary(0, 0);
        }

        @Override
        public int upsert(
            MarketDataPipelineDataset dataset,
            String source,
            List<MarketDataPipelineRecord> records
        ) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void saveCheckpoint(
            String source,
            MarketDataPipelineDataset dataset,
            String status,
            JsonNode checkpoint,
            String sourceVersion,
            String contentHash
        ) {
            throw new UnsupportedOperationException();
        }
    }
}
