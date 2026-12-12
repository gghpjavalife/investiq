package com.investiq.notifications.model;

public record NotificationMessage(
    String ticker,
    String title,
    String body
) {
}
