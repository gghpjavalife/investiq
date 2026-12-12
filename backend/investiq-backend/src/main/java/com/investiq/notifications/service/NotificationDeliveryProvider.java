package com.investiq.notifications.service;

import com.investiq.notifications.model.NotificationChannel;
import com.investiq.notifications.model.NotificationDeliveryStatus;
import com.investiq.notifications.model.NotificationMessage;

public interface NotificationDeliveryProvider {
    NotificationDeliveryStatus status(NotificationChannel channel);

    NotificationDeliveryStatus deliver(
        NotificationChannel channel,
        NotificationMessage message
    );
}
