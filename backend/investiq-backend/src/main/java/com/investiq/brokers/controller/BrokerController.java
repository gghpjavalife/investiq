package com.investiq.brokers.controller;

import com.investiq.brokers.model.BrokerConnectionInitiation;
import com.investiq.brokers.model.BrokerConnectRequest;
import com.investiq.brokers.model.BrokerConnectionStatusInfo;
import com.investiq.brokers.model.BrokerConfigurationRequest;
import com.investiq.brokers.model.BrokerConfigurationStatus;
import com.investiq.brokers.model.BrokerDescriptor;
import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerOAuthCallbackResult;
import com.investiq.brokers.model.BrokerSyncResponse;
import com.investiq.brokers.service.BrokerAdapterRegistry;
import com.investiq.brokers.service.BrokerIntegrationService;
import com.investiq.brokers.service.BrokerConfigurationService;
import com.investiq.brokers.service.BrokerOAuthService;
import com.investiq.security.AuthenticatedOwnerResolver;
import com.investiq.shared.dto.ApiResponse;
import java.util.List;
import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.util.UriComponentsBuilder;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/v1/brokers")
public class BrokerController {
    private final BrokerAdapterRegistry adapters;
    private final BrokerOAuthService oauth;
    private final BrokerConfigurationService configuration;
    private final BrokerIntegrationService integration;
    private final AuthenticatedOwnerResolver owners;
    private final String frontendReturnUri;

    public BrokerController(
        BrokerAdapterRegistry adapters,
        BrokerOAuthService oauth,
        BrokerConfigurationService configuration,
        BrokerIntegrationService integration,
        AuthenticatedOwnerResolver owners,
        @Value("${investiq.brokers.oauth.frontend-return-uri:http://localhost:4200/dashboard}")
        String frontendReturnUri
    ) {
        this.adapters = adapters;
        this.oauth = oauth;
        this.configuration = configuration;
        this.integration = integration;
        this.owners = owners;
        this.frontendReturnUri = frontendReturnUri;
    }

    @GetMapping
    public ApiResponse<List<BrokerDescriptor>> list(Authentication authentication) {
        var owner = owners.resolveScope(authentication);
        List<BrokerDescriptor> descriptors = adapters.descriptors().stream()
            .map(descriptor -> {
                BrokerConnectionStatusInfo status = oauth.connectionStatus(owner, descriptor.id());
                BrokerConfigurationStatus configurationStatus =
                    configuration.status(owner, descriptor.id());
                return new BrokerDescriptor(
                    descriptor.id(),
                    descriptor.displayName(),
                    descriptor.authMethod(),
                    descriptor.capabilities(),
                    status.status(),
                    status.message(),
                    configurationStatus.configured(),
                    configurationStatus.credentialStorageAvailable(),
                    oauth.authorizationConfigured(owner, descriptor.id())
                );
            })
            .toList();
        return ApiResponse.success(descriptors);
    }

    @GetMapping("/configuration")
    public ApiResponse<List<BrokerConfigurationStatus>> configurationStatus(
        Authentication authentication
    ) {
        return ApiResponse.success(configuration.statuses(owners.resolveScope(authentication)));
    }

    @PutMapping("/{broker}/configuration")
    public ApiResponse<BrokerConfigurationStatus> saveConfiguration(
        @PathVariable BrokerId broker,
        @RequestBody BrokerConfigurationRequest request,
        Authentication authentication
    ) {
        return ApiResponse.success(configuration.save(
            owners.resolveScope(authentication),
            broker,
            request
        ));
    }

    @DeleteMapping("/{broker}/configuration")
    public ApiResponse<BrokerConfigurationStatus> removeConfiguration(
        @PathVariable BrokerId broker,
        Authentication authentication
    ) {
        return ApiResponse.success(configuration.remove(
            owners.resolveScope(authentication),
            broker
        ));
    }

    @DeleteMapping("/configuration")
    public ApiResponse<List<BrokerConfigurationStatus>> withdrawConfigurationConsent(
        Authentication authentication
    ) {
        return ApiResponse.success(
            configuration.withdrawConsent(owners.resolveScope(authentication))
        );
    }

    @PostMapping("/{broker}/connect")
    public ApiResponse<BrokerConnectionInitiation> connect(
        @PathVariable BrokerId broker,
        @Valid @RequestBody BrokerConnectRequest request,
        Authentication authentication
    ) {
        var owner = owners.resolveScope(authentication);
        integration.clearAccountIdentity(owner, broker);
        return ApiResponse.success(oauth.initiate(
            broker,
            owner,
            request.consentToStoreCredentials()
        ));
    }

    @GetMapping("/{broker}/oauth/callback")
    public ResponseEntity<Void> callback(
        @PathVariable BrokerId broker,
        @RequestParam(required = false) String state,
        @RequestParam(required = false) String code,
        @RequestParam(required = false, name = "request_token") String requestToken,
        @RequestParam(required = false, name = "tokenId") String tokenId,
        @RequestParam(required = false) String error,
        @RequestParam(required = false) String status,
        Authentication authentication
    ) {
        BrokerOAuthCallbackResult result = oauth.complete(
            broker,
            owners.resolveScope(authentication),
            state,
            code,
            requestToken,
            tokenId,
            error,
            status
        );
        URI destination = UriComponentsBuilder.fromUriString(frontendReturnUri)
            .queryParam("broker", broker.name())
            .queryParam(
                "brokerConnection",
                result.status() == BrokerOAuthCallbackResult.CallbackStatus.CONNECTED
                    ? "connected"
                    : "error"
            )
            .build()
            .encode()
            .toUri();
        return ResponseEntity.status(HttpStatus.SEE_OTHER).location(destination).build();
    }

    @DeleteMapping("/{broker}")
    public ApiResponse<BrokerConnectionStatusInfo> disconnect(
        @PathVariable BrokerId broker,
        Authentication authentication
    ) {
        var owner = owners.resolveScope(authentication);
        BrokerConnectionStatusInfo result = oauth.disconnect(owner, broker);
        integration.clearAccountIdentity(owner, broker);
        return ApiResponse.success(result);
    }

    @PostMapping("/{broker}/sync")
    public ApiResponse<BrokerSyncResponse> sync(
        @PathVariable BrokerId broker,
        Authentication authentication
    ) {
        return ApiResponse.success(integration.sync(owners.resolveScope(authentication), broker));
    }
}
