package com.example.springapp.bootstrap;

import com.example.springapp.config.BootstrapAdmin;
import com.example.springapp.models.Role;
import com.example.springapp.models.Users;
import com.example.springapp.repositories.UsersRepo;
import com.example.springapp.service.UsersService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

import static com.example.springapp.util.TextUtils.blankToNull;

/**
 * Prepares the user data when the service starts. It can run on every start without doing harm:
 * <ol>
 * <li>rows from before roles existed get their {@code role} (from the old {@code type} column);</li>
 * <li>the bootstrap administrator is created if it is missing (password from ADMIN_PASSWORD), and at least one
 * active ADMIN always remains;</li>
 * <li>the accounts of the optional seed file {@code app.seed.users-file} (env SEED_USERS_FILE) are created;
 * no account data is kept in the code ({@link SeedUser}).</li>
 * </ol>
 * An existing account is never overwritten (a changed password survives a restart), and a deleted (retired)
 * account is never created again or re-enabled: its username stays taken.
 *
 * <p>It is a {@link SmartInitializingSingleton}: it runs after all beans exist but before the web server opens
 * its port, so no request (for example a signup that takes the admin username) can come in before the seeding
 * is done. A failure stops the start-up.
 */
@Component
@Slf4j
public class DataSeeder implements SmartInitializingSingleton {

    private final UsersRepo usersRepo;
    private final UsersService usersService;
    /** Runs the whole seeding in one database transaction. */
    private final TransactionTemplate transactionTemplate;
    private final BootstrapAdmin admin;
    private final List<SeedUser> seedUsers;

    @Autowired
    public DataSeeder(UsersRepo usersRepo, UsersService usersService, PlatformTransactionManager transactionManager,
            BootstrapAdmin admin, ObjectMapper objectMapper,
            @Value("${app.seed.users-file:}") String seedUsersFile) {
        this(usersRepo, usersService, transactionManager, admin, SeedUser.load(objectMapper, seedUsersFile));
    }

    DataSeeder(UsersRepo usersRepo, UsersService usersService, PlatformTransactionManager transactionManager,
            BootstrapAdmin admin, List<SeedUser> seedUsers) {
        this.usersRepo = usersRepo;
        this.usersService = usersService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.admin = admin;
        this.seedUsers = List.copyOf(seedUsers);
    }

    @Override
    public void afterSingletonsInstantiated() {
        transactionTemplate.executeWithoutResult(status -> seed());
    }

    void seed() {
        backfillLegacyRows();
        ensureAdmin();
        createSeedUsers();
    }

    private void backfillLegacyRows() {
        List<Users> legacyRows = usersRepo.findByRoleIsNull();
        for (Users user : legacyRows) {
            user.setRole(Role.fromLegacyType(user.getType()));
            if (user.getIsActive() == null && !user.retired()) {
                user.setIsActive(Boolean.TRUE);
            }
        }
        if (!legacyRows.isEmpty()) {
            log.info("Back-filled role for {} legacy user row(s)", legacyRows.size());
        }
    }

    /** Creates the bootstrap admin if its username is free, and makes sure an active ADMIN exists. */
    private void ensureAdmin() {
        Users account = usersRepo.findStoredById(admin.username()).orElse(null);
        if (account == null) {
            account = createBootstrapAdmin();
        }
        boolean activeAdminExists = !usersRepo.lockActiveByRole(Role.ADMIN).isEmpty();
        if (!activeAdminExists) {
            reEnableBootstrapAdmin(account);
        }
    }

    /** Returns the new account, or null when the admin email already belongs to another account. */
    private Users createBootstrapAdmin() {
        if (usersRepo.existsByEmailIgnoreCase(admin.email())) {
            log.error("Cannot create bootstrap admin '{}': email {} is used by another account",
                    admin.username(), admin.email());
            return null;
        }
        Users created = usersService.registerAccount(admin.username(), "System Administrator", admin.email(),
                admin.password(), Role.ADMIN, true);
        log.info("Created bootstrap admin '{}'", admin.username());
        return created;
    }

    /**
     * Called when no active ADMIN is left. The bootstrap account is re-enabled only if it already is an ADMIN
     * account. An account with another role that holds the admin username (for example one registered through
     * public signup) is never made an admin: the start-up fails instead. A deleted (retired) bootstrap account
     * is never re-enabled either; that is only logged as an error.
     */
    private void reEnableBootstrapAdmin(Users account) {
        if (account == null) {
            log.error("No active ADMIN account exists and the bootstrap admin could not be created");
            return;
        }
        if (account.retired()) {
            log.error("No active ADMIN account exists and the bootstrap admin '{}' was deleted; a deleted account is "
                    + "never re-enabled and its username stays reserved. Give an existing account the ADMIN role in "
                    + "the database, or set ADMIN_USERNAME/ADMIN_EMAIL to an unused username and email.",
                    account.getId());
            return;
        }
        if (account.effectiveRole() != Role.ADMIN) {
            log.error("No active ADMIN account exists and the bootstrap admin username '{}' belongs to a {} account. "
                    + "Refusing to promote it: give an existing account the ADMIN role in the database, or set "
                    + "ADMIN_USERNAME/ADMIN_EMAIL to an unused username and email.",
                    account.getId(), account.effectiveRole());
            throw new IllegalStateException("Bootstrap admin username '" + account.getId()
                    + "' is held by a non-ADMIN account; refusing to promote it");
        }
        account.setIsActive(Boolean.TRUE);
        log.warn("No active ADMIN account found - re-enabled the bootstrap admin '{}'", account.getId());
    }

    /** Creates the accounts of the seed file (app.seed.users-file) that do not exist yet. */
    private void createSeedUsers() {
        int created = 0;
        for (SeedUser seed : seedUsers) {
            boolean alreadyExists = usersRepo.existsById(seed.username())
                    || usersRepo.existsByEmailIgnoreCase(seed.email());
            if (alreadyExists) {
                continue;
            }
            Users user = usersService.registerAccount(seed.username(), seed.fullName(), seed.email(),
                    seed.password(), seed.role(), true);
            String supplierId = blankToNull(seed.supplierId());
            if (supplierId != null) {
                user.setSupplierId(supplierId);
            }
            created++;
        }
        if (created > 0) {
            log.info("Seeded {} user(s) from app.seed.users-file", created);
        }
    }
}
