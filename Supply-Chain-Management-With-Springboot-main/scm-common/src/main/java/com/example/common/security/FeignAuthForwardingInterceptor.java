package com.example.common.security;

import feign.RequestInterceptor;
import feign.RequestTemplate;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;

import java.util.Optional;

/**
 * Adds the "Authorization" header to service-to-service (Feign) calls:
 * <ul>
 * <li>inside a user's HTTP request, the user's own token is forwarded, so the other service applies the same
 * user's permissions;</li>
 * <li>in background work (for example a Kafka listener), or when the caller is itself a service, a short-lived
 * SERVICE token for the target service is created instead.</li>
 * </ul>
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
        // A SERVICE token is addressed to this service only (audience): never forward it, call on with our own.
        boolean callerIsService = SecurityUtils.hasRole(Roles.SERVICE);
        Optional<String> callerToken = SecurityUtils.currentToken();
        if (!callerIsService && callerToken.isPresent()) {
            return callerToken.get();
        }
        return jwtService.generateServiceToken(serviceName, targetName(template));
    }

    /** The Feign client name, i.e. the target's service id / spring.application.name (audience of SERVICE tokens). */
    static String targetName(RequestTemplate template) {
        return template.feignTarget() != null ? template.feignTarget().name() : null;
    }
}
