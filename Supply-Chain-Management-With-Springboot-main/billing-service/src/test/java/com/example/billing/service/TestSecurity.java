package com.example.billing.service;

import com.example.common.security.AuthUser;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;

public final class TestSecurity {

    private TestSecurity() {
    }

    /** A user without a supplierId claim (a SUPPLIER logged in this way is unlinked). */
    public static void login(String username, String... roles) {
        login(new AuthUser(username, null, List.of(roles)));
    }

    /** A SUPPLIER account an administrator linked to supplier record {@code supplierId}. */
    public static void loginSupplier(String username, String supplierId) {
        login(new AuthUser(username, null, List.of("SUPPLIER"), supplierId));
    }

    private static void login(AuthUser user) {
        var authorities = user.roles().stream().map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList();
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(user, "token", authorities));
    }

    public static void clear() {
        SecurityContextHolder.clearContext();
    }
}
