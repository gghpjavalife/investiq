package com.investiq.settings.dto;

import jakarta.validation.constraints.NotNull;

public record ApplicationPreferences(
    @NotNull Boolean inAppMarketExitAlertsEnabled,
    @NotNull Boolean emailAlertsEnabled,
    @NotNull Boolean whatsappAlertsEnabled
) {
}
