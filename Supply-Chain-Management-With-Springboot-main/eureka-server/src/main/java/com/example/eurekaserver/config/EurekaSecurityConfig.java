package com.example.eurekaserver.config;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.actuate.autoconfigure.security.servlet.EndpointRequest;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.boot.actuate.info.InfoEndpoint;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.SecurityFilterChain;

/**
 * HTTP Basic login (EUREKA_USERNAME / EUREKA_PASSWORD) for the Eureka registry; every service sends them in its
 * Eureka URL (http://user:password@host:8761/eureka/). Only /actuator/health/** and /actuator/info are open.
 * proxyBeanMethods = false: no proxy class, which is only needed when one bean method calls another.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
public class EurekaSecurityConfig {

    static final String REALM = "eureka";

    @Bean
    public SecurityFilterChain eurekaSecurityFilterChain(HttpSecurity http) throws Exception {
        http
                // Eureka clients POST/PUT/DELETE without a CSRF token; there are no browser forms to protect.
                .csrf(csrf -> csrf.disable())
                // Clients authenticate every call (heartbeats every 30 s): no HTTP session per request.
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // EndpointRequest finds the actuator URLs from the endpoint classes.
                        .requestMatchers(EndpointRequest.to(HealthEndpoint.class, InfoEndpoint.class)).permitAll()
                        // Error pages of requests that were already authorised (e.g. 404 on the dashboard).
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .anyRequest().authenticated())
                // challenge (below) answers missing or wrong credentials.
                .httpBasic(basic -> basic.authenticationEntryPoint(EurekaSecurityConfig::challenge));
        return http.build();
    }

    /** 401 with an empty body: a Eureka client would read an error page as registry data. */
    private static void challenge(HttpServletRequest request, HttpServletResponse response,
            AuthenticationException authException) {
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"" + REALM + "\"");
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
    }
}
