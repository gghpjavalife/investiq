package com.investiq.settings.controller;

import com.investiq.shared.dto.ApiResponse;
import com.investiq.settings.dto.ApplicationPreferences;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/settings")
public class SettingsController {
    @PostMapping("/preferences/validate")
    public ApiResponse<ApplicationPreferences> validatePreferences(
        @Valid @RequestBody ApplicationPreferences preferences
    ) {
        return ApiResponse.success(preferences);
    }
}
