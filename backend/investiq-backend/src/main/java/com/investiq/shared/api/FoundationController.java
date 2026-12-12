package com.investiq.shared.api;

import com.investiq.shared.dto.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/foundation")
public class FoundationController {
    @GetMapping("/status")
    public ApiResponse<Map<String, String>> status() {
        return ApiResponse.success(Map.of("status", "available"));
    }

    @PostMapping("/validation")
    public ApiResponse<Map<String, String>> validation(
        @Valid @RequestBody ValidationRequest request
    ) {
        return ApiResponse.success(Map.of("value", request.value()));
    }

    public record ValidationRequest(@NotBlank String value) {
    }
}
