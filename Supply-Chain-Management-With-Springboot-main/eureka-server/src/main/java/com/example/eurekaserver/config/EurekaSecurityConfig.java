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
 * Protects the Eureka registry with a username and password (HTTP Basic). They come from
 * {@code EUREKA_USERNAME} / {@code EUREKA_PASSWORD} (see application.properties) and every service sends them
 * inside its Eureka URL: {@code http://<user>:<password>@<host>:8761/eureka/}.
 * Only {@code /actuator/health/**} and {@code /actuator/info} are open, for health checks.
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
                        .requestMatchers(EndpointRequest.to(HealthEndpoint.class, InfoEndpoint.class)).permitAll()
                        // Error pages of requests that were already authorised (e.g. 404 on the dashboard).
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .anyRequest().authenticated())
                .httpBasic(basic -> basic.authenticationEntryPoint(EurekaSecurityConfig::challenge));
        return http.build();
    }

    /**
     * Answers 401 with an empty body. A Eureka client would try to read an error page as registry data, so no
     * body is sent. Browsers still show the login prompt for the dashboard.
     */
    private static void challenge(HttpServletRequest request, HttpServletResponse response,
            AuthenticationException e) {
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"" + REALM + "\"");
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
    }
}
