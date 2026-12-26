package com.investiq.marketdata.persistence;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

public interface EquityPublicationStore {
    record InputCoverage(int activeInstrumentCount, int verifiedLegacyAliasCount) {
        public InputCoverage {
            if (activeInstrumentCount < 0
                || verifiedLegacyAliasCount < 0
                || verifiedLegacyAliasCount > activeInstrumentCount) {
                throw new IllegalArgumentException("Publication input coverage is invalid.");
            }
        }

        public int expectedUniqueCount() {
            return activeInstrumentCount - verifiedLegacyAliasCount;
        }
    }

    List<JsonNode> loadInputsAfter(String cursor, int limit);

    InputCoverage loadInputCoverage();

    default List<JsonNode> loadInputsAfter(
        String cursor,
        int limit,
        String snapshotVersion
    ) {
        return loadInputsAfter(cursor, limit);
    }

    JsonNode loadMarketRegime();

    default JsonNode loadMarketRegime(String version) {
        return loadMarketRegime();
    }

    String activeContentHash(String universeKey);

    void createStagingPublication(
        String universeKey,
        String publicationId,
        int totalSymbols,
        String contentHash,
        JsonNode stats
    );

    void writeRows(String universeKey, String publicationId, List<JsonNode> rows);

    boolean validate(String universeKey, String publicationId, int expectedRows);

    void activate(
        String universeKey,
        String publicationId,
        String leaseKey,
        String leaseOwner
    );

    void rollback(
        String universeKey,
        String publicationId,
        String leaseKey,
        String leaseOwner
    );

    default JsonNode loadActivePublication(String universeKey) {
        throw new UnsupportedOperationException("Published equity reads are not supported.");
    }

    default JsonNode validateActivePublication(String universeKey, String publicationId) {
        throw new UnsupportedOperationException("Published equity reads are not supported.");
    }

    default JsonNode loadPublicationHashes(String universeKey, String publicationId) {
        throw new UnsupportedOperationException("Published equity reads are not supported.");
    }

    default JsonNode loadSummaryPage(
        String universeKey,
        String publicationId,
        String marketUniverse,
        int limit,
        int offset,
        String sort,
        String direction,
        JsonNode filters
    ) {
        throw new UnsupportedOperationException("Published equity reads are not supported.");
    }

    default JsonNode loadSummaryCandidates(
        String universeKey,
        String publicationId,
        String marketUniverse,
        String sort,
        String direction,
        JsonNode filters
    ) {
        throw new UnsupportedOperationException("Published equity reads are not supported.");
    }

    default JsonNode loadLegacySpreadGateInputs(String universeKey, String publicationId) {
        throw new UnsupportedOperationException("Published equity reads are not supported.");
    }

    default JsonNode loadSummaryDetails(
        String universeKey,
        String publicationId,
        String instrumentKey
    ) {
        throw new UnsupportedOperationException("Published equity reads are not supported.");
    }

    default JsonNode loadPublishedCatalog(String universeKey, String publicationId) {
        throw new UnsupportedOperationException("Published equity reads are not supported.");
    }

    default JsonNode loadPriorityEnrichmentCandidates(
        String universeKey,
        String publicationId,
        int limit
    ) {
        throw new UnsupportedOperationException(
            "Priority enrichment candidates are not supported."
        );
    }
}
