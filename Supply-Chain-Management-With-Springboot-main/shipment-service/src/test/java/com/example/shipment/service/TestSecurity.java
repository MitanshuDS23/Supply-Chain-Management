package com.example.shipment.service;

import com.example.common.security.AuthUser;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Arrays;
import java.util.List;

final class TestSecurity {

    private TestSecurity() {
    }

    static void login(String username, String... roles) {
        AuthUser user = new AuthUser(username, null, List.of(roles));
        var authorities = Arrays.stream(roles).map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList();
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(user, "token", authorities));
    }

    static void clear() {
        SecurityContextHolder.clearContext();
    }
}
