package com.example.springapp.service;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static com.example.springapp.service.TestFixtures.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LoginLockoutTest {

    @Test
    void propertyValuesUseIsoOrSimpleDurations() {
        assertThat(new LoginLockout(5, "PT5M").lockEnd(NOW)).isEqualTo(NOW.plus(Duration.ofMinutes(5)));
        assertThat(new LoginLockout(5, "90s").lockEnd(NOW)).isEqualTo(NOW.plusSeconds(90));
        assertThatThrownBy(() -> new LoginLockout(5, "PT0S")).isInstanceOf(IllegalArgumentException.class);
        assertThat(new LoginLockout(0, "PT0S").enabled()).isFalse();
    }

    @Test
    void lockedOnlyBeforeLockedUntil() {
        LoginLockout lockout = new LoginLockout(5, "PT5M");
        assertThat(lockout.lockedAt(null, NOW)).isFalse();

        Instant lockedUntil = NOW.plusMillis(1500);
        assertThat(lockout.lockedAt(lockedUntil, NOW)).isTrue();
        assertThat(lockout.retryAfterSeconds(lockedUntil, NOW)).isEqualTo(2);
        assertThat(lockout.lockedAt(lockedUntil, NOW.plusMillis(1500))).isFalse();
        assertThat(lockout.retryAfterSeconds(NOW.plusMillis(1), NOW)).as("at least one second").isEqualTo(1);
    }

    @Test
    void aDisabledLockoutNeverLocks() {
        assertThat(new LoginLockout(0, "PT0S").lockedAt(NOW.plusSeconds(60), NOW)).isFalse();
    }
}
