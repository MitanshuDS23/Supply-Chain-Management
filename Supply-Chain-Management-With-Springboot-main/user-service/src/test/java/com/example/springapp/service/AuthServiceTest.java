package com.example.springapp.service;

import com.example.common.security.AuthUser;
import com.example.common.security.JwtService;
import com.example.common.web.ApiException;
import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.ResourceNotFoundException;
import com.example.common.web.UnauthorizedException;
import com.example.springapp.dto.AuthResponse;
import com.example.springapp.dto.LoginRequest;
import com.example.springapp.dto.SignupRequest;
import com.example.springapp.models.Role;
import com.example.springapp.models.Users;
import com.example.springapp.repositories.UsersRepo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static com.example.springapp.service.TestFixtures.LOCKOUT;
import static com.example.springapp.service.TestFixtures.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock
    UsersRepo usersRepo;

    PasswordService passwords = TestFixtures.PASSWORDS;
    JwtService jwtService = TestFixtures.jwtService();
    AuthService authService;

    @BeforeEach
    void setUp() {
        authService = service(Clock.fixed(NOW, ZoneOffset.UTC), passwords);
    }

    private AuthService service(Clock clock, PasswordService passwordService) {
        UsersService usersService = new UsersService(usersRepo, passwordService);
        return new AuthService(usersRepo, usersService, passwordService, jwtService, TestFixtures.lockout(clock),
                TestFixtures.BOOTSTRAP_ADMIN);
    }

    /**
     * Makes the mocked repository behave like the users table holding {@code row} in MySQL (utf8mb4_0900_ai_ci):
     * <ul>
     * <li>the lookups match the username or e-mail in any casing and return a fresh copy that carries the STORED
     * username, as findStoredById and the derived e-mail query do;</li>
     * <li>the targeted updates change only their own columns, atomically (one statement each), as the JPQL in
     * UsersRepo does - reserveLoginAttempt reserves nothing while the row is locked or retired;</li>
     * <li>save() copies a whole entity over the row, as Hibernate's full-row UPDATE did before DATA-1.</li>
     * </ul>
     * Thread-safe, so concurrent logins see one consistent row.
     */
    private Users table(Users row) {
        lenient().when(usersRepo.findByEmailIgnoreCase(anyString()))
                .thenAnswer(inv -> read(row, r -> r.getEmail().equalsIgnoreCase(inv.getArgument(0))));
        lenient().when(usersRepo.findStoredById(anyString()))
                .thenAnswer(inv -> read(row, r -> r.getId().equalsIgnoreCase(inv.getArgument(0))));
        lenient().when(usersRepo.reserveLoginAttempt(anyString(), any(), anyInt(), any())).thenAnswer(inv -> {
            synchronized (row) {
                Instant now = inv.getArgument(1);
                int maxFailures = inv.getArgument(2);
                if (!row.getId().equalsIgnoreCase(inv.getArgument(0)) || row.getDeletedAt() != null
                        || (row.getLockedUntil() != null && row.getLockedUntil().isAfter(now))) {
                    return 0;
                }
                int attempts = (row.getFailedLoginAttempts() == null ? 0 : row.getFailedLoginAttempts()) + 1;
                if (attempts >= maxFailures) {
                    row.setLockedUntil(inv.getArgument(3));
                }
                row.setFailedLoginAttempts(attempts);
                return 1;
            }
        });
        lenient().when(usersRepo.findLockedUntil(anyString())).thenAnswer(inv -> {
            synchronized (row) {
                return row.getId().equalsIgnoreCase(inv.getArgument(0))
                        ? Optional.ofNullable(row.getLockedUntil()) : Optional.empty();
            }
        });
        lenient().when(usersRepo.recordSuccessfulLogin(anyString(), any())).thenAnswer(inv -> {
            synchronized (row) {
                if (!row.getId().equalsIgnoreCase(inv.getArgument(0)) || row.getDeletedAt() != null) {
                    return 0;
                }
                row.setLastLoginAt(inv.getArgument(1));
                row.setFailedLoginAttempts(0);
                row.setLockedUntil(null);
                return 1;
            }
        });
        lenient().when(usersRepo.save(any(Users.class))).thenAnswer(inv -> {
            synchronized (row) {
                Users stale = inv.getArgument(0);
                row.setPassword(stale.getPassword());
                row.setRole(stale.getRole());
                row.setIsActive(stale.getIsActive());
                row.setLastLoginAt(stale.getLastLoginAt());
                return stale;
            }
        });
        return row;
    }

    private static Optional<Users> read(Users row, Predicate<Users> matches) {
        synchronized (row) {
            return matches.test(row) ? Optional.of(TestFixtures.copy(row)) : Optional.empty();
        }
    }

    /** For tests that hand out one entity instance: the reservation and the success record both go through. */
    private void reservationsAndSuccessGoThrough() {
        lenient().when(usersRepo.reserveLoginAttempt(anyString(), any(), anyInt(), any())).thenReturn(1);
        lenient().when(usersRepo.recordSuccessfulLogin(anyString(), any())).thenReturn(1);
    }

    private LoginRequest login(String identifier, String password) {
        return new LoginRequest(identifier, null, password);
    }

    // ------------------------------------------------------------------ login

    @Test
    void loginWithEmailReturnsBearerTokenAndRecordsTheLoginWithATargetedUpdate() {
        Users row = table(TestFixtures.user("alice", Role.MANAGER, "Secret@123", true));

        AuthResponse res = authService.login(new LoginRequest("alice@scm.local", null, "Secret@123"));

        assertThat(res.message()).isEqualTo("Login successful");
        assertThat(res.tokenType()).isEqualTo("Bearer");
        assertThat(res.expiresIn()).isEqualTo(3600);
        assertThat(res.user().id()).isEqualTo("alice");
        assertThat(res.user().role()).isEqualTo(Role.MANAGER);
        assertThat(res.user().lastLoginAt()).isEqualTo(NOW);
        AuthUser parsed = jwtService.parse(res.token());
        assertThat(parsed.username()).isEqualTo("alice");
        assertThat(parsed.email()).isEqualTo("alice@scm.local");
        assertThat(parsed.roles()).containsExactly("MANAGER");
        verify(usersRepo).reserveLoginAttempt("alice", NOW, 5, NOW.plus(LOCKOUT));
        verify(usersRepo).recordSuccessfulLogin("alice", NOW);
        verify(usersRepo, never()).save(any());
        verify(usersRepo, never()).saveAndFlush(any());
        assertThat(row.getLastLoginAt()).isEqualTo(NOW);
        assertThat(row.getFailedLoginAttempts()).as("the reserved attempt is cleared by the success").isZero();
    }

    /** DATA-1: login reads the row, verifies BCrypt, then writes only lockout/last-login columns. */
    @Test
    void loginNeverWritesTheWholeRowSoAConcurrentAdminChangeSurvives() {
        Users row = table(TestFixtures.user("bob", Role.MANAGER, "Secret@123", true));
        String resetHash = passwords.hash("Reset@1234");
        // An administrator deactivates, demotes and resets bob right after the login read the row.
        doAnswer(inv -> {
            Users snapshot = TestFixtures.copy(row);
            row.setIsActive(false);
            row.setRole(Role.CUSTOMER);
            row.setPassword(resetHash);
            return Optional.of(snapshot);
        }).when(usersRepo).findStoredById("bob");

        authService.login(login("bob", "Secret@123"));

        assertThat(row.getIsActive()).isFalse();
        assertThat(row.getRole()).isEqualTo(Role.CUSTOMER);
        assertThat(row.getType()).isEqualTo("customer");
        assertThat(row.getPassword()).isEqualTo(resetHash);
        assertThat(row.getLastLoginAt()).isEqualTo(NOW);
        verify(usersRepo).findByEmailIgnoreCase("bob");
        verify(usersRepo).findStoredById("bob");
        verify(usersRepo).reserveLoginAttempt("bob", NOW, 5, NOW.plus(LOCKOUT));
        verify(usersRepo).recordSuccessfulLogin("bob", NOW);
        verifyNoMoreInteractions(usersRepo); // no save(), saveAndFlush() or any other write
    }

    /** P1: whatever casing is typed, the response and the token subject carry the username as stored. */
    @Test
    void loginTypedInAnotherCasingIssuesTheStoredUsername() {
        table(TestFixtures.user("bob", Role.CUSTOMER, "Secret@123", true));

        for (String typed : List.of("BOB", "Bob", "bOb")) {
            AuthResponse res = authService.login(login(typed, "Secret@123"));

            assertThat(res.user().id()).as(typed).isEqualTo("bob");
            assertThat(jwtService.parse(res.token()).username()).as(typed).isEqualTo("bob");
            assertThat(jwtService.parse(res.token()).partyId()).as(typed).isEqualTo("bob");
        }
        verify(usersRepo, times(3)).reserveLoginAttempt("bob", NOW, 5, NOW.plus(LOCKOUT));
        verify(usersRepo, times(3)).recordSuccessfulLogin("bob", NOW);
        verify(usersRepo, never()).findById(anyString());
    }

    @Test
    void supplierLoginCarriesTheLinkedSupplierIdClaim() {
        Users sam = TestFixtures.user("sam", Role.SUPPLIER, "Secret@123", true);
        sam.setSupplierId("SUP-1001");
        table(sam);

        AuthResponse res = authService.login(new LoginRequest(null, "sam", "Secret@123"));

        AuthUser parsed = jwtService.parse(res.token());
        assertThat(parsed.supplierId()).isEqualTo("SUP-1001");
        assertThat(parsed.partyId()).isEqualTo("SUP-1001");
        assertThat(res.user().supplierId()).isEqualTo("SUP-1001");
    }

    @Test
    void nonSupplierTokensCarryNoSupplierId() {
        table(TestFixtures.user("alice", Role.MANAGER, "Secret@123", true));

        AuthUser parsed = jwtService.parse(authService.login(new LoginRequest("alice@scm.local", null, "Secret@123")).token());

        assertThat(parsed.supplierId()).isNull();
        assertThat(parsed.partyId()).isEqualTo("alice");
    }

    @Test
    void loginEmailFieldMayHoldAUsername() {
        table(TestFixtures.user("bob", Role.CUSTOMER, "Secret@123", true));

        AuthResponse res = authService.login(new LoginRequest("bob", null, "Secret@123"));

        assertThat(res.user().id()).isEqualTo("bob");
        verify(usersRepo).findByEmailIgnoreCase("bob");
        verify(usersRepo).findStoredById("bob");
    }

    @Test
    void loginAcceptsUsernameField() {
        table(TestFixtures.user("bob", Role.CUSTOMER, "Secret@123", true));

        assertThat(authService.login(new LoginRequest(null, "bob", "Secret@123")).token()).isNotBlank();
    }

    @Test
    void loginWithWrongPasswordIs401AndCountsTheFailureBeforeCheckingIt() {
        Users row = table(TestFixtures.user("alice", Role.MANAGER, "Secret@123", true));

        assertThatThrownBy(() -> authService.login(new LoginRequest("alice", null, "wrong-password")))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessage(AuthService.BAD_CREDENTIALS)
                .extracting(e -> ((ApiException) e).getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(usersRepo).reserveLoginAttempt("alice", NOW, 5, NOW.plus(LOCKOUT));
        verify(usersRepo, never()).recordSuccessfulLogin(anyString(), any());
        verify(usersRepo, never()).save(any());
        assertThat(row.getFailedLoginAttempts()).isEqualTo(1);
        assertThat(row.getLockedUntil()).isNull();
        assertThat(row.getLastLoginAt()).isNull();
    }

    @Test
    void loginWithUnknownAccountIs401WithSameMessage() {
        when(usersRepo.findByEmailIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(usersRepo.findStoredById(anyString())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.login(new LoginRequest("ghost", null, "Secret@123")))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessage(AuthService.BAD_CREDENTIALS);
    }

    /** The disabled state is revealed only to someone who knows the password; the attempt stays counted. */
    @Test
    void loginToDisabledAccountIs401AndTheAttemptStaysCounted() {
        Users row = table(TestFixtures.user("carol", Role.CUSTOMER, "Secret@123", false));

        assertThatThrownBy(() -> authService.login(new LoginRequest("carol", null, "Secret@123")))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessage(AuthService.ACCOUNT_DISABLED);
        verify(usersRepo).findByEmailIgnoreCase("carol");
        verify(usersRepo).findStoredById("carol");
        verify(usersRepo).reserveLoginAttempt("carol", NOW, 5, NOW.plus(LOCKOUT));
        verifyNoMoreInteractions(usersRepo);
        assertThat(row.getFailedLoginAttempts()).isEqualTo(1);
    }

    @Test
    void legacyPlainTextPasswordIsAcceptedAndRehashedByGuardedTargetedUpdates() {
        Users legacy = new Users("legacy", "Legacy User", "legacy@scm.local", "plainpass1", null);
        legacy.setType("supplier");
        when(usersRepo.findByEmailIgnoreCase("legacy")).thenReturn(Optional.empty());
        when(usersRepo.findStoredById("legacy")).thenReturn(Optional.of(legacy));
        when(usersRepo.upgradeLegacyPassword(eq("legacy"), eq("plainpass1"), anyString())).thenReturn(1);
        reservationsAndSuccessGoThrough();

        AuthResponse res = authService.login(new LoginRequest("legacy", null, "plainpass1"));

        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        // guarded by the stored plain-text value, so a password changed meanwhile is never overwritten
        verify(usersRepo).upgradeLegacyPassword(eq("legacy"), eq("plainpass1"), hash.capture());
        assertThat(PasswordService.isBcryptHash(hash.getValue())).isTrue();
        assertThat(passwords.verify("plainpass1", hash.getValue())).isEqualTo(PasswordService.Match.MATCH);
        verify(usersRepo).backfillRole("legacy", Role.SUPPLIER, "supplier");
        verify(usersRepo).recordSuccessfulLogin("legacy", NOW);
        verify(usersRepo, never()).save(any());
        assertThat(res.user().role()).isEqualTo(Role.SUPPLIER);
        assertThat(jwtService.parse(res.token()).roles()).containsExactly("SUPPLIER");
        assertThat(legacy.getPassword()).as("entity untouched").isEqualTo("plainpass1");
        assertThat(legacy.getRole()).as("entity untouched").isNull();
    }

    @Test
    void shortLegacyPasswordStillLogsIn() {
        Users legacy = new Users("legacy", "Legacy User", "legacy@scm.local", "abc", Role.CUSTOMER);
        when(usersRepo.findByEmailIgnoreCase("legacy")).thenReturn(Optional.empty());
        when(usersRepo.findStoredById("legacy")).thenReturn(Optional.of(legacy));
        reservationsAndSuccessGoThrough();

        assertThat(authService.login(new LoginRequest("legacy", null, "abc")).token()).isNotBlank();
        verify(usersRepo).upgradeLegacyPassword(eq("legacy"), eq("abc"), anyString());
        verify(usersRepo, never()).backfillRole(anyString(), any(), anyString());
    }

    @Test
    void legacyPlainTextPasswordMismatchIsRejected() {
        Users legacy = new Users("legacy", "Legacy User", "legacy@scm.local", "plainpass1", Role.CUSTOMER);
        when(usersRepo.findByEmailIgnoreCase("legacy")).thenReturn(Optional.empty());
        when(usersRepo.findStoredById("legacy")).thenReturn(Optional.of(legacy));
        reservationsAndSuccessGoThrough();

        assertThatThrownBy(() -> authService.login(new LoginRequest("legacy", null, "plainpass2")))
                .isInstanceOf(UnauthorizedException.class);
        assertThat(legacy.getPassword()).isEqualTo("plainpass1");
        verify(usersRepo, never()).upgradeLegacyPassword(anyString(), anyString(), anyString());
    }

    @Test
    void loginWithoutIdentifierIs400() {
        assertThatThrownBy(() -> authService.login(new LoginRequest(" ", null, "Secret@123")))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void meReturnsCurrentAccountAnd401OnceDisabled() {
        Users dave = TestFixtures.user("dave", Role.FINANCE, "Secret@123", true);
        when(usersRepo.findStoredById("dave")).thenReturn(Optional.of(dave));
        AuthUser caller = TestFixtures.caller("dave", "FINANCE");

        assertThat(authService.me(caller).id()).isEqualTo("dave");

        dave.setIsActive(false);
        assertThatThrownBy(() -> authService.me(caller))
                .isInstanceOf(UnauthorizedException.class).hasMessage(AuthService.ACCOUNT_DISABLED);
    }

    /** P1: a token issued before the fix may carry another casing; /me still answers with the stored username. */
    @Test
    void meReturnsTheStoredUsernameAnd401OnceDeleted() {
        Users row = table(TestFixtures.user("dave", Role.FINANCE, "Secret@123", true));
        AuthUser oldToken = TestFixtures.caller("DAVE", "FINANCE");

        assertThat(authService.me(oldToken).id()).isEqualTo("dave");

        row.setDeletedAt(NOW);
        assertThatThrownBy(() -> authService.me(oldToken))
                .isInstanceOf(UnauthorizedException.class).hasMessage(AuthService.ACCOUNT_DELETED);
        verify(usersRepo, never()).findById(anyString());
    }

    @Test
    void meForAnUnknownAccountIs404() {
        when(usersRepo.findStoredById("order-service")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.me(TestFixtures.caller("order-service", "SERVICE")))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    // ------------------------------------------------------------------ deleted (retired) accounts (SEC-1)

    /**
     * A retired account is indistinguishable from an unknown one: 401 BAD_CREDENTIALS even with its old password,
     * the same simulated BCrypt check, no reservation (so never 429) and no write.
     */
    @Test
    void retiredAccountGets401ExactlyLikeAnUnknownAccount() {
        PasswordService spyPasswords = spy(passwords);
        AuthService auth = service(Clock.fixed(NOW, ZoneOffset.UTC), spyPasswords);
        Users row = TestFixtures.user("gone", Role.CUSTOMER, "Secret@123", true);
        row.setDeletedAt(NOW.minusSeconds(60)); // even with the old password and active flag left in place
        table(row);

        for (int i = 0; i < 8; i++) {
            for (String typed : List.of("gone", "GONE", "gone@scm.local")) {
                assertThatThrownBy(() -> auth.login(login(typed, "Secret@123")))
                        .as(typed)
                        .isInstanceOf(UnauthorizedException.class)
                        .hasMessage(AuthService.BAD_CREDENTIALS);
            }
        }

        verify(spyPasswords, times(24)).simulateVerification("Secret@123");
        verify(spyPasswords, never()).verify(anyString(), anyString());
        verify(usersRepo, never()).reserveLoginAttempt(anyString(), any(), anyInt(), any());
        verify(usersRepo, never()).recordSuccessfulLogin(anyString(), any());
        assertThat(row.getFailedLoginAttempts()).isNull();
        assertThat(row.getLockedUntil()).isNull();
    }

    @Test
    void anAccountDeletedWhileItsPasswordIsCheckedGetsNoToken() {
        PasswordService spyPasswords = spy(passwords);
        AuthService auth = service(Clock.fixed(NOW, ZoneOffset.UTC), spyPasswords);
        Users row = table(TestFixtures.user("bob", Role.CUSTOMER, "Secret@123", true));
        doAnswer(inv -> {
            row.setDeletedAt(NOW); // an administrator deletes bob during the BCrypt check
            return inv.callRealMethod();
        }).when(spyPasswords).verify(anyString(), anyString());

        assertThatThrownBy(() -> auth.login(login("bob", "Secret@123")))
                .isInstanceOf(UnauthorizedException.class).hasMessage(AuthService.BAD_CREDENTIALS);
        assertThat(row.getLastLoginAt()).isNull();
    }

    @Test
    void anAccountDeletedBeforeItsReservationGets401LikeAnUnknownOne() {
        PasswordService spyPasswords = spy(passwords);
        AuthService auth = service(Clock.fixed(NOW, ZoneOffset.UTC), spyPasswords);
        Users bob = TestFixtures.user("bob", Role.CUSTOMER, "Secret@123", true);
        when(usersRepo.findByEmailIgnoreCase("bob")).thenReturn(Optional.empty());
        when(usersRepo.findStoredById("bob")).thenReturn(Optional.of(bob)); // read just before it was retired
        when(usersRepo.reserveLoginAttempt("bob", NOW, 5, NOW.plus(LOCKOUT))).thenReturn(0);
        when(usersRepo.findLockedUntil("bob")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> auth.login(login("bob", "Secret@123")))
                .isInstanceOf(UnauthorizedException.class).hasMessage(AuthService.BAD_CREDENTIALS);
        verify(usersRepo, times(2)).reserveLoginAttempt("bob", NOW, 5, NOW.plus(LOCKOUT));
        verify(spyPasswords).simulateVerification("Secret@123");
        verify(spyPasswords, never()).verify(anyString(), anyString());
    }

    // ------------------------------------------------------------------ lockout (SEC-5)

    @Test
    void fiveConsecutiveFailuresLockTheAccountForFiveMinutes() {
        TestFixtures.MutableClock clock = new TestFixtures.MutableClock(NOW);
        AuthService auth = service(clock, passwords);
        Users row = table(TestFixtures.user("bob", Role.CUSTOMER, "Secret@123", true));

        for (int i = 1; i <= 5; i++) {
            assertThatThrownBy(() -> auth.login(login("bob", "Wrong@1234")))
                    .isInstanceOf(UnauthorizedException.class).hasMessage(AuthService.BAD_CREDENTIALS);
        }
        assertThat(row.getFailedLoginAttempts()).isEqualTo(5);
        assertThat(row.getLockedUntil()).isEqualTo(NOW.plus(LOCKOUT));

        clock.advance(Duration.ofMinutes(2));
        assertThatThrownBy(() -> auth.login(login("bob", "Secret@123")))
                .isInstanceOf(LoginLockedException.class)
                .hasMessage("Too many failed login attempts; try again later")
                .satisfies(e -> {
                    assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(((LoginLockedException) e).getRetryAfterSeconds()).isEqualTo(180);
                });
        assertThat(row.getFailedLoginAttempts()).as("attempts while locked are not counted").isEqualTo(5);

        clock.advance(Duration.ofMinutes(3)); // the lock has ended
        assertThat(auth.login(login("bob", "Secret@123")).token()).isNotBlank();
        assertThat(row.getFailedLoginAttempts()).isZero();
        assertThat(row.getLockedUntil()).isNull();
        verify(usersRepo, never()).save(any());
    }

    @Test
    void lockedAccountIsRefusedWithoutCheckingThePassword() {
        PasswordService spyPasswords = spy(passwords);
        AuthService auth = service(Clock.fixed(NOW, ZoneOffset.UTC), spyPasswords);
        Users bob = TestFixtures.user("bob", Role.CUSTOMER, "Secret@123", true);
        bob.setFailedLoginAttempts(5);
        bob.setLockedUntil(NOW.plusSeconds(1));
        table(bob);

        assertThatThrownBy(() -> auth.login(login("bob", "Secret@123")))
                .isInstanceOf(LoginLockedException.class)
                .satisfies(e -> assertThat(((LoginLockedException) e).getRetryAfterSeconds()).isEqualTo(1));

        verify(spyPasswords, never()).verify(anyString(), anyString());
        verify(usersRepo).findByEmailIgnoreCase("bob");
        verify(usersRepo).findStoredById("bob");
        verify(usersRepo).reserveLoginAttempt("bob", NOW, 5, NOW.plus(LOCKOUT));
        verify(usersRepo).findLockedUntil("bob");
        verifyNoMoreInteractions(usersRepo);
        assertThat(bob.getFailedLoginAttempts()).isEqualTo(5);
    }

    /** Retry-After comes from the lock end re-read after the refused reservation, not from the stale first read. */
    @Test
    void retryAfterUsesTheLockEndReReadAfterTheRefusedReservation() {
        Users stale = TestFixtures.user("bob", Role.CUSTOMER, "Secret@123", true); // read before the lock existed
        when(usersRepo.findByEmailIgnoreCase("bob")).thenReturn(Optional.empty());
        when(usersRepo.findStoredById("bob")).thenReturn(Optional.of(stale));
        when(usersRepo.reserveLoginAttempt("bob", NOW, 5, NOW.plus(LOCKOUT))).thenReturn(0);
        when(usersRepo.findLockedUntil("bob")).thenReturn(Optional.of(NOW.plusMillis(299_001)));

        assertThatThrownBy(() -> authService.login(login("bob", "Secret@123")))
                .isInstanceOf(LoginLockedException.class)
                .satisfies(e -> assertThat(((LoginLockedException) e).getRetryAfterSeconds()).isEqualTo(300));
    }

    /** A lock cleared between the refused reservation and the re-read (e.g. an admin reset) is retried once. */
    @Test
    void aLockClearedBetweenReservationAndReReadIsRetriedOnce() {
        Users bob = TestFixtures.user("bob", Role.CUSTOMER, "Secret@123", true);
        when(usersRepo.findByEmailIgnoreCase("bob")).thenReturn(Optional.empty());
        when(usersRepo.findStoredById("bob")).thenReturn(Optional.of(bob));
        when(usersRepo.reserveLoginAttempt("bob", NOW, 5, NOW.plus(LOCKOUT))).thenReturn(0, 1);
        when(usersRepo.findLockedUntil("bob")).thenReturn(Optional.empty());
        when(usersRepo.recordSuccessfulLogin("bob", NOW)).thenReturn(1);

        assertThat(authService.login(login("bob", "Secret@123")).user().id()).isEqualTo("bob");
        verify(usersRepo, times(2)).reserveLoginAttempt("bob", NOW, 5, NOW.plus(LOCKOUT));
    }

    @Test
    void afterTheLockEndsEachFurtherAttemptLocksAgainUntilALoginSucceeds() {
        PasswordService spyPasswords = spy(passwords);
        AuthService auth = service(Clock.fixed(NOW, ZoneOffset.UTC), spyPasswords);
        Users row = TestFixtures.user("bob", Role.CUSTOMER, "Secret@123", true);
        row.setFailedLoginAttempts(5);
        row.setLockedUntil(NOW.minusSeconds(1));
        table(row);

        assertThatThrownBy(() -> auth.login(login("bob", "Wrong@1234"))).isInstanceOf(UnauthorizedException.class);

        assertThat(row.getFailedLoginAttempts()).isEqualTo(6);
        assertThat(row.getLockedUntil()).isEqualTo(NOW.plus(LOCKOUT));
        // one password per lock window: even the right one now waits for the new lock to end
        assertThatThrownBy(() -> auth.login(login("bob", "Secret@123"))).isInstanceOf(LoginLockedException.class);
        verify(spyPasswords, times(1)).verify(anyString(), anyString());
    }

    @Test
    void aSuccessfulLoginResetsTheFailureCount() {
        Users row = table(TestFixtures.user("bob", Role.CUSTOMER, "Secret@123", true));
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> authService.login(login("bob", "Wrong@1234")))
                    .isInstanceOf(UnauthorizedException.class);
        }
        authService.login(login("bob", "Secret@123"));
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> authService.login(login("bob", "Wrong@1234")))
                    .isInstanceOf(UnauthorizedException.class);
        }

        assertThat(row.getFailedLoginAttempts()).isEqualTo(4);
        assertThat(row.getLockedUntil()).isNull();
        assertThat(authService.login(login("bob", "Secret@123")).token()).isNotBlank();
    }

    @Test
    void unknownAccountsAlwaysGet401AndAreNeverLocked() {
        when(usersRepo.findByEmailIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(usersRepo.findStoredById(anyString())).thenReturn(Optional.empty());

        for (int i = 0; i < 8; i++) {
            assertThatThrownBy(() -> authService.login(login("ghost", "Wrong@1234")))
                    .isInstanceOf(UnauthorizedException.class).hasMessage(AuthService.BAD_CREDENTIALS);
        }
        verify(usersRepo, never()).reserveLoginAttempt(anyString(), any(), anyInt(), any());
        verify(usersRepo, never()).findLockedUntil(anyString());
    }

    @Test
    void lockoutCanBeDisabled() {
        UsersService usersService = new UsersService(usersRepo, passwords);
        AuthService auth = new AuthService(usersRepo, usersService, passwords, jwtService,
                new LoginLockout(0, LOCKOUT, Clock.fixed(NOW, ZoneOffset.UTC)), TestFixtures.BOOTSTRAP_ADMIN);
        Users bob = TestFixtures.user("bob", Role.CUSTOMER, "Secret@123", true);
        bob.setLockedUntil(NOW.plusSeconds(60)); // ignored while disabled
        table(bob);

        for (int i = 0; i < 8; i++) {
            assertThatThrownBy(() -> auth.login(login("bob", "Wrong@1234"))).isInstanceOf(UnauthorizedException.class);
        }
        assertThat(auth.login(login("bob", "Secret@123")).token()).isNotBlank();
        verify(usersRepo, never()).reserveLoginAttempt(anyString(), any(), anyInt(), any());
    }

    /**
     * SEC-5 under concurrency. The attempt is reserved atomically BEFORE BCrypt, so a burst of 20 wrong passwords
     * whose checks are all still running (verify() blocks until released) reserves only 5 attempts: exactly 5
     * passwords are checked, the other 15 logins get 429 at once, and even the right password sent now gets 429.
     * Once that lock has ended, the next burst checks exactly one password. (A check-then-act lockout checks all 20.)
     */
    @Test
    void concurrentLoginsCheckAtMostMaxFailuresPasswordsPerLockWindow() throws Exception {
        TestFixtures.MutableClock clock = new TestFixtures.MutableClock(NOW);
        Users row = table(TestFixtures.user("bob", Role.CUSTOMER, "Secret@123", true));
        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        BlockingPasswords firstWindow = new BlockingPasswords();
        BlockingPasswords secondWindow = new BlockingPasswords();
        try {
            AuthService auth = service(clock, firstWindow);
            List<Future<RuntimeException>> burst = burst(pool, auth, threads, "Wrong@1234");
            awaitSettled(firstWindow, burst);

            assertThat(firstWindow.started()).as("passwords checked during the burst").isEqualTo(5);
            assertThat(row.getFailedLoginAttempts()).isEqualTo(5);
            assertThat(row.getLockedUntil()).isEqualTo(NOW.plus(LOCKOUT));
            assertThatThrownBy(() -> auth.login(login("bob", "Secret@123")))
                    .as("the right password after the 5th reservation")
                    .isInstanceOf(LoginLockedException.class);
            assertThat(firstWindow.started()).isEqualTo(5);

            firstWindow.release();
            List<RuntimeException> outcomes = outcomes(burst);
            assertThat(outcomes).filteredOn(UnauthorizedException.class::isInstance).hasSize(5);
            assertThat(outcomes).filteredOn(LoginLockedException.class::isInstance).hasSize(15);
            assertThat(row.getFailedLoginAttempts()).isEqualTo(5);

            clock.advance(LOCKOUT); // the lock has just ended
            AuthService later = service(clock, secondWindow);
            List<Future<RuntimeException>> next = burst(pool, later, threads, "Wrong@1234");
            awaitSettled(secondWindow, next);

            assertThat(secondWindow.started()).as("passwords checked right after the lock ended").isEqualTo(1);
            secondWindow.release();
            List<RuntimeException> nextOutcomes = outcomes(next);
            assertThat(nextOutcomes).filteredOn(UnauthorizedException.class::isInstance).hasSize(1);
            assertThat(nextOutcomes).filteredOn(LoginLockedException.class::isInstance).hasSize(19);
            assertThat(row.getFailedLoginAttempts()).isEqualTo(6);
            assertThat(row.getLockedUntil()).isEqualTo(NOW.plus(LOCKOUT).plus(LOCKOUT));
        } finally {
            firstWindow.release();
            secondWindow.release();
            pool.shutdownNow();
        }
    }

    /** Starts {@code threads} logins together; each future yields the exception its login threw (null = success). */
    private List<Future<RuntimeException>> burst(ExecutorService pool, AuthService auth, int threads,
            String password) {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<RuntimeException>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                try {
                    auth.login(login("bob", password));
                    return null;
                } catch (RuntimeException e) {
                    return e;
                }
            }));
        }
        start.countDown();
        return futures;
    }

    /** Waits until every login of the burst has either finished (refused) or is blocked in its password check. */
    private static void awaitSettled(BlockingPasswords passwordChecks, List<Future<RuntimeException>> burst)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (passwordChecks.started() + burst.stream().filter(Future::isDone).count() < burst.size()
                && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
    }

    private static List<RuntimeException> outcomes(List<Future<RuntimeException>> burst) throws Exception {
        List<RuntimeException> outcomes = new ArrayList<>();
        for (Future<RuntimeException> f : burst) {
            outcomes.add(f.get(10, TimeUnit.SECONDS));
        }
        return outcomes;
    }

    /** Password checks that block until released, so that the logins of a burst really overlap. */
    static final class BlockingPasswords extends PasswordService {
        private final AtomicInteger started = new AtomicInteger();
        private final CountDownLatch release = new CountDownLatch(1);

        BlockingPasswords() {
            super(new BCryptPasswordEncoder(4));
        }

        @Override
        public Match verify(String rawPassword, String stored) {
            started.incrementAndGet();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return super.verify(rawPassword, stored);
        }

        int started() {
            return started.get();
        }

        void release() {
            release.countDown();
        }
    }

    // ------------------------------------------------------------------ signup

    private SignupRequest signup(String role) {
        return new SignupRequest("newbie", "New Bie", "Newbie@Example.com", "Secret@123", role);
    }

    @Test
    void signupDefaultsToCustomerAndReturnsToken() {
        when(usersRepo.saveAndFlush(any(Users.class))).thenAnswer(inv -> inv.getArgument(0));

        AuthResponse res = authService.signup(signup(null));

        ArgumentCaptor<Users> saved = ArgumentCaptor.forClass(Users.class);
        verify(usersRepo).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getRole()).isEqualTo(Role.CUSTOMER);
        assertThat(saved.getValue().getType()).isEqualTo("customer");
        assertThat(saved.getValue().getEmail()).isEqualTo("newbie@example.com");
        assertThat(PasswordService.isBcryptHash(saved.getValue().getPassword())).isTrue();
        assertThat(res.message()).isEqualTo("Account created successfully");
        assertThat(res.user().id()).isEqualTo("newbie");
        assertThat(jwtService.parse(res.token()).username()).isEqualTo("newbie");
        assertThat(jwtService.parse(res.token()).roles()).containsExactly("CUSTOMER");
    }

    @Test
    void signupAsSupplierIsAllowedButGetsNoSupplierParty() {
        when(usersRepo.saveAndFlush(any(Users.class))).thenAnswer(inv -> inv.getArgument(0));

        AuthResponse res = authService.signup(signup("supplier"));

        assertThat(res.user().role()).isEqualTo(Role.SUPPLIER);
        assertThat(res.user().supplierId()).isNull();
        AuthUser parsed = jwtService.parse(res.token());
        assertThat(parsed.supplierId()).isNull();
        assertThat(parsed.hasParty()).as("unlinked until an admin sets supplierId").isFalse();
    }

    @Test
    void signupInTheSupplierIdNamespaceIs400() {
        for (String id : List.of("SUP-1003", "sup-1003", "Sup-acme")) {
            for (String role : java.util.Arrays.asList(null, "SUPPLIER")) {
                SignupRequest req = new SignupRequest(id, "Squatter", id + "@example.com", "Secret@123", role);
                assertThatThrownBy(() -> authService.signup(req))
                        .as(id + "/" + role)
                        .isInstanceOf(BadRequestException.class)
                        .hasMessage("Usernames starting with 'SUP-' are reserved for supplier accounts");
            }
        }
        verifyNoInteractions(usersRepo);
    }

    @Test
    void signupNamesThatOnlyLookLikeSupplierIdsAreAllowed() {
        when(usersRepo.saveAndFlush(any(Users.class))).thenAnswer(inv -> inv.getArgument(0));

        for (String id : List.of("SUP1003", "super-user", "supply_co")) {
            SignupRequest req = new SignupRequest(id, "Name", id + "@example.com", "Secret@123", null);
            assertThat(authService.signup(req).user().id()).isEqualTo(id);
        }
    }

    @Test
    void signupCannotTakeTheBootstrapAdminUsernameOrEmail() {
        for (String id : List.of("admin", "ADMIN", "Admin")) {
            SignupRequest req = new SignupRequest(id, "Mallory", "mallory@example.com", "Secret@123", null);
            assertThatThrownBy(() -> authService.signup(req))
                    .as(id)
                    .isInstanceOf(ConflictException.class)
                    .hasMessage("Username '" + id + "' is already taken");
        }
        SignupRequest byEmail = new SignupRequest("mallory", "Mallory", "Admin@SCM.local", "Secret@123", null);
        assertThatThrownBy(() -> authService.signup(byEmail))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Email 'admin@scm.local' is already registered");
        verifyNoInteractions(usersRepo);
    }

    @Test
    void signupWithPrivilegedRoleIsRejected() {
        for (String role : List.of("ADMIN", "MANAGER", "FINANCE", "WAREHOUSE_STAFF", "SERVICE")) {
            assertThatThrownBy(() -> authService.signup(signup(role)))
                    .as(role)
                    .isInstanceOf(BadRequestException.class)
                    .hasMessageContaining("CUSTOMER or SUPPLIER");
        }
        verify(usersRepo, never()).saveAndFlush(any());
    }

    @Test
    void signupWithUnknownRoleIs400() {
        assertThatThrownBy(() -> authService.signup(signup("SUPERUSER")))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void signupWithTakenUsernameIs409() {
        when(usersRepo.existsById("newbie")).thenReturn(true);

        assertThatThrownBy(() -> authService.signup(signup(null)))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("already taken");
    }

    /**
     * SEC-1: a deleted (retired) account keeps its row, so its username stays taken in any casing - the database
     * compares ids case-insensitively, as the mock does here. Its e-mail address, however, is free again.
     */
    @Test
    void signupWithTheUsernameOfADeletedAccountIs409InAnyCasing() {
        Users retired = TestFixtures.user("gone", Role.CUSTOMER, "Secret@123", true);
        retired.retire(NOW, passwords.hash("Unusable@123"));
        when(usersRepo.existsById(anyString())).thenAnswer(inv -> retired.getId().equalsIgnoreCase(inv.getArgument(0)));
        when(usersRepo.existsByEmailIgnoreCase(anyString()))
                .thenAnswer(inv -> retired.getEmail().equalsIgnoreCase(inv.getArgument(0)));
        when(usersRepo.saveAndFlush(any(Users.class))).thenAnswer(inv -> inv.getArgument(0));

        for (String id : List.of("gone", "GONE", "Gone")) {
            SignupRequest req = new SignupRequest(id, "Heir", "heir@example.com", "Secret@123", null);
            assertThatThrownBy(() -> authService.signup(req))
                    .as(id)
                    .isInstanceOf(ConflictException.class)
                    .hasMessage("Username '" + id + "' is already taken");
        }
        verify(usersRepo, never()).saveAndFlush(any());

        AuthResponse reused = authService.signup(new SignupRequest("newcomer", "New", "gone@scm.local", "Secret@123",
                null));
        assertThat(reused.user().email()).as("the deleted account's e-mail is free again").isEqualTo("gone@scm.local");
    }

    @Test
    void signupWithTakenEmailIs409() {
        when(usersRepo.existsByEmailIgnoreCase("newbie@example.com")).thenReturn(true);

        assertThatThrownBy(() -> authService.signup(signup(null)))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("already registered");
    }
}
