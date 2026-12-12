package com.investiq.notifications.service;

import com.investiq.notifications.model.NotificationChannel;
import com.investiq.notifications.model.NotificationDeliveryStatus;
import com.investiq.notifications.model.NotificationMessage;
import org.springframework.stereotype.Component;

@Component
public class DisabledNotificationDeliveryProvider implements NotificationDeliveryProvider {
    @Override
    public NotificationDeliveryStatus status(NotificationChannel channel) {
        return channel == NotificationChannel.IN_APP
            ? NotificationDeliveryStatus.LOCAL_ONLY
            : NotificationDeliveryStatus.DISABLED;
    }

    @Override
    public NotificationDeliveryStatus deliver(
        NotificationChannel channel,
        NotificationMessage message
    ) {
        return channel == NotificationChannel.IN_APP
            ? NotificationDeliveryStatus.LOCAL_ONLY
            : NotificationDeliveryStatus.DISABLED;
    }
}
