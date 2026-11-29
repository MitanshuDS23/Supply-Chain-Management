package com.example.springapp.service;

import com.example.common.security.AuthUser;
import com.example.common.security.JwtProperties;
import com.example.common.security.JwtService;
import com.example.springapp.config.BootstrapAdmin;
import com.example.springapp.models.Role;
import com.example.springapp.models.Users;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

final class TestFixtures {

    /** Low cost factor keeps the tests fast; the production bean uses the default (10). */
    static final PasswordService PASSWORDS = new PasswordService(new BCryptPasswordEncoder(4));
    static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");
    static final Duration LOCKOUT = Duration.ofMinutes(5);
    static final BootstrapAdmin BOOTSTRAP_ADMIN = new BootstrapAdmin("admin", "admin@scm.local", "Admin@123");

    private TestFixtures() {
    }

    static JwtService jwtService() {
        return new JwtService(testJwtProperties());
    }

    static LoginLockout lockout(Clock clock) {
        return new LoginLockout(5, LOCKOUT, clock);
    }

    static Users user(String id, Role role, String rawPassword, boolean active) {
        Users u = new Users(id, id + " name", id + "@scm.local", PASSWORDS.hash(rawPassword), role);
        u.setIsActive(active);
        return u;
    }

    /** What a fresh read of a row returns: an independent copy (version is not copied). */
    static Users copy(Users row) {
        Users c = new Users(row.getId(), row.getFullName(), row.getEmail(), row.getPassword(), null);
        c.setRole(row.getRole());
        c.setType(row.getType());
        c.setIsActive(row.getIsActive());
        c.setCreatedAt(row.getCreatedAt());
        c.setLastLoginAt(row.getLastLoginAt());
        c.setSupplierId(row.getSupplierId());
        c.setFailedLoginAttempts(row.getFailedLoginAttempts());
        c.setLockedUntil(row.getLockedUntil());
        c.setDeletedAt(row.getDeletedAt());
        return c;
    }

    static AuthUser caller(String username, String... roles) {
        return new AuthUser(username, username + "@scm.local", List.of(roles));
    }

    /** A clock the test moves forward. */
    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** JWT settings with a test-only secret (production code has no default secret). */
    static com.example.common.security.JwtProperties testJwtProperties() {
        com.example.common.security.JwtProperties props = new com.example.common.security.JwtProperties();
        props.getJwt().setSecret("test-only-jwt-secret-for-unit-tests-0123456789");
        return props;
    }
}
