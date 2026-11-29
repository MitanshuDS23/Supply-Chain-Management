package com.example.springapp.service;

import com.example.common.security.AuthUser;
import com.example.common.security.JwtService;
import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.ResourceNotFoundException;
import com.example.common.web.UnauthorizedException;
import com.example.springapp.config.BootstrapAdmin;
import com.example.springapp.dto.AuthResponse;
import com.example.springapp.dto.LoginRequest;
import com.example.springapp.dto.SignupRequest;
import com.example.springapp.dto.UserResponse;
import com.example.springapp.models.Role;
import com.example.springapp.models.Users;
import com.example.springapp.repositories.UsersRepo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static com.example.springapp.util.TextUtils.isBlank;

/** Signup, login (creates the JWT token) and the lookup of the logged-in user. */
@Service
@Slf4j
@RequiredArgsConstructor
public class AuthService {

    static final String BAD_CREDENTIALS = "Invalid email/username or password";
    static final String ACCOUNT_DISABLED = "Account is disabled. Please contact an administrator";
    static final String ACCOUNT_DELETED = "Account has been deleted";

    private final UsersRepo usersRepo;
    private final UsersService usersService;
    private final PasswordService passwordService;
    private final JwtService jwtService;
    private final LoginLockout lockout;
    private final BootstrapAdmin bootstrapAdmin;

    /**
     * Registers a new account. People can only sign up as CUSTOMER (the default) or SUPPLIER.
     * The username and email of the bootstrap admin are reserved: they answer 409 as if that account already
     * existed. Usernames that look like a supplier id ("SUP-...") are refused in
     * {@link UsersService#registerAccount}.
     */
    @Transactional
    public AuthResponse signup(SignupRequest req) {
        Role role = isBlank(req.getRole()) ? Role.CUSTOMER : Role.parse(req.getRole());
        if (!Role.SELF_REGISTRATION.contains(role)) {
            throw new BadRequestException("Self-registration is only allowed with role CUSTOMER or SUPPLIER");
        }
        if (bootstrapAdmin.isReservedUsername(req.getId())) {
            log.warn("Signup refused: '{}' is the reserved bootstrap admin username", req.getId());
            throw new ConflictException("Username '" + req.getId().trim() + "' is already taken");
        }
        if (bootstrapAdmin.isReservedEmail(req.getEmail())) {
            log.warn("Signup refused: the bootstrap admin email is reserved");
            String email = req.getEmail().trim().toLowerCase(Locale.ROOT);
            throw new ConflictException("Email '" + email + "' is already registered");
        }
        Users user = usersService.registerAccount(req.getId(), req.getFullName(), req.getEmail(),
                req.getPassword(), role, true);
        log.info("New {} account registered: '{}'", role, user.getId());
        return issueToken("Account created successfully", user, UserResponse.from(user));
    }

    /**
     * Logs in with email or username and returns a token.
     *
     * <p>401 for an unknown account, a deleted account, a wrong password and a disabled account. An unknown and a
     * deleted account get the same answer and take the same time as a wrong password, so the answer does not
     * tell them apart. 429 while the account is locked after too many failed attempts; the password is then not
     * checked at all.
     *
     * <p>Lockout: every attempt is counted as a failure BEFORE its password is checked (one UPDATE, see
     * {@link #reserveAttempt}), and a successful login sets the counter back to 0. So even when many logins
     * arrive at the same moment, at most {@code security.login.max-failures} passwords are checked before the
     * account is locked. A correct password for a disabled account stays counted.
     *
     * <p>This method is deliberately NOT {@code @Transactional} and never saves the user entity. It only runs
     * small UPDATE queries that each change their own columns. Saving the whole entity could overwrite a change
     * that an administrator made at the same moment (deactivation, new role, password reset), and a transaction
     * would hold a database connection while the slow BCrypt check runs.
     */
    public AuthResponse login(LoginRequest req) {
        String identifier = req.identifier();
        if (identifier == null) {
            throw new BadRequestException("Email or username is required");
        }
        String password = req.getPassword();

        Users user = findByEmailOrUsername(identifier);
        if (user == null) {
            throw unknownAccount(password, identifier, false);
        }
        if (user.retired()) {
            throw unknownAccount(password, identifier, true);
        }

        Instant now = lockout.now();
        if (lockout.enabled()) {
            reserveAttempt(user.getId(), now, password);
        }

        PasswordService.Match match = passwordService.verify(password, user.getPassword());
        if (match == PasswordService.Match.NO_MATCH) {
            // already counted by the reservation: nothing more to write
            log.warn("Failed login: wrong password for '{}'", user.getId());
            throw new UnauthorizedException(BAD_CREDENTIALS);
        }
        if (!user.active()) {
            // only someone who knows the password is told that the account is disabled
            log.warn("Failed login: account '{}' is disabled", user.getId());
            throw new UnauthorizedException(ACCOUNT_DISABLED);
        }

        if (match == PasswordService.Match.LEGACY_MATCH) {
            upgradeLegacyPassword(user, password);
        }
        if (user.getRole() == null) {
            // an account from before roles existed: store the role that its old "type" stands for
            Role role = user.effectiveRole();
            usersRepo.backfillRole(user.getId(), role, role.legacyType());
        }
        int updated = usersRepo.recordSuccessfulLogin(user.getId(), now);
        if (updated == 0) {
            // the account was deleted (retired) while its password was being checked
            log.warn("Failed login: account '{}' was deleted during the login", user.getId());
            throw new UnauthorizedException(BAD_CREDENTIALS);
        }
        log.info("User '{}' logged in", user.getId());
        return issueToken("Login successful", user, UserResponse.from(user).withLastLoginAt(now));
    }

    /** Looks the account up by email first, then by username. Returns null when there is no such account. */
    private Users findByEmailOrUsername(String identifier) {
        Optional<Users> byEmail = usersRepo.findByEmailIgnoreCase(identifier);
        if (byEmail.isPresent()) {
            return byEmail.get();
        }
        // findStoredById, not findById: findById would give back the username in the casing typed here, but the
        // response and the token must carry the username as it is stored
        return usersRepo.findStoredById(identifier).orElse(null);
    }

    /**
     * The 401 for an unknown or deleted (retired) account. It first spends the time of a real password check, so
     * the response time does not show that there is no such account.
     */
    private UnauthorizedException unknownAccount(String password, String identifier, boolean retired) {
        passwordService.simulateVerification(password);
        if (retired) {
            log.warn("Failed login: account '{}' was deleted", identifier);
        } else {
            log.warn("Failed login: unknown account '{}'", identifier);
        }
        return new UnauthorizedException(BAD_CREDENTIALS);
    }

    /**
     * Counts this attempt before its password is checked, or throws the 429 while the account is locked.
     *
     * <p>When the UPDATE changes nothing, the end of the lock is read again. Still locked: 429 with Retry-After.
     * Not locked any more (a successful login or a password reset cleared the lock in between): the UPDATE is
     * tried once more. An account that twice can neither be counted nor is locked was deleted meanwhile, and the
     * login is answered like one to an unknown account.
     */
    private void reserveAttempt(String id, Instant now, String password) {
        for (int attempt = 0; attempt < 2; attempt++) {
            int reserved = usersRepo.reserveLoginAttempt(id, now, lockout.maxFailures(), lockout.lockEnd(now));
            if (reserved > 0) {
                return;
            }
            Instant lockedUntil = usersRepo.findLockedUntil(id).orElse(null);
            if (lockout.lockedAt(lockedUntil, now)) {
                log.warn("Refused login for '{}': locked after too many failed attempts until {}", id, lockedUntil);
                throw new LoginLockedException(lockout.retryAfterSeconds(lockedUntil, now));
            }
        }
        throw unknownAccount(password, id, true);
    }

    /**
     * Old data can still hold a password as plain text. After it matched, it is replaced by its BCrypt hash. The
     * UPDATE only changes the row while it still holds the old value, so a password that was changed in the
     * meantime is never overwritten.
     */
    private void upgradeLegacyPassword(Users user, String password) {
        String hash = passwordService.hashLegacy(password);
        int updated = usersRepo.upgradeLegacyPassword(user.getId(), user.getPassword(), hash);
        if (updated > 0) {
            log.info("Migrated legacy plain-text password of '{}' to BCrypt", user.getId());
        }
    }

    /**
     * The caller's own account, with the username as it is stored. 401 once the account has been disabled or
     * deleted, so that clients throw away a token that is no longer good.
     */
    @Transactional(readOnly = true)
    public UserResponse me(AuthUser caller) {
        Users user = usersRepo.findStoredById(caller.username())
                .orElseThrow(() -> new ResourceNotFoundException("No user account for '" + caller.username() + "'"));
        if (user.retired()) {
            throw new UnauthorizedException(ACCOUNT_DELETED);
        }
        if (!user.active()) {
            throw new UnauthorizedException(ACCOUNT_DISABLED);
        }
        return UserResponse.from(user);
    }

    /** Creates the token for the user and builds the signup/login response around it. */
    private AuthResponse issueToken(String message, Users user, UserResponse userResponse) {
        Role role = userResponse.role();
        // a supplier account that is linked to a supplier record carries that supplier's id in its token
        Map<String, Object> extraClaims = Map.of();
        if (role == Role.SUPPLIER && user.getSupplierId() != null) {
            extraClaims = Map.of(JwtService.SUPPLIER_ID_CLAIM, user.getSupplierId());
        }
        String token = jwtService.generateToken(user.getId(), user.getEmail(), List.of(role.authority()),
                extraClaims);
        long expiresInSeconds = jwtService.getExpirationMs() / 1000;
        return new AuthResponse(message, token, AuthResponse.BEARER, expiresInSeconds, userResponse);
    }
}
