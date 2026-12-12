package com.investiq.notifications.controller;

import com.investiq.notifications.dto.MarketExitEvaluationRequest;
import com.investiq.notifications.dto.MarketExitEvaluationResponse;
import com.investiq.notifications.dto.NotificationConfigurationResponse;
import com.investiq.notifications.service.NotificationService;
import com.investiq.shared.dto.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationController {
    private final NotificationService notificationService;

    public NotificationController(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @GetMapping("/configuration")
    public ApiResponse<NotificationConfigurationResponse> configuration() {
        return ApiResponse.success(notificationService.configuration());
    }

    @PostMapping("/market-exit/evaluate")
    public ApiResponse<MarketExitEvaluationResponse> evaluateMarketExit(
        @Valid @RequestBody MarketExitEvaluationRequest request
    ) {
        return ApiResponse.success(notificationService.evaluateMarketExit(request));
    }
}
