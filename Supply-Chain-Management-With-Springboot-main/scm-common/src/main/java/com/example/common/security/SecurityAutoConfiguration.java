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
 * The security setup of every servlet service. A service gets it just by depending on scm-common
 * (it is listed in {@code META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports}):
 * <ul>
 * <li>stateless JWT authentication on every request ({@link JwtAuthenticationFilter});</li>
 * <li>method security, so controllers can use {@code @PreAuthorize(Authz.X)};</li>
 * <li>JSON 401/403 responses and CORS.</li>
 * </ul>
 */
@AutoConfiguration(before = UserDetailsServiceAutoConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(JwtProperties.class)
@EnableMethodSecurity
public class SecurityAutoConfiguration {

    /** Paths that never need a token. Services add their own with {@code security.public-paths}. */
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

    /**
     * The HTTP firewall rejects non-normalised or malicious URLs (e.g. "//", "/../", encoded slashes).
     * Without a handler the request ended as an empty 200; answer with the common 400 JSON body instead.
     */
    @Bean
    @ConditionalOnMissingBean(RequestRejectedHandler.class)
    public RequestRejectedHandler jsonRequestRejectedHandler(ObjectMapper objectMapper) {
        return (request, response, exception) -> writeError(response, objectMapper, 400, "Bad Request",
                "Malformed request URL", request.getRequestURI());
    }

    @Bean
    @ConditionalOnMissingBean(SecurityFilterChain.class)
    public SecurityFilterChain scmSecurityFilterChain(HttpSecurity http, JwtAuthenticationFilter jwtFilter,
            JwtProperties properties, ObjectMapper objectMapper) throws Exception {
        List<String> publicPaths = new ArrayList<>(ALWAYS_PUBLIC);
        publicPaths.addAll(properties.getPublicPaths());

        http.csrf(csrf -> csrf.disable())
                .cors(cors -> cors.configurationSource(corsConfigurationSource(properties)))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers(publicPaths.toArray(new String[0])).permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(unauthorizedHandler(objectMapper))
                        .accessDeniedHandler(forbiddenHandler(objectMapper)))
                .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    /** 401: no token was sent, or the token was rejected by {@link JwtAuthenticationFilter}. */
    private static AuthenticationEntryPoint unauthorizedHandler(ObjectMapper objectMapper) {
        return (request, response, exception) -> {
            String message = tokenWasRejected(request)
                    ? "Invalid or expired token"
                    : "Authentication required: send 'Authorization: Bearer <token>'";
            response.setHeader("WWW-Authenticate", "Bearer");
            writeError(response, objectMapper, 401, "Unauthorized", message, request.getRequestURI());
        };
    }

    private static boolean tokenWasRejected(HttpServletRequest request) {
        return request.getAttribute(JwtAuthenticationFilter.JWT_ERROR_ATTRIBUTE) != null;
    }

    /** 403: the caller is logged in but the URL rules do not allow the request. */
    private static AccessDeniedHandler forbiddenHandler(ObjectMapper objectMapper) {
        return (request, response, exception) -> writeError(response, objectMapper, 403, "Forbidden",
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
    private static void writeError(HttpServletResponse response, ObjectMapper mapper, int status, String error,
            String message, String path) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        mapper.writeValue(response.getOutputStream(), ErrorBody.withRequestId(status, error, message, path));
    }

    /**
     * Adds the Authorization header to Feign calls (see {@link FeignAuthForwardingInterceptor}).
     * Only used by services that have Feign on the classpath.
     */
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
