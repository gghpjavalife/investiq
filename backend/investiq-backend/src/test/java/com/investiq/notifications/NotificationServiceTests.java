package com.investiq.notifications;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import com.investiq.notifications.dto.MarketExitEvaluationRequest;
import com.investiq.notifications.model.NotificationChannel;
import com.investiq.notifications.model.NotificationMessage;
import com.investiq.notifications.service.DisabledNotificationDeliveryProvider;
import com.investiq.notifications.service.NotificationService;
import com.investiq.risk.service.RiskAssessmentService;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class NotificationServiceTests {
    @Test
    void evaluationAndConfigurationNeverInvokeTheDeliveryProvider() {
        var deliveryProvider = spy(new DisabledNotificationDeliveryProvider());
        var service = new NotificationService(
            new RiskAssessmentService(),
            deliveryProvider
        );

        service.configuration();
        service.evaluateMarketExit(new MarketExitEvaluationRequest(
            "ABC",
            new BigDecimal("100"),
            new BigDecimal("69"),
            new BigDecimal("10")
        ));

        verify(deliveryProvider, never()).deliver(
            any(NotificationChannel.class),
            any(NotificationMessage.class)
        );
    }
}
