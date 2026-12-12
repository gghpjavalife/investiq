package com.investiq.portfolio.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;

public record PortfolioRequest(
    @NotEmpty List<@Valid HoldingRequest> holdings
) {
}
