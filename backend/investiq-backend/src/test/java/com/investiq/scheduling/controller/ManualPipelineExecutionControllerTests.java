package com.investiq.scheduling.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.investiq.marketdata.service.EquitySummaryPublicationService;
import com.investiq.marketdata.service.MarketDataPipelineService;
import com.investiq.scheduling.service.InMemoryJobExecutionRepository;
import com.investiq.scheduling.service.JobExecutionCoordinator;
import com.investiq.scheduling.service.ManualPipelineExecutionService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ManualPipelineExecutionControllerTests {
    private static final String OPERATOR_TOKEN =
        "synthetic-operator-token-for-controller-tests";

    private final MarketDataPipelineService pipeline =
        mock(MarketDataPipelineService.class);
    private final EquitySummaryPublicationService publication =
        mock(EquitySummaryPublicationService.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        MockEnvironment environment = new MockEnvironment()
            .withProperty("investiq.scheduling.manual.enabled", "true");
        environment.setActiveProfiles("local");
        JobExecutionCoordinator coordinator = new JobExecutionCoordinator(
            repository,
            Clock.fixed(Instant.parse("2026-01-06T12:00:00Z"), ZoneOffset.UTC),
            false,
            "Asia/Kolkata",
            0,
            environment
        );
        ManualPipelineExecutionService service = new ManualPipelineExecutionService(
            coordinator,
            pipeline,
            publication,
            repository,
            environment,
            OPERATOR_TOKEN,
            false,
            "turso"
        );
        mockMvc = MockMvcBuilders.standaloneSetup(
            new ManualPipelineExecutionController(service)
        ).build();
    }

    @Test
    void endpointRejectsMissingOperatorToken() throws Exception {
        mockMvc.perform(post("/api/v1/scheduling/manual-pipeline")
                .contentType("application/json")
                .content("""
                    {
                      "runId": "c7897812-f69f-4d05-bd01-aa619ed6d5f7",
                      "jobKeys": ["instrument-catalog-sync"]
                    }
                    """))
            .andExpect(status().isForbidden());
    }

    @Test
    void endpointAcceptsAuthorizedOneShotRequest() throws Exception {
        mockMvc.perform(post("/api/v1/scheduling/manual-pipeline")
                .header(ManualPipelineExecutionService.OPERATOR_HEADER, OPERATOR_TOKEN)
                .contentType("application/json")
                .content("""
                    {
                      "runId": "c7897812-f69f-4d05-bd01-aa619ed6d5f7",
                      "jobKeys": ["instrument-catalog-sync"]
                    }
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.schedulingEnabled").value(false))
            .andExpect(jsonPath("$.data.jobs[0].jobKey").value("instrument-catalog-sync"))
            .andExpect(jsonPath("$.data.jobs[0].status").value("SUCCEEDED"));

        verify(pipeline).executeScheduled("instrument-catalog-sync");
    }

    @Test
    void historyBackfillDryRunRouteRequiresOperatorTokenAndReturnsPlan() throws Exception {
        var fromDate = java.time.LocalDate.parse("2025-12-03");
        var toDate = java.time.LocalDate.parse("2025-12-08");
        when(pipeline.dryRunHistoryBackfill(
            fromDate,
            toDate,
            java.util.List.of("NSE_EQ|INE000000001")
        )).thenReturn(new MarketDataPipelineService.HistoryBackfillDryRun(
            fromDate,
            toDate,
            1,
            1,
            1,
            100,
            1,
            400,
            1,
            "checkpoint-id",
            "NOT_STARTED",
            ""
        ));
        String request = """
            {
              "runId": "c7897812-f69f-4d05-bd01-aa619ed6d5f7",
              "fromDate": "2025-12-03",
              "toDate": "2025-12-08",
              "instrumentKeys": ["NSE_EQ|INE000000001"],
              "confirmed": false
            }
            """;

        mockMvc.perform(post("/api/v1/scheduling/manual-history-backfill/dry-run")
                .contentType("application/json")
                .content(request))
            .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/scheduling/manual-history-backfill/dry-run")
                .header(ManualPipelineExecutionService.OPERATOR_HEADER, OPERATOR_TOKEN)
                .contentType("application/json")
                .content(request))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.selectedInstrumentCount").value(1))
            .andExpect(jsonPath("$.data.estimatedProviderRequests").value(1))
            .andExpect(jsonPath("$.data.checkpointIdentity").value("checkpoint-id"));

        verify(pipeline).dryRunHistoryBackfill(
            fromDate,
            toDate,
            java.util.List.of("NSE_EQ|INE000000001")
        );
    }

    private static final class DurableMemoryRepository
        extends InMemoryJobExecutionRepository {
        @Override
        public boolean supportsCrossProcessLeases() {
            return true;
        }
    }
}
