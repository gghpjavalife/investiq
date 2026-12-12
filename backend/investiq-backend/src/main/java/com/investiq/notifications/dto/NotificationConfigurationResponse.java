package com.investiq.notifications.dto;

import java.util.List;

public record NotificationConfigurationResponse(
    List<NotificationChannelConfiguration> channels
) {
}
