package com.investiq.brokers.controller;

import com.investiq.brokers.model.BrokerConnectionInitiation;
import com.investiq.brokers.model.BrokerDescriptor;
import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerOAuthCallbackResult;
import com.investiq.brokers.model.BrokerSyncResponse;
import com.investiq.brokers.service.BrokerAdapterRegistry;
import com.investiq.brokers.service.BrokerIntegrationService;
import com.investiq.brokers.service.BrokerOAuthService;
import com.investiq.security.AuthenticatedOwnerResolver;
import com.investiq.shared.dto.ApiResponse;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/brokers")
public class BrokerController {
    private final BrokerAdapterRegistry adapters;
    private final BrokerOAuthService oauth;
    private final BrokerIntegrationService integration;
    private final AuthenticatedOwnerResolver owners;

    public BrokerController(
        BrokerAdapterRegistry adapters,
        BrokerOAuthService oauth,
        BrokerIntegrationService integration,
        AuthenticatedOwnerResolver owners
    ) {
        this.adapters = adapters;
        this.oauth = oauth;
        this.integration = integration;
        this.owners = owners;
    }

    @GetMapping
    public ApiResponse<List<BrokerDescriptor>> list() {
        return ApiResponse.success(adapters.descriptors());
    }

    @PostMapping("/{broker}/connect")
    public ApiResponse<BrokerConnectionInitiation> connect(
        @PathVariable BrokerId broker,
        Authentication authentication
    ) {
        return ApiResponse.success(oauth.initiate(broker, owners.resolve(authentication)));
    }

    @GetMapping("/{broker}/oauth/callback")
    public ApiResponse<BrokerOAuthCallbackResult> callback(
        @PathVariable BrokerId broker,
        @RequestParam(required = false) String state,
        @RequestParam(required = false) String code,
        @RequestParam(required = false) String error,
        Authentication authentication
    ) {
        return ApiResponse.success(
            oauth.complete(broker, owners.resolve(authentication), state, code, error)
        );
    }

    @PostMapping("/{broker}/sync")
    public ApiResponse<BrokerSyncResponse> sync(
        @PathVariable BrokerId broker,
        Authentication authentication
    ) {
        return ApiResponse.success(integration.sync(owners.resolve(authentication), broker));
    }
}
