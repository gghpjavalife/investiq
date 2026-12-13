package com.investiq.portfolio.repository;

import com.investiq.portfolio.model.HoldingResearchEnrichment;
import com.investiq.portfolio.model.HoldingResearchIdentity;
import java.util.List;
import java.util.Map;

public interface TursoResearchRepository {
    Map<String, HoldingResearchEnrichment> findForHoldings(List<String> symbols);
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
