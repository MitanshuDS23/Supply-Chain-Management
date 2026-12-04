package com.example.common.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;

/** Static helpers to read the current caller inside controllers/services. */
public final class SecurityUtils {

    private SecurityUtils() {
    }

    /** The logged-in caller, or empty when there is none (for example in a Kafka listener). */
    public static Optional<AuthUser> currentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof AuthUser user) {
            return Optional.of(user);
        }
        return Optional.empty();
    }

    /** The caller's username; "system" when there is no caller (background work) or it has no username. */
    public static String currentUsername() {
        Optional<AuthUser> user = currentUser();
        if (user.isPresent() && user.get().username() != null) {
            return user.get().username();
        }
        return "system";
    }

    public static boolean hasRole(String role) {
        Optional<AuthUser> user = currentUser();
        if (user.isEmpty()) {
            return false;
        }
        return user.get().hasRole(role);
    }

    /** ADMIN, MANAGER or SERVICE. */
    public static boolean isPrivileged() {
        Optional<AuthUser> user = currentUser();
        if (user.isEmpty()) {
            return false;
        }
        return user.get().isPrivileged();
    }

    /** The raw bearer token of the current request, if any. */
    public static Optional<String> currentToken() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getCredentials() instanceof String token && !token.isBlank()) {
            return Optional.of(token);
        }
        return Optional.empty();
    }
}
