package com.example.common.security;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Security settings of a service, all starting with "security." in its configuration:
 * - jwt.secret: required, at least 32 bytes, the same in every service (env JWT_SECRET)
 * - jwt.expiration-ms and jwt.service-token-expiration-ms: how long a user and a service token are valid
 * - jwt.issuer: written into every token and checked when a token is read
 * - public-paths: extra paths that need no token, for example /api/auth/login
 * - cors.allowed-origins: web sites allowed to call the API (env CORS_ALLOWED_ORIGINS)
 */
@ConfigurationProperties(prefix = "security")
@Getter
@Setter
public class JwtProperties {

    private final Jwt jwt = new Jwt();
    private final Cors cors = new Cors();
    /** The actuator health and info paths and /error are always public too. */
    private List<String> publicPaths = new ArrayList<>();

    @Getter
    @Setter
    public static class Jwt {
        /** No default: without it JwtService stops the service from starting. */
        private String secret;
        private long expirationMs = 3_600_000L; // 1 hour
        private long serviceTokenExpirationMs = 300_000L; // 5 minutes
        private String issuer = "scm-platform";
    }

    @Getter
    @Setter
    public static class Cors {
        /** No default. An empty list allows no cross-origin calls. */
        private List<String> allowedOrigins = new ArrayList<>();
    }
}
