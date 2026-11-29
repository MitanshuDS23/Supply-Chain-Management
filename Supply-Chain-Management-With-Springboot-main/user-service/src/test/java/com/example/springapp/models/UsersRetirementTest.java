package com.example.springapp.models;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** SEC-1: deleting an account retires the row in place; nothing ever brings a retired row back to life. */
class UsersRetirementTest {

    private static final Instant AT = Instant.parse("2026-11-16T10:00:00Z");

    @Test
    void retireKeepsTheUsernameAndMakesTheAccountUnusable() {
        Users u = new Users("bob", "Bob", "bob@scm.local", "$2a$10$hash", Role.SUPPLIER);
        u.setSupplierId("SUP-1001");
        u.setFailedLoginAttempts(4);
        u.setLockedUntil(AT.plusSeconds(60));

        u.retire(AT, "unusable-hash");

        assertThat(u.getId()).isEqualTo("bob");
        assertThat(u.retired()).isTrue();
        assertThat(u.getDeletedAt()).isEqualTo(AT);
        assertThat(u.active()).isFalse();
        assertThat(u.getPassword()).isEqualTo("unusable-hash");
        assertThat(u.getEmail()).matches("deleted\\+[0-9a-f-]{36}@invalid");
        assertThat(u.getSupplierId()).isNull();
        assertThat(u.getFailedLoginAttempts()).isZero();
        assertThat(u.getLockedUntil()).isNull();
        assertThat(u.getFullName()).isEqualTo("Bob");
    }

    @Test
    void liveRowsAreNotRetired() {
        assertThat(new Users("bob", "Bob", "bob@scm.local", "hash", Role.CUSTOMER).retired()).isFalse();
    }

    /** The save callback fills a missing active flag: never with true for a retired row. */
    @Test
    void theSaveCallbackNeverReActivatesARetiredRow() {
        Users retired = new Users("old", "Old", "old@scm.local", "hash", Role.CUSTOMER);
        retired.retire(AT, "unusable-hash");
        retired.setIsActive(null);
        Users live = new Users("new", "New", "new@scm.local", "hash", Role.CUSTOMER);
        live.setIsActive(null);

        retired.beforeSave();
        live.beforeSave();

        assertThat(retired.getIsActive()).isFalse();
        assertThat(live.getIsActive()).isTrue();
    }
}
