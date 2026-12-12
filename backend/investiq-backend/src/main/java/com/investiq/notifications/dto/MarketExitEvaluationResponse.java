package com.investiq.notifications.dto;

import com.investiq.notifications.model.NotificationDeliveryStatus;
import java.math.BigDecimal;

public record MarketExitEvaluationResponse(
    String ticker,
    BigDecimal lastTradedPrice,
    BigDecimal highWaterPrice,
    BigDecimal dailyAtr,
    BigDecimal riskBoundary,
    boolean alertTriggered,
    NotificationDeliveryStatus deliveryStatus
) {
}
