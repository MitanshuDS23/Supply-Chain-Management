package com.example.common.security;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Security settings read from each service's configuration:
 * <pre>
 * security.jwt.secret=...            # required, >= 32 bytes, shared by every service (env JWT_SECRET)
 * security.jwt.expiration-ms=3600000
 * security.jwt.issuer=scm-platform
 * security.public-paths=/api/auth/login,/api/auth/signup
 * security.cors.allowed-origins=...  # env CORS_ALLOWED_ORIGINS
 * </pre>
 */
@ConfigurationProperties(prefix = "security")
@Getter
@Setter
public class JwtProperties {

    private final Jwt jwt = new Jwt();
    private final Cors cors = new Cors();
    /** Extra Ant-style paths that do not require a token (health/actuator/error are always public). */
    private List<String> publicPaths = new ArrayList<>();

    @Getter
    @Setter
    public static class Jwt {
        /** No default: must come from configuration (env JWT_SECRET). JwtService fails fast when it is missing. */
        private String secret;
        private long expirationMs = 3_600_000L;
        private long serviceTokenExpirationMs = 300_000L;
        private String issuer = "scm-platform";
    }

    @Getter
    @Setter
    public static class Cors {
        /** No default: configure with security.cors.allowed-origins (env CORS_ALLOWED_ORIGINS). Empty = no cross-origin access. */
        private List<String> allowedOrigins = new ArrayList<>();
    }
}
