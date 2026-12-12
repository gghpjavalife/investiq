package com.investiq.notifications.service;

import com.investiq.notifications.dto.MarketExitEvaluationRequest;
import com.investiq.notifications.dto.MarketExitEvaluationResponse;
import com.investiq.notifications.dto.NotificationChannelConfiguration;
import com.investiq.notifications.dto.NotificationConfigurationResponse;
import com.investiq.notifications.model.NotificationChannel;
import com.investiq.notifications.model.NotificationDeliveryStatus;
import com.investiq.risk.model.MarketExitAssessment;
import com.investiq.risk.service.RiskAssessmentService;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;

@Service
public class NotificationService {
    private final RiskAssessmentService riskService;
    private final NotificationDeliveryProvider deliveryProvider;

    public NotificationService(
        RiskAssessmentService riskService,
        NotificationDeliveryProvider deliveryProvider
    ) {
        this.riskService = riskService;
        this.deliveryProvider = deliveryProvider;
    }

    public NotificationConfigurationResponse configuration() {
        List<NotificationChannelConfiguration> channels = Arrays.stream(
            NotificationChannel.values()
        ).map(channel -> new NotificationChannelConfiguration(
            channel,
            deliveryProvider.status(channel),
            description(channel)
        )).toList();
        return new NotificationConfigurationResponse(channels);
    }

    public MarketExitEvaluationResponse evaluateMarketExit(
        MarketExitEvaluationRequest request
    ) {
        String ticker = request.ticker().trim().toUpperCase(Locale.ROOT);
        MarketExitAssessment assessment = riskService.assessMarketExit(
            request.previousHighWater(),
            request.lastTradedPrice(),
            request.dailyAtr()
        );
        return new MarketExitEvaluationResponse(
            ticker,
            request.lastTradedPrice(),
            assessment.highWaterPrice(),
            request.dailyAtr(),
            assessment.riskBoundary(),
            assessment.alertTriggered(),
            assessment.alertTriggered()
                ? NotificationDeliveryStatus.NOT_SENT
                : NotificationDeliveryStatus.NOT_APPLICABLE
        );
    }

    private String description(NotificationChannel channel) {
        return switch (channel) {
            case IN_APP -> "Session-only presentation; no external delivery.";
            case EMAIL -> "Disabled until provider security and configuration are validated.";
            case WHATSAPP -> "Disabled until provider security and configuration are validated.";
        };
    }
}
