package com.example.common.security;

import feign.RequestInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;

/**
 * For Feign calls made as this service (role SERVICE) instead of with the user's token, for example order-service
 * reserving stock for a customer's order (it checks the user's rights first). Add it to a client with
 * configuration = ServiceAuthFeignConfiguration.class. No @Configuration on purpose: it only applies to those clients.
 */
public class ServiceAuthFeignConfiguration {

    @Bean
    public RequestInterceptor serviceTokenRequestInterceptor(JwtService jwtService, Environment env) {
        String serviceName = env.getProperty("spring.application.name", "service");
        return template -> {
            // header() adds to an existing header instead of replacing it, so remove the old one first
            template.removeHeader(HttpHeaders.AUTHORIZATION);
            String targetService = FeignAuthForwardingInterceptor.targetName(template);
            String serviceToken = jwtService.generateServiceToken(serviceName, targetService);
            template.header(HttpHeaders.AUTHORIZATION, JwtAuthenticationFilter.BEARER + serviceToken);
        };
    }
}
