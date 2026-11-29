package com.example.common.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;

import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Issues and validates HS256 JWTs. One shared secret across the platform. */
public class JwtService {

    public static final String ROLES_CLAIM = "roles";
    public static final String EMAIL_CLAIM = "email";
    public static final String SUPPLIER_ID_CLAIM = "supplierId";

    private static final int MIN_SECRET_BYTES = 32;

    private final JwtProperties.Jwt props;
    private final Key key;

    /** @throws IllegalStateException if the secret is missing or shorter than 32 bytes (the service must not start) */
    public JwtService(JwtProperties properties) {
        this.props = properties.getJwt();
        String secret = props.getSecret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("security.jwt.secret is not configured: set the JWT_SECRET environment "
                    + "variable (or add it to the .env file, see .env.example)");
        }
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("security.jwt.secret (JWT_SECRET) must be at least 32 bytes (256 bits), got "
                    + bytes.length);
        }
        this.key = Keys.hmacShaKeyFor(bytes);
    }

    // ---------------------------------------------------------------- issuing tokens

    /** Token for a logged-in user. */
    public String generateToken(String username, String email, Collection<String> roles) {
        return build(username, email, roles, props.getExpirationMs(), Map.of());
    }

    /** Token for a logged-in user with extra claims (for example the supplierId of a supplier account). */
    public String generateToken(String username, String email, Collection<String> roles, Map<String, Object> extra) {
        return build(username, email, roles, props.getExpirationMs(), extra);
    }

    /**
     * Short-lived SERVICE token without an audience. Services reject it (see {@link #parse(String, String)});
     * use {@link #generateServiceToken(String, String)} for real calls.
     */
    public String generateServiceToken(String serviceName) {
        return generateServiceToken(serviceName, null);
    }

    /**
     * Short-lived token a service uses to call {@code audience} (the target's spring.application.name)
     * with its own identity. The audience stops a token handed to one service from being replayed
     * against another.
     */
    public String generateServiceToken(String serviceName, String audience) {
        Map<String, Object> extra = Map.of();
        if (audience != null && !audience.isBlank()) {
            extra = Map.of(Claims.AUDIENCE, audience.toLowerCase(Locale.ROOT));
        }
        return build(serviceName, null, List.of(Roles.SERVICE), props.getServiceTokenExpirationMs(), extra);
    }

    public long getExpirationMs() {
        return props.getExpirationMs();
    }

    private String build(String subject, String email, Collection<String> roles, long ttlMs, Map<String, Object> extra) {
        long now = System.currentTimeMillis();
        JwtBuilder builder = Jwts.builder()
                .setId(UUID.randomUUID().toString())
                .setIssuer(props.getIssuer())
                .setSubject(subject)
                .setIssuedAt(new Date(now))
                .setExpiration(new Date(now + ttlMs))
                .claim(ROLES_CLAIM, List.copyOf(roles));
        if (email != null) {
            builder.claim(EMAIL_CLAIM, email);
        }
        extra.forEach(builder::claim);
        return builder.signWith(key, SignatureAlgorithm.HS256).compact();
    }

    // ---------------------------------------------------------------- reading tokens

    /** @throws JwtException if the token is malformed, expired or signed with another key. */
    public AuthUser parse(String token) {
        return toUser(claims(token));
    }

    /**
     * Like {@link #parse(String)}, and additionally requires a SERVICE token to name {@code serviceName}
     * as its audience. {@code serviceName == null} skips the audience check.
     *
     * @throws JwtException if the token is invalid or a SERVICE token was issued for another service
     */
    public AuthUser parse(String token, String serviceName) {
        Claims claims = claims(token);
        AuthUser user = toUser(claims);
        if (serviceName != null && user.hasRole(Roles.SERVICE)) {
            String audience = claims.getAudience();
            if (audience == null || !audience.equalsIgnoreCase(serviceName)) {
                throw new JwtException("Service token was not issued for " + serviceName);
            }
        }
        return user;
    }

    /** Checks the signature, the expiry and the issuer, and returns the token's content. */
    private Claims claims(String token) {
        return Jwts.parserBuilder()
                .setSigningKey(key)
                .requireIssuer(props.getIssuer())
                .build()
                .parseClaimsJws(token)
                .getBody();
    }

    private static AuthUser toUser(Claims claims) {
        List<String> roles = List.of();
        if (claims.get(ROLES_CLAIM) instanceof Collection<?> roleClaim) {
            roles = roleClaim.stream().map(String::valueOf).toList();
        }
        return new AuthUser(claims.getSubject(), claims.get(EMAIL_CLAIM, String.class), roles,
                claims.get(SUPPLIER_ID_CLAIM, String.class));
    }
}
