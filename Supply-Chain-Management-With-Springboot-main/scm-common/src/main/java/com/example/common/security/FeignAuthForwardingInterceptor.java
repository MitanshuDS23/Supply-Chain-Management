package com.example.common.security;

import feign.RequestInterceptor;
import feign.RequestTemplate;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;

import java.util.Optional;

/**
 * Adds the "Authorization" header to calls to other services (Feign). Inside a user's HTTP request the
 * user's own token is forwarded, so the other service applies that user's permissions. In background work
 * (for example a Kafka listener), or when the caller is itself a service, a short-lived SERVICE token for
 * the target service is created instead.
 */
@RequiredArgsConstructor
public class FeignAuthForwardingInterceptor implements RequestInterceptor {

    private final JwtService jwtService;
    private final String serviceName;

    @Override
    public void apply(RequestTemplate template) {
        if (template.headers().containsKey(HttpHeaders.AUTHORIZATION)) {
            return;
        }
        template.header(HttpHeaders.AUTHORIZATION, JwtAuthenticationFilter.BEARER + tokenFor(template));
    }

    private String tokenFor(RequestTemplate template) {
        // A SERVICE token we received is valid for this service only, so it is never forwarded:
        // we create our own token for the target service.
        boolean callerIsService = SecurityUtils.hasRole(Roles.SERVICE);
        Optional<String> callerToken = SecurityUtils.currentToken();
        if (!callerIsService && callerToken.isPresent()) {
            return callerToken.get();
        }
        return jwtService.generateServiceToken(serviceName, targetName(template));
    }

    /** The Feign client's name, which is the target service's spring.application.name; null if it is not known. */
    static String targetName(RequestTemplate template) {
        return template.feignTarget() != null ? template.feignTarget().name() : null;
    }
}
