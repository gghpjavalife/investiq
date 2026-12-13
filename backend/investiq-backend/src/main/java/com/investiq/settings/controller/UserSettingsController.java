package com.investiq.settings.controller;

import com.investiq.security.AuthenticatedOwnerResolver;
import com.investiq.shared.dto.ApiResponse;
import com.investiq.settings.model.UserProfileSettingsRequest;
import com.investiq.settings.model.UserProfileSettingsResponse;
import com.investiq.settings.model.UserProfileSettingsStatus;
import com.investiq.settings.service.UserProfileSettingsService;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/settings/profile")
public class UserSettingsController {
    private final UserProfileSettingsService profiles;
    private final AuthenticatedOwnerResolver owners;

    public UserSettingsController(
        UserProfileSettingsService profiles,
        AuthenticatedOwnerResolver owners
    ) {
        this.profiles = profiles;
        this.owners = owners;
    }

    @GetMapping
    public ApiResponse<UserProfileSettingsResponse> load(Authentication authentication) {
        return ApiResponse.success(profiles.load(owners.resolveScope(authentication)));
    }

    @PutMapping
    public ApiResponse<UserProfileSettingsStatus> save(
        @RequestBody UserProfileSettingsRequest request,
        Authentication authentication
    ) {
        return ApiResponse.success(profiles.save(
            owners.resolveScope(authentication),
            request
        ));
    }
}
