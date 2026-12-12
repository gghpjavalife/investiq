package com.investiq.notifications.dto;

import com.investiq.notifications.model.NotificationChannel;
import com.investiq.notifications.model.NotificationDeliveryStatus;

public record NotificationChannelConfiguration(
    NotificationChannel channel,
    NotificationDeliveryStatus status,
    String description
) {
}
