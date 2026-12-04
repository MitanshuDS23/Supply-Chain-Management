package com.example.common.security;

import com.example.common.web.ErrorBody;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.firewall.RequestRejectedHandler;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Security setup of every servlet service: checks each request's JWT (JwtAuthenticationFilter), turns on
 * method security for @PreAuthorize(Authz.X), answers 401 and 403 with JSON and sets up CORS. Spring Boot loads
 * it because it is listed in META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports.
 * The annotations here and in the other auto-configuration classes:
 * - @ConditionalOnMissingBean: only if the service has not defined such a bean itself
 * - @ConditionalOnClass: only when that library (Feign, Kafka, Tomcat) is on the classpath
 * - @ConditionalOnWebApplication(SERVLET): only in Spring MVC services, not in the reactive api-gateway
 * - proxyBeanMethods = false: no proxy; one is only needed when a bean method calls another
 */
@AutoConfiguration(before = UserDetailsServiceAutoConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(JwtProperties.class)
@EnableMethodSecurity
public class SecurityAutoConfiguration {

    /** Paths that never need a token. Services add their own with security.public-paths. */
    private static final List<String> ALWAYS_PUBLIC = List.of("/actuator/health/**", "/actuator/info", "/error");

    @Bean
    @ConditionalOnMissingBean
    public JwtService jwtService(JwtProperties properties) {
        return new JwtService(properties);
    }

    @Bean
    @ConditionalOnMissingBean
    public JwtAuthenticationFilter jwtAuthenticationFilter(JwtService jwtService, Environment env) {
        return new JwtAuthenticationFilter(jwtService, env.getProperty("spring.application.name"));
    }

    /** Prevents Spring Boot from creating the default in-memory user with a generated password. */
    @Bean
    @ConditionalOnMissingBean
    public UserDetailsService noopUserDetailsService() {
        return username -> {
            throw new UsernameNotFoundException(username);
        };
    }

    /** Spring Security's firewall rejects odd or malicious URLs ("//", "/../", encoded slashes): answer with JSON. */
    @Bean
    @ConditionalOnMissingBean(RequestRejectedHandler.class)
    public RequestRejectedHandler jsonRequestRejectedHandler(ObjectMapper objectMapper) {
        return (request, response, exception) -> writeError(response, objectMapper, HttpStatus.BAD_REQUEST,
                "Malformed request URL", request.getRequestURI());
    }

    @Bean
    @ConditionalOnMissingBean(SecurityFilterChain.class)
    public SecurityFilterChain scmSecurityFilterChain(HttpSecurity http, JwtAuthenticationFilter jwtFilter,
            JwtProperties properties, ObjectMapper objectMapper) throws Exception {
        List<String> publicPaths = new ArrayList<>(ALWAYS_PUBLIC);
        publicPaths.addAll(properties.getPublicPaths());
        String[] publicPathPatterns = publicPaths.toArray(new String[0]);

        // no CSRF check: it protects cookie logins, these services use a Bearer token
        http.csrf(csrf -> csrf.disable());
        // which web sites may call the API from a browser
        http.cors(cors -> cors.configurationSource(corsConfigurationSource(properties)));
        // no HTTP session: every request brings its own token
        http.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
        // no HTTP Basic and no login form
        http.httpBasic(basic -> basic.disable());
        http.formLogin(form -> form.disable());
        // CORS preflight (OPTIONS) and the public paths need no token; everything else does
        http.authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                .requestMatchers(publicPathPatterns).permitAll()
                .anyRequest().authenticated());
        // JSON answers for 401 (no valid token) and 403 (not allowed)
        http.exceptionHandling(errors -> errors
                .authenticationEntryPoint(unauthorizedHandler(objectMapper))
                .accessDeniedHandler(forbiddenHandler(objectMapper)));
        // check the JWT early, just before where Spring Security's (disabled) login filter would run
        http.addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    /** 401: no token was sent, or JwtAuthenticationFilter rejected the token. */
    private static AuthenticationEntryPoint unauthorizedHandler(ObjectMapper objectMapper) {
        return (request, response, exception) -> {
            String message;
            if (tokenWasRejected(request)) {
                message = "Invalid or expired token";
            } else {
                message = "Authentication required: send 'Authorization: Bearer <token>'";
            }
            response.setHeader("WWW-Authenticate", "Bearer");
            writeError(response, objectMapper, HttpStatus.UNAUTHORIZED, message, request.getRequestURI());
        };
    }

    private static boolean tokenWasRejected(HttpServletRequest request) {
        return request.getAttribute(JwtAuthenticationFilter.JWT_ERROR_ATTRIBUTE) != null;
    }

    /** 403: the caller is logged in but is not allowed to make the request. */
    private static AccessDeniedHandler forbiddenHandler(ObjectMapper objectMapper) {
        return (request, response, exception) -> writeError(response, objectMapper, HttpStatus.FORBIDDEN,
                "You do not have permission to perform this action", request.getRequestURI());
    }

    private CorsConfigurationSource corsConfigurationSource(JwtProperties properties) {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(properties.getCors().getAllowedOrigins());
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setExposedHeaders(List.of("Authorization", "X-Request-Id"));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    /** Writes the common JSON error body straight to the response (used where no controller is involved). */
    private static void writeError(HttpServletResponse response, ObjectMapper mapper, HttpStatus status,
            String message, String path) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        mapper.writeValue(response.getOutputStream(),
                ErrorBody.withRequestId(status.value(), status.getReasonPhrase(), message, path));
    }

    /** Adds the Authorization header to Feign calls; only in services that have Feign. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "feign.RequestInterceptor")
    public static class FeignAuthConfiguration {

        @Bean
        @ConditionalOnMissingBean(FeignAuthForwardingInterceptor.class)
        public FeignAuthForwardingInterceptor feignAuthForwardingInterceptor(JwtService jwtService, Environment env) {
            return new FeignAuthForwardingInterceptor(jwtService, env.getProperty("spring.application.name", "service"));
        }
    }
}
