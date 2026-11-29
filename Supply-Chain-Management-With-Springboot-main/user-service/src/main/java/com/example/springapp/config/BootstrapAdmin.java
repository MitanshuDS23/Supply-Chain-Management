package com.example.springapp.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Locale;

import static com.example.springapp.util.TextUtils.isBlank;

/**
 * The first administrator account, read from the configuration ({@code app.admin.*}, env ADMIN_USERNAME /
 * ADMIN_EMAIL / ADMIN_PASSWORD; there are no built-in defaults). DataSeeder creates it at start-up. Nobody can
 * sign up with its username or email, in any casing.
 */
@Component
public class BootstrapAdmin {

    private final String username;
    private final String email;
    private final String password;

    public BootstrapAdmin(@Value("${app.admin.username}") String username,
            @Value("${app.admin.email}") String email,
            @Value("${app.admin.password}") String password) {
        if (isBlank(username) || isBlank(email) || isBlank(password)) {
            throw new IllegalStateException("Bootstrap admin is not configured: set ADMIN_USERNAME, ADMIN_EMAIL and "
                    + "ADMIN_PASSWORD (environment or .env file, see .env.example)");
        }
        this.username = username.trim();
        this.email = email.trim().toLowerCase(Locale.ROOT);
        this.password = password;
    }

    public String username() {
        return username;
    }

    public String email() {
        return email;
    }

    public String password() {
        return password;
    }

    public boolean isReservedUsername(String candidate) {
        return candidate != null && !username.isEmpty() && candidate.trim().equalsIgnoreCase(username);
    }

    public boolean isReservedEmail(String candidate) {
        return candidate != null && !email.isEmpty() && candidate.trim().equalsIgnoreCase(email);
    }
}
