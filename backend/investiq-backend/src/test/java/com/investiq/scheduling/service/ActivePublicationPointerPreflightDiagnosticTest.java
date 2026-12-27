package com.investiq.scheduling.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.investiq.marketdata.persistence.EquityPublicationStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(
    properties = {
        "investiq.scheduling.enabled=false",
        "investiq.migration.enabled=false",
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=none"
    }
)
@ActiveProfiles("local")
class ActivePublicationPointerPreflightDiagnosticTest {
    @Autowired
    private EquityPublicationStore publicationStore;

    @Test
    void selectsCurrentReadyPublicationPointer() {
        JsonNode active = publicationStore.loadActivePublication("ALL_NSE_BSE");

        assertThat(active).isNotNull();
        assertThat(active.path("status").asText()).isEqualTo("READY");
        assertThat(active.path("publication_id").asText()).isNotBlank();
        System.out.println(
            "READ_ONLY_PUBLICATION_POINTER status=" + active.path("status").asText()
                + " publicationId=" + active.path("publication_id").asText()
                + " totalSymbols=" + active.path("total_symbols").asInt()
                + " contentHash=" + active.path("content_hash").asText()
        );
    }
}
