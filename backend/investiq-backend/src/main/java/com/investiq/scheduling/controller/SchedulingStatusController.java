package com.investiq.scheduling.controller;

import com.investiq.scheduling.model.SchedulerStatusResponse;
import com.investiq.scheduling.service.JobExecutionCoordinator;
import com.investiq.shared.dto.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/scheduling")
public class SchedulingStatusController {
    private final JobExecutionCoordinator coordinator;

    public SchedulingStatusController(JobExecutionCoordinator coordinator) {
        this.coordinator = coordinator;
    }

    @GetMapping("/jobs")
    public ApiResponse<SchedulerStatusResponse> jobs() {
        return ApiResponse.success(coordinator.status());
    }
}
