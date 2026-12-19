package com.investiq.equities.dto;

import com.investiq.equities.service.JevEligibilityPolicy;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record JevEligibilitySettingsRequest(
    @NotNull Boolean enableMinLastPrice,
    @NotNull @DecimalMin("0.0") Double minLastPrice,
    @NotNull Boolean enableMaxSpreadPct,
    @NotNull @DecimalMin("0.0") Double maxSpreadPct,
    @NotNull Boolean enableMinDailyVolume,
    @NotNull @Min(0) Integer minDailyVolume,
    @NotNull Boolean enableMinAdxTrend,
    @NotNull @DecimalMin("0.0") Double minAdxTrend,
    @NotNull Boolean enableMaxChoppinessIndex,
    @NotNull @DecimalMin("0.0") Double maxChoppinessIndex,
    @NotNull Boolean enableMinPiotroskiScore,
    @NotNull @Min(0) Integer minPiotroskiScore,
    @NotNull Boolean enableMinAltmanZScore,
    @NotNull @DecimalMin("0.0") Double minAltmanZScore,
    @NotNull Boolean enableMaxPromoterPledgePct,
    @NotNull @DecimalMin("0.0") Double maxPromoterPledgePct,
    @NotNull @Min(50) Integer minHistoryBars
) {
    public JevEligibilityPolicy.Settings toPolicySettings() {
        return new JevEligibilityPolicy.Settings(
            enableMinLastPrice,
            minLastPrice,
            enableMaxSpreadPct,
            maxSpreadPct,
            enableMinDailyVolume,
            minDailyVolume,
            enableMinAdxTrend,
            minAdxTrend,
            enableMaxChoppinessIndex,
            maxChoppinessIndex,
            enableMinPiotroskiScore,
            minPiotroskiScore,
            enableMinAltmanZScore,
            minAltmanZScore,
            enableMaxPromoterPledgePct,
            maxPromoterPledgePct,
            minHistoryBars
        );
    }

    public static JevEligibilitySettingsRequest defaults() {
        JevEligibilityPolicy.Settings settings = JevEligibilityPolicy.Settings.defaults();
        return new JevEligibilitySettingsRequest(
            settings.enableMinLastPrice(),
            settings.minLastPrice(),
            settings.enableMaxSpreadPct(),
            settings.maxSpreadPct(),
            settings.enableMinDailyVolume(),
            (int) settings.minDailyVolume(),
            settings.enableMinAdxTrend(),
            settings.minAdxTrend(),
            settings.enableMaxChoppinessIndex(),
            settings.maxChoppinessIndex(),
            settings.enableMinPiotroskiScore(),
            (int) settings.minPiotroskiScore(),
            settings.enableMinAltmanZScore(),
            settings.minAltmanZScore(),
            settings.enableMaxPromoterPledgePct(),
            settings.maxPromoterPledgePct(),
            settings.minHistoryBars()
        );
    }
}
