package com.investiq.portfolio.repository;

import com.investiq.equities.service.JevEligibilityPolicy;
import com.investiq.portfolio.model.HoldingResearchEnrichment;
import com.investiq.portfolio.model.HoldingResearchIdentity;
import com.investiq.portfolio.model.PublishedEquityScannerCatalog;
import com.investiq.portfolio.model.PublishedEquityScannerRow;
import com.investiq.portfolio.model.PublishedEquityScannerRows;
import com.investiq.portfolio.model.CachedEquityThesis;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface TursoResearchRepository {
    Map<String, HoldingResearchEnrichment> findForHoldings(List<String> symbols);
    default PublishedEquityScannerCatalog findPublishedEquityScannerCatalog() {
        return PublishedEquityScannerCatalog.unavailable(
            "The published equity scanner source is not available."
        );
    }
    default PublishedEquityScannerRows findPublishedEquityScannerRows(
        List<String> instrumentKeys
    ) {
        return PublishedEquityScannerRows.unavailable(
            "The published equity scanner source is not available."
        );
    }
    default PublishedEquityScannerRows findPublishedEquityScannerRows(
        List<String> instrumentKeys,
        String activeAccessTokenFingerprint
    ) {
        return findPublishedEquityScannerRows(instrumentKeys);
    }
    default PublishedEquityScannerRows findPublishedEquityScannerRows(
        List<String> instrumentKeys,
        String activeAccessTokenFingerprint,
        JevEligibilityPolicy.Settings jevSettings
    ) {
        if (jevSettings == null || jevSettings.equals(JevEligibilityPolicy.Settings.defaults())) {
            return findPublishedEquityScannerRows(
                instrumentKeys,
                activeAccessTokenFingerprint
            );
        }
        return PublishedEquityScannerRows.unavailable(
            "The published equity scanner source does not support editable JEV settings."
        );
    }
    default Optional<CachedEquityThesis> findCachedEquityThesis(String thesisKey) {
        return Optional.empty();
    }
    default boolean saveCachedEquityThesis(
        String thesisKey,
        String instrumentKey,
        String thesisJson,
        long createdAtEpochSeconds
    ) {
        return false;
    }
    default Boolean tryAcquireEquityThesisLease(
        String leaseKey,
        String owner,
        long nowEpochSeconds,
        long expiresAtEpochSeconds
    ) {
        return null;
    }
    default void releaseEquityThesisLease(String leaseKey, String owner) {
    }
    default Map<String, HoldingResearchEnrichment> findForResearchIdentities(
        List<HoldingResearchIdentity> identities
    ) {
        if (identities == null) {
            return findForHoldings(List.of());
        }
        return findForHoldings(
            identities.stream()
                .map(HoldingResearchIdentity::symbol)
                .toList()
        );
    }
}
