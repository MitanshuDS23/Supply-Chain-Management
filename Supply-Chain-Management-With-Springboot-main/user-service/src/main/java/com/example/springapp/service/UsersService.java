package com.example.springapp.service;

import com.example.common.security.AuthUser;
import com.example.common.security.Roles;
import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.ForbiddenException;
import com.example.common.web.Paging;
import com.example.common.web.ResourceNotFoundException;
import com.example.springapp.dto.CreateUserRequest;
import com.example.springapp.dto.PasswordUpdateRequest;
import com.example.springapp.dto.UpdateUserRequest;
import com.example.springapp.dto.UserResponse;
import com.example.springapp.models.Role;
import com.example.springapp.models.Users;
import com.example.springapp.repositories.UserSpecifications;
import com.example.springapp.repositories.UsersRepo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

import static com.example.springapp.util.TextUtils.blankToNull;
import static com.example.springapp.util.TextUtils.isBlank;

/**
 * Business logic for user accounts: list, read, create, update, change role/status/password and delete.
 *
 * <p>Rules that go beyond the role checks on the controller:
 * <ul>
 * <li>read: your own account, or any account for MANAGER/ADMIN and for other services (SERVICE token), which
 * check that an account exists, is active and has a certain role;</li>
 * <li>update: your own name and email; only an ADMIN can also change role, status and supplier link;</li>
 * <li>password: your own with the current password; an ADMIN can reset someone else's without it;</li>
 * <li>a SERVICE token never changes an account (user administration is for people only);</li>
 * <li>an ADMIN cannot delete or deactivate their own account, and one active ADMIN always remains;</li>
 * <li>a new username must not start with "SUP-": those names are supplier ids.</li>
 * </ul>
 * Every account is loaded with {@code UsersRepo.findStoredById}, so the user JSON always carries the username as
 * it is stored, whatever casing the client typed. Deleting an account only marks it as deleted
 * ({@link Users#retire}): the username stays taken in any casing, and from then on the account is treated as if
 * it did not exist (404, not listed).
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class UsersService {

    static final int MAX_PAGE_SIZE = 100;
    /** Supplier ids look like "SUP-1001"; a username that looks like one could be taken for a supplier. */
    static final String SUPPLIER_ID_PREFIX = "SUP-";
    static final String SUPPLIER_NAMESPACE_MESSAGE = "Usernames starting with 'SUP-' are reserved for supplier accounts";
    static final String SERVICE_CANNOT_CHANGE_USERS = "Service tokens cannot change user accounts";

    private final UsersRepo usersRepo;
    private final PasswordService passwordService;

    // ------------------------------------------------------------------ queries

    /** One page of accounts sorted by username, optionally filtered by role and search text. */
    @Transactional(readOnly = true)
    public Page<UserResponse> list(String role, String search, int page, int size) {
        Role roleFilter = isBlank(role) ? null : Role.parse(role);
        Pageable pageable = Paging.of(page, size, Sort.by("id"), MAX_PAGE_SIZE);
        Specification<Users> spec = Specification.where(UserSpecifications.notRetired())
                .and(UserSpecifications.hasRole(roleFilter))
                .and(UserSpecifications.matches(search));
        return usersRepo.findAll(spec, pageable).map(UserResponse::from);
    }

    /** Your own account, MANAGER/ADMIN, or any SERVICE token (order-service checks customer accounts this way). */
    @Transactional(readOnly = true)
    public UserResponse get(AuthUser caller, String id) {
        // The permission is checked before the lookup, so other callers cannot find out which usernames exist.
        boolean mayView = isSelf(caller, id) || isManagement(caller);
        if (!mayView) {
            throw new ForbiddenException("You can only view your own account");
        }
        return UserResponse.from(find(id));
    }

    // ------------------------------------------------------------------ commands

    /** Creates an account after checking that username and email are free. Used by signup, POST /users and seeding. */
    @Transactional
    public Users registerAccount(String id, String fullName, String email, String rawPassword, Role role,
            boolean active) {
        String username = requireText(id, "Username (id) is required");
        requireAllowedUsername(username);
        String normalizedEmail = normalizeEmail(email);
        Objects.requireNonNull(role, "role");
        if (!role.assignableToUsers()) {
            throw new BadRequestException("Role SERVICE is reserved for internal service identities");
        }
        // The database compares usernames without looking at upper/lower case, and a deleted account keeps its
        // row: a username that ever existed is taken for good, in any casing.
        if (usersRepo.existsById(username)) {
            throw new ConflictException("Username '" + username + "' is already taken");
        }
        if (usersRepo.existsByEmailIgnoreCase(normalizedEmail)) {
            throw new ConflictException("Email '" + normalizedEmail + "' is already registered");
        }
        String trimmedFullName = fullName == null ? null : fullName.trim();
        String passwordHash = passwordService.hash(rawPassword);
        Users user = new Users(username, trimmedFullName, normalizedEmail, passwordHash, role);
        user.setIsActive(active);
        // saveAndFlush: when another request creates the same username at the same moment, the database error
        // (DataIntegrityViolationException, answered with 409) happens here and not later at the commit
        Users saved = usersRepo.saveAndFlush(user);
        log.info("Created user '{}' with role {}", saved.getId(), role);
        return saved;
    }

    /** POST /users: an administrator creates an account with any role except SERVICE (default CUSTOMER). */
    @Transactional
    public UserResponse create(CreateUserRequest req) {
        Role role = isBlank(req.getRole()) ? Role.CUSTOMER : Role.parseAssignable(req.getRole());
        boolean active = req.getIsActive() == null || req.getIsActive();
        String supplierId = blankToNull(req.getSupplierId());
        if (supplierId != null && role != Role.SUPPLIER) {
            throw new BadRequestException("supplierId can only be set for SUPPLIER accounts");
        }
        Users user = registerAccount(req.getId(), req.getFullName(), req.getEmail(), req.getPassword(), role, active);
        if (supplierId != null) {
            user.setSupplierId(supplierId);
        }
        return UserResponse.from(user);
    }

    /** Changes only the fields that are present in the request. Role, status and supplier link need an ADMIN. */
    @Transactional
    public UserResponse update(AuthUser caller, String id, UpdateUserRequest req) {
        rejectServiceCaller(caller);
        boolean admin = isAdmin(caller);
        if (!admin && !isSelf(caller, id)) {
            throw new ForbiddenException("You can only update your own profile");
        }
        Users user = find(id);

        Role newRole = isBlank(req.getRole()) ? null : Role.parseAssignable(req.getRole());
        boolean roleChange = newRole != null && newRole != user.effectiveRole();
        boolean statusChange = req.getIsActive() != null && req.getIsActive() != user.active();
        if ((roleChange || statusChange) && !admin) {
            throw new ForbiddenException("Only administrators can change a user's role or status");
        }

        if (req.getFullName() != null) {
            user.setFullName(requireText(req.getFullName(), "Full name must not be blank"));
        }
        if (req.getEmail() != null) {
            changeEmail(user, req.getEmail());
        }
        if (statusChange && !req.getIsActive()) {
            guardDeactivation(caller, user);
        }
        if (roleChange) {
            guardRoleChange(user, newRole);
            user.setRole(newRole);
        }
        if (statusChange) {
            user.setIsActive(req.getIsActive());
        }
        if (req.getSupplierId() != null) {
            changeSupplierLink(user, req.getSupplierId(), admin);
        }
        log.info("User '{}' updated by '{}'", user.getId(), caller.username());
        return UserResponse.from(user);
    }

    private void changeEmail(Users user, String requestedEmail) {
        String email = normalizeEmail(requestedEmail);
        boolean emailChanged = !email.equalsIgnoreCase(user.getEmail());
        if (emailChanged && usersRepo.existsByEmailIgnoreCaseAndIdNot(email, user.getId())) {
            throw new ConflictException("Email '" + email + "' is already registered");
        }
        user.setEmail(email);
    }

    /** Links a SUPPLIER account to a supplier record. An empty supplierId removes the link. */
    private void changeSupplierLink(Users user, String requestedSupplierId, boolean admin) {
        if (!admin) {
            throw new ForbiddenException("Only administrators can link an account to a supplier");
        }
        String supplierId = blankToNull(requestedSupplierId);
        if (supplierId != null && user.effectiveRole() != Role.SUPPLIER) {
            throw new BadRequestException("supplierId can only be set for SUPPLIER accounts");
        }
        user.setSupplierId(supplierId);
    }

    @Transactional
    public UserResponse changeRole(AuthUser caller, String id, String role) {
        rejectServiceCaller(caller);
        Role newRole = Role.parseAssignable(role);
        Users user = find(id);
        if (user.getRole() != newRole) {
            guardRoleChange(user, newRole);
            Role previous = user.effectiveRole();
            user.setRole(newRole);
            log.info("Role of '{}' changed {} -> {} by '{}'", user.getId(), previous, newRole, caller.username());
        }
        return UserResponse.from(user);
    }

    @Transactional
    public UserResponse changeStatus(AuthUser caller, String id, boolean active) {
        rejectServiceCaller(caller);
        Users user = find(id);
        if (user.active() != active) {
            if (!active) {
                guardDeactivation(caller, user);
            }
            user.setIsActive(active);
            log.info("User '{}' {} by '{}'", user.getId(), active ? "activated" : "deactivated", caller.username());
        }
        return UserResponse.from(user);
    }

    /** Your own password (the current one is needed), or an ADMIN resetting someone else's password. */
    @Transactional
    public void changePassword(AuthUser caller, String id, PasswordUpdateRequest req) {
        rejectServiceCaller(caller);
        if (!isSelf(caller, id) && !isAdmin(caller)) {
            throw new ForbiddenException("You can only change your own password");
        }
        PasswordService.requireValid(req.getNewpassword());
        Users user = find(id);
        boolean self = isOwnAccount(caller, user);
        if (self) {
            // Users (administrators included) must prove they know their current password.
            requireCurrentPassword(user, req);
        }
        user.setPassword(passwordService.hash(req.getNewpassword()));
        // failures counted against the old password no longer matter; an admin reset also unlocks the account
        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
        log.info("Password of '{}' {} by '{}'", user.getId(), self ? "changed" : "reset", caller.username());
    }

    private void requireCurrentPassword(Users user, PasswordUpdateRequest req) {
        String oldPassword = req.getOldpassword();
        if (oldPassword == null || oldPassword.isEmpty()) {
            throw new BadRequestException("Current password (oldpassword) is required");
        }
        if (passwordService.verify(oldPassword, user.getPassword()) == PasswordService.Match.NO_MATCH) {
            throw new BadRequestException("Current password is incorrect");
        }
        if (req.getNewpassword().equals(oldPassword)) {
            throw new BadRequestException("New password must be different from the current password");
        }
    }

    /**
     * Deletes an account by "retiring" it: the row stays, so the username can never be given to someone else, in
     * any casing. Orders, shipments, invoices and notifications still refer to that username, and a new owner of
     * the name would get them. The retired account answers 404 here and 401 at login like an unknown account, and
     * it is no longer listed; its email address can be used again.
     */
    @Transactional
    public void delete(AuthUser caller, String id) {
        rejectServiceCaller(caller);
        Users user = find(id);
        if (isOwnAccount(caller, user)) {
            throw new ConflictException("You cannot delete your own account");
        }
        if (user.effectiveRole() == Role.ADMIN && user.active()) {
            requireAnotherActiveAdmin(user);
        }
        Instant now = Instant.now();
        // a password nobody knows: even code that forgot to check "retired" could never log in with it
        String unusablePasswordHash = passwordService.hash(UUID.randomUUID().toString());
        user.retire(now, unusablePasswordHash);
        log.info("User '{}' deleted (retired; the username stays reserved) by '{}'", user.getId(), caller.username());
    }

    // ------------------------------------------------------------------ rules

    private void guardDeactivation(AuthUser caller, Users user) {
        if (isOwnAccount(caller, user)) {
            throw new ConflictException("You cannot deactivate your own account");
        }
        if (user.effectiveRole() == Role.ADMIN) {
            requireAnotherActiveAdmin(user);
        }
    }

    private void guardRoleChange(Users user, Role newRole) {
        boolean losesAdminRole = user.effectiveRole() == Role.ADMIN && newRole != Role.ADMIN;
        if (losesAdminRole && user.active()) {
            requireAnotherActiveAdmin(user);
        }
    }

    /**
     * Fails unless an active admin other than {@code user} remains. The rows of the active admins are locked, so
     * two requests at the same moment cannot both remove "the other" admin.
     */
    private void requireAnotherActiveAdmin(Users user) {
        int otherActiveAdmins = 0;
        for (Users admin : usersRepo.lockActiveByRole(Role.ADMIN)) {
            if (!admin.getId().equalsIgnoreCase(user.getId())) {
                otherActiveAdmins++;
            }
        }
        if (otherActiveAdmins == 0) {
            throw new ConflictException("At least one active ADMIN must remain");
        }
    }

    /**
     * The account with this username (in any casing), carrying the username as it is stored. A deleted (retired)
     * account is reported exactly like a missing one (404).
     */
    Users find(String id) {
        if (isBlank(id)) {
            throw new BadRequestException("User id is required");
        }
        Users user = usersRepo.findStoredById(id.trim()).orElse(null);
        if (user == null || user.retired()) {
            throw new ResourceNotFoundException("User not found: " + id);
        }
        return user;
    }

    /**
     * Whether the requested id is the caller's own username. Used for the permission check before any lookup.
     * Upper/lower case is ignored, as in the database: "/users/BOB" can only be bob's own account.
     */
    static boolean isSelf(AuthUser caller, String id) {
        if (caller == null || caller.username() == null || id == null) {
            return false;
        }
        return caller.username().equalsIgnoreCase(id.trim());
    }

    /**
     * Whether a loaded account is the caller's own. Upper/lower case is ignored because the database finds the
     * "admin" row for "/users/ADMIN": an admin must not get around the own-account rules that way.
     */
    static boolean isOwnAccount(AuthUser caller, Users user) {
        if (caller == null || caller.username() == null) {
            return false;
        }
        return caller.username().equalsIgnoreCase(user.getId());
    }

    /** A human administrator (Authz.ADMIN_ONLY): SERVICE tokens do not count. */
    static boolean isAdmin(AuthUser caller) {
        return caller != null && caller.hasRole(Roles.ADMIN) && !caller.hasRole(Roles.SERVICE);
    }

    /** MANAGER, ADMIN or SERVICE: may read any account. */
    static boolean isManagement(AuthUser caller) {
        return caller != null && caller.isPrivileged();
    }

    /** User administration is for people only: a SERVICE token never changes an account, not even "its own". */
    static void rejectServiceCaller(AuthUser caller) {
        if (caller != null && caller.hasRole(Roles.SERVICE)) {
            throw new ForbiddenException(SERVICE_CANNOT_CHANGE_USERS);
        }
    }

    /** 400 for a username that starts with "SUP-" (in any casing), because it would look like a supplier id. */
    static void requireAllowedUsername(String username) {
        if (username == null) {
            return;
        }
        boolean startsWithSupplierPrefix = username.trim()
                .regionMatches(true, 0, SUPPLIER_ID_PREFIX, 0, SUPPLIER_ID_PREFIX.length());
        if (startsWithSupplierPrefix) {
            throw new BadRequestException(SUPPLIER_NAMESPACE_MESSAGE);
        }
    }

    /** Emails are stored trimmed and in lower case. */
    static String normalizeEmail(String email) {
        return requireText(email, "Email is required").toLowerCase(Locale.ROOT);
    }

    /** The trimmed text, or a 400 with the given message when it is null or blank. */
    private static String requireText(String value, String message) {
        if (isBlank(value)) {
            throw new BadRequestException(message);
        }
        return value.trim();
    }
}
