package com.investiq.portfolio.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.investiq.portfolio.service.TursoResearchProperties;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.Test;

class TursoReadOnlyExecutionTests {
    @Test
    void rejectsWritesBeforeSendingAnyHttpRequest() {
        HttpClient httpClient = mock(HttpClient.class);
        TursoResearchProperties properties = readOnlyProperties();
        HttpTursoResearchRepository repository = new HttpTursoResearchRepository(
            properties,
            new ObjectMapper(),
            httpClient
        );

        assertThatThrownBy(() -> repository.executeScheduledJobStatement(
            "INSERT INTO investiq_job_executions VALUES ('x')",
            List.of()
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("read-only mode");

        assertThatThrownBy(() -> repository.executeMigrationStatement(
            "BEGIN",
            List.of()
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("read-only mode");
        verifyNoInteractions(httpClient);
    }

    @Test
    void permitsSelectThroughTheExistingHttpClient() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn(
            "{\"results\":[{\"type\":\"ok\",\"response\":{\"result\":{"
                + "\"cols\":[{\"name\":\"1\"}],"
                + "\"rows\":[[{\"type\":\"integer\",\"value\":\"1\"}]]"
                + "}}},{\"type\":\"ok\"}]}"
        );
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenReturn(response);
        HttpTursoResearchRepository repository = new HttpTursoResearchRepository(
            readOnlyProperties(),
            new ObjectMapper(),
            httpClient
        );

        var rows = repository.executeMigrationStatement("SELECT 1", List.of());

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).path("1").asText()).isEqualTo("1");
        verify(httpClient).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }

    private TursoResearchProperties readOnlyProperties() {
        TursoResearchProperties properties = new TursoResearchProperties(
            "https://example.turso.io",
            "test-only-token",
            100
        );
        properties.setReadOnly(true);
        return properties;
    }
}
