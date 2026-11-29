package com.example.common.security;

import feign.RequestInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;

/**
 * Opt-in Feign configuration for internal system calls that must run with the calling
 * service's own identity (role SERVICE) instead of the end user's token, e.g. an order placed by a
 * CUSTOMER reserving stock in inventory-service. The calling service authorizes the user at its
 * own boundary first.
 *
 * <pre>
 * &#64;FeignClient(name = "inventory-service", configuration = ServiceAuthFeignConfiguration.class)
 * </pre>
 *
 * Deliberately NOT annotated with {@code @Configuration} so it only applies to clients that name it.
 */
public class ServiceAuthFeignConfiguration {

    @Bean
    public RequestInterceptor serviceTokenRequestInterceptor(JwtService jwtService, Environment env) {
        String serviceName = env.getProperty("spring.application.name", "service");
        return template -> {
            template.removeHeader(HttpHeaders.AUTHORIZATION);
            template.header(HttpHeaders.AUTHORIZATION, JwtAuthenticationFilter.BEARER
                    + jwtService.generateServiceToken(serviceName, FeignAuthForwardingInterceptor.targetName(template)));
        };
    }
}
